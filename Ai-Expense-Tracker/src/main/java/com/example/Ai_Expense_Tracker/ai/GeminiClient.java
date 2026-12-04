package com.example.Ai_Expense_Tracker.ai;

import com.google.gson.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.List;
import java.util.Map;

@Service
@Slf4j
public class GeminiClient {

    @Value("${gemini.api.key}")
    private String apiKey;

    @Value("${gemini.api.url}")
    private String apiUrl;

    private final WebClient webClient;
    private final Gson gson;

    public GeminiClient(WebClient.Builder webClientBuilder) {
        this.webClient = webClientBuilder.build();
        this.gson = new Gson(); // Reusable Gson instance
    }

    public String askGemini(String prompt) {
        String trimmedKey = (apiKey != null) ? apiKey.trim() : "";
        if (trimmedKey.isEmpty()) {
            log.warn("GEMINI_API_KEY is not configured");
            return "AI service unavailable: GEMINI_API_KEY is not configured";
        }

        String requestBody = buildRequestBody(prompt);
        log.info("Calling Gemini AI with prompt length: {}", prompt.length());

        // Attempt 1: Configured primary endpoint
        try {
            String response = callEndpoint(apiUrl, trimmedKey, requestBody, 12);
            log.info("Gemini primary model responded successfully");
            return extractText(response);
        } catch (Exception primaryEx) {
            String safePrimaryError = sanitizeError(primaryEx);
            if (isInvalidApiKeyError(primaryEx)) {
                log.error("Gemini API key rejected: {}", safePrimaryError);
                return "AI service unavailable: invalid API key";
            }

            log.warn("Gemini primary endpoint failed ({}). Attempting fallback model...", safePrimaryError);

            // Attempt 2: High-availability fast fallback model if primary is different
            String fallbackUrl = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent";
            if (!apiUrl.equals(fallbackUrl)) {
                try {
                    String fallbackResponse = callEndpoint(fallbackUrl, trimmedKey, requestBody, 10);
                    log.info("Gemini fallback model responded successfully");
                    return extractText(fallbackResponse);
                } catch (Exception fallbackEx) {
                    log.warn("Gemini fallback endpoint also failed: {}", sanitizeError(fallbackEx));
                }
            }

            if (safePrimaryError.contains("429") || safePrimaryError.contains("RESOURCE_EXHAUSTED")) {
                log.warn("Gemini rate limit reached: {}", safePrimaryError);
                return "Rate limit reached. Please wait 1 minute and try again.";
            }
            if (safePrimaryError.toLowerCase().contains("timeout")
                    || primaryEx instanceof java.util.concurrent.TimeoutException
                    || primaryEx.getCause() instanceof java.util.concurrent.TimeoutException) {
                log.warn("Gemini request timed out");
                return "AI service unavailable: request timed out";
            }
            log.error("Gemini AI service unavailable: {}", safePrimaryError);
            return "AI service unavailable: " + safePrimaryError;
        }
    }

    private String callEndpoint(String url, String key, String requestBody, int timeoutSeconds) {
        return webClient.post()
                .uri(url)
                .header("x-goog-api-key", key)
                .header("Content-Type", "application/json")
                .bodyValue(requestBody)
                .retrieve()
                .bodyToMono(String.class)
                .timeout(java.time.Duration.ofSeconds(timeoutSeconds))
                .block();
    }

    private boolean isInvalidApiKeyError(Exception ex) {
        if (ex instanceof WebClientResponseException webEx) {
            int code = webEx.getStatusCode().value();
            String body = webEx.getResponseBodyAsString();
            if (code == 401 || code == 403) {
                return true;
            }
            if (code == 400 && body != null && (body.contains("API_KEY_INVALID") || body.contains("API key not valid"))) {
                return true;
            }
        }
        String msg = ex.getMessage() != null ? ex.getMessage() : "";
        return msg.contains("API_KEY_INVALID") || msg.contains("API key not valid");
    }

    private String sanitizeError(Throwable ex) {
        if (ex == null || ex.getMessage() == null) {
            return "unknown error";
        }
        return ex.getMessage()
                .replaceAll("([?&]key=)[^&\\s]+", "$1***")
                .replaceAll("AIza[0-9A-Za-z\\-_]{20,}", "***")
                .replaceAll("AQ\\.[0-9A-Za-z\\-_]{20,}", "***");
    }

    // Clean, readable request payload assembly using Java Maps/Lists
    private String buildRequestBody(String prompt) {
        var body = Map.of(
                "contents", List.of(
                        Map.of("parts", List.of(
                                Map.of("text", prompt)
                        ))
                ),
                "generationConfig", Map.of(
                        "maxOutputTokens", 1024,
                        "temperature", 0.2
                )
        );
        return gson.toJson(body);
    }

    // Safely navigates the JSON payload with explicit validation checks
    private String extractText(String jsonResponse) {
        if (jsonResponse == null || jsonResponse.isBlank()) {
            log.warn("Gemini returned an empty response body.");
            return "Could not generate content based on the input.";
        }
        try {
            JsonObject responseObj = JsonParser.parseString(jsonResponse).getAsJsonObject();

            if (!responseObj.has("candidates") || responseObj.getAsJsonArray("candidates").isEmpty()) {
                log.warn("Gemini returned a response with no candidates. Check safety settings or prompt filter.");
                return "Could not generate content based on the input.";
            }

            JsonObject candidate = responseObj.getAsJsonArray("candidates").get(0).getAsJsonObject();
            String finishReason = candidate.has("finishReason") && !candidate.get("finishReason").isJsonNull()
                    ? candidate.get("finishReason").getAsString()
                    : "";

            JsonObject content = candidate.getAsJsonObject("content");
            if (content == null || !content.has("parts") || content.getAsJsonArray("parts").isEmpty()) {
                log.warn("Gemini candidate had no content parts (finishReason={}).", finishReason);
                return "Could not generate content based on the input.";
            }

            StringBuilder combined = new StringBuilder();
            for (JsonElement partEl : content.getAsJsonArray("parts")) {
                if (!partEl.isJsonObject()) {
                    continue;
                }
                JsonObject partObj = partEl.getAsJsonObject();
                // Skip internal thought parts if returned by thinking-enabled models
                if (partObj.has("thought") && partObj.get("thought").isJsonPrimitive() && partObj.get("thought").getAsBoolean()) {
                    continue;
                }
                if (partObj.has("text") && !partObj.get("text").isJsonNull()) {
                    combined.append(partObj.get("text").getAsString());
                }
            }

            String text = combined.toString().trim();
            if (text.isEmpty()) {
                log.warn("Gemini returned an empty text field in candidate response (finishReason={}).", finishReason);
                return "Could not generate content based on the input.";
            }

            if ("MAX_TOKENS".equalsIgnoreCase(finishReason)) {
                log.warn("Gemini output hit MAX_TOKENS limit (length={}), rejecting potentially truncated text.", text.length());
                return "AI response truncated due to token limit";
            }

            return text;

        } catch (Exception e) {
            log.error("Failed to parse Gemini response: {}", sanitizeError(e));
            return "Could not read AI response";
        }
    }
}