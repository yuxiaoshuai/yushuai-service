package com.yushuai.yushuai_service.entity.system;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_user_wechat")
public class UserWechat {

  @TableId(type = IdType.AUTO)
  private Integer id;

  private Integer userId;

  private String appId;

  private String openid;

  private String unionid;

  private String nickname;

  private String avatarUrl;

  private String rawJson;

  private LocalDateTime createTime;

  private LocalDateTime updateTime;
}
