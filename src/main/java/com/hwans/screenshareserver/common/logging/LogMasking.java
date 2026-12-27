package com.hwans.screenshareserver.common.logging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Keeps passwords, tokens and conversations out of the request log.
 */
final class LogMasking {
    private static final String MASK = "***";
    private static final Set<String> SECRET_HEADERS = Set.of("authorization", "cookie", "proxy-authorization");
    private static final Set<String> SECRET_FIELDS = Set.of(
            "password", "token", "hostToken", "guestToken", "authorizationToken", "username", "credential");
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private LogMasking() {
    }

    static Map<String, String> headers(HttpServletRequest request) {
        return Collections.list(request.getHeaderNames()).stream()
                .collect(Collectors.toMap(name -> name,
                        name -> SECRET_HEADERS.contains(name.toLowerCase(Locale.ROOT)) ? MASK : request.getHeader(name),
                        (first, second) -> first));
    }

    static String json(byte[] content) {
        if (content.length == 0) {
            return null;
        }
        try {
            var root = OBJECT_MAPPER.readTree(content);
            mask(root);
            return OBJECT_MAPPER.writeValueAsString(root);
        } catch (IOException e) {
            // What cannot be understood cannot be masked either.
            return "(" + content.length + " bytes, not valid JSON)";
        }
    }

    private static void mask(JsonNode node) {
        if (node instanceof ObjectNode object) {
            var names = new ArrayList<String>();
            object.fieldNames().forEachRemaining(names::add);
            // An error answer consists of a name and a message; any other message is chat.
            var isError = object.has("name");
            for (var name : names) {
                if (SECRET_FIELDS.contains(name) || (name.equals("message") && !isError)) {
                    if (!object.get(name).isNull()) {
                        object.put(name, MASK);
                    }
                }
            }
        }
        node.forEach(LogMasking::mask);
    }
}
