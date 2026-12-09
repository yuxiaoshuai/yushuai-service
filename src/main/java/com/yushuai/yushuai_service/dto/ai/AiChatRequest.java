package com.yushuai.yushuai_service.dto.ai;

import java.util.List;

public class AiChatRequest {

  private List<AiChatMessage> messages;
  private Long projectId;
  private Long sessionId;
  private String content;
  private Long quotedMessageId;
  private String quotedContent;
  private Long userMessageId;
  private Long assistantMessageId;
  private String systemPrompt;
  private String model;
  private Double temperature;

  public List<AiChatMessage> getMessages() {
    return messages;
  }

  public void setMessages(List<AiChatMessage> messages) {
    this.messages = messages;
  }

  public Long getProjectId() {
    return projectId;
  }

  public void setProjectId(Long projectId) {
    this.projectId = projectId;
  }

  public Long getSessionId() {
    return sessionId;
  }

  public void setSessionId(Long sessionId) {
    this.sessionId = sessionId;
  }

  public String getContent() {
    return content;
  }

  public void setContent(String content) {
    this.content = content;
  }

  public Long getQuotedMessageId() {
    return quotedMessageId;
  }

  public void setQuotedMessageId(Long quotedMessageId) {
    this.quotedMessageId = quotedMessageId;
  }

  public String getQuotedContent() {
    return quotedContent;
  }

  public void setQuotedContent(String quotedContent) {
    this.quotedContent = quotedContent;
  }

  public Long getUserMessageId() {
    return userMessageId;
  }

  public void setUserMessageId(Long userMessageId) {
    this.userMessageId = userMessageId;
  }

  public Long getAssistantMessageId() {
    return assistantMessageId;
  }

  public void setAssistantMessageId(Long assistantMessageId) {
    this.assistantMessageId = assistantMessageId;
  }

  public String getSystemPrompt() {
    return systemPrompt;
  }

  public void setSystemPrompt(String systemPrompt) {
    this.systemPrompt = systemPrompt;
  }

  public String getModel() {
    return model;
  }

  public void setModel(String model) {
    this.model = model;
  }

  public Double getTemperature() {
    return temperature;
  }

  public void setTemperature(Double temperature) {
    this.temperature = temperature;
  }
}
