package com.yushuai.yushuai_service.dto.auth;

import lombok.Data;

@Data
public class ChangePasswordReq {
  private String oldPassword;
  private String newPassword;
}
