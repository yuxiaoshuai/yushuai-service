package com.yushuai.yushuai_service.dto.model3d;

import lombok.Data;

@Data
public class Model3dCorrectionRequest {

  private String message;

  private Integer baseSeq;

  private String selectedObjectId;
}
