package com.yushuai.yushuai_service.service.model3d;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.dto.ai.AiChatMessage;
import com.yushuai.yushuai_service.dto.ai.AiChatRequest;
import com.yushuai.yushuai_service.dto.ai.AiChatResponse;
import com.yushuai.yushuai_service.dto.model3d.Model3dPlan;
import com.yushuai.yushuai_service.dto.model3d.Model3dPlanStep;
import com.yushuai.yushuai_service.service.ai.DeepSeekChatService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class Model3dPlanningService {

  private static final Logger log = LoggerFactory.getLogger(Model3dPlanningService.class);

  private static final String SYSTEM_PROMPT =
      "You create safe structured plans for Blender 3D model generation. "
          + "Return JSON only. Do not return Markdown, code fences, scripts, shell commands, "
          + "Python, file operations, or executable instructions. "
          + "The JSON shape is: {\"title\":\"...\",\"style\":\"...\","
          + "\"steps\":[{\"key\":\"blockout\",\"title\":\"...\",\"goal\":\"...\"}]}."
          + "Use 4 to 6 concise modeling steps.";

  private final DeepSeekChatService deepSeekChatService;
  private final ObjectMapper objectMapper;

  public Model3dPlanningService(DeepSeekChatService deepSeekChatService,
                                ObjectMapper objectMapper) {
    this.deepSeekChatService = deepSeekChatService;
    this.objectMapper = objectMapper;
  }

  public Model3dPlan createPlan(String prompt) {
    try {
      AiChatRequest request = new AiChatRequest();
      List<AiChatMessage> messages = new ArrayList<AiChatMessage>();
      messages.add(message("system", SYSTEM_PROMPT));
      messages.add(message("user", "User prompt:\n" + prompt));
      request.setMessages(messages);
      request.setTemperature(0.2D);

      AiChatResponse response = deepSeekChatService.chat(request);
      return parsePlan(response == null ? null : response.getReply());
    } catch (Exception ex) {
      log.warn("Model3d planning fallback used: {}", ex.getClass().getSimpleName());
      return fallbackPlan(prompt);
    }
  }

  public String toJson(Model3dPlan plan) {
    try {
      return objectMapper.writeValueAsString(plan);
    } catch (JsonProcessingException ex) {
      return "{\"title\":\"fallback\",\"style\":\"low_poly\",\"steps\":[]}";
    }
  }

  private Model3dPlan parsePlan(String content) throws JsonProcessingException {
    String json = stripCodeFence(content);
    Model3dPlan plan = objectMapper.readValue(json, Model3dPlan.class);
    if (plan == null || plan.getSteps() == null || plan.getSteps().isEmpty()) {
      throw new JsonProcessingException("empty model3d plan") {
      };
    }
    normalizePlan(plan);
    return plan;
  }

  private void normalizePlan(Model3dPlan plan) {
    if (isBlank(plan.getTitle())) {
      plan.setTitle("model3d");
    }
    if (isBlank(plan.getStyle())) {
      plan.setStyle("general");
    }
    List<Model3dPlanStep> validSteps = new ArrayList<Model3dPlanStep>();
    for (Model3dPlanStep step : plan.getSteps()) {
      if (step == null) {
        continue;
      }
      if (isBlank(step.getKey())) {
        step.setKey("step_" + (validSteps.size() + 1));
      }
      if (isBlank(step.getTitle())) {
        step.setTitle("step");
      }
      if (isBlank(step.getGoal())) {
        step.setGoal(step.getTitle());
      }
      validSteps.add(step);
    }
    if (validSteps.isEmpty()) {
      throw new IllegalArgumentException("model3d plan has no steps");
    }
    plan.setSteps(validSteps);
  }

  private Model3dPlan fallbackPlan(String prompt) {
    Model3dPlan plan = new Model3dPlan();
    plan.setTitle(isBlank(prompt) ? "\u6a21\u578b\u751f\u6210" : truncate(prompt.trim(), 40));
    plan.setStyle("low_poly");
    List<Model3dPlanStep> steps = new ArrayList<Model3dPlanStep>();
    steps.add(step("blockout", "\u4e3b\u4f53\u7ed3\u6784", "\u5efa\u7acb\u4e3b\u4f53\u3001\u573a\u666f\u548c\u5927\u4f53\u6bd4\u4f8b"));
    steps.add(step("details", "\u4e3b\u8981\u7ec6\u8282", "\u8865\u5145\u95e8\u7a97\u3001\u88c5\u9970\u548c\u5173\u952e\u7269\u4ef6"));
    steps.add(step("materials", "\u6750\u8d28", "\u8bbe\u7f6e\u4e3b\u8981\u6750\u8d28\u548c\u989c\u8272"));
    steps.add(step("export", "\u5bfc\u51fa", "\u5bfc\u51fa\u9884\u89c8\u548c\u6700\u7ec8\u6a21\u578b"));
    plan.setSteps(steps);
    return plan;
  }

  private Model3dPlanStep step(String key, String title, String goal) {
    Model3dPlanStep step = new Model3dPlanStep();
    step.setKey(key);
    step.setTitle(title);
    step.setGoal(goal);
    return step;
  }

  private AiChatMessage message(String role, String content) {
    AiChatMessage message = new AiChatMessage();
    message.setRole(role);
    message.setContent(content);
    return message;
  }

  private String stripCodeFence(String content) {
    if (content == null) {
      return "";
    }
    String value = content.trim();
    if (value.startsWith("```")) {
      int firstLineEnd = value.indexOf('\n');
      int lastFence = value.lastIndexOf("```");
      if (firstLineEnd >= 0 && lastFence > firstLineEnd) {
        value = value.substring(firstLineEnd + 1, lastFence).trim();
      }
    }
    return value;
  }

  private String truncate(String value, int maxLength) {
    if (value.length() <= maxLength) {
      return value;
    }
    return value.substring(0, maxLength);
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }
}
