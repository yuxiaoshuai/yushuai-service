package com.yushuai.yushuai_service.online.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.online.config.OnlineProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

// Load the actual production profile, not copied test origins. The isolated app
// excludes database/AI beans; every HTTP/WS target remains a loopback random port.
@SpringBootTest(classes = OnlineTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.profiles.active=prod", "server.address=127.0.0.1",
                "logging.level.org.springframework.web.socket=WARN"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OnlineProductionOriginIntegrationTest {
    static { System.setProperty("sun.net.http.allowRestrictedHeaders", "true"); }
    private static final String ORIGIN = "https://yushuai.online";
    @LocalServerPort private int port;
    @Autowired private TestRestTemplate http;
    @Autowired private OnlineProperties properties;
    @Autowired private Environment environment;

    @BeforeEach void configureClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setOutputStreaming(false);
        factory.setConnectTimeout(5000); factory.setReadTimeout(5000);
        http.getRestTemplate().setRequestFactory(factory);
    }

    @Test void productionSiteCanObtainSecureGuestCookieAndUpgradeWithTheSameOrigin() throws Exception {
        assertArrayEquals(new String[] {"prod"}, environment.getActiveProfiles());
        ResponseEntity<String> response = bootstrap(ORIGIN);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(Collections.singletonList(ORIGIN), properties.getAllowedOrigins());
        assertTrue(properties.isCookieSecure());
        assertEquals(ORIGIN, response.getHeaders().getAccessControlAllowOrigin());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        String setCookie = response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertNotNull(setCookie);
        // Assert only flags, never dump a generated cookie or ticket on failure.
        assertTrue(setCookie.contains("Secure"));
        assertTrue(setCookie.contains("HttpOnly"));
        assertTrue(setCookie.contains("SameSite=Lax"));
        JsonNode body = new ObjectMapper().readTree(response.getBody());
        assertEquals("guest", body.path("player").path("identityKind").asText());
        assertEquals(43, body.path("wsTicket").asText().length());

        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin(ORIGIN);
        headers.set(HttpHeaders.COOKIE, setCookie.split(";", 2)[0]);
        headers.setSecWebSocketProtocol(Arrays.asList("online-v1", "ticket." + body.path("wsTicket").asText()));
        // The native test client explicitly forwards the cookie over loopback;
        // this tests server authorization, not production TLS/browser cookie delivery.
        WebSocketSession socket = new StandardWebSocketClient().doHandshake(new TextWebSocketHandler(), headers,
                URI.create("ws://127.0.0.1:" + port + "/ws/online")).get(5, TimeUnit.SECONDS);
        try {
            assertTrue(socket.isOpen());
            assertEquals("online-v1", socket.getAcceptedProtocol());
        } finally { socket.close(CloseStatus.NORMAL); }
    }

    @Test void productionOnlineDoesNotInheritBroaderLegacyCorsOrigins() {
        // chat is allowed by legacy /** CORS, but not the exact online endpoint.
        for (String origin : Arrays.asList("https://chat.yushuai.online", "https://attacker.invalid", "http://localhost:5173")) {
            ResponseEntity<String> response = bootstrap(origin);
            assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
            assertNull(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE));
        }
    }

    private ResponseEntity<String> bootstrap(String origin) {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(origin); headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange("/api/online/session", HttpMethod.POST, new HttpEntity<String>("{}", headers), String.class);
    }
}
