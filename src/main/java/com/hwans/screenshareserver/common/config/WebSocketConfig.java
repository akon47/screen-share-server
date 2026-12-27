package com.hwans.screenshareserver.common.config;

import com.hwans.screenshareserver.service.sharing.SharingService;
import com.hwans.screenshareserver.service.sharing.SharingWebSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

@Configuration
@RequiredArgsConstructor
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
    private static final int MAX_TEXT_MESSAGE_BYTES = 64 * 1024;

    private final SharingWebSocketHandler sharingWebSocketHandler;

    @Value("${allowedOrigins}")
    private String[] allowedOrigins;

    /**
     * A session description with many codecs comes close to the default limit of 8 KB,
     * and exceeding it closes the connection.
     */
    @Bean
    public ServletServerContainerFactoryBean webSocketContainer() {
        var container = new ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(MAX_TEXT_MESSAGE_BYTES);
        return container;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(sharingWebSocketHandler, "/ws")
                .setAllowedOrigins(allowedOrigins)
                .withSockJS();
    }
}
