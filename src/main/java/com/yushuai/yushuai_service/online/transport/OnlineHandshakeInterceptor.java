package com.yushuai.yushuai_service.online.transport;

import com.yushuai.yushuai_service.online.config.OnlineProperties;
import com.yushuai.yushuai_service.online.identity.OnlineAccessException;
import com.yushuai.yushuai_service.online.identity.OnlineIdentityService;
import com.yushuai.yushuai_service.online.identity.OnlinePrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Ticket transport is deliberately isolated here: never copy request headers into attributes or logs. */
public final class OnlineHandshakeInterceptor implements HandshakeInterceptor {
    public static final String PRINCIPAL_ATTRIBUTE = "online.validatedPrincipal";
    public static final String PROTOCOL = "online-v1";
    private final OnlineIdentityService identities;
    private final OnlineProperties properties;

    public OnlineHandshakeInterceptor(OnlineIdentityService identities, OnlineProperties properties) {
        this.identities = identities;
        this.properties = properties;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler handler, Map<String, Object> attributes) {
        response.getHeaders().setCacheControl("no-store");
        try {
            properties.requireEnabled();
            List<String> origins = request.getHeaders().get("Origin");
            if (origins == null || origins.size() != 1) return reject(response, HttpStatus.FORBIDDEN);
            String origin = origins.get(0);
            properties.requireAllowedOrigin(origin);
            if (!(request instanceof ServletServerHttpRequest) || request.getURI().getRawQuery() != null) {
                return reject(response, HttpStatus.BAD_REQUEST);
            }
            List<String> protocols = new ArrayList<>();
            List<String> headerValues = request.getHeaders().get("Sec-WebSocket-Protocol");
            if (headerValues != null) for (String header : headerValues) {
                for (String item : header.split(",", -1)) protocols.add(item.trim());
            }
            if (protocols.size() != 2 || !PROTOCOL.equals(protocols.get(0))
                    || !protocols.get(1).matches("ticket\\.[A-Za-z0-9_-]{43}")) {
                return reject(response, HttpStatus.UNAUTHORIZED);
            }
            String cookieValue = OnlineIdentityService.readCookieCredential(
                    ((ServletServerHttpRequest) request).getServletRequest().getCookies());
            OnlinePrincipal principal = identities.consumeTicket(protocols.get(1).substring(7), cookieValue, origin);
            attributes.put(PRINCIPAL_ATTRIBUTE, principal);
            return true;
        } catch (OnlineAccessException ex) {
            return reject(response, ex.getStatus());
        }
    }

    private boolean reject(ServerHttpResponse response, HttpStatus status) { response.setStatusCode(status); return false; }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception exception) {
        // No logging of request headers, URL, or failures that could include the ticket.
    }
}
