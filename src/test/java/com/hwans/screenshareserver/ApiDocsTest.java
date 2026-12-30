package com.hwans.screenshareserver;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiDocsTest {
    @LocalServerPort
    private int port;

    @Test
    void openApi3DocumentIsServed() throws Exception {
        var response = get("/v3/api-docs");
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"openapi\":\"3."), response.body());
    }

    // springfox cannot write the bearer scheme in the Swagger 2 format, so that document is switched off
    @Test
    void swagger2DocumentIsNotFoundInsteadOfFailing() throws Exception {
        assertEquals(404, get("/v2/api-docs").statusCode());
    }

    @Test
    void swaggerUiOffersOnlyTheDocumentThatWorks() throws Exception {
        assertEquals(200, get("/swagger-ui/index.html").statusCode());
        var resources = get("/swagger-resources").body();
        assertTrue(resources.contains("/v3/api-docs"), resources);
        assertFalse(resources.contains("/v2/api-docs"), resources);
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }
}
