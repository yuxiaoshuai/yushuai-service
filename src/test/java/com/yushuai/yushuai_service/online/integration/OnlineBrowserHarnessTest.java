package com.yushuai.yushuai_service.online.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Explicitly opt-in local browser harness; never starts the application's database-backed context. */
@EnabledIfSystemProperty(named = "online.browser.harness", matches = "true")
class OnlineBrowserHarnessTest {
    @Test
    void serveIsolatedOnlineStackForBrowserAcceptance() throws Exception {
        String stopFile = System.getProperty("online.browser.stop-file");
        if (stopFile == null) throw new IllegalStateException("An explicit stop-file outside the repository is required");
        Path stop = Paths.get(stopFile).toAbsolutePath();
        if (Files.exists(stop)) throw new IllegalStateException("Choose a fresh stop-file path");
        SpringApplication app = new SpringApplication(OnlineTestApplication.class);
        Map<String, Object> defaults = new HashMap<>();
        defaults.put("spring.config.name", "online-isolated-browser-test");
        defaults.put("server.address", "127.0.0.1");
        int port = Integer.parseInt(System.getProperty("online.browser.port", "9090"));
        if (port < 1024 || port > 65535) throw new IllegalArgumentException("Invalid local test port");
        defaults.put("server.port", String.valueOf(port));
        defaults.put("logging.level.org.springframework.web.socket", "WARN");
        defaults.put("logging.level.org.springframework.web", "WARN");
        app.setDefaultProperties(defaults);
        try (ConfigurableApplicationContext ignored = app.run()) {
            long until = System.nanoTime() + TimeUnit.MINUTES.toNanos(30);
            while (!Files.exists(stop) && System.nanoTime() < until) Thread.sleep(200);
        }
    }
}
