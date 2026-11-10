package com.yushuai.yushuai_service.service.blog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BlogContentTest {
  private final ObjectMapper json = new ObjectMapper();
  private final BlogContent content = new BlogContent(json);

  private ObjectNode working() throws Exception {
    return (ObjectNode) json.readTree("{\"title\":\"中文文章\",\"slug\":\"中文文章\",\"content\":{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"正文\"}]}]}}");
  }

  @Test void unsafeLinksAndArbitraryAttributesDoNotSurvivePersistence() throws Exception {
    ObjectNode input = working();
    ObjectNode text = (ObjectNode) input.path("content").path("content").get(0).path("content").get(0);
    ArrayNode marks = text.putArray("marks");
    for (String href : new String[]{"javascript:alert(1)", "/\n/\nevil.example", "https://safe.example/\r\npath", "https://safe.example/path"}) {
      marks.addObject().put("type", "link").putObject("attrs").put("href", href).put("onclick", "alert(1)");
    }
    text.put("html", "<script>alert(1)</script>");
    ObjectNode saved = content.normalize(input, false);
    ObjectNode savedText = (ObjectNode) saved.path("content").path("content").get(0).path("content").get(0);
    assertFalse(savedText.has("html"));
    assertEquals(1, savedText.path("marks").size());
    assertEquals("https://safe.example/path", savedText.path("marks").get(0).path("attrs").path("href").asText());
    assertFalse(savedText.path("marks").get(0).path("attrs").has("onclick"));
  }

  @Test void deeplyNestedInputCannotOverflowBeforeValidation() throws Exception {
    ObjectNode input = working();
    ObjectNode current = input.putObject("ignored");
    for (int i = 0; i < 10000; i++) current = current.putObject("ignored");
    assertFalse(content.normalize(input, false).has("ignored"));
    current = (ObjectNode) input.path("content");
    for (int i = 0; i < 45; i++) current = current.putArray("content").addObject().put("type", "blockquote");
    BlogException error = assertThrows(BlogException.class, () -> content.normalize(input, false));
    assertEquals(400, error.getStatus());
  }

  @Test void richContentRetainsLayoutAndPendingMediaCannotBePublished() throws Exception {
    ObjectNode input = working();
    ObjectNode body = (ObjectNode) input.path("content");
    ArrayNode blocks = (ArrayNode) body.path("content");
    blocks.addObject().put("type", "heading").putObject("attrs").put("level", 3).put("textAlign", "right");
    ObjectNode cell = blocks.addObject().put("type", "table").putArray("content").addObject().put("type", "tableRow")
        .putArray("content").addObject().put("type", "tableCell");
    cell.putObject("attrs").put("colspan", 2).putArray("colwidth").add(120).add(150);
    cell.putArray("content").addObject().put("type", "paragraph");
    ObjectNode imageAttrs = blocks.addObject().put("type", "mediaImage").putObject("attrs");
    imageAttrs.put("state", "processing").put("width", 800).put("height", 600).put("displayWidth", 60).put("align", "left");
    ObjectNode saved = content.normalize(input, false);
    assertEquals(3, saved.path("content").path("content").get(1).path("attrs").path("level").asInt());
    assertEquals(60, saved.path("content").path("content").get(3).path("attrs").path("displayWidth").asInt());
    assertThrows(BlogException.class, () -> content.validatePublication(saved));
  }

  @Test void inlineFormattingDoesNotSplitSearchableWords() throws Exception {
    ObjectNode input = working();
    ArrayNode words = ((ObjectNode) input.path("content").path("content").get(0)).putArray("content");
    words.addObject().put("type", "text").put("text", "数据").putArray("marks").addObject().put("type", "bold");
    words.addObject().put("type", "text").put("text", "库");
    words.addObject().put("type", "hardBreak");
    words.addObject().put("type", "text").put("text", "hello ");
    words.addObject().put("type", "text").put("text", "world");
    assertEquals("数据库\nhello world", BlogContent.plainText(input.path("content")));
  }

  @Test void rejectsContentThatTheReaderWouldDropAsAnInvalidDocument() throws Exception {
    ObjectNode input = working();
    ((ObjectNode) input.path("content")).putArray("content").addObject().put("type", "text").put("text", "invisible");
    assertThrows(BlogException.class, () -> content.normalize(input, false));
    ObjectNode layout = ((ObjectNode) input.path("content")).putArray("content").addObject().put("type", "mediaText");
    layout.putArray("content").addObject().put("type", "paragraph");
    assertThrows(BlogException.class, () -> content.normalize(input, false));
  }
}
