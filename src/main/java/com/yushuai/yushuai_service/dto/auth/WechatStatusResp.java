package com.yushuai.yushuai_service.dto.auth;

import lombok.Data;

import java.util.Map;

@Data
public class WechatStatusResp {

  private String status;

  private String token;

  private Map<String, Object> me;

  public static WechatStatusResp pending() {
    WechatStatusResp resp = new WechatStatusResp();
    resp.setStatus("PENDING");
    return resp;
  }

  public static WechatStatusResp expired() {
    WechatStatusResp resp = new WechatStatusResp();
    resp.setStatus("EXPIRED");
    return resp;
  }

  public static WechatStatusResp success(String token, Map<String, Object> me) {
    WechatStatusResp resp = new WechatStatusResp();
    resp.setStatus("SUCCESS");
    resp.setToken(token);
    resp.setMe(me);
    return resp;
  }
}
