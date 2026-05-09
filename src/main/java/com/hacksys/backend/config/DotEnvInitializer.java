package com.hacksys.backend.config;

import io.github.cdimascio.dotenv.Dotenv;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loads environment variables from .env file at application startup
 * Safely injects credentials without exposing them to console
 */
@Component
public class DotEnvInitializer implements ApplicationRunner {
    
    private static final Logger logger = LoggerFactory.getLogger(DotEnvInitializer.class);

    @Override
    public void run(ApplicationArguments args) throws Exception {
        try {
            // Load .env file from project root
            Dotenv dotenv = Dotenv.configure()
                    .directory(".")
                    .filename(".env")
                    .ignoreIfMissing()
                    .load();

            // Set system properties from .env (will be available to Spring @Value)
            String[] keys = {"GITHUB_TOKEN", "SLACK_WEBHOOK_URL", "ANTHROPIC_API_KEY", "ANTHROPIC_MODEL", "TOKEN_USAGE_TRACKING"};
            
            for (String key : keys) {
                String value = dotenv.get(key);
                if (value != null && !value.isEmpty()) {
                    System.setProperty(key, value);
                    logger.info("✅ Loaded {} from .env file", key);
                } else {
                    logger.warn("⚠️  {} not found in .env file", key);
                }
            }

            logger.info("✅ Environment variables loaded successfully from .env");
        } catch (Exception e) {
            logger.error("❌ Error loading .env file: {}", e.getMessage());
            logger.warn("⚠️  Proceeding without .env file - credentials may need to be configured manually");
        }
    }
}
