package com.yushuai.yushuai_service.service.ai;

import com.yushuai.yushuai_service.dto.ai.AiChatMessage;
import com.yushuai.yushuai_service.dto.ai.AiChatRequest;
import com.yushuai.yushuai_service.dto.ai.AiChatResponse;
import com.yushuai.yushuai_service.entity.ai.AiChatMessageEntity;
import com.yushuai.yushuai_service.entity.ai.AiProject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

@Service
public class AiChatService {

  private static final Logger log = LoggerFactory.getLogger(AiChatService.class);
  private static final String USER_ERROR_MESSAGE = "AI 生成失败，请稍后重试";
  private static final String BASE_SYSTEM_PROMPT =
      "你是 YuShuai 项目中的 AI 助手。请优先理解用户当前问题，结合会话历史和项目共享记忆回答，"
          + "使用 Markdown 输出，结构清晰，必要时给出可执行步骤。";

  private final DeepSeekChatService deepSeekChatService;
  private final DeepSeekStreamClient deepSeekStreamClient;
  private final AiProjectService aiProjectService;
  private final AiSessionService aiSessionService;
  private final AiMemoryService aiMemoryService;
  private final ExecutorService streamExecutor = Executors.newFixedThreadPool(4, new ThreadFactory() {
    private int index = 1;

    @Override
    public synchronized Thread newThread(Runnable runnable) {
      Thread thread = new Thread(runnable, "ai-chat-stream-" + index++);
      thread.setDaemon(true);
      return thread;
    }
  });

  public AiChatService(DeepSeekChatService deepSeekChatService,
                       DeepSeekStreamClient deepSeekStreamClient,
                       AiProjectService aiProjectService,
                       AiSessionService aiSessionService,
                       AiMemoryService aiMemoryService) {
    this.deepSeekChatService = deepSeekChatService;
    this.deepSeekStreamClient = deepSeekStreamClient;
    this.aiProjectService = aiProjectService;
    this.aiSessionService = aiSessionService;
    this.aiMemoryService = aiMemoryService;
  }

  public AiChatResponse chat(AiChatRequest request) {
    return deepSeekChatService.chat(request);
  }

  public SseEmitter streamChat(AiChatRequest request, String ownerKey) {
    validateSystemPrompt(request);
    if (isProjectSessionChat(request)) {
      validateProjectSessionChat(request, ownerKey);
      return startStream(emitter -> streamProjectSessionChat(request, ownerKey.trim(), null, emitter));
    }
    if (request != null && !isBlank(request.getSystemPrompt())) {
      List<AiChatMessage> messages = new ArrayList<>();
      messages.add(message("system", request.getSystemPrompt().trim()));
      if (request.getMessages() != null) messages.addAll(request.getMessages());
      request.setMessages(messages);
    }
    return startStream(emitter -> deepSeekStreamClient.streamChat(request,
        (event, text) -> sendDelta(emitter, event, text)));
  }

  public SseEmitter regenerate(AiChatRequest request, String ownerKey) {
    validateSystemPrompt(request);
    if (request == null || request.getProjectId() == null || request.getSessionId() == null) {
      throw new IllegalArgumentException("缺少项目或会话");
    }
    aiSessionService.requireActiveSessionInProject(ownerKey, request.getProjectId(), request.getSessionId());
    AiSessionService.LastTurn turn = aiSessionService.requireLastTurn(ownerKey, request.getSessionId(),
        request.getAssistantMessageId(), request.getUserMessageId());
    return startStream(emitter -> streamProjectSessionChat(request, ownerKey, turn, emitter));
  }

  private void validateSystemPrompt(AiChatRequest request) {
    if (request != null && request.getSystemPrompt() != null
        && request.getSystemPrompt().length() > DeepSeekChatService.MAX_CONTENT_LENGTH) {
      throw new IllegalArgumentException("自定义系统提示词最长 8000 字");
    }
  }

  private SseEmitter startStream(java.util.function.Consumer<SseEmitter> generate) {
    SseEmitter emitter = new SseEmitter(0L);
    streamExecutor.execute(() -> {
      try {
        log.info("AI stream chat request started");
        generate.accept(emitter);
        sendDoneAndComplete(emitter);
        log.info("AI stream chat request finished");
      } catch (SseSendException ex) {
        log.debug("AI stream client disconnected: {}", ex.getMessage());
        emitter.complete();
      } catch (IllegalArgumentException ex) {
        sendErrorAndComplete(emitter, ex.getMessage());
      } catch (DeepSeekChatException ex) {
        log.warn("AI stream chat request failed: {}", ex.getMessage());
        sendErrorAndComplete(emitter, USER_ERROR_MESSAGE);
      } catch (Exception ex) {
        log.warn("AI stream chat request failed: {}", ex.toString());
        sendErrorAndComplete(emitter, USER_ERROR_MESSAGE);
      }
    });
    return emitter;
  }

  private void streamProjectSessionChat(AiChatRequest request, String ownerKey,
                                        AiSessionService.LastTurn previous, SseEmitter emitter) {
    Long projectId = request.getProjectId();
    Long sessionId = request.getSessionId();
    AiChatMessageEntity userMessage = previous == null
        ? aiSessionService.saveUserMessage(ownerKey, projectId, sessionId, request.getContent(),
            request.getQuotedMessageId(), request.getQuotedContent())
        : previous.user();
    String userContent = userMessage.getContent();
    String quotedContent = userMessage.getQuotedContent();
    AiProject project = aiProjectService.requireActiveProject(ownerKey, projectId);
    List<AiChatMessageEntity> histories = aiSessionService.listRecentMessagesBefore(ownerKey, sessionId, userMessage.getId(), 30);
    AiChatRequest deepSeekRequest = buildProjectDeepSeekRequest(request, userContent, project.getMemorySummary(), quotedContent, histories);
    StringBuilder assistantReply = new StringBuilder();
    StringBuilder reasoning = new StringBuilder();
    deepSeekStreamClient.streamChat(deepSeekRequest, (event, text) -> {
      if ("reasoning".equals(event)) {
        reasoning.append(text);
      } else {
        assistantReply.append(text);
      }
      sendDelta(emitter, event, text);
    });

    String assistantContent = assistantReply.toString();
    if (isBlank(assistantContent)) throw new IllegalArgumentException("模型未返回回复内容，请重试");
    String reasoningContent = reasoning.length() > 0 ? reasoning.toString() : null;
    if (previous != null && previous.assistant() != null) {
      aiSessionService.replaceLastReply(ownerKey, previous, assistantContent, reasoningContent);
    } else {
      aiSessionService.saveAssistantReply(ownerKey, userMessage, assistantContent, reasoningContent);
      aiMemoryService.updateProjectMemory(ownerKey, projectId, userContent, assistantContent, quotedContent);
    }
  }

  private AiChatRequest buildProjectDeepSeekRequest(AiChatRequest request,
                                                    String userContent,
                                                    String memorySummary,
                                                    String quotedContent,
                                                    List<AiChatMessageEntity> histories) {
    List<AiChatMessage> messages = new ArrayList<AiChatMessage>();
    messages.add(message("system", isBlank(request.getSystemPrompt()) ? BASE_SYSTEM_PROMPT : request.getSystemPrompt().trim()));
    if (!isBlank(memorySummary)) {
      messages.add(message("system", "项目共享记忆：\n" + truncateForModel(memorySummary, 7600)));
    }
    if (!isBlank(quotedContent)) {
      messages.add(message("system",
          "用户本轮引用了以下 AI 回复，请优先围绕引用内容回答，但不要忽略当前会话历史和项目共享记忆：\n"
              + truncateForModel(quotedContent, 7400)));
    }
    for (AiChatMessageEntity history : histories) {
      if (history != null && isAllowedRole(history.getRole()) && !isBlank(history.getContent())) {
        messages.add(message(history.getRole(), truncateForModel(history.getContent(), DeepSeekChatService.MAX_CONTENT_LENGTH)));
      }
    }
    messages.add(message("user", userContent));

    AiChatRequest deepSeekRequest = new AiChatRequest();
    deepSeekRequest.setMessages(messages);
    deepSeekRequest.setModel(request.getModel());
    deepSeekRequest.setTemperature(request.getTemperature());
    return deepSeekRequest;
  }

  private void validateProjectSessionChat(AiChatRequest request, String ownerKey) {
    if (isBlank(ownerKey)) {
      throw new IllegalArgumentException("clientId 不能为空");
    }
    if (request.getProjectId() == null) {
      throw new IllegalArgumentException("projectId 不能为空");
    }
    if (request.getSessionId() == null) {
      throw new IllegalArgumentException("sessionId 不能为空");
    }

    String normalizedOwnerKey = ownerKey.trim();
    String content = aiSessionService.validateUserContent(request.getContent());
    aiSessionService.requireActiveSessionInProject(normalizedOwnerKey, request.getProjectId(), request.getSessionId());
    String quotedContent = aiSessionService.resolveQuotedContent(
        normalizedOwnerKey,
        request.getProjectId(),
        request.getSessionId(),
        request.getQuotedMessageId(),
        request.getQuotedContent()
    );
    request.setContent(content);
    request.setQuotedContent(quotedContent);
  }

  private boolean isProjectSessionChat(AiChatRequest request) {
    return request != null
        && (request.getProjectId() != null
        || request.getSessionId() != null
        || !isBlank(request.getContent()));
  }

  @PreDestroy
  public void shutdown() {
    streamExecutor.shutdown();
  }

  private void sendDelta(SseEmitter emitter, String event, String deltaText) {
    if (deltaText == null || deltaText.length() == 0) {
      return;
    }
    try {
      emitter.send(SseEmitter.event().name(event).data(deltaText));
    } catch (IOException ex) {
      throw new SseSendException(event + " event could not be sent", ex);
    }
  }

  private void sendDoneAndComplete(SseEmitter emitter) {
    try {
      emitter.send(SseEmitter.event().name("done").data("[DONE]"));
    } catch (IOException ex) {
      log.debug("AI stream done event could not be sent");
    } finally {
      emitter.complete();
    }
  }

  private void sendErrorAndComplete(SseEmitter emitter, String message) {
    try {
      emitter.send(SseEmitter.event().name("error").data(message));
    } catch (IOException ignored) {
      log.debug("AI stream error event could not be sent");
    } finally {
      emitter.complete();
    }
  }

  private AiChatMessage message(String role, String content) {
    AiChatMessage message = new AiChatMessage();
    message.setRole(role);
    message.setContent(content);
    return message;
  }

  private String truncateForModel(String value, int maxLength) {
    if (value == null) {
      return null;
    }
    if (value.length() <= maxLength) {
      return value;
    }
    return value.substring(0, maxLength);
  }

  private boolean isAllowedRole(String role) {
    String normalizedRole = role == null ? "" : role.trim();
    return "system".equals(normalizedRole)
        || "user".equals(normalizedRole)
        || "assistant".equals(normalizedRole);
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }

  private static class SseSendException extends RuntimeException {

    SseSendException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
