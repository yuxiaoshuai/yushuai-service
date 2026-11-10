package com.yushuai.yushuai_service.service.model3d;

import com.yushuai.yushuai_service.config.Model3dProperties;
import com.yushuai.yushuai_service.dto.model3d.Model3dPlan;
import com.yushuai.yushuai_service.dto.model3d.Model3dPlanStep;
import com.yushuai.yushuai_service.entity.model3d.Model3dJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class MockModel3dWorkerClient implements Model3dWorkerClient {

  private static final Logger log = LoggerFactory.getLogger(MockModel3dWorkerClient.class);

  private final Model3dProperties properties;
  private ExecutorService executorService;

  public MockModel3dWorkerClient(Model3dProperties properties) {
    this.properties = properties;
  }

  @PostConstruct
  public void init() {
    int poolSize = Math.max(1, properties.getJobThreadPoolSize());
    executorService = Executors.newFixedThreadPool(poolSize, new ThreadFactory() {
      private int index = 1;

      @Override
      public synchronized Thread newThread(Runnable runnable) {
        Thread thread = new Thread(runnable, "model3d-mock-worker-" + index++);
        thread.setDaemon(true);
        return thread;
      }
    });
  }

  @Override
  public void run(Model3dJob job, Model3dPlan plan, Model3dWorkerCallback callback) {
    executorService.execute(() -> runSafely(job, plan, callback));
  }

  private void runSafely(Model3dJob job, Model3dPlan plan, Model3dWorkerCallback callback) {
    String jobId = job == null ? "" : job.getJobId();
    try {
      List<Model3dPlanStep> steps = plan.getSteps();
      if (steps == null || steps.isEmpty()) {
        callback.onProgress("blockout", 70);
        sendCompletedAssets(jobId, callback, false, false);
        callback.onCompleted();
        return;
      }
      boolean previewImageSent = false;
      boolean previewModelSent = false;
      int total = steps.size();
      for (int i = 0; i < total; i++) {
        if (callback.isCancelled()) {
          return;
        }
        Model3dPlanStep step = steps.get(i);
        int startPercent = Math.min(90, 15 + (i * 70 / total));
        callback.onStepStarted(shortTitle(step, i), startPercent);
        sleepMock();
        if (callback.isCancelled()) {
          return;
        }
        int progressPercent = Math.min(95, 15 + ((i + 1) * 70 / total));
        callback.onProgress(shortTitle(step, i), progressPercent);

        if (i == 0) {
          sendPreviewImage(jobId, callback);
          previewImageSent = true;
        } else if (i == 1) {
          sendPreviewModel(jobId, callback);
          previewModelSent = true;
        }
      }
      if (callback.isCancelled()) {
        return;
      }
      sendCompletedAssets(jobId, callback, previewImageSent, previewModelSent);
      callback.onCompleted();
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      callback.onFailed("interrupted");
    } catch (Exception ex) {
      callback.onFailed("worker failed");
    }
  }

  private String shortTitle(Model3dPlanStep step, int index) {
    if (step != null && !isBlank(step.getTitle())) {
      return step.getTitle().trim();
    }
    return "step " + (index + 1);
  }

  private void sendCompletedAssets(String jobId,
                                   Model3dWorkerCallback callback,
                                   boolean previewImageSent,
                                   boolean previewModelSent) {
    if (!previewImageSent) {
      sendPreviewImage(jobId, callback);
    }
    if (!previewModelSent) {
      sendPreviewModel(jobId, callback);
    }
    sendFinalModel(jobId, callback);
  }

  private void sendPreviewImage(String jobId, Model3dWorkerCallback callback) {
    String url = properties.getPreviewImagePlaceholderUrl();
    log.info("Mock model3d worker preview image ready taskId={} url={}", jobId, url);
    callback.onPreviewImage(url);
  }

  private void sendPreviewModel(String jobId, Model3dWorkerCallback callback) {
    String url = properties.getPreviewModelPlaceholderUrl();
    log.info("Mock model3d worker preview model ready taskId={} url={}", jobId, url);
    callback.onPreviewModel(url);
  }

  private void sendFinalModel(String jobId, Model3dWorkerCallback callback) {
    String url = properties.getFinalModelPlaceholderUrl();
    log.info("Mock model3d worker final model ready taskId={} url={}", jobId, url);
    callback.onFinalModel(url);
  }

  private void sleepMock() throws InterruptedException {
    Thread.sleep(ThreadLocalRandom.current().nextInt(800, 1501));
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }

  @PreDestroy
  public void shutdown() {
    if (executorService != null) {
      executorService.shutdownNow();
    }
  }
}
