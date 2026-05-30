package com.yushuai.yushuai_service.service.ai;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.yushuai.yushuai_service.entity.ai.AiChatMessageEntity;
import com.yushuai.yushuai_service.entity.ai.AiChatSession;
import com.yushuai.yushuai_service.entity.ai.AiProject;
import com.yushuai.yushuai_service.mapper.ai.AiChatMessageMapper;
import com.yushuai.yushuai_service.mapper.ai.AiChatSessionMapper;
import com.yushuai.yushuai_service.mapper.ai.AiProjectMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class AiProjectService extends ServiceImpl<AiProjectMapper, AiProject> {

  private static final int NAME_MAX_LENGTH = 80;

  private final AiChatSessionMapper aiChatSessionMapper;
  private final AiChatMessageMapper aiChatMessageMapper;

  public AiProjectService(AiChatSessionMapper aiChatSessionMapper,
                          AiChatMessageMapper aiChatMessageMapper) {
    this.aiChatSessionMapper = aiChatSessionMapper;
    this.aiChatMessageMapper = aiChatMessageMapper;
  }

  public List<AiProject> listProjects(String ownerKey) {
    return lambdaQuery()
        .eq(AiProject::getOwnerKey, ownerKey)
        .eq(AiProject::getIsDeleted, 0)
        .orderByDesc(AiProject::getUpdateTime)
        .orderByDesc(AiProject::getId)
        .list();
  }

  public AiProject createProject(String ownerKey, String name) {
    String validName = validateName(name);
    LocalDateTime now = LocalDateTime.now();

    AiProject project = new AiProject();
    project.setOwnerKey(ownerKey);
    project.setName(validName);
    project.setMemorySummary(null);
    project.setIsDeleted(0);
    project.setCreateTime(now);
    project.setUpdateTime(now);
    save(project);
    return project;
  }

  public AiProject updateProjectName(String ownerKey, Long projectId, String name) {
    requireActiveProject(ownerKey, projectId);
    lambdaUpdate()
        .eq(AiProject::getId, projectId)
        .eq(AiProject::getOwnerKey, ownerKey)
        .eq(AiProject::getIsDeleted, 0)
        .set(AiProject::getName, validateName(name))
        .set(AiProject::getUpdateTime, LocalDateTime.now())
        .update();
    return requireActiveProject(ownerKey, projectId);
  }

  public void deleteProject(String ownerKey, Long projectId) {
    requireActiveProject(ownerKey, projectId);
    LocalDateTime now = LocalDateTime.now();

    lambdaUpdate()
        .eq(AiProject::getId, projectId)
        .eq(AiProject::getOwnerKey, ownerKey)
        .eq(AiProject::getIsDeleted, 0)
        .set(AiProject::getIsDeleted, 1)
        .set(AiProject::getUpdateTime, now)
        .update();

    aiChatSessionMapper.update(null, new LambdaUpdateWrapper<AiChatSession>()
        .eq(AiChatSession::getProjectId, projectId)
        .eq(AiChatSession::getOwnerKey, ownerKey)
        .eq(AiChatSession::getIsDeleted, 0)
        .set(AiChatSession::getIsDeleted, 1)
        .set(AiChatSession::getUpdateTime, now));

    aiChatMessageMapper.update(null, new LambdaUpdateWrapper<AiChatMessageEntity>()
        .eq(AiChatMessageEntity::getProjectId, projectId)
        .eq(AiChatMessageEntity::getOwnerKey, ownerKey)
        .eq(AiChatMessageEntity::getIsDeleted, 0)
        .set(AiChatMessageEntity::getIsDeleted, 1));
  }

  public AiProject requireActiveProject(String ownerKey, Long projectId) {
    if (projectId == null) {
      throw new IllegalArgumentException("projectId 不能为空");
    }
    AiProject project = lambdaQuery()
        .eq(AiProject::getId, projectId)
        .eq(AiProject::getOwnerKey, ownerKey)
        .eq(AiProject::getIsDeleted, 0)
        .last("limit 1")
        .one();
    if (project == null) {
      throw new IllegalArgumentException("项目不存在");
    }
    return project;
  }

  private String validateName(String name) {
    if (isBlank(name)) {
      throw new IllegalArgumentException("项目名不能为空");
    }
    String value = name.trim();
    if (value.length() > NAME_MAX_LENGTH) {
      throw new IllegalArgumentException("项目名最长 80 字");
    }
    return value;
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }
}
