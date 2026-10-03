package com.example.oj.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PetChatServiceTest {
    @Test
    void sendsNonThinkingChatRequestAndReturnsAnswer() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<JsonNode> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                requestBody.set(mapper.readTree(exchange.getRequestBody()));
                byte[] response = "{\"choices\":[{\"message\":{\"content\":\"先从变量和输出开始学习。\"}}]}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            PetChatService service = new PetChatService(mapper);
            ReflectionTestUtils.setField(service, "apiKey", "test-key");
            ReflectionTestUtils.setField(service, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(service, "model", "deepseek-flash");

            String answer = service.reply("耐心鼓励学生", List.of(new PetChatService.ChatMessage("user", "如何学习 C++？")));

            assertEquals("先从变量和输出开始学习。", answer);
            assertEquals("disabled", requestBody.get().path("thinking").path("type").asText());
            assertEquals("deepseek-flash", requestBody.get().path("model").asText());
            assertEquals("如何学习 C++？", requestBody.get().path("messages").get(1).path("content").asText());
        } finally {
            server.stop(0);
        }
    }
}
