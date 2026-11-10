package com.yushuai.yushuai_service.service.model3d;

import com.yushuai.yushuai_service.dto.model3d.Model3dPlan;
import com.yushuai.yushuai_service.entity.model3d.Model3dJob;

public interface Model3dWorkerClient {

  void run(Model3dJob job, Model3dPlan plan, Model3dWorkerCallback callback);
}
