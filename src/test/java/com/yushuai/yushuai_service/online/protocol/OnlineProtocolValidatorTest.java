package com.yushuai.yushuai_service.online.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure JUnit: loading the application would also initialize its configured database. */
class OnlineProtocolValidatorTest {

  private final ObjectMapper mapper = new ObjectMapper();
  private final ProtocolValidator validator = new ProtocolValidator();

  @TestFactory
  Stream<DynamicTest> sharedProtocolFixtures() throws IOException {
    JsonNode fixture = resource("/online/protocol-fixtures.v1.json");
    assertEquals(1, fixture.path("version").asInt());
    assertTrue(fixture.path("cases").size() > 0, "Shared fixture collection must not be empty");
    List<DynamicTest> tests = new ArrayList<DynamicTest>();
    for (JsonNode sample : fixture.path("cases")) {
      tests.add(DynamicTest.dynamicTest(sample.path("name").asText(), () -> {
        String raw = mapper.writeValueAsString(sample.get("message"));
        String direction = sample.path("direction").asText();
        if (sample.path("valid").asBoolean()) {
          assertDoesNotThrow(() -> validator.parse(raw, direction));
          assertDoesNotThrow(() -> validator.validate(sample.get("message"), direction));
        } else {
          ProtocolException rejection = assertThrows(ProtocolException.class, () -> validator.parse(raw, direction));
          assertEquals(sample.path("errorCode").asText(), rejection.getCode());
          assertTrue(rejection.getPath().startsWith("$"));
        }
      }));
    }
    return tests.stream();
  }

  @Test
  void rejectsInvalidJsonIncludingTrailingTokensBeforeShapeChecks() {
    for (String raw : new String[] {null, "", " ", "{", "{} {}", "{\"version\":NaN}"}) {
      assertCode("INVALID_JSON", raw, "c2s");
    }
    assertCode("INVALID_MESSAGE", "null", "c2s");
    assertCode("INVALID_MESSAGE", "[]", "c2s");
  }

  @Test
  void capsEncodedBytesBeforeParsing() throws IOException {
    int byteLimit = resource("/online/contracts/protocol.v1.json").path("maxMessageBytes").asInt();
    String command = sampleCommand();
    int commandBytes = command.getBytes(StandardCharsets.UTF_8).length;
    String atLimit = command + repeat(" ", byteLimit - commandBytes);
    assertEquals(byteLimit, atLimit.getBytes(StandardCharsets.UTF_8).length);
    assertDoesNotThrow(() -> validator.parse(atLimit, "c2s"));
    assertCode("MESSAGE_TOO_LARGE", atLimit + " ", "c2s");

    // The text is shorter than the byte limit in UTF-16 chars, but exceeds it in UTF-8.
    String multibyte = "{\"value\":\"" + repeat("\u6c49", byteLimit / 3 + 1) + "\"}";
    assertTrue(multibyte.length() < byteLimit);
    assertCode("MESSAGE_TOO_LARGE", multibyte, "c2s");
  }

  @Test
  void matchesBrowserIntegerAndDuplicateKeyParsing() throws IOException {
    String command = sampleCommand();
    assertDoesNotThrow(() -> validator.parse(command.replaceFirst("\"version\":1", "\"version\":1.0"), "c2s"));
    // Both native JSON.parse and Jackson's default tree reader retain the last key.
    assertDoesNotThrow(() -> validator.parse("{\"version\":99," + command.substring(1), "c2s"));
  }

  private String sampleCommand() throws IOException {
    for (JsonNode sample : resource("/online/protocol-fixtures.v1.json").path("cases")) {
      if (sample.path("valid").asBoolean() && "c2s".equals(sample.path("direction").asText())) {
        return mapper.writeValueAsString(sample.get("message"));
      }
    }
    throw new AssertionError("Shared fixtures must contain a valid client command");
  }

  private JsonNode resource(String path) throws IOException {
    try (InputStream input = getClass().getResourceAsStream(path)) {
      assertNotNull(input, "Missing shared contract resource: " + path);
      return mapper.readTree(input);
    }
  }

  private void assertCode(String code, String raw, String direction) {
    ProtocolException rejection = assertThrows(ProtocolException.class, () -> validator.parse(raw, direction));
    assertEquals(code, rejection.getCode());
  }

  private String repeat(String text, int times) {
    return String.join("", Collections.nCopies(times, text));
  }
}
