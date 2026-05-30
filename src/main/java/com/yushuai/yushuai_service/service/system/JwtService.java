package com.yushuai.yushuai_service.service.system;

import com.yushuai.yushuai_service.config.JwtProperties;
import com.yushuai.yushuai_service.entity.system.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Service
public class JwtService {

  private final JwtProperties properties;

  public JwtService(JwtProperties properties) {
    this.properties = properties;
  }

  public String generateToken(User user) {
    SecretKey key = getSigningKey();
    long nowMillis = System.currentTimeMillis();
    long expireSeconds = properties.getExpireSeconds() > 0 ? properties.getExpireSeconds() : 604800L;

    return Jwts.builder()
        .setSubject(String.valueOf(user.getId()))
        .claim("userId", user.getId())
        .claim("userName", user.getUserName())
        .claim("phone", user.getPhone())
        .claim("registerSource", user.getRegisterSource())
        .setIssuedAt(new Date(nowMillis))
        .setExpiration(new Date(nowMillis + expireSeconds * 1000L))
        .signWith(key, SignatureAlgorithm.HS256)
        .compact();
  }

  public Claims parseToken(String token) {
    if (token == null || token.trim().length() == 0) {
      throw new JwtException("token为空");
    }
    return Jwts.parserBuilder()
        .setSigningKey(getSigningKey())
        .build()
        .parseClaimsJws(token.trim())
        .getBody();
  }

  public Integer getUserId(String token) {
    Claims claims = parseToken(token);
    Object userId = claims.get("userId");
    if (userId instanceof Integer) {
      return (Integer) userId;
    }
    if (userId instanceof Number) {
      return Integer.valueOf(((Number) userId).intValue());
    }
    String subject = claims.getSubject();
    return subject == null ? null : Integer.valueOf(subject);
  }

  private SecretKey getSigningKey() {
    String secret = properties.getSecret();
    if (secret == null || secret.trim().length() == 0) {
      throw new IllegalStateException("JWT_SECRET 未配置");
    }

    byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
    if (bytes.length < 32) {
      throw new IllegalStateException("JWT_SECRET 至少需要32字节");
    }
    return Keys.hmacShaKeyFor(bytes);
  }
}
