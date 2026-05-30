package com.yushuai.yushuai_service.config;

import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Component
public class JwtAuthFilter extends OncePerRequestFilter {

  private final JwtService jwtService;
  private final SysUserService sysUserService;

  public JwtAuthFilter(JwtService jwtService, SysUserService sysUserService) {
    this.jwtService = jwtService;
    this.sysUserService = sysUserService;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    if (isPublicRequest(request)) {
      filterChain.doFilter(request, response);
      return;
    }

    String authorization = request.getHeader("Authorization");
    if (authorization == null || !authorization.startsWith("Bearer ")) {
      unauthorized(response, "未登录");
      return;
    }

    try {
      Integer userId = jwtService.getUserId(authorization.substring("Bearer ".length()));
      User user = userId == null ? null : sysUserService.getById(userId);
      if (user == null || !Integer.valueOf(1).equals(user.getStatus()) || Integer.valueOf(1).equals(user.getIsDeleted())) {
        unauthorized(response, "未登录");
        return;
      }
      request.setAttribute("userId", userId);
      filterChain.doFilter(request, response);
    } catch (IllegalStateException ex) {
      unauthorized(response, ex.getMessage());
    } catch (RuntimeException ex) {
      unauthorized(response, "token无效或已过期");
    }
  }

  private boolean isPublicRequest(HttpServletRequest request) {
    if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
      return true;
    }
    String path = request.getRequestURI();
    if (!path.startsWith("/api/")) {
      return true;
    }
    if ("GET".equalsIgnoreCase(request.getMethod()) && "/api/auth/captcha".equals(path)) {
      return true;
    }
    if ("POST".equalsIgnoreCase(request.getMethod()) && "/api/auth/login".equals(path)) {
      return true;
    }
    if ("POST".equalsIgnoreCase(request.getMethod()) && "/api/auth/register".equals(path)) {
      return true;
    }
    return path.startsWith("/api/auth/wechat/");
  }

  private void unauthorized(HttpServletResponse response, String message) throws IOException {
    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.getWriter().write("{\"message\":\"" + escapeJson(message) + "\"}");
  }

  private String escapeJson(String value) {
    if (value == null) {
      return "";
    }
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
