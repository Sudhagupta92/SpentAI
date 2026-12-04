package com.example.Ai_Expense_Tracker.ai;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GeminiClientTest {

    private GeminiClient createClient(String key, String url, ExchangeFunction exchange) {
        WebClient.Builder builder = WebClient.builder().exchangeFunction(exchange);
        GeminiClient client = new GeminiClient(builder);
        ReflectionTestUtils.setField(client, "apiKey", key);
        ReflectionTestUtils.setField(client, "apiUrl", url);
        return client;
    }

    @Test
    void returnsUnavailableWhenApiKeyMissing() {
        GeminiClient client = createClient("   ", "https://example.test/primary", req -> Mono.empty());
        String result = client.askGemini("hello");
        assertTrue(result.contains("GEMINI_API_KEY is not configured"));
    }

    @Test
    void usesFallbackModelWhenPrimaryReturns503AndSendsKeyViaHeader() {
        AtomicInteger calls = new AtomicInteger(0);
        AtomicReference<String> seenHeader = new AtomicReference<>();
        AtomicReference<String> seenUrl = new AtomicReference<>();

        GeminiClient client = createClient("test-secret-key-123",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent",
                req -> {
                    seenHeader.set(req.headers().getFirst("x-goog-api-key"));
                    seenUrl.set(req.url().toString());
                    if (calls.getAndIncrement() == 0) {
                        return Mono.just(ClientResponse.create(HttpStatus.SERVICE_UNAVAILABLE)
                                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                                .body("{\"error\":{\"code\":503,\"status\":\"UNAVAILABLE\"}}")
                                .build());
                    }
                    return Mono.just(ClientResponse.create(HttpStatus.OK)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Live Gemini response\"}]}}]}")
                            .build());
                });

        String result = client.askGemini("hello");

        assertEquals("Live Gemini response", result);
        assertEquals(2, calls.get());
        assertEquals("test-secret-key-123", seenHeader.get());
        assertFalse(seenUrl.get().contains("test-secret-key-123"));
    }

    @Test
    void handlesInvalidApiKeyWithoutRetryingFallbackOrLeakingKey() {
        AtomicInteger calls = new AtomicInteger(0);
        GeminiClient client = createClient("AIzaSyFakeSecretKey123456789012345",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent",
                req -> {
                    calls.incrementAndGet();
                    return Mono.just(ClientResponse.create(HttpStatus.BAD_REQUEST)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body("{\"error\":{\"code\":400,\"message\":\"API key not valid.\",\"status\":\"INVALID_ARGUMENT\"}}")
                            .build());
                });

        String result = client.askGemini("hello");

        assertEquals(1, calls.get());
        assertEquals("AI service unavailable: invalid API key", result);
        assertFalse(result.contains("AIzaSyFakeSecretKey"));
    }

    @Test
    void handlesEmptyResponseBodyGracefully() {
        GeminiClient client = createClient("test-key",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent",
                req -> Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body("")
                        .build()));

        String result = client.askGemini("hello");
        assertEquals("Could not generate content based on the input.", result);
    }

    @Test
    void handlesTimeoutExceptionGracefully() {
        GeminiClient client = createClient("test-key",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent",
                req -> Mono.error(new java.util.concurrent.TimeoutException("Timed out")));

        String result = client.askGemini("hello");
        assertEquals("AI service unavailable: request timed out", result);
    }

    @Test
    void concatenatesMultipleTextPartsAndSkipsThoughtParts() {
        GeminiClient client = createClient("test-key",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent",
                req -> Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body("{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"thought\":true,\"text\":\"internal\"},{\"text\":\"Based on your transactions, your total spending in November 202\"},{\"text\":\"6 was **Rs 300.00**.\"}]}}]}")
                        .build()));

        String result = client.askGemini("hello");
        assertEquals("Based on your transactions, your total spending in November 2026 was **Rs 300.00**.", result);
    }

    @Test
    void rejectsTruncatedResponseWhenFinishReasonIsMaxTokens() {
        GeminiClient client = createClient("test-key",
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent",
                req -> Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body("{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\",\"content\":{\"parts\":[{\"text\":\"Based on your transactions, your total spending in November 202\"}]}}]}")
                        .build()));

        String result = client.askGemini("hello");
        assertEquals("AI response truncated due to token limit", result);
    }
}
