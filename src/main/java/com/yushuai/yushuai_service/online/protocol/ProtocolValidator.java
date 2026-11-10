package com.yushuai.yushuai_service.online.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates the shared, finite contract DSL without creating a Spring context.
 * This only establishes message shape: identity, room permissions, revisions,
 * seats, and all game decisions still require authoritative server checks.
 */
public final class ProtocolValidator {

  private static final double MAX_SAFE_INTEGER = 9007199254740991D;
  private static final Pattern REQUEST_ID = Pattern.compile("^[A-Za-z0-9_-]+$");
  private static final ObjectMapper MAPPER = new ObjectMapper()
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private final JsonNode catalog;

  public ProtocolValidator() {
    try (InputStream input = ProtocolValidator.class.getResourceAsStream("/online/contracts/protocol.v1.json")) {
      if (input == null) {
        throw new IllegalStateException("Missing online protocol catalog");
      }
      catalog = MAPPER.readTree(input);
    } catch (IOException ex) {
      throw new IllegalStateException("Cannot read online protocol catalog", ex);
    }
  }

  public JsonNode parse(String raw, String direction) {
    if (raw == null) {
      throw rejection("INVALID_JSON", "$");
    }
    // Limits are encoded UTF-8 bytes, not Java UTF-16 char count.
    if (raw.getBytes(StandardCharsets.UTF_8).length > catalog.path("maxMessageBytes").asInt()) {
      throw rejection("MESSAGE_TOO_LARGE", "$");
    }
    final JsonNode message;
    try {
      message = MAPPER.readTree(raw);
    } catch (JsonProcessingException ex) {
      throw rejection("INVALID_JSON", "$");
    }
    if (message == null || message.isMissingNode()) {
      throw rejection("INVALID_JSON", "$");
    }
    return validate(message, direction);
  }

  public JsonNode validate(JsonNode message, String direction) {
    if (message == null || !message.isObject()) {
      throw rejection("INVALID_MESSAGE", "$");
    }
    if (!message.has("version")) {
      throw rejection("INVALID_MESSAGE", "$.version");
    }
    JsonNode version = message.get("version");
    if (!version.isNumber() || version.doubleValue() != catalog.path("version").doubleValue()) {
      throw rejection("UNSUPPORTED_VERSION", "$.version");
    }
    if (!message.has("type")) {
      throw rejection("INVALID_MESSAGE", "$.type");
    }
    JsonNode type = message.get("type");
    JsonNode definition = type.isTextual() ? catalog.path("messages").get(type.textValue()) : null;
    if (definition == null) {
      throw rejection("UNKNOWN_TYPE", "$.type");
    }
    if (!definition.path("direction").asText().equals(direction)) {
      throw rejection("WRONG_DIRECTION", "$.type");
    }

    Set<String> allowed = new HashSet<String>(Arrays.asList("version", "type", "requestId", "payload"));
    Iterator<String> contextNames = definition.path("context").fieldNames();
    while (contextNames.hasNext()) {
      allowed.add(contextNames.next());
    }
    Iterator<String> actualNames = message.fieldNames();
    while (actualNames.hasNext()) {
      String name = actualNames.next();
      if (!allowed.contains(name)) {
        throw rejection("INVALID_MESSAGE", "$." + name);
      }
    }
    if (!message.has("requestId")) {
      throw rejection("INVALID_MESSAGE", "$.requestId");
    }
    JsonNode requestId = message.get("requestId");
    String requestKind = definition.path("request").asText();
    boolean validRequestId;
    if ("event".equals(requestKind)) {
      validRequestId = requestId.isNull();
    } else if ("response".equals(requestKind) && definition.path("nullableRequestId").asBoolean()
        && requestId.isNull()) {
      validRequestId = true;
    } else {
      validRequestId = requestId.isTextual()
          && requestId.textValue().length() <= 64
          && REQUEST_ID.matcher(requestId.textValue()).matches();
    }
    if (!validRequestId) {
      throw rejection("INVALID_MESSAGE", "$.requestId");
    }

    Iterator<Map.Entry<String, JsonNode>> context = definition.path("context").fields();
    while (context.hasNext()) {
      Map.Entry<String, JsonNode> field = context.next();
      check(message.get(field.getKey()), field.getValue(), "$." + field.getKey());
    }
    check(message.get("payload"), definition.path("payload"), "$.payload");
    if ("game.snapshot".equals(type.asText())) {
      checkSnapshot(message.get("payload"), "$.payload");
    } else if ("game.recovered".equals(type.asText())) {
      JsonNode payload = message.get("payload");
      checkSnapshot(payload.get("snapshot"), "$.payload.snapshot");
      // Compatibility metadata must agree with the recipient-specific control state.
      if (payload.get("controlEpoch").longValue() != payload.get("selfControl").get("controlEpoch").longValue()) {
        throw rejection("INVALID_MESSAGE", "$.payload.controlEpoch");
      }
    }
    return message;
  }

  private void checkSnapshot(JsonNode snapshot, String path) {
    // Snapshots completely replace dynamic entities and terrain so queued older
    // snapshots may be coalesced without losing brick removals or duplicating IDs.
    if (snapshot.get("terrainRevision").intValue() != snapshot.get("destroyedBricks").size()) {
      throw rejection("INVALID_MESSAGE", path + ".terrainRevision");
    }
    unique(snapshot.get("destroyedBricks"), null, path + ".destroyedBricks");
    unique(snapshot.get("tanks"), "playerId", path + ".tanks");
    unique(snapshot.get("tanks"), "seat", path + ".tanks");
    unique(snapshot.get("bullets"), "bulletId", path + ".bullets");
  }

  private void unique(JsonNode items, String key, String path) {
    Set<String> seen = new HashSet<String>();
    for (int index = 0; index < items.size(); index++) {
      JsonNode value = key == null ? items.get(index) : items.get(index).get(key);
      // JSON 1 and 1.0 are the same mathematical integer in the shared contract.
      String normalized = value.isNumber() ? Long.toString(value.longValue()) : value.asText();
      if (!seen.add(normalized)) {
        throw rejection("INVALID_MESSAGE", path + "[" + index + "]" + (key == null ? "" : "." + key));
      }
    }
  }

  private void check(JsonNode value, JsonNode schema, String path) {
    if (schema.has("$ref")) {
      String ref = schema.get("$ref").asText();
      if (!ref.startsWith("#/defs/") || !catalog.path("defs").has(ref.substring(7))) {
        throw new IllegalStateException("Unknown contract reference");
      }
      check(value, catalog.path("defs").get(ref.substring(7)), path);
      return;
    }
    if (value == null || !matchesTypes(value, schema.get("type"))) {
      throw rejection("INVALID_MESSAGE", path);
    }
    if (schema.has("enum")) {
      boolean found = false;
      for (JsonNode option : schema.get("enum")) {
        if (value.isNumber() && option.isNumber()
            ? value.doubleValue() == option.doubleValue() : value.equals(option)) {
          found = true;
          break;
        }
      }
      if (!found) {
        throw rejection("INVALID_MESSAGE", path);
      }
    }
    if (value.isTextual()) {
      String text = value.textValue();
      int length = text.codePointCount(0, text.length());
      if (length < schema.path("minLength").asInt(0)
          || length > schema.path("maxLength").asInt(Integer.MAX_VALUE)
          || (schema.has("pattern") && !Pattern.compile(schema.get("pattern").asText()).matcher(text).matches())) {
        throw rejection("INVALID_MESSAGE", path);
      }
    }
    if (value.isNumber()) {
      double number = value.doubleValue();
      if ((schema.has("minimum") && number < schema.get("minimum").doubleValue())
          || (schema.has("maximum") && number > schema.get("maximum").doubleValue())) {
        throw rejection("INVALID_MESSAGE", path);
      }
    }
    if (value.isArray()) {
      if (value.size() < schema.path("minItems").asInt(0)
          || value.size() > schema.path("maxItems").asInt(Integer.MAX_VALUE)) {
        throw rejection("INVALID_MESSAGE", path);
      }
      for (int index = 0; index < value.size(); index++) {
        check(value.get(index), schema.path("items"), path + "[" + index + "]");
      }
    }
    if (value.isObject()) {
      for (JsonNode name : schema.path("required")) {
        if (!value.has(name.asText())) {
          throw rejection("INVALID_MESSAGE", path + "." + name.asText());
        }
      }
      Iterator<Map.Entry<String, JsonNode>> fields = value.fields();
      while (fields.hasNext()) {
        Map.Entry<String, JsonNode> field = fields.next();
        JsonNode childSchema = schema.path("properties").get(field.getKey());
        if (childSchema == null) {
          if (schema.has("additionalProperties") && !schema.get("additionalProperties").asBoolean()) {
            throw rejection("INVALID_MESSAGE", path + "." + field.getKey());
          }
        } else {
          check(field.getValue(), childSchema, path + "." + field.getKey());
        }
      }
    }
  }

  private boolean matchesTypes(JsonNode value, JsonNode types) {
    if (types == null) {
      return true;
    }
    if (types.isArray()) {
      for (JsonNode type : types) {
        if (matchesType(value, type.asText())) {
          return true;
        }
      }
      return false;
    }
    return matchesType(value, types.asText());
  }

  private boolean matchesType(JsonNode value, String type) {
    switch (type) {
      case "string": return value.isTextual();
      case "boolean": return value.isBoolean();
      case "object": return value.isObject();
      case "array": return value.isArray();
      case "null": return value.isNull();
      case "integer":
        if (!value.isNumber()) {
          return false;
        }
        double number = value.doubleValue();
        // Java and JavaScript share mathematical integers within IEEE-754's safe range.
        return !Double.isNaN(number) && !Double.isInfinite(number)
            && Math.abs(number) <= MAX_SAFE_INTEGER && Math.rint(number) == number;
      default: throw new IllegalStateException("Unknown contract type: " + type);
    }
  }

  private ProtocolException rejection(String code, String path) {
    return new ProtocolException(code, path);
  }
}
