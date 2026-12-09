package com.yushuai.yushuai_service.entity.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("ai_chat_message")
public class AiChatMessageEntity {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long projectId;

  private Long sessionId;

  private String ownerKey;

  private String role;

  private String content;

  @TableField(select = false, insertStrategy = FieldStrategy.NOT_NULL)
  private String reasoning;

  private Long quotedMessageId;

  private String quotedContent;

  private Integer isDeleted;

  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime createTime;
}
