package com.yushuai.yushuai_service.entity.model3d;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("ai_model3d_job_event")
public class Model3dJobEvent {

  @TableId(type = IdType.AUTO)
  private Long id;

  private String jobId;

  private String ownerKey;

  private Integer seq;

  private String type;

  private String status;

  private Integer percent;

  private String message;

  private String payloadJson;

  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime createTime;
}
