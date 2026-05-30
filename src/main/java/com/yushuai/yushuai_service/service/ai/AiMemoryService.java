package com.yushuai.yushuai_service.service.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.yushuai.yushuai_service.dto.ai.AiChatMessage;
import com.yushuai.yushuai_service.dto.ai.AiChatRequest;
import com.yushuai.yushuai_service.dto.ai.AiChatResponse;
import com.yushuai.yushuai_service.entity.ai.AiProject;
import com.yushuai.yushuai_service.mapper.ai.AiProjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class AiMemoryService {

  private static final Logger log = LoggerFactory.getLogger(AiMemoryService.class);
  private static final int MEMORY_MAX_LENGTH = 2000;

  private final AiProjectMapper aiProjectMapper;
  private final DeepSeekChatService deepSeekChatService;

  public AiMemoryService(AiProjectMapper aiProjectMapper, DeepSeekChatService deepSeekChatService) {
    this.aiProjectMapper = aiProjectMapper;
    this.deepSeekChatService = deepSeekChatService;
  }

  public void updateProjectMemory(String ownerKey,
                                  Long projectId,
                                  String userContent,
                                  String assistantContent,
                                  String quotedContent) {
    if (isBlank(assistantContent)) {
      return;
    }
    try {
      AiProject project = aiProjectMapper.selectOne(new LambdaQueryWrapper<AiProject>()
          .eq(AiProject::getId, projectId)
          .eq(AiProject::getOwnerKey, ownerKey)
          .eq(AiProject::getIsDeleted, 0)
          .last("limit 1"));
      if (project == null) {
        return;
      }

      AiChatRequest request = new AiChatRequest();
      request.setTemperature(0.2D);
      request.setMessages(buildMemoryMessages(project.getMemorySummary(), userContent, assistantContent, quotedContent));
      AiChatResponse response = deepSeekChatService.chat(request);
      String memorySummary = limit(response.getReply(), MEMORY_MAX_LENGTH);

      aiProjectMapper.update(null, new LambdaUpdateWrapper<AiProject>()
          .eq(AiProject::getId, projectId)
          .eq(AiProject::getOwnerKey, ownerKey)
          .eq(AiProject::getIsDeleted, 0)
          .set(AiProject::getMemorySummary, memorySummary));
    } catch (Exception ex) {
      log.warn("AI project memory update failed, projectId={}: {}", projectId, ex.toString());
    }
  }

  private List<AiChatMessage> buildMemoryMessages(String oldMemory,
                                                   String userContent,
                                                   String assistantContent,
                                                   String quotedContent) {
    List<AiChatMessage> messages = new ArrayList<AiChatMessage>();
    messages.add(message("system",
        "你是项目长期记忆维护助手。请根据本轮对话更新项目共享记忆，要求："
            + "只保留长期有用的信息，如用户偏好、项目背景、技术栈、已确认方案、重要约定；"
            + "不保存一次性闲聊；不保存密码、验证码、密钥、身份证等敏感信息；"
            + "输出 2000 字以内的中文摘要；如果没有值得保留的新信息，返回原摘要或空字符串。"));

    StringBuilder prompt = new StringBuilder();
    prompt.append("旧项目记忆：\n").append(defaultText(limit(oldMemory, 2000))).append("\n\n");
    if (!isBlank(quotedContent)) {
      prompt.append("本轮引用内容：\n").append(limit(quotedContent, 1000)).append("\n\n");
    }
    prompt.append("本轮用户输入：\n").append(limit(userContent, 2000)).append("\n\n");
    prompt.append("本轮 AI 回复：\n").append(limit(assistantContent, 3000));
    messages.add(message("user", limit(prompt.toString(), DeepSeekChatService.MAX_CONTENT_LENGTH)));
    return messages;
  }

  private AiChatMessage message(String role, String content) {
    AiChatMessage message = new AiChatMessage();
    message.setRole(role);
    message.setContent(content);
    return message;
  }

  private String defaultText(String value) {
    return isBlank(value) ? "" : value;
  }

  private String limit(String value, int maxLength) {
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.length() <= maxLength) {
      return trimmed;
    }
    return trimmed.substring(0, maxLength);
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }
}
