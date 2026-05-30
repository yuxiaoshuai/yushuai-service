package com.yushuai.yushuai_service.dto.auth;

import lombok.Data;

@Data
public class CaptchaResp {
  private String captchaId;
  private String captchaSvg;
}