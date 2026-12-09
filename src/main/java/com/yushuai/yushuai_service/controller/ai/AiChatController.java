package com.yushuai.yushuai_service.controller.ai;

import com.yushuai.yushuai_service.dto.ai.AiChatRequest;
import com.yushuai.yushuai_service.dto.ai.AiChatResponse;
import com.yushuai.yushuai_service.service.ai.AiChatService;
import com.yushuai.yushuai_service.service.ai.AiProjectService;
import com.yushuai.yushuai_service.service.ai.AiSessionService;
import com.yushuai.yushuai_service.service.ai.DeepSeekChatException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/ai")
public class AiChatController {

  private final AiChatService aiChatService;
  private final AiProjectService aiProjectService;
  private final AiSessionService aiSessionService;

  public AiChatController(AiChatService aiChatService,
                          AiProjectService aiProjectService,
                          AiSessionService aiSessionService) {
    this.aiChatService = aiChatService;
    this.aiProjectService = aiProjectService;
    this.aiSessionService = aiSessionService;
  }

  @PostMapping("/chat")
  public AiChatResponse chat(@RequestBody AiChatRequest request) {
    return aiChatService.chat(request);
  }

  @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public ResponseEntity<SseEmitter> streamChat(@RequestBody AiChatRequest request,
                                               @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    return streamResponse(aiChatService.streamChat(request, clientId));
  }

  @PostMapping(value = "/chat/regenerate", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public ResponseEntity<SseEmitter> regenerate(@RequestBody AiChatRequest request,
                                              @RequestHeader("X-YuShuai-Client-Id") String clientId) {
    return streamResponse(aiChatService.regenerate(request, requireClientId(clientId)));
  }

  private ResponseEntity<SseEmitter> streamResponse(SseEmitter emitter) {
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8"))
        .header("Cache-Control", "no-cache, no-transform")
        .header("X-Accel-Buffering", "no")
        .body(emitter);
  }

  @GetMapping("/projects")
  public ResponseEntity<?> listProjects(@RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    return ResponseEntity.ok(aiProjectService.listProjects(ownerKey));
  }

  @PostMapping("/projects")
  public ResponseEntity<?> createProject(@RequestBody Map<String, Object> body,
                                         @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    return ResponseEntity.ok(aiProjectService.createProject(ownerKey, text(body, "name")));
  }

  @PutMapping("/projects/{projectId}")
  public ResponseEntity<?> updateProject(@PathVariable Long projectId,
                                         @RequestBody Map<String, Object> body,
                                         @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    return ResponseEntity.ok(aiProjectService.updateProjectName(ownerKey, projectId, text(body, "name")));
  }

  @DeleteMapping("/projects/{projectId}")
  public ResponseEntity<Map<String, String>> deleteProject(@PathVariable Long projectId,
                                                           @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    aiProjectService.deleteProject(ownerKey, projectId);
    return ResponseEntity.ok(message("删除成功"));
  }

  @GetMapping("/projects/{projectId}/sessions")
  public ResponseEntity<?> listSessions(@PathVariable Long projectId,
                                        @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    return ResponseEntity.ok(aiSessionService.listSessions(ownerKey, projectId));
  }

  @PostMapping("/projects/{projectId}/sessions")
  public ResponseEntity<?> createSession(@PathVariable Long projectId,
                                         @RequestBody Map<String, Object> body,
                                         @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    return ResponseEntity.ok(aiSessionService.createSession(ownerKey, projectId, text(body, "title")));
  }

  @PutMapping("/sessions/{sessionId}")
  public ResponseEntity<?> updateSession(@PathVariable Long sessionId,
                                         @RequestBody Map<String, Object> body,
                                         @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    return ResponseEntity.ok(aiSessionService.updateSessionTitle(ownerKey, sessionId, text(body, "title")));
  }

  @DeleteMapping("/sessions/{sessionId}")
  public ResponseEntity<Map<String, String>> deleteSession(@PathVariable Long sessionId,
                                                           @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    aiSessionService.deleteSession(ownerKey, sessionId);
    return ResponseEntity.ok(message("删除成功"));
  }

  @GetMapping("/sessions/{sessionId}/messages")
  public ResponseEntity<?> listMessages(@PathVariable Long sessionId,
                                        @RequestHeader(value = "X-YuShuai-Client-Id", required = false) String clientId) {
    String ownerKey = requireClientId(clientId);
    return ResponseEntity.ok(aiSessionService.listMessages(ownerKey, sessionId));
  }

  @DeleteMapping("/sessions/{sessionId}/messages")
  public ResponseEntity<Map<String, String>> clearMessages(@PathVariable Long sessionId,
                                                          @RequestHeader("X-YuShuai-Client-Id") String clientId) {
    aiSessionService.clearMessages(requireClientId(clientId), sessionId);
    return ResponseEntity.ok(message("清空成功"));
  }

  @GetMapping("/health")
  public ResponseEntity<Map<String, String>> health() {
    Map<String, String> body = new HashMap<String, String>();
    body.put("status", "ok");
    return ResponseEntity.ok(body);
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException ex) {
    return ResponseEntity.badRequest().body(error(ex.getMessage()));
  }

  @ExceptionHandler(DeepSeekChatException.class)
  public ResponseEntity<Map<String, String>> handleDeepSeekError(DeepSeekChatException ex) {
    HttpStatus status = ex.isConfigurationError() ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
    return ResponseEntity.status(status).body(error(ex.getMessage()));
  }

  private Map<String, String> error(String message) {
    Map<String, String> body = new HashMap<String, String>();
    body.put("message", message);
    return body;
  }

  private Map<String, String> message(String message) {
    Map<String, String> body = new HashMap<String, String>();
    body.put("message", message);
    return body;
  }

  private String requireClientId(String clientId) {
    if (clientId == null || clientId.trim().length() == 0) {
      throw new IllegalArgumentException("clientId 不能为空");
    }
    return clientId.trim();
  }

  private String text(Map<String, Object> body, String key) {
    Object value = body == null ? null : body.get(key);
    return value == null ? null : String.valueOf(value);
  }
}
