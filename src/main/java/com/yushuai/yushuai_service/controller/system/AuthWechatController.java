package com.yushuai.yushuai_service.controller.system;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth/wechat")
public class AuthWechatController {

  @PostMapping("/qr")
  public ResponseEntity<Map<String, String>> createQrSession() {
    return disabledJson();
  }

  @GetMapping("/status")
  public ResponseEntity<Map<String, String>> status() {
    return disabledJson();
  }

  @GetMapping(value = "/callback", produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> callback() {
    return ResponseEntity.status(HttpStatus.GONE).body("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><title>登录</title></head><body><p>微信登录暂未开放</p></body></html>");
  }

  private ResponseEntity<Map<String, String>> disabledJson() {
    Map<String, String> body = new HashMap<String, String>();
    body.put("message", "微信登录暂未开放");
    return ResponseEntity.status(HttpStatus.GONE).body(body);
  }
}
