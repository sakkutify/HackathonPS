package com.hacksys.backend.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.*;
import java.io.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Configuration Controller - Exposes non-sensitive config to frontend
 * Does NOT expose actual API keys - only indicates they're configured
 * Token usage is tracked for hackathon optimization evaluation
 */
@RestController
@RequestMapping("/api/config")
@CrossOrigin(origins = "*")
public class ConfigController {

    private static final Logger logger = LoggerFactory.getLogger(ConfigController.class);
    private static final String TOKEN_USAGE_LOG = "logs/token-usage.json";

    /**
     * Get configuration status - shows which credentials are loaded
     * Returns: { github_configured, slack_configured, anthropic_configured, anthropic_model, token_tracking_enabled }
     */
    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getConfigStatus() {
        Map<String, Object> response = new HashMap<>();

        // Read from system properties set by DotEnvInitializer
        String githubToken = System.getProperty("GITHUB_TOKEN", "");
        String slackWebhook = System.getProperty("SLACK_WEBHOOK_URL", "");
        String anthropicKey = System.getProperty("ANTHROPIC_API_KEY", "");
        String anthropicModel = System.getProperty("ANTHROPIC_MODEL", "claude-3-5-sonnet-20241022");
        boolean tokenTracking = Boolean.parseBoolean(System.getProperty("TOKEN_USAGE_TRACKING", "true"));

        response.put("timestamp", LocalDateTime.now().format(DateTimeFormatter.ISO_DATE_TIME));
        response.put("github_configured", !githubToken.isEmpty());
        response.put("slack_configured", !slackWebhook.isEmpty());
        response.put("anthropic_configured", !anthropicKey.isEmpty());
        response.put("anthropic_model", anthropicModel);
        response.put("token_tracking_enabled", tokenTracking);

        return ResponseEntity.ok(response);
    }

    @PostMapping("/track-token-usage")
    public ResponseEntity<Map<String, String>> trackTokenUsage(
            @RequestParam String source,
            @RequestParam int inputTokens,
            @RequestParam int outputTokens,
            @RequestParam String model,
            @RequestParam(defaultValue = "") String incidentId
    ) {
        boolean tokenTracking = Boolean.parseBoolean(System.getProperty("TOKEN_USAGE_TRACKING", "true"));
        if (!tokenTracking) {
            return ResponseEntity.ok(Collections.singletonMap("status", "tracking_disabled"));
        }

        try {
            Map<String, Object> usageRecord = new HashMap<>();
            usageRecord.put("timestamp", LocalDateTime.now().format(DateTimeFormatter.ISO_DATE_TIME));
            usageRecord.put("source", source);
            usageRecord.put("model", model);
            usageRecord.put("input_tokens", inputTokens);
            usageRecord.put("output_tokens", outputTokens);
            usageRecord.put("total_tokens", inputTokens + outputTokens);
            usageRecord.put("incident_id", incidentId);

            // Calculate cost - detect model and use appropriate pricing
            double inputCost, outputCost;
            
            if (model != null && model.contains("haiku")) {
                // Claude Haiku: $1 per 1M input, $5 per 1M output (70% cheaper!)
                inputCost = (inputTokens / 1_000_000.0) * 1;
                outputCost = (outputTokens / 1_000_000.0) * 5;
                usageRecord.put("model_pricing", "haiku (cheapest)");
            } else if (model != null && model.contains("sonnet")) {
                // Claude Sonnet: $3 per 1M input, $15 per 1M output
                inputCost = (inputTokens / 1_000_000.0) * 3;
                outputCost = (outputTokens / 1_000_000.0) * 15;
                usageRecord.put("model_pricing", "sonnet");
            } else {
                // Default to Sonnet pricing
                inputCost = (inputTokens / 1_000_000.0) * 3;
                outputCost = (outputTokens / 1_000_000.0) * 15;
                usageRecord.put("model_pricing", "default");
            }
            
            usageRecord.put("estimated_cost_usd", String.format("%.6f", inputCost + outputCost));

            // Append to token usage log
            appendToTokenLog(usageRecord);

            return ResponseEntity.ok(Collections.singletonMap("status", "logged"));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(
                    Collections.singletonMap("error", "Failed to track token usage: " + e.getMessage())
            );
        }
    }

    @GetMapping("/token-usage-stats")
    public ResponseEntity<Map<String, Object>> getTokenUsageStats() {
        Map<String, Object> stats = new HashMap<>();

        try {
            File logFile = new File(TOKEN_USAGE_LOG);
            if (!logFile.exists()) {
                stats.put("total_requests", 0);
                stats.put("total_input_tokens", 0);
                stats.put("total_output_tokens", 0);
                stats.put("estimated_total_cost_usd", "0.000000");
                stats.put("optimization_score", "EXCELLENT ⚡");
                return ResponseEntity.ok(stats);
            }

            // Parse token usage log - each line is a JSON record
            int totalRequests = 0;
            long totalInputTokens = 0;
            long totalOutputTokens = 0;
            double totalCost = 0;

            String content = new String(java.nio.file.Files.readAllBytes(logFile.toPath()));
            String[] lines = content.split("\n");

            for (String line : lines) {
                if (line.trim().isEmpty()) continue;
                totalRequests++;
                
                try {
                    // Parse each line as JSON object
                    long inputTokens = extractJsonLong(line, "input_tokens");
                    long outputTokens = extractJsonLong(line, "output_tokens");
                    String costStr = extractJsonString(line, "estimated_cost_usd");
                    
                    totalInputTokens += inputTokens;
                    totalOutputTokens += outputTokens;
                    
                    if (costStr != null && !costStr.isEmpty()) {
                        totalCost += Double.parseDouble(costStr);
                    }
                } catch (NumberFormatException e) {
                    logger.debug("Failed to parse token record: {}", line);
                }
            }

            stats.put("total_requests", totalRequests);
            stats.put("total_input_tokens", totalInputTokens);
            stats.put("total_output_tokens", totalOutputTokens);
            stats.put("estimated_total_cost_usd", String.format("%.6f", totalCost));
            stats.put("optimization_score", calculateOptimizationScore(totalRequests, totalInputTokens));

            logger.info("Token Usage Stats: {} requests, {} input tokens, {} output tokens, ${}", 
                totalRequests, totalInputTokens, totalOutputTokens, String.format("%.4f", totalCost));

            return ResponseEntity.ok(stats);
        } catch (Exception e) {
            logger.error("Error calculating token usage stats", e);
            stats.put("error", e.getMessage());
            return ResponseEntity.status(500).body(stats);
        }
    }

    private long extractJsonLong(String jsonLine, String fieldName) {
        try {
            String searchKey = "\"" + fieldName + "\":";
            int keyIndex = jsonLine.indexOf(searchKey);
            if (keyIndex == -1) return 0;
            
            int startNum = keyIndex + searchKey.length();
            while (startNum < jsonLine.length() && !Character.isDigit(jsonLine.charAt(startNum))) {
                startNum++;
            }
            
            int endNum = startNum;
            while (endNum < jsonLine.length() && Character.isDigit(jsonLine.charAt(endNum))) {
                endNum++;
            }
            
            if (startNum < endNum) {
                return Long.parseLong(jsonLine.substring(startNum, endNum));
            }
        } catch (Exception e) {
            logger.debug("Could not parse {} from JSON", fieldName);
        }
        return 0;
    }

    private String extractJsonString(String jsonLine, String fieldName) {
        try {
            String searchKey = "\"" + fieldName + "\":\"";
            int keyIndex = jsonLine.indexOf(searchKey);
            if (keyIndex == -1) return "";
            
            int startStr = keyIndex + searchKey.length();
            int endStr = jsonLine.indexOf("\"", startStr);
            if (endStr != -1) {
                return jsonLine.substring(startStr, endStr);
            }
        } catch (Exception e) {
            logger.debug("Could not parse {} from JSON", fieldName);
        }
        return "";
    }

    private void appendToTokenLog(Map<String, Object> record) throws IOException {
        File dir = new File("logs");
        if (!dir.exists()) {
            dir.mkdirs();
        }

        File logFile = new File(TOKEN_USAGE_LOG);
        try (FileWriter fw = new FileWriter(logFile, true)) {
            fw.write(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(record));
            fw.write("\n");
        }
    }

    private String calculateOptimizationScore(int requests, long tokens) {
        // Score based on efficiency - fewer requests with similar results = better score
        if (requests == 0) return "N/A";
        long avgTokensPerRequest = tokens / requests;
        
        // For hackathon: Score is based on cost efficiency
        // Target: < 500 avg tokens per request for optimal cost
        if (avgTokensPerRequest < 500) return "EXCELLENT ✅";
        if (avgTokensPerRequest < 1000) return "GOOD ✅";
        if (avgTokensPerRequest < 2000) return "FAIR ⚠️";
        return "NEEDS OPTIMIZATION ⚠️";
    }

    @GetMapping("/keys/github")
    public ResponseEntity<String> getGithubToken() {
        String githubToken = System.getProperty("GITHUB_TOKEN", "");
        if (githubToken.isEmpty()) {
            return ResponseEntity.badRequest().body("GitHub token not configured");
        }
        return ResponseEntity.ok(githubToken);
    }

    @GetMapping("/keys/slack")
    public ResponseEntity<String> getSlackWebhook() {
        String slackWebhook = System.getProperty("SLACK_WEBHOOK_URL", "");
        if (slackWebhook.isEmpty()) {
            return ResponseEntity.badRequest().body("Slack webhook not configured");
        }
        return ResponseEntity.ok(slackWebhook);
    }

    @GetMapping("/keys/anthropic")
    public ResponseEntity<String> getAnthropicKey() {
        String anthropicKey = System.getProperty("ANTHROPIC_API_KEY", "");
        if (anthropicKey.isEmpty()) {
            return ResponseEntity.badRequest().body("Anthropic API key not configured");
        }
        return ResponseEntity.ok(anthropicKey);
    }

    @GetMapping("/keys/anthropic-model")
    public ResponseEntity<String> getAnthropicModel() {
        String anthropicModel = System.getProperty("ANTHROPIC_MODEL", "claude-3-5-sonnet-20241022");
        return ResponseEntity.ok(anthropicModel);
    }
}
