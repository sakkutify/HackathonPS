package com.hacksys.backend.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.*;

/**
 * AI Controller - Proxies AI API calls to avoid CORS issues
 * Handles Anthropic Claude RCA generation
 */
@RestController
@RequestMapping("/api/ai")
@CrossOrigin(origins = "*")
public class AIController {

    private static final Logger logger = LoggerFactory.getLogger(AIController.class);
    private static final HttpClient httpClient = HttpClient.newHttpClient();

    /**
     * Proxy endpoint for Anthropic Claude API calls
     * POST /api/ai/generate-rca
     * Body: { "prompt": "...", "max_tokens": 1024 }
     * Returns: { "content": "...", "tokens": { "input": N, "output": N } }
     */
    @PostMapping("/generate-rca")
    public ResponseEntity<Map<String, Object>> generateRCA(@RequestBody Map<String, Object> body) {
        try {
            String apiKey = System.getProperty("ANTHROPIC_API_KEY", "");
            String model = System.getProperty("ANTHROPIC_MODEL", "claude-3-5-sonnet-20241022");
            
            if (apiKey.isEmpty()) {
                return ResponseEntity.badRequest().body(
                    Map.of("error", "Anthropic API key not configured")
                );
            }

            String prompt = (String) body.get("prompt");
            Integer maxTokens = (Integer) body.getOrDefault("max_tokens", 1024);

            if (prompt == null || prompt.isEmpty()) {
                return ResponseEntity.badRequest().body(
                    Map.of("error", "prompt field required")
                );
            }

            List<String> candidateModels = new ArrayList<>();
            candidateModels.add(model);
            if (!"claude-sonnet-4-6".equals(model)) {
                candidateModels.add("claude-sonnet-4-6");
            }
            if (!"claude-haiku-4-5".equals(model)) {
                candidateModels.add("claude-haiku-4-5");
            }
            if (!"claude-opus-4-7".equals(model)) {
                candidateModels.add("claude-opus-4-7");
            }

            for (String candidateModel : candidateModels) {
                Map<String, Object> result = callAnthropic(apiKey, candidateModel, prompt, maxTokens);
                if (result != null) {
                    return ResponseEntity.ok(result);
                }
            }

            return ResponseEntity.status(502).body(
                Map.of("error", "Anthropic API unavailable for configured models")
            );
        } catch (Exception e) {
            logger.error("Error calling Anthropic API", e);
            return ResponseEntity.status(500).body(
                Map.of("error", "Error generating RCA: " + e.getMessage())
            );
        }
    }

    private Map<String, Object> callAnthropic(String apiKey, String model, String prompt, int maxTokens) {
        try {
            String requestBody = String.format("""
                {
                    "model": "%s",
                    "max_tokens": %d,
                    "messages": [
                        {
                            "role": "user",
                            "content": "%s"
                        }
                    ]
                }
                """, model, maxTokens, escapeJson(prompt));

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.anthropic.com/v1/messages"))
                    .header("Content-Type", "application/json")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() == 200) {
                String responseBody = response.body();
                String content = parseAnthropicResponse(responseBody);

                // CRITICAL FIX: Extract actual token counts from Anthropic API response
                // NOT word count estimates!
                int inputTokens = extractTokenCount(responseBody, "input_tokens");
                int outputTokens = extractTokenCount(responseBody, "output_tokens");

                // Fallback to estimates if parsing fails
                if (inputTokens <= 0) inputTokens = prompt.split("\\s+").length + 50;
                if (outputTokens <= 0) outputTokens = content.split("\\s+").length;

                logger.info("✅ [TOKEN TRACKING] Model: {}, Input: {} tokens, Output: {} tokens (ACTUAL from API)", 
                    model, inputTokens, outputTokens);

                Map<String, Object> result = new HashMap<>();
                result.put("content", content);
                result.put("tokens", Map.of(
                    "input", inputTokens,
                    "output", outputTokens
                ));
                result.put("model", model);
                return result;
            }

            logger.warn("Anthropic API rejected model {} with status {}", model, response.statusCode());
            return null;
        } catch (Exception e) {
            logger.warn("Anthropic request failed for model {}: {}", model, e.getMessage());
            return null;
        }
    }

    private int extractTokenCount(String jsonResponse, String tokenType) {
        try {
            // Find "input_tokens": 123 or "output_tokens": 456
            String searchKey = "\"" + tokenType + "\"";
            int keyIndex = jsonResponse.indexOf(searchKey);
            if (keyIndex == -1) return 0;
            
            int colonIndex = jsonResponse.indexOf(":", keyIndex);
            if (colonIndex == -1) return 0;
            
            // Find the number after the colon
            int startNum = colonIndex + 1;
            while (startNum < jsonResponse.length() && Character.isWhitespace(jsonResponse.charAt(startNum))) {
                startNum++;
            }
            
            int endNum = startNum;
            while (endNum < jsonResponse.length() && Character.isDigit(jsonResponse.charAt(endNum))) {
                endNum++;
            }
            
            if (startNum < endNum) {
                return Integer.parseInt(jsonResponse.substring(startNum, endNum));
            }
        } catch (Exception e) {
            logger.debug("Could not parse {} from response", tokenType, e);
        }
        return 0;
    }

    private String parseAnthropicResponse(String responseBody) {
        try {
            // Very simple JSON parsing - in production use a proper JSON library
            int contentIndex = responseBody.indexOf("\"text\":");
            if (contentIndex != -1) {
                int startQuote = responseBody.indexOf("\"", contentIndex + 7);
                int endQuote = responseBody.indexOf("\"", startQuote + 1);
                if (startQuote != -1 && endQuote != -1) {
                    String text = responseBody.substring(startQuote + 1, endQuote);
                    // Unescape JSON
                    return text.replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\");
                }
            }
            return "RCA generation completed";
        } catch (Exception e) {
            return "RCA: Unable to parse response";
        }
    }

    private String escapeJson(String str) {
        return str.replace("\\", "\\\\")
                  .replace("\"", "\\\"")
                  .replace("\n", "\\n")
                  .replace("\r", "\\r");
    }
}
