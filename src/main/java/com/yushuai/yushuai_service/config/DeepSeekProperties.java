package com.yushuai.yushuai_service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "deepseek")
public class DeepSeekProperties {

  private String apiKey;
  private String baseUrl = "https://api.deepseek.com";
  private String model = "deepseek-v4-flash";
  private int connectTimeoutMs = 10000;
  private int readTimeoutMs = 60000;
  private boolean thinkingDisabledEnabled = false;

  public String getApiKey() {
    return apiKey;
  }

  public void setApiKey(String apiKey) {
    this.apiKey = apiKey;
  }

  public String getBaseUrl() {
    return baseUrl;
  }

  public void setBaseUrl(String baseUrl) {
    this.baseUrl = baseUrl;
  }

  public String getModel() {
    return model;
  }

  public void setModel(String model) {
    this.model = model;
  }

  public int getConnectTimeoutMs() {
    return connectTimeoutMs;
  }

  public void setConnectTimeoutMs(int connectTimeoutMs) {
    this.connectTimeoutMs = connectTimeoutMs;
  }

  public int getReadTimeoutMs() {
    return readTimeoutMs;
  }

  public void setReadTimeoutMs(int readTimeoutMs) {
    this.readTimeoutMs = readTimeoutMs;
  }

  public boolean isThinkingDisabledEnabled() {
    return thinkingDisabledEnabled;
  }

  public void setThinkingDisabledEnabled(boolean thinkingDisabledEnabled) {
    this.thinkingDisabledEnabled = thinkingDisabledEnabled;
  }
}
