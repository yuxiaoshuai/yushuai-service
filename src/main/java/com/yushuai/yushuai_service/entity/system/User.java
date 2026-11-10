package com.yushuai.yushuai_service.entity.system;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_user")
public class User {

  @TableId(type = IdType.AUTO)
  private Integer id;

  private String userName;

  private String phone;

  // Bind through trusted administration; generic User APIs cannot read or write email.
  @JsonIgnore
  private String email;

  @JsonIgnore
  private String passwordHash;

  private String nickName;

  private String avatarUrl;

  private Integer status;

  private Integer isDeleted;

  private String registerSource;

  private LocalDateTime lastLoginTime;

  private String lastLoginIp;

  private LocalDateTime createTime;

  private LocalDateTime updateTime;
}
