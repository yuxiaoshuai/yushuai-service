package com.yushuai.yushuai_service.service.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.config.DeepSeekProperties;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DeepSeekStreamClientTest {

  @Test
  void readSseSeparatesReasoningAndPreservesContentWhitespace() throws Exception {
    DeepSeekStreamClient client = new DeepSeekStreamClient(new DeepSeekProperties(), new ObjectMapper());
    String stream = ""
        + "event: message\n"
        + "data: {\"choices\":[{\"delta\":{\"content\":\" \"}}]}\n\n"
        + "data: {\"choices\":[{\"delta\":\n"
        + "data: {\"content\":\"### title\"}}]}\n\n"
        + "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hidden\"}}]}\n\n"
        + "data: {\"choices\":[{\"delta\":{\"content\":\"\\n\"}}]}\n\n"
        + "data: [DONE]\n\n"
        + "data: {\"choices\":[{\"delta\":{\"content\":\"after done\"}}]}\n\n";

    List<String> deltas = new ArrayList<String>();
    invokeReadSse(client, stream, (event, text) -> deltas.add(event + ":" + text));

    assertEquals(Arrays.asList("delta: ", "delta:### title", "reasoning:hidden", "delta:\n"), deltas);
  }

  @Test
  void readSseSkipsInvalidJsonEventAndContinues() throws Exception {
    DeepSeekStreamClient client = new DeepSeekStreamClient(new DeepSeekProperties(), new ObjectMapper());
    String stream = ""
        + "data: not-json\n\n"
        + "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n"
        + "data: [DONE]\n\n";

    List<String> deltas = new ArrayList<String>();
    invokeReadSse(client, stream, (event, text) -> deltas.add(event + ":" + text));

    assertEquals(Arrays.asList("delta:ok"), deltas);
  }

  @Test
  void incompleteGenerationCannotReplaceASavedReply() {
    DeepSeekStreamClient client = new DeepSeekStreamClient(new DeepSeekProperties(), new ObjectMapper());
    String partial = "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n";
    assertThrows(DeepSeekChatException.class, () -> invokeReadSse(client, partial, (event, text) -> {}));
  }

  private void invokeReadSse(DeepSeekStreamClient client, String stream, DeepSeekStreamClient.DeltaHandler handler)
      throws Exception {
    Method method = DeepSeekStreamClient.class.getDeclaredMethod(
        "readSse",
        java.io.InputStream.class,
        DeepSeekStreamClient.DeltaHandler.class
    );
    method.setAccessible(true);
    try {
      method.invoke(client, new ByteArrayInputStream(stream.getBytes(StandardCharsets.UTF_8)), handler);
    } catch (InvocationTargetException ex) {
      Throwable cause = ex.getCause();
      if (cause instanceof Exception) {
        throw (Exception) cause;
      }
      throw ex;
    }
  }
}
