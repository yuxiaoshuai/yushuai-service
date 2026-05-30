package com.yushuai.yushuai_service.service.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.yushuai.yushuai_service.entity.ai.AiChatMessageEntity;
import com.yushuai.yushuai_service.entity.ai.AiChatSession;
import com.yushuai.yushuai_service.mapper.ai.AiChatMessageMapper;
import com.yushuai.yushuai_service.mapper.ai.AiChatSessionMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@Service
public class AiSessionService extends ServiceImpl<AiChatSessionMapper, AiChatSession> {

  private static final int TITLE_MAX_LENGTH = 80;
  private static final int CONTENT_MAX_LENGTH = 8000;

  private final AiProjectService aiProjectService;
  private final AiChatMessageMapper aiChatMessageMapper;

  public AiSessionService(AiProjectService aiProjectService,
                          AiChatMessageMapper aiChatMessageMapper) {
    this.aiProjectService = aiProjectService;
    this.aiChatMessageMapper = aiChatMessageMapper;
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

  public void deleteSession(String ownerKey, Long sessionId) {
    AiChatSession session = requireActiveSession(ownerKey, sessionId);
    LocalDateTime now = LocalDateTime.now();

    lambdaUpdate()
        .eq(AiChatSession::getId, sessionId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .set(AiChatSession::getIsDeleted, 1)
        .set(AiChatSession::getUpdateTime, now)
        .update();

    aiChatMessageMapper.update(null, new LambdaUpdateWrapper<AiChatMessageEntity>()
        .eq(AiChatMessageEntity::getSessionId, session.getId())
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .set(AiChatMessageEntity::getIsDeleted, 1));
  }

  public List<AiChatMessageEntity> listMessages(String ownerKey, Long sessionId) {
    requireActiveSession(ownerKey, sessionId);
    return aiChatMessageMapper.selectList(new LambdaQueryWrapper<AiChatMessageEntity>()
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

  public AiChatMessageEntity saveUserMessage(String ownerKey,
                                             Long projectId,
                                             Long sessionId,
                                             String content,
                                             Long quotedMessageId,
                                             String quotedContent) {
    return saveMessage(ownerKey, projectId, sessionId, "user", content, quotedMessageId, quotedContent);
  }

  public AiChatMessageEntity saveAssistantMessage(String ownerKey, Long projectId, Long sessionId, String content) {
    return saveMessage(ownerKey, projectId, sessionId, "assistant", content, null, null);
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
                                          Long quotedMessageId,
                                          String quotedContent) {
    LocalDateTime now = LocalDateTime.now();
    AiChatMessageEntity message = new AiChatMessageEntity();
    message.setProjectId(projectId);
    message.setSessionId(sessionId);
    message.setOwnerKey(ownerKey);
    message.setRole(role);
    message.setContent(content);
    message.setQuotedMessageId(quotedMessageId);
    message.setQuotedContent(quotedContent);
    message.setIsDeleted(0);
    message.setCreateTime(now);
    aiChatMessageMapper.insert(message);

    lambdaUpdate()
        .eq(AiChatSession::getId, sessionId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .set(AiChatSession::getUpdateTime, now)
        .update();
    return message;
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
