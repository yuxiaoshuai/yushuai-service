package com.yushuai.yushuai_service.online.protocol;

/** A structural protocol rejection; never includes credentials or the received payload. */
public final class ProtocolException extends IllegalArgumentException {

  private final String code;
  private final String path;

  public ProtocolException(String code, String path) {
    super(code + " at " + path);
    this.code = code;
    this.path = path;
  }

  public String getCode() {
    return code;
  }

  public String getPath() {
    return path;
  }
}
