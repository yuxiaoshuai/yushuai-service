package com.yushuai.yushuai_service.service.model3d;

public interface Model3dWorkerCallback {

  void onStepStarted(String message, int percent);

  void onProgress(String message, int percent);

  void onPreviewImage(String url);

  void onPreviewModel(String url);

  void onFinalModel(String url);

  void onCompleted();

  void onFailed(String message);

  boolean isCancelled();
}
