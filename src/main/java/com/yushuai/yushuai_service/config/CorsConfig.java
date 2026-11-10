package com.yushuai.yushuai_service.config;

import com.yushuai.yushuai_service.online.config.OnlineProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.filter.CorsFilter;

import java.util.Arrays;

@Configuration
public class CorsConfig implements WebMvcConfigurer {

  private final OnlineProperties onlineProperties;

  public CorsConfig(OnlineProperties onlineProperties) {
    this.onlineProperties = onlineProperties;
  }

  @Override
  public void addCorsMappings(CorsRegistry registry) {
    // Put the exact online mapping before the legacy catch-all; do not broaden other API origins.
    registry.addMapping("/api/online/session")
        .allowedOrigins(onlineProperties.getAllowedOrigins().toArray(new String[0]))
        .allowCredentials(true)
        .allowedMethods("POST", "OPTIONS")
        .allowedHeaders("Authorization", "Content-Type")
        .maxAge(600);
    registry.addMapping("/**")
        .allowedOrigins("https://yushuai.online", "https://chat.yushuai.online",
            "http://localhost:5174", "http://localhost:5173", "http://localhost:3000")
        .allowCredentials(true)
        .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
        .allowedHeaders("Authorization", "Content-Type", "X-Requested-With")
        .maxAge(3600);
  }

  @Bean
  public FilterRegistrationBean<CorsFilter> aiCorsFilterRegistration() {
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowCredentials(true);
    config.setAllowedOrigins(Arrays.asList(
        "https://yushuai.online",
        "https://chat.yushuai.online",
        "http://localhost:5174",
        "http://localhost:5173",
        "http://localhost:3000"
    ));
    config.setAllowedOriginPatterns(Arrays.asList(
        "http://localhost:*",
        "http://127.0.0.1:*"
    ));
    config.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "DELETE", "OPTIONS"));
    config.setAllowedHeaders(Arrays.asList("*"));
    config.setMaxAge(3600L);

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/ai/**", config);

    FilterRegistrationBean<CorsFilter> registration = new FilterRegistrationBean<CorsFilter>(new CorsFilter(source));
    registration.addUrlPatterns("/ai/*");
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }

}
