package com.yushuai.yushuai_service.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.yushuai.yushuai_service.config.DeepSeekProperties;
import com.yushuai.yushuai_service.dto.ai.AiChatMessage;
import com.yushuai.yushuai_service.dto.ai.AiChatRequest;
import com.yushuai.yushuai_service.dto.ai.AiChatResponse;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class DeepSeekChatService {

  static final int MAX_MESSAGE_COUNT = 40;
  static final int MAX_CONTENT_LENGTH = 8000;

  private final DeepSeekProperties properties;

  public DeepSeekChatService(DeepSeekProperties properties) {
    this.properties = properties;
  }

  public AiChatResponse chat(AiChatRequest request) {
    validate(request);
    String model = resolveModel(request);

    RestTemplate restTemplate = createRestTemplate();
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    headers.setBearerAuth(properties.getApiKey().trim());

    Map<String, Object> body = new HashMap<String, Object>();
    body.put("model", model);
    body.put("messages", toDeepSeekMessages(request.getMessages()));
    if (request.getTemperature() != null) {
      body.put("temperature", request.getTemperature());
    }
    Map<String, String> thinking = new HashMap<String, String>();
    thinking.put("type", "disabled");
    body.put("thinking", thinking);
    body.put("stream", false);

    try {
      ResponseEntity<JsonNode> response = restTemplate.postForEntity(
          buildChatCompletionsUrl(),
          new HttpEntity<Map<String, Object>>(body, headers),
          JsonNode.class
      );
      return new AiChatResponse(parseContent(response.getBody()), model);
    } catch (HttpStatusCodeException ex) {
      throw new DeepSeekChatException("DeepSeek 调用失败，请稍后重试", false);
    } catch (RestClientException ex) {
      throw new DeepSeekChatException("DeepSeek 调用失败，请稍后重试", false);
    }
  }

  public boolean isConfigured() {
    return !isBlank(properties.getApiKey());
  }

  private void validate(AiChatRequest request) {
    if (request == null || request.getMessages() == null || request.getMessages().isEmpty()) {
      throw new IllegalArgumentException("messages 不能为空");
    }
    if (request.getMessages().size() > MAX_MESSAGE_COUNT) {
      throw new IllegalArgumentException("messages 最多允许 40 条");
    }
    for (AiChatMessage message : request.getMessages()) {
      if (message == null || isBlank(message.getRole()) || isBlank(message.getContent())) {
        throw new IllegalArgumentException("每条消息都必须包含 role 和 content");
      }
      if (!isAllowedRole(message.getRole())) {
        throw new IllegalArgumentException("message role 只允许 system、user、assistant");
      }
      if (message.getContent().length() > MAX_CONTENT_LENGTH) {
        throw new IllegalArgumentException("单条 content 长度不能超过 8000 字符");
      }
    }
    if (!isConfigured()) {
      throw new DeepSeekChatException("DeepSeek API Key 未配置", true);
    }
  }

  private String resolveModel(AiChatRequest request) {
    if (request != null && !isBlank(request.getModel())) {
      return request.getModel().trim();
    }
    if (!isBlank(properties.getModel())) {
      return properties.getModel().trim();
    }
    return "deepseek-v4-flash";
  }

  private RestTemplate createRestTemplate() {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(properties.getConnectTimeoutMs());
    factory.setReadTimeout(properties.getReadTimeoutMs());
    return new RestTemplate(factory);
  }

  private List<Map<String, String>> toDeepSeekMessages(List<AiChatMessage> messages) {
    List<Map<String, String>> deepSeekMessages = new ArrayList<Map<String, String>>();
    for (AiChatMessage message : messages) {
      Map<String, String> item = new HashMap<String, String>();
      item.put("role", message.getRole().trim());
      item.put("content", message.getContent());
      deepSeekMessages.add(item);
    }
    return deepSeekMessages;
  }

  private String buildChatCompletionsUrl() {
    String baseUrl = properties.getBaseUrl();
    if (baseUrl.endsWith("/")) {
      baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
    }
    return baseUrl + "/chat/completions";
  }

  private String parseContent(JsonNode body) {
    JsonNode content = body == null ? null : body.path("choices").path(0).path("message").path("content");
    if (content == null || content.isMissingNode() || content.isNull()) {
      throw new DeepSeekChatException("DeepSeek 响应内容为空", false);
    }
    return content.asText();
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
}
