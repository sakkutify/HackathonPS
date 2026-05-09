package com.hacksys.backend.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.Base64;
import java.util.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Alerting Controller - Proxies Slack and GitHub API calls
 * Avoids CORS issues by routing calls through backend
 */
@RestController
@RequestMapping("/api/alerts")
@CrossOrigin(origins = "*")
public class AlertingController {

    private static final Logger logger = LoggerFactory.getLogger(AlertingController.class);
    private static final HttpClient httpClient = HttpClient.newHttpClient();
    private static final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * Send alert to Slack webhook
     * POST /api/alerts/slack
     * Body: { "title": "...", "text": "...", "severity": "critical|high|medium|low" }
     */
    @PostMapping("/slack")
    public ResponseEntity<Map<String, Object>> sendSlackAlert(@RequestBody Map<String, Object> body) {
        try {
            String webhookUrl = System.getProperty("SLACK_WEBHOOK_URL", "");
            
            if (webhookUrl.isEmpty()) {
                return ResponseEntity.badRequest().body(
                    Map.of("error", "Slack webhook not configured")
                );
            }

            String title = (String) body.getOrDefault("title", "Incident Alert");
            String text = (String) body.getOrDefault("text", "An incident has been detected");
            String severity = (String) body.getOrDefault("severity", "high");
            String incidentId = (String) body.getOrDefault("incident_id", "N/A");

            // Build Slack message
            String color = switch(severity) {
                case "critical" -> "#FF0000";
                case "high" -> "#FF6600";
                case "medium" -> "#FFFF00";
                default -> "#0099FF";
            };

            String slackPayload = String.format("""
                {
                    "attachments": [
                        {
                            "color": "%s",
                            "title": "%s",
                            "text": "%s",
                            "fields": [
                                {
                                    "title": "Incident ID",
                                    "value": "%s",
                                    "short": true
                                },
                                {
                                    "title": "Severity",
                                    "value": "%s",
                                    "short": true
                                },
                                {
                                    "title": "Timestamp",
                                    "value": "<!date^%%s^{date_num} {time_secs}|{fallback}>",
                                    "short": false
                                }
                            ]
                        }
                    ]
                }
                """, color, escapeJson(title), escapeJson(text), incidentId, severity.toUpperCase());

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(webhookUrl))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(slackPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return ResponseEntity.ok(Map.of(
                    "status", "success",
                    "message", "Slack alert sent successfully"
                ));
            } else {
                logger.warn("Slack API returned status {}: {}", response.statusCode(), response.body());
                return ResponseEntity.status(response.statusCode()).body(
                    Map.of("status", "error", "message", "Slack API error: " + response.statusCode())
                );
            }
        } catch (Exception e) {
            logger.error("Error sending Slack alert", e);
            return ResponseEntity.status(500).body(
                Map.of("status", "error", "message", "Error sending alert: " + e.getMessage())
            );
        }
    }

    /**
     * Create GitHub PR with automated fix
     * POST /api/alerts/github-pr
     * Body: { "title": "...", "description": "...", "fix_code": "...", "branch_name": "..." }
     */
    @PostMapping("/github-pr")
    public ResponseEntity<Map<String, Object>> createGitHubPR(@RequestBody Map<String, Object> body) {
        try {
            String githubToken = System.getProperty("GITHUB_TOKEN", "");
            
            if (githubToken.isEmpty()) {
                return ResponseEntity.badRequest().body(
                    Map.of("error", "GitHub token not configured")
                );
            }

            String title = (String) body.getOrDefault("title", "Auto-fix");
            String description = (String) body.getOrDefault("description", "Automated fix for incident");
            String fixCode = (String) body.getOrDefault("fix_code", "");
                String repo = resolveGitHubRepo();
                String baseBranch = (String) body.getOrDefault("base_branch", "main");
                String branchName = (String) body.getOrDefault(
                    "branch_name",
                    "auto-fix-" + System.currentTimeMillis()
                );

                String normalizedBranchName = normalizeBranchName(branchName);

        String fixFilePath = "generated-fixes/" + normalizedBranchName + ".md";
        String fixFileContent = buildFixReport(title, description, fixCode, normalizedBranchName, baseBranch);
        writeFixReportToWorkspace(fixFilePath, fixFileContent);

        runGitCommand(List.of("checkout", "-B", normalizedBranchName));
        runGitCommand(List.of("add", "-A"));
        runGitCommand(List.of("commit", "-m", "Automated fix report for %s".formatted(normalizedBranchName)), true);
        runGitPush(githubToken, normalizedBranchName);

                JsonNode prResponse = createGitHubJson(
                    githubToken,
                    "https://api.github.com/repos/%s/pulls".formatted(repo),
                    Map.of(
                        "title", title,
                        "body", description + "\n\nThis pull request was generated automatically from the incident dashboard.",
                        "head", normalizedBranchName,
                        "base", baseBranch
                    )
                );

                String prUrl = prResponse.path("html_url").asText(null);
                long prNumber = prResponse.path("number").asLong(-1);
            String commitSha = runGitCommand(List.of("rev-parse", "HEAD")).trim();

            try {
                runGitCommand(List.of("checkout", baseBranch));
            } catch (Exception checkoutException) {
                logger.warn("Unable to switch back to base branch {} after PR creation: {}", baseBranch, checkoutException.getMessage());
            }

                if (prUrl == null || prUrl.isBlank()) {
                return ResponseEntity.status(502).body(Map.of(
                    "status", "error",
                    "message", "GitHub PR response did not include a PR URL"
                ));
                }

            return ResponseEntity.ok(Map.of(
                "status", "success",
                    "message", "GitHub PR created",
                "pr_url", prUrl,
                    "pr_number", prNumber,
                    "branch_name", normalizedBranchName,
                    "commit_sha", commitSha,
                    "file_path", fixFilePath
            ));
        } catch (Exception e) {
            logger.error("Error creating GitHub PR", e);
            return ResponseEntity.status(500).body(
                Map.of("status", "error", "message", "Error creating PR: " + e.getMessage())
            );
        }
    }

            private JsonNode getGitHubJson(String token, String url) throws Exception {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer " + token)
                .header("X-GitHub-Api-Version", "2022-11-28")
                .GET()
                .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("GitHub API GET failed: " + response.statusCode() + " " + response.body());
            }
            return objectMapper.readTree(response.body());
            }

        private void writeFixReportToWorkspace(String relativePath, String content) throws IOException {
            java.io.File reportFile = new java.io.File(relativePath);
            java.io.File parent = reportFile.getParentFile();
            if (parent != null && !parent.exists()) {
                if (!parent.mkdirs() && !parent.exists()) {
                    throw new IOException("Unable to create directory: " + parent.getAbsolutePath());
                }
            }
            try (java.io.FileWriter writer = new java.io.FileWriter(reportFile, StandardCharsets.UTF_8)) {
                writer.write(content);
            }
        }

        private String runGitCommand(List<String> arguments) throws IOException, InterruptedException {
            return runGitCommand(arguments, false);
        }

        private String runGitCommand(List<String> arguments, boolean allowNonZeroExit) throws IOException, InterruptedException {
            List<String> command = new ArrayList<>();
            command.add("git");
            command.addAll(arguments);

            ProcessBuilder processBuilder = new ProcessBuilder(command);
            processBuilder.directory(new java.io.File("."));
            processBuilder.redirectErrorStream(true);

            Process process = processBuilder.start();
            String output;
            try (java.io.InputStream inputStream = process.getInputStream()) {
                output = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
            }

            int exitCode = process.waitFor();
            if (exitCode != 0 && !allowNonZeroExit) {
                throw new IllegalStateException("Git command failed (" + String.join(" ", arguments) + "): " + output.trim());
            }
            return output;
        }

        private void runGitPush(String githubToken, String branchName) throws IOException, InterruptedException {
            String basicAuth = Base64.getEncoder().encodeToString(("x-access-token:" + githubToken).getBytes(StandardCharsets.UTF_8));
            runGitCommand(List.of(
                    "-c",
                "http.extraHeader=AUTHORIZATION: Basic " + basicAuth,
                    "push",
                    "-u",
                    "origin",
                    branchName
            ));
        }

            private JsonNode createGitHubJson(String token, String url, Map<String, Object> payload) throws Exception {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer " + token)
                .header("X-GitHub-Api-Version", "2022-11-28")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("GitHub API POST failed: " + response.statusCode() + " " + response.body());
            }
            return objectMapper.readTree(response.body());
            }

            private String buildFixReport(String title, String description, String fixCode, String branchName, String baseBranch) {
            return "# Automated Fix Report\n\n" +
                "- Branch: `" + branchName + "`\n" +
                "- Base branch: `" + baseBranch + "`\n" +
                "- Title: " + title + "\n\n" +
                "## Summary\n" +
                description + "\n\n" +
                "## Recommended Fix\n" +
                fixCode + "\n";
            }

            private String resolveGitHubRepo() {
                String configuredRepo = System.getProperty("GITHUB_REPO", "").trim();
                String remoteRepo = readOriginRepoFromGit();
                if (remoteRepo != null && !remoteRepo.isBlank()) {
                    return remoteRepo;
                }
                if (!configuredRepo.isBlank()) {
                    return configuredRepo;
                }
                return "Sparky17561/HackathonPS";
            }

            private String readOriginRepoFromGit() {
                try {
                    Process process = new ProcessBuilder("git", "config", "--get", "remote.origin.url")
                            .directory(new java.io.File("."))
                            .redirectErrorStream(true)
                            .start();

                    String output;
                    try (java.io.InputStream inputStream = process.getInputStream()) {
                        output = new String(inputStream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
                    }

                    int exitCode = process.waitFor();
                    if (exitCode != 0 || output.isBlank()) {
                        return null;
                    }

                    return normalizeGitHubRepoUrl(output);
                } catch (Exception e) {
                    logger.warn("Unable to resolve GitHub repo from git remote: {}", e.getMessage());
                    return null;
                }
            }

            private String normalizeGitHubRepoUrl(String remoteUrl) {
                String cleaned = remoteUrl.trim();
                if (cleaned.endsWith(".git")) {
                    cleaned = cleaned.substring(0, cleaned.length() - 4);
                }
                if (cleaned.startsWith("https://github.com/")) {
                    return cleaned.substring("https://github.com/".length());
                }
                if (cleaned.startsWith("git@github.com:")) {
                    return cleaned.substring("git@github.com:".length());
                }
                return cleaned;
            }

            private String normalizeBranchName(String branchName) {
            String normalized = branchName == null ? "auto-fix" : branchName.toLowerCase(Locale.ROOT);
            normalized = normalized.replaceAll("[^a-z0-9._/-]+", "-");
            normalized = normalized.replaceAll("-+", "-");
            normalized = normalized.replaceAll("^-|-$", "");
            return normalized.isBlank() ? "auto-fix" : normalized;
            }

    private String escapeJson(String str) {
        if (str == null) return "";
        return str.replace("\\", "\\\\")
                  .replace("\"", "\\\"")
                  .replace("\n", "\\n")
                  .replace("\r", "\\r");
    }
}
