package com.yushuai.yushuai_service.service.model3d;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.dto.model3d.Model3dCorrectionRequest;
import com.yushuai.yushuai_service.dto.model3d.Model3dJobCreateRequest;
import com.yushuai.yushuai_service.dto.model3d.Model3dJobEventResponse;
import com.yushuai.yushuai_service.dto.model3d.Model3dJobResponse;
import com.yushuai.yushuai_service.dto.model3d.Model3dPlan;
import com.yushuai.yushuai_service.entity.model3d.Model3dJob;
import com.yushuai.yushuai_service.entity.model3d.Model3dJobEvent;
import com.yushuai.yushuai_service.mapper.model3d.Model3dJobEventMapper;
import com.yushuai.yushuai_service.mapper.model3d.Model3dJobMapper;
import com.yushuai.yushuai_service.service.ai.AiSessionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class Model3dJobService extends ServiceImpl<Model3dJobMapper, Model3dJob> {

  private static final Logger log = LoggerFactory.getLogger(Model3dJobService.class);

  private static final int PROMPT_MAX_LENGTH = 2000;
  private static final int CORRECTION_MAX_LENGTH = 1000;

  private final AiSessionService aiSessionService;
  private final Model3dPlanningService planningService;
  private final Model3dWorkerClient workerClient;
  private final Model3dJobEventMapper eventMapper;
  private final ObjectMapper objectMapper;
  private final Object eventLock = new Object();
  private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters =
      new ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>>();
  private final Map<String, AtomicInteger> runVersions =
      new ConcurrentHashMap<String, AtomicInteger>();
  private final ExecutorService coordinatorExecutor = Executors.newFixedThreadPool(2, new ThreadFactory() {
    private int index = 1;

    @Override
    public synchronized Thread newThread(Runnable runnable) {
      Thread thread = new Thread(runnable, "model3d-coordinator-" + index++);
      thread.setDaemon(true);
      return thread;
    }
  });

  public Model3dJobService(AiSessionService aiSessionService,
                           Model3dPlanningService planningService,
                           Model3dWorkerClient workerClient,
                           Model3dJobEventMapper eventMapper,
                           ObjectMapper objectMapper) {
    this.aiSessionService = aiSessionService;
    this.planningService = planningService;
    this.workerClient = workerClient;
    this.eventMapper = eventMapper;
    this.objectMapper = objectMapper;
  }

  public Model3dJobResponse createJob(String ownerKey, Model3dJobCreateRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("request cannot be empty");
    }
    aiSessionService.requireActiveSessionInProject(ownerKey, request.getProjectId(), request.getSessionId());
    String prompt = validateText(request.getPrompt(), PROMPT_MAX_LENGTH, "prompt");
    LocalDateTime now = LocalDateTime.now();

    Model3dJob job = new Model3dJob();
    job.setJobId(UUID.randomUUID().toString());
    job.setOwnerKey(ownerKey);
    job.setProjectId(request.getProjectId());
    job.setSessionId(request.getSessionId());
    job.setPrompt(prompt);
    job.setStatus("created");
    job.setPercent(0);
    job.setSeq(0);
    job.setIsDeleted(0);
    job.setCreateTime(now);
    job.setUpdateTime(now);
    save(job);
    log.info("Created model3d job taskId={}", job.getJobId());

    insertInitialEvent(job);
    coordinatorExecutor.execute(() -> runJob(job.getJobId(), ownerKey, prompt));
    return Model3dJobResponse.from(job);
  }

  public Model3dJobResponse getJob(String ownerKey, String jobId) {
    return Model3dJobResponse.from(requireJob(ownerKey, jobId));
  }

  public SseEmitter subscribe(String ownerKey, String jobId, Integer lastSeq) {
    Model3dJob job = requireJob(ownerKey, jobId);
    SseEmitter emitter = new SseEmitter(0L);
    CopyOnWriteArrayList<SseEmitter> jobEmitters =
        emitters.computeIfAbsent(jobId, key -> new CopyOnWriteArrayList<SseEmitter>());
    emitter.onCompletion(() -> jobEmitters.remove(emitter));
    emitter.onTimeout(() -> jobEmitters.remove(emitter));
    emitter.onError(ex -> jobEmitters.remove(emitter));

    synchronized (eventLock) {
      jobEmitters.add(emitter);
      List<Model3dJobEvent> history = listHistory(ownerKey, jobId, lastSeq);
      for (Model3dJobEvent event : history) {
        if (!sendEvent(emitter, event, job)) {
          jobEmitters.remove(emitter);
          break;
        }
      }
    }
    return emitter;
  }

  public Model3dJobResponse correctJob(String ownerKey, String jobId, Model3dCorrectionRequest request) {
    Model3dJob job = requireMutableJob(ownerKey, jobId);
    if (request == null) {
      throw new IllegalArgumentException("request cannot be empty");
    }
    String message = validateText(request.getMessage(), CORRECTION_MAX_LENGTH, "message");
    if (request.getBaseSeq() != null && request.getBaseSeq() > safeInt(job.getSeq())) {
      throw new IllegalArgumentException("baseSeq is newer than job seq");
    }
    nextRunVersion(jobId);
    Map<String, Object> payload = new HashMap<String, Object>();
    payload.put("baseSeq", request.getBaseSeq());
    payload.put("selectedObjectId", request.getSelectedObjectId());
    appendEvent(ownerKey, jobId, "step_started", "planning", 10, "\u91cd\u65b0\u89c4\u5212", payload, null, null, null, null);
    coordinatorExecutor.execute(() -> runJob(jobId, ownerKey, job.getPrompt() + "\nCorrection:\n" + message));
    return Model3dJobResponse.from(requireJob(ownerKey, jobId));
  }

  public Model3dJobResponse cancelJob(String ownerKey, String jobId) {
    Model3dJob job = requireJob(ownerKey, jobId);
    if (!isTerminal(job.getStatus())) {
      nextRunVersion(jobId);
      appendEvent(ownerKey, jobId, "cancelled", "cancelled", safeInt(job.getPercent()),
          "\u5df2\u53d6\u6d88", null, null, null, null, null);
    }
    return Model3dJobResponse.from(requireJob(ownerKey, jobId));
  }

  private void runJob(String jobId, String ownerKey, String prompt) {
    final int version = nextRunVersion(jobId);
    appendEvent(ownerKey, jobId, "planning", "planning", 10, "\u89c4\u5212\u4e2d", null, null, null, null, null);
    if (!isRunActive(ownerKey, jobId, version)) {
      return;
    }
    Model3dPlan plan = planningService.createPlan(prompt);
    Model3dJob plannedJob = requireJob(ownerKey, jobId);
    plannedJob.setPlanJson(planningService.toJson(plan));
    plannedJob.setUpdateTime(LocalDateTime.now());
    updateById(plannedJob);
    appendEvent(ownerKey, jobId, "progress", "running", 15, "\u751f\u6210\u4e3b\u4f53", null, null, null, null, null);

    workerClient.run(plannedJob, plan, new Model3dWorkerCallback() {
      @Override
      public void onStepStarted(String message, int percent) {
        if (isRunActive(ownerKey, jobId, version)) {
          appendEvent(ownerKey, jobId, "step_started", "running", percent, message, null, null, null, null, null);
        }
      }

      @Override
      public void onProgress(String message, int percent) {
        if (isRunActive(ownerKey, jobId, version)) {
          appendEvent(ownerKey, jobId, "progress", "running", percent, message, null, null, null, null, null);
        }
      }

      @Override
      public void onPreviewImage(String url) {
        if (isRunActive(ownerKey, jobId, version)) {
          appendEvent(ownerKey, jobId, "preview_image", "running", 65, "\u5bfc\u51fa\u9884\u89c8", null, url, null, null, null);
        }
      }

      @Override
      public void onPreviewModel(String url) {
        if (isRunActive(ownerKey, jobId, version)) {
          appendEvent(ownerKey, jobId, "preview_model", "running", 80, "\u6574\u7406\u6750\u8d28", null, null, url, null, null);
        }
      }

      @Override
      public void onFinalModel(String url) {
        if (isRunActive(ownerKey, jobId, version)) {
          appendEvent(ownerKey, jobId, "final_model", "running", 95, "\u5bfc\u51fa\u6a21\u578b", null, null, null, url, null);
        }
      }

      @Override
      public void onCompleted() {
        if (isRunActive(ownerKey, jobId, version)) {
          appendEvent(ownerKey, jobId, "completed", "completed", 100, "\u5b8c\u6210", null, null, null, null, null);
        }
      }

      @Override
      public void onFailed(String message) {
        if (isRunActive(ownerKey, jobId, version)) {
          appendEvent(ownerKey, jobId, "failed", "failed", 0, "\u5931\u8d25", null, null, null, null, safeError(message));
        }
      }

      @Override
      public boolean isCancelled() {
        return !isRunActive(ownerKey, jobId, version);
      }
    });
  }

  private void insertInitialEvent(Model3dJob job) {
    Model3dJobEvent event = new Model3dJobEvent();
    event.setJobId(job.getJobId());
    event.setOwnerKey(job.getOwnerKey());
    event.setSeq(0);
    event.setType("job_created");
    event.setStatus("created");
    event.setPercent(0);
    event.setMessage("created");
    event.setCreateTime(job.getCreateTime());
    eventMapper.insert(event);
  }

  private void appendEvent(String ownerKey,
                           String jobId,
                           String type,
                           String status,
                           Integer percent,
                           String message,
                           Map<String, Object> payload,
                           String previewImageUrl,
                           String previewModelUrl,
                           String finalModelUrl,
                           String errorMessage) {
    synchronized (eventLock) {
      Model3dJob job = requireJob(ownerKey, jobId);
      if (isTerminal(job.getStatus()) && !isTerminal(status)) {
        return;
      }
      int nextSeq = safeInt(job.getSeq()) + 1;
      LocalDateTime now = LocalDateTime.now();
      String safePreviewImageUrl = normalizeUrl(previewImageUrl);
      String safePreviewModelUrl = normalizeUrl(previewModelUrl);
      String safeFinalModelUrl = normalizeUrl(finalModelUrl);
      job.setSeq(nextSeq);
      job.setStatus(status);
      job.setPercent(percent);
      if (safePreviewImageUrl != null) {
        job.setPreviewImageUrl(safePreviewImageUrl);
      }
      if (safePreviewModelUrl != null) {
        job.setPreviewModelUrl(safePreviewModelUrl);
      }
      if (safeFinalModelUrl != null) {
        job.setFinalModelUrl(safeFinalModelUrl);
      }
      if (errorMessage != null) {
        job.setErrorMessage(errorMessage);
      }
      if ("completed".equals(status) && isBlank(job.getFinalModelUrl())) {
        log.warn("Model3d job completed without finalModelUrl taskId={}", jobId);
      }
      job.setUpdateTime(now);
      updateById(job);

      Model3dJobEvent event = new Model3dJobEvent();
      event.setJobId(jobId);
      event.setOwnerKey(ownerKey);
      event.setSeq(nextSeq);
      event.setType(type);
      event.setStatus(status);
      event.setPercent(percent);
      event.setMessage(message);
      event.setPayloadJson(toPayloadJson(payload));
      event.setCreateTime(now);
      eventMapper.insert(event);
      publish(event, job);
    }
  }

  private void publish(Model3dJobEvent event, Model3dJob job) {
    CopyOnWriteArrayList<SseEmitter> jobEmitters = emitters.get(event.getJobId());
    if (jobEmitters == null || jobEmitters.isEmpty()) {
      return;
    }
    for (SseEmitter emitter : jobEmitters) {
      if (!sendEvent(emitter, event, job)) {
        jobEmitters.remove(emitter);
      } else if (isTerminal(event.getStatus())) {
        emitter.complete();
        jobEmitters.remove(emitter);
      }
    }
  }

  private boolean sendEvent(SseEmitter emitter, Model3dJobEvent event, Model3dJob job) {
    try {
      emitter.send(SseEmitter.event()
          .name(event.getType())
          .id(String.valueOf(event.getSeq()))
          .data(objectMapper.writeValueAsString(toEventResponse(event, job))));
      return true;
    } catch (IOException ex) {
      return false;
    }
  }

  private Model3dJobEventResponse toEventResponse(Model3dJobEvent event, Model3dJob job) {
    Model3dJobEventResponse response = new Model3dJobEventResponse();
    response.setType(event.getType());
    response.setJobId(event.getJobId());
    response.setSeq(event.getSeq());
    response.setStatus(event.getStatus());
    response.setPercent(event.getPercent());
    response.setMessage(event.getMessage());
    response.setPreviewImageUrl(job.getPreviewImageUrl());
    response.setPreviewModelUrl(job.getPreviewModelUrl());
    response.setFinalModelUrl(job.getFinalModelUrl());
    response.setModelUrl(firstNotBlank(job.getFinalModelUrl(), job.getPreviewModelUrl()));
    response.setErrorMessage(job.getErrorMessage());
    response.setCreatedAt(event.getCreateTime());
    return response;
  }

  private List<Model3dJobEvent> listHistory(String ownerKey, String jobId, Integer lastSeq) {
    LambdaQueryWrapper<Model3dJobEvent> wrapper = new LambdaQueryWrapper<Model3dJobEvent>()
        .eq(Model3dJobEvent::getOwnerKey, ownerKey)
        .eq(Model3dJobEvent::getJobId, jobId)
        .orderByAsc(Model3dJobEvent::getSeq)
        .orderByAsc(Model3dJobEvent::getId);
    if (lastSeq != null) {
      wrapper.gt(Model3dJobEvent::getSeq, lastSeq);
    }
    List<Model3dJobEvent> events = eventMapper.selectList(wrapper);
    return events == null ? Collections.emptyList() : events;
  }

  private Model3dJob requireMutableJob(String ownerKey, String jobId) {
    Model3dJob job = requireJob(ownerKey, jobId);
    if (isTerminal(job.getStatus())) {
      throw new IllegalArgumentException("job is already finished");
    }
    return job;
  }

  private Model3dJob requireJob(String ownerKey, String jobId) {
    if (isBlank(jobId)) {
      throw new IllegalArgumentException("jobId cannot be empty");
    }
    Model3dJob job = lambdaQuery()
        .eq(Model3dJob::getJobId, jobId)
        .eq(Model3dJob::getOwnerKey, ownerKey)
        .eq(Model3dJob::getIsDeleted, 0)
        .last("limit 1")
        .one();
    if (job == null) {
      throw new IllegalArgumentException("job not found");
    }
    return job;
  }

  private int nextRunVersion(String jobId) {
    return runVersions.computeIfAbsent(jobId, key -> new AtomicInteger(0)).incrementAndGet();
  }

  private boolean isRunActive(String ownerKey, String jobId, int version) {
    AtomicInteger current = runVersions.get(jobId);
    if (current == null || current.get() != version) {
      return false;
    }
    Model3dJob job = requireJob(ownerKey, jobId);
    return !isTerminal(job.getStatus());
  }

  private boolean isTerminal(String status) {
    return "completed".equals(status) || "failed".equals(status) || "cancelled".equals(status);
  }

  private String validateText(String value, int maxLength, String fieldName) {
    if (isBlank(value)) {
      throw new IllegalArgumentException(fieldName + " cannot be empty");
    }
    String text = value.trim();
    if (text.length() > maxLength) {
      throw new IllegalArgumentException(fieldName + " is too long");
    }
    return text;
  }

  private String safeError(String message) {
    if (isBlank(message)) {
      return "worker failed";
    }
    String value = message.trim();
    if (value.length() > 500) {
      return value.substring(0, 500);
    }
    return value;
  }

  private String toPayloadJson(Map<String, Object> payload) {
    if (payload == null || payload.isEmpty()) {
      return null;
    }
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException ex) {
      return null;
    }
  }

  private int safeInt(Integer value) {
    return value == null ? 0 : value;
  }

  private String normalizeUrl(String value) {
    if (isBlank(value)) {
      return null;
    }
    return value.trim();
  }

  private String firstNotBlank(String first, String second) {
    String normalizedFirst = normalizeUrl(first);
    if (normalizedFirst != null) {
      return normalizedFirst;
    }
    return normalizeUrl(second);
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }

  @PreDestroy
  public void shutdown() {
    coordinatorExecutor.shutdownNow();
  }
}
