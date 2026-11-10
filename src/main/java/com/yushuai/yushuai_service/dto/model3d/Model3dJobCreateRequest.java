package com.yushuai.yushuai_service.dto.model3d;

import lombok.Data;

@Data
public class Model3dJobCreateRequest {

  private Long projectId;

  private Long sessionId;

  private String prompt;
}
