package com.yushuai.yushuai_service.controller.blog;

import com.yushuai.yushuai_service.service.blog.BlogException;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import java.util.LinkedHashMap;
import java.util.Map;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackages = "com.yushuai.yushuai_service.controller.blog")
public class BlogExceptionHandler {
  @ExceptionHandler(BlogException.class)
  public ResponseEntity<Map<String, Object>> blog(BlogException ex) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", ex.getMessage());
    body.put("code", ex.getCode());
    if (ex.getCurrentVersion() != null) body.put("currentVersion", ex.getCurrentVersion());
    return ResponseEntity.status(ex.getStatus()).body(body);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<Map<String, Object>> malformed(HttpMessageNotReadableException ex) {
    return blog(new BlogException(400, "VALIDATION", "文章请求格式不正确。"));
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  public ResponseEntity<Map<String, Object>> oversized(MaxUploadSizeExceededException ex) {
    return blog(new BlogException(413, "MEDIA_SIZE", "单张图片不能超过 10 MB。"));
  }
}
