package com.ipl.backend_ipl_auction.config;

import com.ipl.backend_ipl_auction.auth.GoogleLogin;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final TaskScheduler heartbeatScheduler;

    public WebSocketConfig(@Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler heartbeatScheduler) {
        this.heartbeatScheduler = heartbeatScheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.setPreserveReceiveOrder(true);
        var login = new HttpSessionHandshakeInterceptor(List.of(GoogleLogin.ATTRIBUTE));
        login.setCopyHttpSessionId(false);
        registry.addEndpoint("/ws")
                .addInterceptors(login)
                .setAllowedOriginPatterns("*")
                .withSockJS();
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.setPreservePublishOrder(true);
        registry.enableSimpleBroker("/topic", "/queue")
                .setTaskScheduler(heartbeatScheduler)
                .setHeartbeatValue(new long[] {10000, 10000});
        registry.setApplicationDestinationPrefixes("/app");
    }

    // Clients may subscribe to their own private queues, never to raw broker queues.
    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                var headers = message.getHeaders();
                var type = SimpMessageHeaderAccessor.getMessageType(headers);
                String destination = SimpMessageHeaderAccessor.getDestination(headers);
                var attributes = SimpMessageHeaderAccessor.getSessionAttributes(headers);
                if (type == SimpMessageType.MESSAGE && attributes != null
                        && attributes.get(GoogleLogin.IN_USE) instanceof GoogleLogin login && !login.active()) {
                    throw new IllegalStateException("Google session expired. Sign in again.");
                }
                if (type == SimpMessageType.MESSAGE && (destination == null || !destination.startsWith("/app/rooms/"))) {
                    return null;
                }
                if (type == SimpMessageType.SUBSCRIBE && (destination == null ||
                        !(destination.matches("/user/queue/(joined|errors|trades|picks|players)") ||
                          destination.matches("/topic/room/[a-zA-Z0-9_-]+/[a-z-]+")))) {
                    return null;
                }
                return message;
            }
        });
    }
}
