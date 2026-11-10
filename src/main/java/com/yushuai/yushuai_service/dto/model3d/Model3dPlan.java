package com.yushuai.yushuai_service.dto.model3d;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class Model3dPlan {

  private String title;

  private String style;

  private List<Model3dPlanStep> steps = new ArrayList<Model3dPlanStep>();
}
