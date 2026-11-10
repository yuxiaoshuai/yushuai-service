package com.yushuai.yushuai_service.controller.model3d;

import com.yushuai.yushuai_service.dto.model3d.Model3dCorrectionRequest;
import com.yushuai.yushuai_service.dto.model3d.Model3dJobCreateRequest;
import com.yushuai.yushuai_service.dto.model3d.Model3dJobResponse;
import com.yushuai.yushuai_service.service.model3d.Model3dJobService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/ai/3d/jobs")
public class Model3dJobController {

  private final Model3dJobService model3dJobService;

  public Model3dJobController(Model3dJobService model3dJobService) {
    this.model3dJobService = model3dJobService;
  }

  @PostMapping
  public ResponseEntity<Model3dJobResponse> createJob(
      @RequestBody Model3dJobCreateRequest request,
      @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    return ResponseEntity.ok(model3dJobService.createJob(requireClientId(clientId), request));
  }

  @GetMapping("/{jobId}")
  public ResponseEntity<Model3dJobResponse> getJob(
      @PathVariable String jobId,
      @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    return ResponseEntity.ok(model3dJobService.getJob(requireClientId(clientId), jobId));
  }

  @GetMapping(value = "/{jobId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public ResponseEntity<SseEmitter> events(
      @PathVariable String jobId,
      @RequestParam(value = "lastSeq", required = false) Integer lastSeq,
      @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    SseEmitter emitter = model3dJobService.subscribe(requireClientId(clientId), jobId, lastSeq);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8"))
        .header("Cache-Control", "no-cache, no-transform")
        .header("X-Accel-Buffering", "no")
        .body(emitter);
  }

  @PostMapping("/{jobId}/corrections")
  public ResponseEntity<Model3dJobResponse> correctJob(
      @PathVariable String jobId,
      @RequestBody Model3dCorrectionRequest request,
      @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    return ResponseEntity.ok(model3dJobService.correctJob(requireClientId(clientId), jobId, request));
  }

  @PostMapping("/{jobId}/cancel")
  public ResponseEntity<Model3dJobResponse> cancelJob(
      @PathVariable String jobId,
      @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    return ResponseEntity.ok(model3dJobService.cancelJob(requireClientId(clientId), jobId));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException ex) {
    Map<String, String> body = new HashMap<String, String>();
    body.put("message", ex.getMessage());
    return ResponseEntity.badRequest().body(body);
  }

  private String requireClientId(String clientId) {
    if (clientId == null || clientId.trim().length() == 0) {
      throw new IllegalArgumentException("clientId cannot be empty");
    }
    return clientId.trim();
  }
}
