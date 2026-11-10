package com.yushuai.yushuai_service.online.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.yushuai.yushuai_service.online.transport.OnlinePresenceCoordinator;
import com.yushuai.yushuai_service.service.system.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.Arrays;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Starts only the isolated online application; disabled online must not disable existing account APIs. */
@SpringBootTest(classes = OnlineTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=online-isolated-test", "server.address=127.0.0.1",
                "yushuai.online.enabled=false", "yushuai.online.cookie-secure=false",
                "logging.level.org.springframework.web.socket=WARN"})
class OnlineDisabledIntegrationTest {
    static { System.setProperty("sun.net.http.allowRestrictedHeaders", "true"); }
    @LocalServerPort private int port;
    @Autowired private TestRestTemplate http;
    @Autowired private OnlinePresenceCoordinator coordinator;
    @Autowired private JwtService jwt;

    @Test void disabledSessionAndHandshakeDoNotAuthorizeOrStartWorkersWhileAccountApiStillWorks() throws Exception {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setOutputStreaming(false); factory.setConnectTimeout(5000); factory.setReadTimeout(5000);
        http.getRestTemplate().setRequestFactory(factory);
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin("http://localhost:5173"); headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> denied = http.exchange("/api/online/session", HttpMethod.POST,
                new HttpEntity<String>("{}", headers), JsonNode.class);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, denied.getStatusCode());
        assertEquals("ONLINE_DISABLED", denied.getBody().path("code").asText());
        assertFalse(denied.getBody().path("retryable").asBoolean());
        assertNull(denied.getHeaders().getFirst(HttpHeaders.SET_COOKIE));
        ResponseEntity<String> deniedSocket = http.exchange("/ws/online", HttpMethod.GET,
                new HttpEntity<String>(null, headers), String.class);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, deniedSocket.getStatusCode());
        assertEquals("no-store", deniedSocket.getHeaders().getCacheControl());
        WebSocketHttpHeaders upgrade = new WebSocketHttpHeaders(); upgrade.setOrigin("http://localhost:5173");
        upgrade.setSecWebSocketProtocol(Arrays.asList("online-v1", "ticket.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"));
        assertThrows(Exception.class, () -> new StandardWebSocketClient().doHandshake(new TextWebSocketHandler(), upgrade,
                URI.create("ws://127.0.0.1:" + port + "/ws/online")).get(5, TimeUnit.SECONDS));

        headers.setBearerAuth(jwt.generateToken(OnlineTestApplication.testUser(17, 1)));
        assertEquals(HttpStatus.OK, http.exchange("/api/online/private-check", HttpMethod.GET,
                new HttpEntity<String>(null, headers), String.class).getStatusCode());
        // These test-only inspections prove the kill switch avoids idle timer wakeups and worker threads.
        Object games = ReflectionTestUtils.getField(coordinator, "games");
        assertNull(ReflectionTestUtils.getField(games, "pulse"));
        assertEquals(0, ((ThreadPoolExecutor) ReflectionTestUtils.getField(games, "workers")).getPoolSize());
        assertEquals(0, ((ThreadPoolExecutor) ReflectionTestUtils.getField(coordinator, "senderExecutor")).getPoolSize());
        // Inspect our own field, then use executor metrics without reflecting into Java internals.
        ScheduledThreadPoolExecutor timer = (ScheduledThreadPoolExecutor) ReflectionTestUtils.getField(coordinator, "scheduler");
        assertEquals(0, timer.getQueue().size()); assertEquals(0, timer.getPoolSize());
    }
}
