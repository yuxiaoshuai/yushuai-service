package com.yushuai.yushuai_service.dto.auth;

import lombok.Data;

@Data
public class WechatQrResp {

  private String state;

  private String qrUrl;

  private long expiresIn;
}
