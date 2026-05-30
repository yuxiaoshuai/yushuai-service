package com.yushuai.yushuai_service.dto.auth;

import lombok.Data;

@Data
public class LoginReq {
  private String phone;
  private String userName;
  private String password;
  private String captchaId;
  private String captchaCode;
}
