package com.yushuai.yushuai_service.online.identity;

import com.yushuai.yushuai_service.online.config.OnlineProperties;
import com.yushuai.yushuai_service.online.transport.OnlineHandshakeInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import jakarta.servlet.http.Cookie;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OnlineHandshakeInterceptorTest {
    private static final String TICKET = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String COOKIE = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final String ORIGIN = "http://127.0.0.1:5173";

    @Test void forwardsOnlyValidatedPrincipalAndNeverTicketProtocol() {
        OnlineIdentityService identity = mock(OnlineIdentityService.class);
        OnlinePrincipal principal = new OnlinePrincipal(new OnlinePlayer("p1", "访客", "guest"), "private", 1, Long.MAX_VALUE);
        when(identity.consumeTicket(TICKET, COOKIE, ORIGIN)).thenReturn(principal);
        Map<String, Object> attributes = new HashMap<>();
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertTrue(handshake(identity, request(), response, attributes));
        assertEquals(1, attributes.size());
        assertSame(principal, attributes.get(OnlineHandshakeInterceptor.PRINCIPAL_ATTRIBUTE));
        assertNull(response.getHeader("Sec-WebSocket-Protocol"), "Only the handshake handler selects online-v1 later");
        verify(identity).consumeTicket(TICKET, COOKIE, ORIGIN);
    }

    @Test void rejectsUntrustedOriginDuplicateCookieAndQueryBeforeConsumingTicket() {
        OnlineIdentityService identity = mock(OnlineIdentityService.class);
        MockHttpServletRequest badOrigin = request();
        badOrigin.removeHeader("Origin"); badOrigin.addHeader("Origin", "http://127.0.0.1:5173.attacker.invalid");
        assertRejected(identity, badOrigin, 403);
        MockHttpServletRequest missingOrigin = request(); missingOrigin.removeHeader("Origin");
        assertRejected(identity, missingOrigin, 403);
        MockHttpServletRequest duplicateOrigin = request(); duplicateOrigin.addHeader("Origin", ORIGIN);
        assertRejected(identity, duplicateOrigin, 403);
        MockHttpServletRequest duplicateCookie = request();
        duplicateCookie.setCookies(new Cookie(OnlineIdentityService.COOKIE_NAME, COOKIE), new Cookie(OnlineIdentityService.COOKIE_NAME, COOKIE));
        assertRejected(identity, duplicateCookie, 401);
        MockHttpServletRequest query = request(); query.setQueryString("ticket=not-allowed");
        assertRejected(identity, query, 400);
        verify(identity, never()).consumeTicket(any(), any(), any());
    }

    @Test void requiresOneWellFormedTicketAndDoesNotExposeAccessException() {
        OnlineIdentityService identity = mock(OnlineIdentityService.class);
        for (String protocols : new String[] {"online-v1", "online-v1,ticket." + TICKET + ",ticket." + TICKET,
                "online-v1,ticket.short", "ticket." + TICKET + ",online-v1"}) {
            MockHttpServletRequest request = request(); request.removeHeader("Sec-WebSocket-Protocol"); request.addHeader("Sec-WebSocket-Protocol", protocols);
            assertRejected(identity, request, 401);
        }
        verify(identity, never()).consumeTicket(any(), any(), any());
        when(identity.consumeTicket(TICKET, COOKIE, ORIGIN)).thenThrow(new OnlineAccessException("AUTH_REQUIRED", "safe", HttpStatus.UNAUTHORIZED, false, null));
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertFalse(handshake(identity, request(), response, new HashMap<>()));
        assertEquals(401, response.getStatus());
        assertEquals(0, response.getContentAsByteArray().length);
    }

    @Test void disabledHandshakeRejectsBeforeConsumingEvenAWellFormedTicket() {
        OnlineIdentityService identity = mock(OnlineIdentityService.class);
        OnlineProperties properties = new OnlineProperties(); properties.setEnabled(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        ServletServerHttpResponse serverResponse = new ServletServerHttpResponse(response);
        Map<String, Object> attributes = new HashMap<>();
        assertFalse(new OnlineHandshakeInterceptor(identity, properties).beforeHandshake(
                new ServletServerHttpRequest(request()), serverResponse, new TextWebSocketHandler(), attributes));
        // The real WebSocketHttpRequestHandler closes the wrapper on rejection; this flushes its deferred headers.
        serverResponse.close();
        assertEquals(503, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertTrue(attributes.isEmpty());
        verifyNoInteractions(identity);
    }

    private void assertRejected(OnlineIdentityService identity, MockHttpServletRequest request, int status) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();
        assertFalse(handshake(identity, request, response, attributes));
        assertEquals(status, response.getStatus()); assertTrue(attributes.isEmpty());
    }
    private boolean handshake(OnlineIdentityService identity, MockHttpServletRequest request, MockHttpServletResponse response, Map<String, Object> attributes) {
        return new OnlineHandshakeInterceptor(identity, new OnlineProperties()).beforeHandshake(
                new ServletServerHttpRequest(request), new ServletServerHttpResponse(response), new TextWebSocketHandler(), attributes);
    }
    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/online");
        request.setServerName("127.0.0.1"); request.setServerPort(9090);
        request.addHeader("Origin", ORIGIN);
        request.addHeader("Sec-WebSocket-Protocol", "online-v1,ticket." + TICKET);
        request.setCookies(new Cookie(OnlineIdentityService.COOKIE_NAME, COOKIE));
        return request;
    }
}
