package com.yushuai.yushuai_service.service.blog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Only structured editor nodes are persisted; arbitrary HTML and image URLs are never accepted. */
@Component
public class BlogContent {
  private final ObjectMapper json;
  private static final Set<String> TYPES = new HashSet<>(Arrays.asList("doc", "paragraph", "heading", "text", "hardBreak",
      "blockquote", "bulletList", "orderedList", "listItem", "taskList", "taskItem", "codeBlock", "horizontalRule",
      "table", "tableRow", "tableCell", "tableHeader", "mediaImage", "mediaText"));
  private static final Set<String> MARKS = new HashSet<>(Arrays.asList("bold", "italic", "underline", "strike", "code", "link", "textStyle", "highlight"));
  private static final Set<String> BLOCKS = new HashSet<>(Arrays.asList("paragraph", "heading", "blockquote", "bulletList", "orderedList",
      "taskList", "codeBlock", "horizontalRule", "table", "mediaImage", "mediaText"));

  public BlogContent(ObjectMapper json) { this.json = json; }

  public ObjectNode normalize(JsonNode value, boolean creating) {
    if (value == null || !value.isObject()) throw invalid("请提供文章内容。");
    ObjectNode out = json.createObjectNode();
    String title = field(value, "title", 300);
    String slug = field(value, "slug", 120).trim();
    if (creating && slug.isEmpty()) {
      slug = Normalizer.normalize(title, Normalizer.Form.NFKC).toLowerCase(java.util.Locale.ROOT).trim()
          .replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("^-+|-+$", "");
      if (slug.length() > 120) slug = slug.substring(0, 120).replaceAll("-+$", "");
    }
    if (!slug.isEmpty() && !slug.matches("[\\p{L}\\p{N}]+(?:-[\\p{L}\\p{N}]+)*")) throw invalid("文章标识仅支持中文、字母、数字及单个连字符分隔。");
    out.put("title", title);
    out.put("slug", slug);
    out.put("summary", field(value, "summary", 1000));
    out.put("categoryId", field(value, "categoryId", 150));
    ArrayNode tags = out.putArray("tagIds");
    JsonNode inputTags = value.get("tagIds");
    Set<String> seen = new HashSet<>();
    if (inputTags != null && (!inputTags.isArray() || inputTags.size() > 50)) throw invalid("最多选择 50 个标签。");
    if (inputTags != null) for (JsonNode tag : inputTags) {
      if (!tag.isTextual() || tag.asText().length() > 150 || tag.asText().isEmpty()) throw invalid("标签格式不正确。");
      if (seen.add(tag.asText())) tags.add(tag.asText());
    }
    JsonNode content = value.get("content");
    if (content == null || content.isNull()) content = json.createObjectNode().put("type", "doc")
        .set("content", json.createArrayNode().add(json.createObjectNode().put("type", "paragraph")));
    if (!"doc".equals(content.path("type").asText())) throw invalid("正文必须为编辑器文档。");
    out.set("content", node(content, 0, new int[]{0}));
    JsonNode cover = value.get("cover");
    if (cover == null || cover.isNull()) out.putNull("cover");
    else {
      if (!cover.isObject()) throw invalid("封面格式不正确。");
      ObjectNode clean = out.putObject("cover");
      clean.put("mediaId", field(cover, "mediaId", 150));
      clean.put("width", number(cover, "width", 640, 1, 20000));
      clean.put("height", number(cover, "height", 400, 1, 20000));
      clean.put("alt", field(cover, "alt", 1000));
    }
    // Serialize only the bounded, normalized tree, never arbitrary nested input attributes.
    if (out.toString().getBytes(StandardCharsets.UTF_8).length > 2 * 1024 * 1024) throw invalid("文章内容不能超过 2 MB。");
    return out;
  }

  private ObjectNode node(JsonNode value, int depth, int[] count) {
    if (!value.isObject() || depth > 40 || ++count[0] > 30000) throw invalid("正文结构过大或层级过深。");
    String type = value.path("type").asText();
    if (!TYPES.contains(type) || (depth > 0 && "doc".equals(type))) throw invalid("正文包含不支持的节点。");
    ObjectNode out = json.createObjectNode().put("type", type);
    JsonNode attrs = value.path("attrs");
    ObjectNode clean = json.createObjectNode();
    if ("text".equals(type)) {
      out.put("text", field(value, "text", 1000000));
      if (out.path("text").asText().isEmpty()) throw invalid("正文包含空文字节点。");
      if (value.has("marks")) {
        if (!value.path("marks").isArray() || value.path("marks").size() > 20) throw invalid("文字样式格式不正确。");
        ArrayNode marks = out.putArray("marks");
        for (JsonNode mark : value.path("marks")) {
          String markType = mark.path("type").asText();
          if (!MARKS.contains(markType)) continue;
          ObjectNode safe = json.createObjectNode().put("type", markType);
          if ("link".equals(markType)) {
            String href = field(mark.path("attrs"), "href", 4000).trim();
            if (!safeUrl(href)) continue;
            safe.putObject("attrs").put("href", href).put("target", "_blank").put("rel", "noopener noreferrer nofollow");
          } else if ("textStyle".equals(markType) || "highlight".equals(markType)) {
            String color = mark.path("attrs").path("color").asText();
            if (!color.matches("#[a-fA-F0-9]{3}(?:[a-fA-F0-9]{3})?")) color = "#fef08a";
            safe.putObject("attrs").put("color", color);
          }
          marks.add(safe);
        }
      }
      return out;
    }
    if ("paragraph".equals(type) || "heading".equals(type)) clean.put("textAlign", align(attrs.path("textAlign").asText(), "left"));
    if ("heading".equals(type)) clean.put("level", number(attrs, "level", 2, 2, 4));
    if ("orderedList".equals(type)) clean.put("start", number(attrs, "start", 1, 1, 100000));
    if ("taskItem".equals(type)) clean.put("checked", attrs.path("checked").asBoolean(false));
    if ("codeBlock".equals(type)) clean.put("language", field(attrs, "language", 30).replaceAll("[^a-zA-Z0-9+#-]", ""));
    if ("mediaText".equals(type)) clean.put("side", "right".equals(attrs.path("side").asText()) ? "right" : "left");
    if ("mediaImage".equals(type)) {
      clean.put("mediaId", field(attrs, "mediaId", 150));
      clean.put("width", number(attrs, "width", 640, 1, 20000));
      clean.put("height", number(attrs, "height", 400, 1, 20000));
      clean.put("displayWidth", number(attrs, "displayWidth", 100, 20, 100));
      clean.put("align", align(attrs.path("align").asText(), "center"));
      clean.put("alt", field(attrs, "alt", 1000));
      clean.put("caption", field(attrs, "caption", 2000));
      String state = attrs.path("state").asText("ready");
      if (!Arrays.asList("ready", "processing", "error").contains(state)) throw invalid("图片状态不正确。");
      clean.put("state", state);
      clean.put("uploadId", field(attrs, "uploadId", 150));
      clean.put("error", field(attrs, "error", 300));
    }
    if ("tableCell".equals(type) || "tableHeader".equals(type)) {
      clean.put("colspan", number(attrs, "colspan", 1, 1, 30));
      clean.put("rowspan", number(attrs, "rowspan", 1, 1, 100));
      if (attrs.path("colwidth").isArray()) {
        if (attrs.path("colwidth").size() > 30) throw invalid("表格列数过多。");
        ArrayNode widths = clean.putArray("colwidth");
        for (JsonNode width : attrs.path("colwidth")) widths.add(Math.max(30, Math.min(2000, width.asInt(120))));
      } else clean.putNull("colwidth");
    }
    if (clean.size() > 0) out.set("attrs", clean);
    if (value.has("content") && !"mediaImage".equals(type) && !"horizontalRule".equals(type) && !"hardBreak".equals(type)) {
      if (!value.path("content").isArray()) throw invalid("正文节点内容格式不正确。");
      ArrayNode children = out.putArray("content");
      for (JsonNode child : value.path("content")) children.add(node(child, depth + 1, count));
    }
    validateChildren(out, type);
    return out;
  }

  private void validateChildren(ObjectNode node, String type) {
    JsonNode children = node.path("content");
    for (int index = 0; index < children.size(); index++) {
      JsonNode child = children.get(index);
      String childType = child.path("type").asText();
      boolean allowed;
      switch (type) {
        case "paragraph": case "heading": allowed = "text".equals(childType) || "hardBreak".equals(childType); break;
        case "codeBlock":
          allowed = "text".equals(childType);
          ((ObjectNode) child).remove("marks");
          break;
        case "bulletList": case "orderedList": allowed = "listItem".equals(childType); break;
        case "taskList": allowed = "taskItem".equals(childType); break;
        case "table": allowed = "tableRow".equals(childType); break;
        case "tableRow": allowed = "tableCell".equals(childType) || "tableHeader".equals(childType); break;
        case "mediaText":
          allowed = index == 0 ? "mediaImage".equals(childType) : BLOCKS.contains(childType) && !"mediaImage".equals(childType) && !"mediaText".equals(childType);
          break;
        default: allowed = BLOCKS.contains(childType);
      }
      if (!allowed) throw invalid("正文节点的嵌套结构不正确。");
    }
    if (Arrays.asList("bulletList", "orderedList", "taskList", "table", "tableRow", "blockquote", "listItem", "taskItem", "tableCell", "tableHeader").contains(type)
        && children.size() == 0) throw invalid("正文包含空的列表、表格或容器。");
    if (("listItem".equals(type) || "taskItem".equals(type)) && !"paragraph".equals(children.get(0).path("type").asText()))
      throw invalid("列表项需要以段落开始。");
    if ("mediaText".equals(type) && children.size() < 2) throw invalid("图文布局需要图片和正文。");
  }

  private boolean safeUrl(String href) {
    if (href.isEmpty() || java.util.regex.Pattern.compile("[\\x00-\\x20\\x7f-\\x9f\\\\]").matcher(href).find()) return false;
    String lower = href.toLowerCase(java.util.Locale.ROOT);
    return lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("mailto:") || lower.startsWith("tel:") ||
        href.startsWith("#") || (href.startsWith("/") && !href.startsWith("//"));
  }

  private String align(String value, String fallback) { return Arrays.asList("left", "center", "right").contains(value) ? value : fallback; }
  private int number(JsonNode value, String key, int fallback, int min, int max) {
    return Math.max(min, Math.min(max, value.path(key).asInt(fallback)));
  }
  private String field(JsonNode value, String key, int max) {
    JsonNode field = value.get(key);
    if (field == null || field.isNull()) return "";
    if (!field.isTextual() || field.textValue().length() > max) throw invalid(key + " 格式不正确或超过长度限制（" + max + "）。");
    return field.textValue();
  }

  public void validatePublication(ObjectNode working) {
    if (working.path("title").asText().trim().isEmpty()) throw invalid("请填写文章标题。");
    if (working.path("slug").asText().isEmpty()) throw invalid("请填写文章标识。");
    if (!hasContent(working.path("content"))) throw invalid("请填写正文，或插入已处理完成的图片。");
    checkImages(working.path("content"));
    if (!working.path("cover").isNull() && working.path("cover").path("mediaId").asText().isEmpty()) throw invalid("封面尚未处理完成。");
  }
  private boolean hasContent(JsonNode node) {
    if ("text".equals(node.path("type").asText()) && !node.path("text").asText().trim().isEmpty()) return true;
    if ("mediaImage".equals(node.path("type").asText()) && !node.path("attrs").path("mediaId").asText().isEmpty()) return true;
    for (JsonNode child : node.path("content")) if (hasContent(child)) return true;
    return false;
  }
  private void checkImages(JsonNode node) {
    if ("mediaImage".equals(node.path("type").asText()) && (!"ready".equals(node.path("attrs").path("state").asText()) || node.path("attrs").path("mediaId").asText().isEmpty()))
      throw invalid("有图片尚未处理完成，请等待、重试或移除后再发布。");
    for (JsonNode child : node.path("content")) checkImages(child);
  }
  public static String plainText(JsonNode node) {
    StringBuilder text = new StringBuilder();
    appendText(node, text);
    return text.toString().replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
  }
  private static void appendText(JsonNode node, StringBuilder text) {
    String type = node.path("type").asText();
    if ("text".equals(type)) text.append(node.path("text").asText());
    if ("hardBreak".equals(type)) text.append('\n');
    for (JsonNode child : node.path("content")) appendText(child, text);
    if (Arrays.asList("paragraph", "heading", "codeBlock", "listItem", "taskItem", "tableRow").contains(type)) text.append('\n');
  }
  private BlogException invalid(String message) { return new BlogException(400, "VALIDATION", message); }
}
