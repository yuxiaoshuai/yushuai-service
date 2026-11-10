package com.yushuai.yushuai_service.controller.blog;

import com.fasterxml.jackson.databind.JsonNode;
import com.yushuai.yushuai_service.service.blog.BlogSessionService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.Map;

@RestController
@RequestMapping("/api/blog/session")
public class BlogSessionController {
  private final BlogSessionService sessions;

  public BlogSessionController(BlogSessionService sessions) { this.sessions = sessions; }

  @ModelAttribute
  public void cachePolicy(HttpServletResponse response) { response.setHeader("Cache-Control", "no-store"); }

  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  public Map<String, Boolean> login(@RequestBody JsonNode body, HttpServletRequest request, HttpServletResponse response) {
    JsonNode password = body.path("password");
    sessions.login(password.isTextual() ? password.textValue() : null, request, response);
    return Collections.singletonMap("canAuthor", true);
  }

  @DeleteMapping
  public Map<String, Boolean> logout(HttpServletRequest request, HttpServletResponse response) {
    sessions.logout(request, response);
    return Collections.singletonMap("canAuthor", false);
  }
}
