package com.yushuai.yushuai_service.online.transport;

import com.yushuai.yushuai_service.online.config.OnlineProperties;
import com.yushuai.yushuai_service.online.identity.OnlineIdentityService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

@Configuration
@EnableWebSocket
public class OnlineWebSocketConfig implements WebSocketConfigurer {
    private final OnlineIdentityService identities;
    private final OnlineProperties properties;

    public OnlineWebSocketConfig(OnlineIdentityService identities, OnlineProperties properties) {
        this.identities = identities;
        this.properties = properties;
    }

    // Disabled online keeps the existing site/controllers available without starting heartbeat or game tasks.
    @Bean public OnlinePresenceCoordinator onlinePresenceCoordinator() { return new OnlinePresenceCoordinator(identities, properties.isEnabled()); }
    @Bean public OnlineWebSocketHandler onlineWebSocketHandler() { return new OnlineWebSocketHandler(onlinePresenceCoordinator()); }

    @Bean public ServletServerContainerFactoryBean onlineWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(32768);
        container.setMaxBinaryMessageBufferSize(1);
        container.setAsyncSendTimeout(OnlinePresenceCoordinator.SEND_TIMEOUT_MS);
        return container;
    }

    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(onlineWebSocketHandler(), "/ws/online")
                .addInterceptors(new OnlineHandshakeInterceptor(identities, properties))
                .setAllowedOrigins(properties.getAllowedOrigins().toArray(new String[0]));
    }
}
