package com.yushuai.yushuai_service.service.ai;

public class DeepSeekChatException extends RuntimeException {

  private final boolean configurationError;

  public DeepSeekChatException(String message, boolean configurationError) {
    super(message);
    this.configurationError = configurationError;
  }

  public boolean isConfigurationError() {
    return configurationError;
  }
}
