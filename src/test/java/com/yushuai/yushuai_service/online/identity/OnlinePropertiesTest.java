package com.yushuai.yushuai_service.online.identity;

import com.yushuai.yushuai_service.config.CorsConfig;
import com.yushuai.yushuai_service.online.config.OnlineProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

class OnlinePropertiesTest {
  @Test
  void documentedEnvironmentNamesBindThroughTheSystemEnvironmentPropertySource() {
    Map<String, Object> environment = new HashMap<>();
    environment.put("YUSHUAI_ONLINE_ENABLED", "false");
    environment.put("YUSHUAI_ONLINE_ALLOWEDORIGINS", "https://example.com");
    environment.put("YUSHUAI_ONLINE_COOKIESECURE", "true");
    OnlineProperties properties = fromEnvironment(environment);
    properties.validate();
    assertFalse(properties.isEnabled());
    assertEquals(Collections.singletonList("https://example.com"), properties.getAllowedOrigins());
    assertTrue(properties.isCookieSecure());
    assertTrue(new OnlineProperties().isEnabled(), "Existing installs remain enabled unless explicitly configured otherwise");
    environment.put("YUSHUAI_ONLINE_ALLOWEDORIGINS", "http://localhost:5173");
    environment.put("YUSHUAI_ONLINE_COOKIESECURE", "false");
    OnlineProperties development = fromEnvironment(environment);
    development.validate();
    assertFalse(development.isCookieSecure(), "Check a nondefault value so a silently ignored variable cannot pass");
  }

  private OnlineProperties fromEnvironment(Map<String, Object> environment) {
    // Boot 2.7 selects its environment mapper only for the real systemEnvironment source name.
    return new Binder(ConfigurationPropertySources.from(new SystemEnvironmentPropertySource(
        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment)))
        .bind("yushuai.online", Bindable.of(OnlineProperties.class)).get();
  }

  @Test
  void productionCookieSecurityFailsClosedForNonLocalHttpAndMixedInsecureConfiguration() {
    OnlineProperties properties = new OnlineProperties();
    properties.validate();
    assertTrue(properties.cookieSecureFor("http://localhost:5173"));
    properties.setAllowedOrigins(Collections.singletonList("https://website.invalid"));
    properties.validate();
    assertTrue(properties.cookieSecureFor("https://website.invalid"));
    properties.setCookieSecure(false);
    assertThrows(IllegalStateException.class, properties::validate);
    properties.setAllowedOrigins(Arrays.asList("http://localhost:5173", "https://website.invalid"));
    assertThrows(IllegalStateException.class, properties::validate);
    properties.setAllowedOrigins(Collections.singletonList("http://localhost:5173"));
    properties.validate();
    assertFalse(properties.cookieSecureFor("http://localhost:5173"));
  }

  @Test
  void explicitOriginsCannotContainWildcardsCredentialsPathsOrNonLocalPlainHttp() {
    for (String value : new String[] {"*", "https://*.invalid", "https://user@website.invalid", "https://website.invalid/path",
        "https://website.invalid/", "https://website.invalid?x=1", "http://website.invalid", "http://localhost.evil.invalid:5173", "null"}) {
      OnlineProperties properties = new OnlineProperties();
      properties.setAllowedOrigins(Collections.singletonList(value));
      assertThrows(IllegalStateException.class, properties::validate, value);
    }
  }

  @Test
  void onlineCorsMappingIsExactAndPrecedesUnmodifiedLegacyMapping() {
    OnlineProperties properties = new OnlineProperties();
    ExposedCorsRegistry registry = new ExposedCorsRegistry();
    new CorsConfig(properties).addCorsMappings(registry);
    Map<String, CorsConfiguration> mappings = registry.mappings();
    assertEquals("/api/online/session", mappings.keySet().iterator().next());
    assertEquals(properties.getAllowedOrigins(), mappings.get("/api/online/session").getAllowedOrigins());
    assertTrue(mappings.get("/api/online/session").getAllowedOrigins().contains("http://127.0.0.1:5173"));
    assertFalse(mappings.get("/**").getAllowedOrigins().contains("http://127.0.0.1:5173"));
    assertTrue(mappings.get("/**").getAllowedOrigins().contains("https://yushuai.online"));
    assertEquals(Arrays.asList("POST", "OPTIONS"), mappings.get("/api/online/session").getAllowedMethods());
  }

  private static final class ExposedCorsRegistry extends CorsRegistry {
    Map<String, CorsConfiguration> mappings() { return getCorsConfigurations(); }
  }
}
