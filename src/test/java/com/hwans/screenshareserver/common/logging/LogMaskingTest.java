package com.hwans.screenshareserver.common.logging;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class LogMaskingTest {
    private static String json(String content) {
        return LogMasking.json(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void hidesPasswordsTokensAndConversations() {
        assertEquals("{\"password\":\"***\",\"title\":\"t\",\"isPublic\":true}", json("{\"password\":\"1234\",\"title\":\"t\",\"isPublic\":true}"));
        assertEquals("{\"userId\":\"u\",\"hostToken\":\"***\"}", json("{\"userId\":\"u\",\"hostToken\":\"a.b.c\"}"));
        assertEquals("{\"data\":[{\"id\":1,\"message\":\"***\"}]}", json("{\"data\":[{\"id\":1,\"message\":\"hi\"}]}"));
        assertEquals("{\"iceServers\":[{\"urls\":[\"turn:x\"],\"credential\":\"***\"}]}", json("{\"iceServers\":[{\"urls\":[\"turn:x\"],\"credential\":\"c\"}]}"));
    }

    @Test
    void keepsTheTextOfErrors() {
        assertEquals("{\"name\":\"not_found\",\"message\":\"does not exist.\"}", json("{\"name\":\"not_found\",\"message\":\"does not exist.\"}"));
    }

    @Test
    void doesNotQuoteWhatItCannotRead() {
        assertEquals("(18 bytes, not valid JSON)", json("{\"password\":\"1234\""));
        assertNull(json(""));
    }

    @Test
    void hidesCredentialsInHeaders() {
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "a.b.c");
        request.addHeader("User-Agent", "test");
        var headers = LogMasking.headers(request);
        assertEquals("***", headers.get("Authorization"));
        assertEquals("test", headers.get("User-Agent"));
    }
}
