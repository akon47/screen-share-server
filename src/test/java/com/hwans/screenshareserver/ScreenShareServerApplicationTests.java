package com.hwans.screenshareserver;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ScreenShareServerApplicationTests {
    @LocalServerPort
    private int port;

    @Test
    void contextLoads() {
    }

    // The transport SockJS falls back to where WebSocket is blocked
    @Test
    void xhrStreamingOpensAndStaysOpen() throws Exception {
        var session = UUID.randomUUID().toString().substring(0, 8);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ws/123/" + session + "/xhr_streaming"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        var response = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).get(10, TimeUnit.SECONDS);
        assertEquals(200, response.statusCode());
        assertEquals("no", response.headers().firstValue("X-Accel-Buffering").orElse(null));
        try (var body = response.body()) {
            // 2048 characters and a line break, then the opening frame
            var opening = CompletableFuture.supplyAsync(() -> read(body, 2048 + 1 + 2)).get(10, TimeUnit.SECONDS);
            assertTrue(opening.endsWith("o\n"), "no opening frame");

            var end = CompletableFuture.runAsync(() -> {
                while (!read(body, 1).isEmpty()) {
                    // keep reading
                }
            });
            assertThrows(TimeoutException.class, () -> end.get(3, TimeUnit.SECONDS), "the response ended");
        }
    }

    private static String read(java.io.InputStream in, int count) {
        try {
            return new String(in.readNBytes(count), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            return "";
        }
    }
}
