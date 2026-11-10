package com.yushuai.yushuai_service.dto.model3d;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class Model3dJobEventResponse {

  private String type;

  private String jobId;

  private Integer seq;

  private String status;

  private Integer percent;

  private String message;

  private String previewImageUrl;

  private String previewModelUrl;

  private String finalModelUrl;

  private String modelUrl;

  private String errorMessage;

  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime createdAt;
}
