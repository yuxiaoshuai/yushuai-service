package com.yushuai.yushuai_service.dto.model3d;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.yushuai.yushuai_service.entity.model3d.Model3dJob;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class Model3dJobResponse {

  private String jobId;

  private Long projectId;

  private Long sessionId;

  private String status;

  private Integer seq;

  private Integer percent;

  private String prompt;

  private String previewImageUrl;

  private String previewModelUrl;

  private String finalModelUrl;

  private String modelUrl;

  private String errorMessage;

  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime createTime;

  @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
  private LocalDateTime updateTime;

  public static Model3dJobResponse from(Model3dJob job) {
    Model3dJobResponse response = new Model3dJobResponse();
    response.setJobId(job.getJobId());
    response.setProjectId(job.getProjectId());
    response.setSessionId(job.getSessionId());
    response.setStatus(job.getStatus());
    response.setSeq(job.getSeq());
    response.setPercent(job.getPercent());
    response.setPrompt(job.getPrompt());
    response.setPreviewImageUrl(job.getPreviewImageUrl());
    response.setPreviewModelUrl(job.getPreviewModelUrl());
    response.setFinalModelUrl(job.getFinalModelUrl());
    response.setModelUrl(firstNotBlank(job.getFinalModelUrl(), job.getPreviewModelUrl()));
    response.setErrorMessage(job.getErrorMessage());
    response.setCreateTime(job.getCreateTime());
    response.setUpdateTime(job.getUpdateTime());
    return response;
  }

  private static String firstNotBlank(String first, String second) {
    if (!isBlank(first)) {
      return first.trim();
    }
    if (!isBlank(second)) {
      return second.trim();
    }
    return null;
  }

  private static boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }
}
