package com.yushuai.yushuai_service.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.config.DeepSeekProperties;
import com.yushuai.yushuai_service.dto.ai.AiChatMessage;
import com.yushuai.yushuai_service.dto.ai.AiChatRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class DeepSeekStreamClient {

  private static final Logger log = LoggerFactory.getLogger(DeepSeekStreamClient.class);

  private final DeepSeekProperties properties;
  private final ObjectMapper objectMapper;

  public DeepSeekStreamClient(DeepSeekProperties properties, ObjectMapper objectMapper) {
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  public void streamChat(AiChatRequest chatRequest, DeltaHandler handler) {
    validate(chatRequest);
    final Map<String, Object> body = buildRequestBody(chatRequest);

    RestTemplate restTemplate = createRestTemplate();
    try {
      restTemplate.execute(buildChatCompletionsUrl(), HttpMethod.POST, request -> {
        request.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        request.getHeaders().setAccept(Collections.singletonList(MediaType.TEXT_EVENT_STREAM));
        request.getHeaders().setBearerAuth(properties.getApiKey().trim());
        objectMapper.writeValue(request.getBody(), body);
      }, response -> {
        if (!response.getStatusCode().is2xxSuccessful()) {
          throw new DeepSeekChatException("DeepSeek 调用失败，请稍后重试", false);
        }
        readSse(response.getBody(), handler);
        return null;
      });
    } catch (DeepSeekChatException ex) {
      throw ex;
    } catch (RestClientException ex) {
      throw new DeepSeekChatException("DeepSeek 调用失败，请稍后重试", false);
    }
  }

  private void readSse(java.io.InputStream body, DeltaHandler handler) throws IOException {
    BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
    StringBuilder dataBuffer = new StringBuilder();
    String line;
    while ((line = reader.readLine()) != null) {
      if (line.length() == 0) {
        if (dispatchSseEvent(dataBuffer, handler)) {
          return;
        }
        dataBuffer.setLength(0);
        continue;
      }
      if (line.startsWith(":")) {
        continue;
      }

      int separatorIndex = line.indexOf(':');
      String fieldName = separatorIndex >= 0 ? line.substring(0, separatorIndex) : line;
      String fieldValue = separatorIndex >= 0 ? line.substring(separatorIndex + 1) : "";
      if (fieldValue.startsWith(" ")) {
        fieldValue = fieldValue.substring(1);
      }

      if ("data".equals(fieldName)) {
        dataBuffer.append(fieldValue).append('\n');
      }
    }
    if (!dispatchSseEvent(dataBuffer, handler)) {
      throw new DeepSeekChatException("上游连接提前结束，请重试", false);
    }
  }

  private boolean dispatchSseEvent(StringBuilder dataBuffer, DeltaHandler handler) throws IOException {
    if (dataBuffer.length() == 0) {
      return false;
    }

    dataBuffer.setLength(dataBuffer.length() - 1);
    String payload = dataBuffer.toString();
    if (payload.length() == 0) {
      return false;
    }
    if ("[DONE]".equals(payload.trim())) {
      return true;
    }

    JsonNode chunk;
    try {
      chunk = objectMapper.readTree(payload);
    } catch (IOException ex) {
      log.warn("DeepSeek stream event JSON parse failed");
      return false;
    }
    if (chunk.hasNonNull("error")) {
      throw new DeepSeekChatException("DeepSeek 流式请求失败", false);
    }
    JsonNode delta = chunk.path("choices").path(0).path("delta");
    String reasoning = delta.path("reasoning_content").asText("");
    String content = delta.path("content").asText("");
    if (!reasoning.isEmpty()) handler.onDelta("reasoning", reasoning);
    if (!content.isEmpty()) handler.onDelta("delta", content);
    return chunk.path("choices").path(0).hasNonNull("finish_reason");
  }

  private Map<String, Object> buildRequestBody(AiChatRequest request) {
    Map<String, Object> body = new HashMap<String, Object>();
    body.put("model", resolveModel(request));
    body.put("messages", toDeepSeekMessages(request.getMessages()));
    if (request.getTemperature() != null) {
      body.put("temperature", request.getTemperature());
    }
    if (properties.isThinkingDisabledEnabled()) {
      Map<String, String> thinking = new HashMap<String, String>();
      thinking.put("type", "disabled");
      body.put("thinking", thinking);
    }
    body.put("stream", true);
    return body;
  }

  private void validate(AiChatRequest request) {
    if (request == null || request.getMessages() == null || request.getMessages().isEmpty()) {
      throw new IllegalArgumentException("messages 不能为空");
    }
    if (request.getMessages().size() > DeepSeekChatService.MAX_MESSAGE_COUNT) {
      throw new IllegalArgumentException("messages 最多允许 40 条");
    }
    for (AiChatMessage message : request.getMessages()) {
      if (message == null || isBlank(message.getRole()) || isBlank(message.getContent())) {
        throw new IllegalArgumentException("每条消息都必须包含 role 和 content");
      }
      if (!isAllowedRole(message.getRole())) {
        throw new IllegalArgumentException("message role 只允许 system、user、assistant");
      }
      if (message.getContent().length() > DeepSeekChatService.MAX_CONTENT_LENGTH) {
        throw new IllegalArgumentException("单条 content 长度不能超过 8000 字符");
      }
    }
    if (isBlank(properties.getApiKey())) {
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

  private boolean isAllowedRole(String role) {
    String normalizedRole = role == null ? "" : role.trim();
    return "system".equals(normalizedRole)
        || "user".equals(normalizedRole)
        || "assistant".equals(normalizedRole);
  }

  private boolean isBlank(String value) {
    return value == null || value.trim().length() == 0;
  }

  public interface DeltaHandler {
    void onDelta(String event, String text) throws IOException;
  }
}
