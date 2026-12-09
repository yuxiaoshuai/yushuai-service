package com.yushuai.yushuai_service.service.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.yushuai.yushuai_service.entity.ai.AiChatMessageEntity;
import com.yushuai.yushuai_service.entity.ai.AiChatSession;
import com.yushuai.yushuai_service.mapper.ai.AiChatMessageMapper;
import com.yushuai.yushuai_service.mapper.ai.AiChatSessionMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

@Service
public class AiSessionService extends ServiceImpl<AiChatSessionMapper, AiChatSession> {

  private static final int TITLE_MAX_LENGTH = 80;
  private static final int CONTENT_MAX_LENGTH = 8000;

  private final AiProjectService aiProjectService;
  private final AiChatMessageMapper aiChatMessageMapper;

  private final JdbcTemplate jdbc;
  private volatile Boolean reasoningColumnAvailable;

  public AiSessionService(AiProjectService aiProjectService,
                          AiChatMessageMapper aiChatMessageMapper, JdbcTemplate jdbc) {
    this.aiProjectService = aiProjectService;
    this.aiChatMessageMapper = aiChatMessageMapper;
    this.jdbc = jdbc;
  }

  private boolean hasReasoningColumn() {
    Boolean available = reasoningColumnAvailable;
    if (available == null) {
      // Some profiles use a pre-existing schema with automatic migrations disabled.
      String[] columns = jdbc.queryForRowSet("SELECT * FROM ai_chat_message WHERE 1 = 0")
          .getMetaData().getColumnNames();
      available = Arrays.stream(columns).anyMatch("reasoning"::equalsIgnoreCase);
      reasoningColumnAvailable = available;
    }
    return available;
  }

  private LambdaQueryWrapper<AiChatMessageEntity> messageWithOptionalReasoning() {
    LambdaQueryWrapper<AiChatMessageEntity> query = new LambdaQueryWrapper<>();
    if (hasReasoningColumn()) {
      query.select(AiChatMessageEntity.class, field -> field.isSelect() || "reasoning".equals(field.getProperty()));
    }
    return query;
  }

  public List<AiChatSession> listSessions(String ownerKey, Long projectId) {
    aiProjectService.requireActiveProject(ownerKey, projectId);
    return lambdaQuery()
        .eq(AiChatSession::getProjectId, projectId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .orderByDesc(AiChatSession::getUpdateTime)
        .orderByDesc(AiChatSession::getId)
        .list();
  }

  public AiChatSession createSession(String ownerKey, Long projectId, String title) {
    aiProjectService.requireActiveProject(ownerKey, projectId);
    String validTitle = validateTitle(title);
    LocalDateTime now = LocalDateTime.now();

    AiChatSession session = new AiChatSession();
    session.setProjectId(projectId);
    session.setOwnerKey(ownerKey);
    session.setTitle(validTitle);
    session.setIsDeleted(0);
    session.setCreateTime(now);
    session.setUpdateTime(now);
    save(session);
    return session;
  }

  public AiChatSession updateSessionTitle(String ownerKey, Long sessionId, String title) {
    requireActiveSession(ownerKey, sessionId);
    lambdaUpdate()
        .eq(AiChatSession::getId, sessionId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .set(AiChatSession::getTitle, validateTitle(title))
        .set(AiChatSession::getUpdateTime, LocalDateTime.now())
        .update();
    return requireActiveSession(ownerKey, sessionId);
  }

  @Transactional
  public void deleteSession(String ownerKey, Long sessionId) {
    lockActiveSession(ownerKey, sessionId);
    LocalDateTime now = LocalDateTime.now();

    lambdaUpdate()
        .eq(AiChatSession::getId, sessionId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .set(AiChatSession::getIsDeleted, 1)
        .set(AiChatSession::getUpdateTime, now)
        .update();

    hideMessages(ownerKey, sessionId);
  }

  @Transactional
  public void clearMessages(String ownerKey, Long sessionId) {
    lockActiveSession(ownerKey, sessionId);
    hideMessages(ownerKey, sessionId);
    touchSession(ownerKey, sessionId);
  }

  private void hideMessages(String ownerKey, Long sessionId) {
    aiChatMessageMapper.update(null, new LambdaUpdateWrapper<AiChatMessageEntity>()
        .eq(AiChatMessageEntity::getSessionId, sessionId)
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .set(AiChatMessageEntity::getIsDeleted, 1));
  }

  public List<AiChatMessageEntity> listMessages(String ownerKey, Long sessionId) {
    requireActiveSession(ownerKey, sessionId);
    return aiChatMessageMapper.selectList(messageWithOptionalReasoning()
        .eq(AiChatMessageEntity::getSessionId, sessionId)
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .orderByAsc(AiChatMessageEntity::getCreateTime)
        .orderByAsc(AiChatMessageEntity::getId));
  }

  public List<AiChatMessageEntity> listRecentMessagesBefore(String ownerKey, Long sessionId, Long beforeMessageId, int limit) {
    int safeLimit = Math.max(1, Math.min(30, limit));
    List<AiChatMessageEntity> messages = aiChatMessageMapper.selectList(new LambdaQueryWrapper<AiChatMessageEntity>()
        .eq(AiChatMessageEntity::getSessionId, sessionId)
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .lt(AiChatMessageEntity::getId, beforeMessageId)
        .orderByDesc(AiChatMessageEntity::getCreateTime)
        .orderByDesc(AiChatMessageEntity::getId)
        .last("limit " + safeLimit));
    Collections.reverse(messages);
    return messages;
  }

  @Transactional
  public AiChatMessageEntity saveUserMessage(String ownerKey, Long projectId, Long sessionId,
                                             String content, Long quotedMessageId, String quotedContent) {
    lockActiveSession(ownerKey, sessionId);
    return saveMessage(ownerKey, projectId, sessionId, "user", content, null, quotedMessageId, quotedContent);
  }

  @Transactional
  public void saveAssistantReply(String ownerKey, AiChatMessageEntity userMessage, String content, String reasoning) {
    Long sessionId = userMessage.getSessionId();
    lockActiveSession(ownerKey, sessionId);
    List<AiChatMessageEntity> latest = latestMessages(ownerKey, sessionId);
    if (latest.isEmpty() || !userMessage.getId().equals(latest.get(0).getId())) {
      throw new IllegalArgumentException("会话已更新，请刷新后重试");
    }
    saveMessage(ownerKey, userMessage.getProjectId(), sessionId, "assistant", content, reasoning, null, null);
  }

  public record LastTurn(AiChatMessageEntity user, AiChatMessageEntity assistant) {}

  public LastTurn requireLastTurn(String ownerKey, Long sessionId, Long assistantId, Long userId) {
    List<AiChatMessageEntity> latest = latestMessages(ownerKey, sessionId);
    if (userId != null && assistantId == null && !latest.isEmpty()
        && userId.equals(latest.get(0).getId()) && "user".equals(latest.get(0).getRole())) {
      return new LastTurn(latest.get(0), null);
    }
    if (userId != null || latest.size() != 2 || !latest.get(0).getId().equals(assistantId)
        || !"assistant".equals(latest.get(0).getRole()) || !"user".equals(latest.get(1).getRole())) {
      throw new IllegalArgumentException("只能重试当前会话最后一轮对话");
    }
    return new LastTurn(latest.get(1), latest.get(0));
  }

  private List<AiChatMessageEntity> latestMessages(String ownerKey, Long sessionId) {
    return aiChatMessageMapper.selectList(messageWithOptionalReasoning()
        .eq(AiChatMessageEntity::getSessionId, sessionId)
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .orderByDesc(AiChatMessageEntity::getId)
        .last("limit 2"));
  }

  @Transactional
  public void replaceLastReply(String ownerKey, LastTurn original, String content, String reasoning) {
    AiChatMessageEntity expected = original.assistant();
    lockActiveSession(ownerKey, expected.getSessionId());
    AiChatMessageEntity current = requireLastTurn(ownerKey, expected.getSessionId(), expected.getId(), null).assistant();
    if (!Objects.equals(current.getContent(), expected.getContent())
        || !Objects.equals(current.getReasoning(), expected.getReasoning())) {
      throw new IllegalArgumentException("该回复已更新，请刷新后重试");
    }
    aiChatMessageMapper.update(null, new LambdaUpdateWrapper<AiChatMessageEntity>()
        .eq(AiChatMessageEntity::getId, current.getId())
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .set(AiChatMessageEntity::getContent, content)
        .set(hasReasoningColumn(), AiChatMessageEntity::getReasoning, reasoning));
    touchSession(ownerKey, current.getSessionId());
  }

  private void lockActiveSession(String ownerKey, Long sessionId) {
    AiChatSession session = lambdaQuery()
        .eq(AiChatSession::getId, sessionId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .last("FOR UPDATE")
        .one();
    if (session == null) throw new IllegalArgumentException("会话不存在");
  }

  public AiChatSession requireActiveSession(String ownerKey, Long sessionId) {
    if (sessionId == null) {
      throw new IllegalArgumentException("sessionId 不能为空");
    }
    AiChatSession session = lambdaQuery()
        .eq(AiChatSession::getId, sessionId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .last("limit 1")
        .one();
    if (session == null) {
      throw new IllegalArgumentException("会话不存在");
    }
    return session;
  }

  public AiChatSession requireActiveSessionInProject(String ownerKey, Long projectId, Long sessionId) {
    aiProjectService.requireActiveProject(ownerKey, projectId);
    AiChatSession session = requireActiveSession(ownerKey, sessionId);
    if (!projectId.equals(session.getProjectId())) {
      throw new IllegalArgumentException("会话不存在");
    }
    return session;
  }

  public String resolveQuotedContent(String ownerKey,
                                     Long projectId,
                                     Long sessionId,
                                     Long quotedMessageId,
                                     String quotedContent) {
    String validQuotedContent = validateOptionalContent(quotedContent, "quotedContent");
    if (quotedMessageId == null) {
      return validQuotedContent;
    }
    AiChatMessageEntity quotedMessage = aiChatMessageMapper.selectOne(new LambdaQueryWrapper<AiChatMessageEntity>()
        .eq(AiChatMessageEntity::getId, quotedMessageId)
        .eq(AiChatMessageEntity::getProjectId, projectId)
        .eq(AiChatMessageEntity::getSessionId, sessionId)
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getRole, "assistant")
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .last("limit 1"));
    if (quotedMessage == null) {
      throw new IllegalArgumentException("引用消息不存在");
    }
    return isBlank(validQuotedContent) ? quotedMessage.getContent() : validQuotedContent;
  }

  public String validateUserContent(String content) {
    if (isBlank(content)) {
      throw new IllegalArgumentException("content 不能为空");
    }
    String value = content.trim();
    if (value.length() > CONTENT_MAX_LENGTH) {
      throw new IllegalArgumentException("content 最长 8000 字");
    }
    return value;
  }

  private AiChatMessageEntity saveMessage(String ownerKey,
                                          Long projectId,
                                          Long sessionId,
                                          String role,
                                          String content,
                                          String reasoning,
                                          Long quotedMessageId,
                                          String quotedContent) {
    LocalDateTime now = LocalDateTime.now();
    AiChatMessageEntity message = new AiChatMessageEntity();
    message.setProjectId(projectId);
    message.setSessionId(sessionId);
    message.setOwnerKey(ownerKey);
    message.setRole(role);
    message.setContent(content);
    if (reasoning != null && hasReasoningColumn()) message.setReasoning(reasoning);
    message.setQuotedMessageId(quotedMessageId);
    message.setQuotedContent(quotedContent);
    message.setIsDeleted(0);
    message.setCreateTime(now);
    aiChatMessageMapper.insert(message);
    touchSession(ownerKey, sessionId);
    return message;
  }

  private void touchSession(String ownerKey, Long sessionId) {
    lambdaUpdate()
        .eq(AiChatSession::getId, sessionId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .set(AiChatSession::getUpdateTime, LocalDateTime.now())
        .update();
  }

  private String validateTitle(String title) {
    if (isBlank(title)) {
      throw new IllegalArgumentException("会话名不能为空");
    }
    String value = title.trim();
    if (value.length() > TITLE_MAX_LENGTH) {
      throw new IllegalArgumentException("会话名最长 80 字");
    }
    return value;
  }

  private String validateOptionalContent(String content, String fieldName) {
    if (content == null) {
      return null;
    }
    String value = content.trim();
    if (value.length() == 0) {
      return null;
    }
    if (value.length() > CONTENT_MAX_LENGTH) {
      throw new IllegalArgumentException(fieldName + " 最长 8000 字");
    }
    return value;
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }
}
