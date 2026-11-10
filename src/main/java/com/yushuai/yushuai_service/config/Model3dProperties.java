package com.yushuai.yushuai_service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "yushuai.model3d")
public class Model3dProperties {

  public static final String DEFAULT_PREVIEW_IMAGE_PLACEHOLDER_URL = "/model3d/mock-preview.svg";
  public static final String DEFAULT_PREVIEW_MODEL_PLACEHOLDER_URL = "/model3d/mock-model.gltf";
  public static final String DEFAULT_FINAL_MODEL_PLACEHOLDER_URL = "/model3d/mock-model.gltf";

  private boolean mockWorker = true;
  private String previewImagePlaceholderUrl = DEFAULT_PREVIEW_IMAGE_PLACEHOLDER_URL;
  private String previewModelPlaceholderUrl = DEFAULT_PREVIEW_MODEL_PLACEHOLDER_URL;
  private String finalModelPlaceholderUrl = DEFAULT_FINAL_MODEL_PLACEHOLDER_URL;
  private int jobThreadPoolSize = 2;

  public boolean isMockWorker() {
    return mockWorker;
  }

  public void setMockWorker(boolean mockWorker) {
    this.mockWorker = mockWorker;
  }

  public String getPreviewImagePlaceholderUrl() {
    return valueOrDefault(previewImagePlaceholderUrl, DEFAULT_PREVIEW_IMAGE_PLACEHOLDER_URL);
  }

  public void setPreviewImagePlaceholderUrl(String previewImagePlaceholderUrl) {
    this.previewImagePlaceholderUrl = previewImagePlaceholderUrl;
  }

  public String getPreviewModelPlaceholderUrl() {
    return valueOrDefault(previewModelPlaceholderUrl, DEFAULT_PREVIEW_MODEL_PLACEHOLDER_URL);
  }

  public void setPreviewModelPlaceholderUrl(String previewModelPlaceholderUrl) {
    this.previewModelPlaceholderUrl = previewModelPlaceholderUrl;
  }

  public String getFinalModelPlaceholderUrl() {
    return valueOrDefault(finalModelPlaceholderUrl, DEFAULT_FINAL_MODEL_PLACEHOLDER_URL);
  }

  public void setFinalModelPlaceholderUrl(String finalModelPlaceholderUrl) {
    this.finalModelPlaceholderUrl = finalModelPlaceholderUrl;
  }

  public int getJobThreadPoolSize() {
    return jobThreadPoolSize;
  }

  public void setJobThreadPoolSize(int jobThreadPoolSize) {
    this.jobThreadPoolSize = jobThreadPoolSize;
  }

  private String valueOrDefault(String value, String defaultValue) {
    if (value == null || value.trim().length() == 0) {
      return defaultValue;
    }
    return value.trim();
  }
}
