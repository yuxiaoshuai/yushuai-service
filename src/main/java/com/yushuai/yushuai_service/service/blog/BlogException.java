package com.yushuai.yushuai_service.service.blog;

public class BlogException extends RuntimeException {
  private final int status;
  private final String code;
  private Integer currentVersion;

  public BlogException(int status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  public int getStatus() { return status; }
  public String getCode() { return code; }
  public Integer getCurrentVersion() { return currentVersion; }

  public static BlogException conflict(int version) {
    BlogException error = new BlogException(409, "VERSION_CONFLICT", "文章已被更新，请保留当前内容，重新加载后再继续。");
    error.currentVersion = version;
    return error;
  }
}
