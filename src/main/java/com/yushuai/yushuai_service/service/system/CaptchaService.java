package com.yushuai.yushuai_service.service.system;

import com.yushuai.yushuai_service.dto.auth.CaptchaResp;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class CaptchaService {

  private static final String CHARSET = "0123456789";
  private static final long EXPIRE_MILLIS = 2 * 60 * 1000L;

  private final Map<String, CaptchaCacheItem> cache = new ConcurrentHashMap<String, CaptchaCacheItem>();

  public CaptchaResp generate() {
    clearExpired();

    String code = randomCode(4);
    String captchaId = UUID.randomUUID().toString().replace("-", "");

    CaptchaCacheItem item = new CaptchaCacheItem();
    item.setCode(code);
    item.setExpireAt(System.currentTimeMillis() + EXPIRE_MILLIS);
    cache.put(captchaId, item);

    CaptchaResp resp = new CaptchaResp();
    resp.setCaptchaId(captchaId);
    resp.setCaptchaSvg(buildSvg(code));
    return resp;
  }

  public boolean verify(String captchaId, String inputCode) {
    if (isBlank(captchaId) || isBlank(inputCode)) {
      return false;
    }

    if (!inputCode.matches("^\\d{4}$")) {
      return false;
    }

    CaptchaCacheItem item = cache.remove(captchaId);
    if (item == null) {
      return false;
    }

    if (item.getExpireAt() < System.currentTimeMillis()) {
      return false;
    }

    return item.getCode().equals(inputCode.trim());
  }

  private void clearExpired() {
    long now = System.currentTimeMillis();
    for (Map.Entry<String, CaptchaCacheItem> entry : cache.entrySet()) {
      if (entry.getValue().getExpireAt() < now) {
        cache.remove(entry.getKey());
      }
    }
  }

  private String randomCode(int len) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < len; i++) {
      int idx = ThreadLocalRandom.current().nextInt(CHARSET.length());
      sb.append(CHARSET.charAt(idx));
    }
    return sb.toString();
  }

  private String buildSvg(String code) {
    int width = 120;
    int height = 42;

    StringBuilder sb = new StringBuilder();
    sb.append("<svg xmlns='http://www.w3.org/2000/svg' width='")
        .append(width)
        .append("' height='")
        .append(height)
        .append("' viewBox='0 0 ")
        .append(width)
        .append(" ")
        .append(height)
        .append("'>");

    sb.append("<rect width='100%' height='100%' rx='8' ry='8' fill='#101826'/>");

    for (int i = 0; i < 6; i++) {
      int x1 = rand(0, width);
      int y1 = rand(0, height);
      int x2 = rand(0, width);
      int y2 = rand(0, height);
      sb.append("<line x1='").append(x1)
          .append("' y1='").append(y1)
          .append("' x2='").append(x2)
          .append("' y2='").append(y2)
          .append("' stroke='").append(randomColor())
          .append("' stroke-width='1' opacity='0.45'/>");
    }

    for (int i = 0; i < code.length(); i++) {
      int x = 18 + i * 22;
      int y = 29 + rand(-3, 3);
      int rotate = rand(-20, 20);
      int fontSize = 24 + rand(-2, 2);

      sb.append("<text x='").append(x)
          .append("' y='").append(y)
          .append("' fill='").append(randomColor())
          .append("' font-size='").append(fontSize)
          .append("' font-family='Verdana, Arial, sans-serif' ")
          .append("transform='rotate(").append(rotate).append(" ").append(x).append(" ").append(y).append(")'>")
          .append(code.charAt(i))
          .append("</text>");
    }

    for (int i = 0; i < 18; i++) {
      int cx = rand(0, width);
      int cy = rand(0, height);
      int r = rand(1, 2);
      sb.append("<circle cx='").append(cx)
          .append("' cy='").append(cy)
          .append("' r='").append(r)
          .append("' fill='").append(randomColor())
          .append("' opacity='0.6'/>");
    }

    sb.append("</svg>");
    return sb.toString();
  }

  private int rand(int min, int max) {
    return ThreadLocalRandom.current().nextInt(max - min + 1) + min;
  }

  private String randomColor() {
    int r = rand(120, 255);
    int g = rand(120, 255);
    int b = rand(120, 255);
    return String.format("#%02x%02x%02x", r, g, b);
  }

  private boolean isBlank(String s) {
    return s == null || s.trim().length() == 0;
  }

  private static class CaptchaCacheItem {
    private String code;
    private long expireAt;

    public String getCode() {
      return code;
    }

    public void setCode(String code) {
      this.code = code;
    }

    public long getExpireAt() {
      return expireAt;
    }

    public void setExpireAt(long expireAt) {
      this.expireAt = expireAt;
    }
  }
}