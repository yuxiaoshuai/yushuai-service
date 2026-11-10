package com.yushuai.yushuai_service.entity.model3d;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("ai_model3d_job")
public class Model3dJob {

  @TableId(type = IdType.AUTO)
  private Long id;

  private String jobId;

  private String ownerKey;

  private Long projectId;

  private Long sessionId;

  private String prompt;

  private String status;

  private Integer percent;

  private Integer seq;

  private String planJson;

  private String previewImageUrl;

  private String previewModelUrl;

  private String finalModelUrl;

  private String errorMessage;

  private Integer isDeleted;

  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime createTime;

  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime updateTime;
}
