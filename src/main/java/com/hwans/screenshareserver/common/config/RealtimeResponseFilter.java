package com.hwans.screenshareserver.common.config;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Asks a reverse proxy (nginx) not to collect the responses of the realtime connection.
 * Where WebSocket is blocked, SockJS streams messages over a response that never ends; a proxy that
 * buffers it delivers nothing, and the browser waits a long time before trying the next transport.
 */
@Component
public class RealtimeResponseFilter extends OncePerRequestFilter {
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/ws/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        response.setHeader("X-Accel-Buffering", "no");
        filterChain.doFilter(request, response);
    }
}
