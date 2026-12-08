package com.example.oj.service;

import com.example.oj.common.BusinessException;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PetChatServiceTest {
    @Test
    void sendsNonThinkingChatRequestAndReturnsAnswer() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<JsonNode> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                requestBody.set(mapper.readTree(exchange.getRequestBody()));
                byte[] response = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"先从变量和输出开始学习。\"}}]}"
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
            assertEquals(1024, requestBody.get().path("max_tokens").asInt());
            assertEquals("deepseek-flash", requestBody.get().path("model").asText());
            assertEquals("如何学习 C++？", requestBody.get().path("messages").get(1).path("content").asText());
            assertTrue(requestBody.get().path("messages").get(0).path("content").asText().contains("纯文本"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void doesNotReturnAnAnswerCutOffByTheModel() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] response = "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"先学变量，然后学\"}}]}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            PetChatService service = new PetChatService(new ObjectMapper());
            ReflectionTestUtils.setField(service, "apiKey", "test-key");
            ReflectionTestUtils.setField(service, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(service, "model", "deepseek-flash");

            assertThrows(BusinessException.class,
                    () -> service.reply("耐心鼓励学生", List.of(new PetChatService.ChatMessage("user", "如何学习 C++？"))));
        } finally {
            server.stop(0);
        }
    }
}
