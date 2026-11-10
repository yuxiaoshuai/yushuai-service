package com.yushuai.yushuai_service.online.transport;

import com.yushuai.yushuai_service.online.identity.OnlinePrincipal;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.SubProtocolCapable;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.standard.StandardWebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import java.util.Collections;
import java.util.List;

/** Socket callbacks only forward lifecycle and frames; no invitation/room/game state lives here. */
public final class OnlineWebSocketHandler extends AbstractWebSocketHandler implements SubProtocolCapable {
    private final OnlinePresenceCoordinator coordinator;

    public OnlineWebSocketHandler(OnlinePresenceCoordinator coordinator) { this.coordinator = coordinator; }

    @Override public List<String> getSubProtocols() { return Collections.singletonList(OnlineHandshakeInterceptor.PROTOCOL); }

    @Override public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(32768);
        session.setBinaryMessageSizeLimit(1);
        if (session instanceof StandardWebSocketSession) {
            // Spring's standard session uses BasicRemote; bound Tomcat's blocking send as well as async sends.
            jakarta.websocket.Session nativeSession = ((StandardWebSocketSession) session).getNativeSession();
            nativeSession.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", OnlinePresenceCoordinator.SEND_TIMEOUT_MS);
        }
        Object principal = session.getAttributes().get(OnlineHandshakeInterceptor.PRINCIPAL_ATTRIBUTE);
        coordinator.connected(session, principal instanceof OnlinePrincipal ? (OnlinePrincipal) principal : null);
    }

    @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) { coordinator.text(session, message.getPayload()); }
    @Override protected void handlePongMessage(WebSocketSession session, PongMessage message) { coordinator.pong(session); }
    @Override protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) { coordinator.rejectedBinary(session); }
    @Override public void handleTransportError(WebSocketSession session, Throwable exception) { coordinator.disconnected(session); }
    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) { coordinator.disconnected(session); }
}
