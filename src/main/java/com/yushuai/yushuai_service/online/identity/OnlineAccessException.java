package com.yushuai.yushuai_service.online.identity;

import org.springframework.http.HttpStatus;

/** Only fixed, safe messages cross this boundary; exception causes and credentials are not returned. */
public final class OnlineAccessException extends RuntimeException {
  private final String code;
  private final HttpStatus status;
  private final boolean retryable;
  private final Long retryAfterMs;

  public OnlineAccessException(String code, String message, HttpStatus status, boolean retryable, Long retryAfterMs) {
    super(message);
    this.code = code;
    this.status = status;
    this.retryable = retryable;
    this.retryAfterMs = retryAfterMs;
  }

  public String getCode() { return code; }
  public HttpStatus getStatus() { return status; }
  public boolean isRetryable() { return retryable; }
  public Long getRetryAfterMs() { return retryAfterMs; }
}
