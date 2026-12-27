package com.hwans.screenshareserver.common.logging;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.logstash.logback.marker.Markers;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.stream.Collectors;

@Component
@Slf4j(topic = "ioLog")
public class LoggingFilter extends OncePerRequestFilter {
    private static final String RequestType = "REQUEST";
    private static final String ResponseType = "RESPONSE";
    private static final String WEB_SOCKET_PATH = "/ws/";

    /**
     * SockJS falls back to streamed and long-polled responses where WebSockets are blocked. Those
     * must reach the client as they are written, which the buffered response would prevent.
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith(WEB_SOCKET_PATH);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        try {
            MDC.put("traceId", UUID.randomUUID().toString());
            MDC.put("clientIp", getRemoteAddr(request));
            if (isAsyncDispatch(request)) {
                filterChain.doFilter(request, response);
            } else {
                doFilterWrapped(new RequestWrapper(request), new ResponseWrapper(response), filterChain);
            }
        } finally {
            MDC.clear();
        }
    }

    protected void doFilterWrapped(RequestWrapper request, ContentCachingResponseWrapper response, FilterChain filterChain) throws ServletException, IOException {
        try {
            logRequest(request);
            filterChain.doFilter(request, response);
        } finally {
            logResponse(request, response);
            response.copyBodyToResponse();
        }
    }

    private static void logRequest(RequestWrapper request) throws IOException {
        var headers = LogMasking.headers(request);

        var parameters = Collections.list(request.getParameterNames()).stream()
                .collect(Collectors.toMap(name -> name, request::getParameter));


        var marker = Markers.append("io", HttpData
                .builder()
                .type(RequestType)
                .uri(getUri(request))
                .method(request.getMethod().toUpperCase())
                .contentType(request.getContentType())
                .contentLength(request.getContentLength())
                .payload(getPayloadString(request.getContentType(), request.getInputStream()))
                .headers(headers)
                .parameters(parameters)
                .build());

        log.info(marker, null);
    }

    private static void logResponse(RequestWrapper request, ContentCachingResponseWrapper response) throws IOException {
        var headers = LogMasking.headers(request);

        var marker = Markers.append("io", HttpData
                .builder()
                .type(ResponseType)
                .uri(getUri(request))
                .method(request.getMethod().toUpperCase())
                .contentType(response.getContentType())
                .contentLength(response.getContentSize())
                .httpStatus(response.getStatus())
                .payload(getPayloadString(response.getContentType(), response.getContentInputStream()))
                .headers(headers)
                .build());

        log.info(marker, null);
    }

    private static String getRemoteAddr(HttpServletRequest request) {
        var clientIp = request.getHeader("X-Forwarded-For");

        if (clientIp == null || clientIp.length() == 0 || "unknown".equalsIgnoreCase(clientIp)) {
            clientIp = request.getHeader("Proxy-Client-IP");
        }
        if (clientIp == null || clientIp.length() == 0 || "unknown".equalsIgnoreCase(clientIp)) {
            clientIp = request.getHeader("WL-Proxy-Client-IP");
        }
        if (clientIp == null || clientIp.length() == 0 || "unknown".equalsIgnoreCase(clientIp)) {
            clientIp = request.getHeader("HTTP_CLIENT_IP");
        }
        if (clientIp == null || clientIp.length() == 0 || "unknown".equalsIgnoreCase(clientIp)) {
            clientIp = request.getHeader("HTTP_X_FORWARDED_FOR");
        }
        if (clientIp == null || clientIp.length() == 0 || "unknown".equalsIgnoreCase(clientIp)) {
            clientIp = request.getRemoteAddr();
        }

        return clientIp;
    }

    private static String getUri(HttpServletRequest request) {
        var queryString = request.getQueryString();
        return queryString == null ? request.getRequestURI() : request.getRequestURI() + "?" + queryString;
    }

    private static String getPayloadString(String contentType, InputStream inputStream) throws IOException {
        // Everything this service exchanges is JSON; the rest is static content of the API document.
        if (contentType == null || !MediaType.APPLICATION_JSON.includes(MediaType.valueOf(contentType))) {
            return null;
        }
        return LogMasking.json(StreamUtils.copyToByteArray(inputStream));
    }

    @Getter
    @Builder
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private static class HttpData {
        String type;
        Integer httpStatus;
        String contentType;
        Integer contentLength;
        String uri;
        String method;
        String payload;
        Map<String, String> headers;
        Map<String, String> parameters;

        public Integer getContentLength() {
            if (this.contentLength < 0) {
                return null;
            }

            return this.contentLength;
        }
    }
}
