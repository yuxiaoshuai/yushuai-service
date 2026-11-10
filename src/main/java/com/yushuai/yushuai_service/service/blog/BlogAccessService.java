package com.yushuai.yushuai_service.service.blog;

import org.springframework.stereotype.Service;
import jakarta.servlet.http.HttpServletRequest;

@Service
public class BlogAccessService {
  private final BlogSessionService sessions;

  public BlogAccessService(BlogSessionService sessions) { this.sessions = sessions; }

  public boolean canAuthor(HttpServletRequest request) { return sessions.isAuthenticated(request); }

  public boolean passwordConfigured() { return sessions.isPasswordConfigured(); }

  public Integer requireAuthor(HttpServletRequest request) {
    if (!canAuthor(request)) throw new BlogException(401, "UNAUTHORIZED", "请先输入文章管理密码。");
    // Shared password management uses a reserved system owner, independent of account JWTs.
    return 0;
  }
}
