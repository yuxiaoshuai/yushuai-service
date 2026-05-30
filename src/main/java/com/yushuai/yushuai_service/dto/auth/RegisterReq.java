package com.yushuai.yushuai_service.dto.auth;

import lombok.Data;

@Data
public class RegisterReq {
  private String phone;
  private String password;
  private String captchaId;
  private String captchaCode;
}
