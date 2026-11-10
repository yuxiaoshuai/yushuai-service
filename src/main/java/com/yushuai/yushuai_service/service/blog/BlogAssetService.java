package com.yushuai.yushuai_service.service.blog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;

@Service
public class BlogAssetService {
  static final int MAX_BYTES = 10 * 1024 * 1024;
  private final JdbcTemplate jdbc;
  private final ObjectMapper mapper;

  public BlogAssetService(JdbcTemplate jdbc, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.mapper = mapper;
  }

  public Map<String, List<Map<String, String>>> listTaxonomy() {
    Map<String, List<Map<String, String>>> result = new LinkedHashMap<>();
    result.put("categories", new ArrayList<>());
    result.put("tags", new ArrayList<>());
    jdbc.query("SELECT id, kind, name FROM blog_term ORDER BY name, id", rs -> {
      List<Map<String, String>> group = result.get(rs.getString("kind"));
      if (group != null) group.add(term(rs.getString("id"), rs.getString("name")));
    });
    return result;
  }

  @Transactional
  public Map<String, String> createTerm(String kind, String name) {
    kind = kind(kind);
    name = name(name);
    lockWrites();
    String id = UUID.randomUUID().toString();
    try {
      jdbc.update("INSERT INTO blog_term (id, kind, name) VALUES (?, ?, ?)", id, kind, name);
    } catch (DuplicateKeyException exception) {
      throw new BlogException(409, "TERM_CONFLICT", "该名称已存在。");
    }
    return term(id, name);
  }

  @Transactional
  public Map<String, String> renameTerm(String kind, String id, String name) {
    kind = kind(kind);
    name = name(name);
    lockWrites();
    assertTerm(kind, id);
    try {
      jdbc.update("UPDATE blog_term SET name = ? WHERE id = ? AND kind = ?", name, id, kind);
    } catch (DuplicateKeyException exception) {
      throw new BlogException(409, "TERM_CONFLICT", "该名称已存在。");
    }
    return term(id, name);
  }

  @Transactional
  public Map<String, Integer> deleteTerm(String kind, String id) {
    kind = kind(kind);
    lockWrites();
    assertTerm(kind, id);
    List<Map<String, Object>> articles = jdbc.queryForList("SELECT id, working_json, published_json FROM blog_article");
    int affected = 0;
    String now = Instant.now().toString();
    for (Map<String, Object> article : articles) {
      ObjectNode working = readObject((String) article.get("working_json"));
      ObjectNode published = article.get("published_json") == null ? null : readObject((String) article.get("published_json"));
      // Both snapshots are cleaned in this transaction; stale editor saves must
      // then conflict instead of restoring a reference to the deleted term.
      boolean changed = removeTerm(working, kind, id);
      changed = removeTerm(published, kind, id) || changed;
      if (changed) {
        jdbc.update("UPDATE blog_article SET working_json = ?, published_json = ?, version = version + 1, updated_at = ? WHERE id = ?",
            working.toString(), published == null ? null : published.toString(), now, article.get("id"));
        affected++;
      }
    }
    jdbc.update("DELETE FROM blog_term WHERE id = ? AND kind = ?", id, kind);
    return Collections.singletonMap("affectedArticles", affected);
  }

  /** Called while the article write transaction holds the shared blog lock. */
  public void assertReferences(ObjectNode working) {
    String categoryId = working.path("categoryId").asText("");
    if (!categoryId.isEmpty()) assertTerm("categories", categoryId);
    for (JsonNode tag : working.path("tagIds")) assertTerm("tags", tag.asText(""));
    for (String mediaId : mediaIds(working)) {
      Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM blog_media WHERE id = ?", Integer.class, mediaId);
      if (count == null || count == 0) throw new BlogException(400, "MEDIA_MISSING", "文章中的图片已缺失，请重新上传或移除。");
    }
  }

  public Map<String, Object> saveMedia(Integer ownerId, MultipartFile file) {
    if (file == null || file.isEmpty()) throw new BlogException(400, "MEDIA_INVALID", "图片文件为空，请重新选择。");
    if (file.getSize() > MAX_BYTES) throw new BlogException(413, "MEDIA_SIZE", "单张图片不能超过 10 MB。");
    byte[] bytes;
    try {
      bytes = file.getBytes();
    } catch (IOException exception) {
      throw new BlogException(400, "MEDIA_INVALID", "图片无法读取，请重新选择。");
    }
    ImageInfo info = inspectImage(bytes, file.getContentType());
    String id = UUID.randomUUID().toString();
    jdbc.update("INSERT INTO blog_media (id, owner_id, mime_type, width, height, data, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
        id, ownerId, info.mimeType, info.width, info.height, bytes, Instant.now().toString());
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("mediaId", id);
    result.put("width", info.width);
    result.put("height", info.height);
    return result;
  }

  public MediaFile getMedia(String id, boolean author) {
    // Never accept local file paths or return unreferenced draft uploads publicly.
    if (id == null || !id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
      throw new BlogException(404, "NOT_FOUND", "图片不存在。");
    }
    if (!author && !isPublicMedia(id)) throw new BlogException(404, "NOT_FOUND", "图片不存在。");
    List<MediaFile> matches = jdbc.query("SELECT mime_type, data FROM blog_media WHERE id = ?",
        (rs, row) -> new MediaFile(rs.getString("mime_type"), rs.getBytes("data")), id);
    if (matches.isEmpty()) throw new BlogException(404, "NOT_FOUND", "图片不存在。");
    return matches.get(0);
  }

  private boolean isPublicMedia(String id) {
    List<String> snapshots = jdbc.queryForList("SELECT published_json FROM blog_article WHERE deleted_at IS NULL AND published_json IS NOT NULL", String.class);
    for (String snapshot : snapshots) if (mediaIds(readObject(snapshot)).contains(id)) return true;
    return false;
  }

  private void lockWrites() {
    jdbc.queryForObject("SELECT id FROM blog_write_lock WHERE id = 1 FOR UPDATE", Integer.class);
  }

  private void assertTerm(String kind, String id) {
    Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM blog_term WHERE id = ? AND kind = ?", Integer.class, id, kind);
    if (count == null || count == 0) throw new BlogException(400, "TERM_NOT_FOUND", "所选分类或标签已不存在，请重新选择。");
  }

  private ObjectNode readObject(String json) {
    try {
      JsonNode node = mapper.readTree(json);
      if (node instanceof ObjectNode) return (ObjectNode) node;
    } catch (IOException exception) {
      throw new BlogException(500, "BLOG_DATA_INVALID", "文章数据无法读取。");
    }
    throw new BlogException(500, "BLOG_DATA_INVALID", "文章数据无法读取。");
  }

  static boolean removeTerm(ObjectNode snapshot, String kind, String id) {
    if (snapshot == null) return false;
    if ("categories".equals(kind) && id.equals(snapshot.path("categoryId").asText())) {
      snapshot.put("categoryId", "");
      return true;
    }
    if ("tags".equals(kind) && snapshot.path("tagIds").isArray()) {
      ArrayNode tags = (ArrayNode) snapshot.path("tagIds");
      boolean changed = false;
      for (int i = tags.size() - 1; i >= 0; i--) {
        if (id.equals(tags.get(i).asText())) { tags.remove(i); changed = true; }
      }
      return changed;
    }
    return false;
  }

  static Set<String> mediaIds(JsonNode snapshot) {
    Set<String> result = new LinkedHashSet<>();
    String cover = snapshot.path("cover").path("mediaId").asText("");
    if (!cover.isEmpty()) result.add(cover);
    Deque<JsonNode> nodes = new ArrayDeque<>();
    nodes.push(snapshot.path("content"));
    while (!nodes.isEmpty()) {
      JsonNode node = nodes.pop();
      if ("mediaImage".equals(node.path("type").asText())) {
        String id = node.path("attrs").path("mediaId").asText("");
        if (!id.isEmpty()) result.add(id);
      }
      if (node.path("content").isArray()) for (JsonNode child : node.path("content")) nodes.push(child);
    }
    return result;
  }

  private static String kind(String value) {
    if ("category".equals(value) || "categories".equals(value)) return "categories";
    if ("tag".equals(value) || "tags".equals(value)) return "tags";
    throw new BlogException(400, "VALIDATION", "分类或标签类型不正确。");
  }

  private static String name(String value) {
    String normalized = value == null ? "" : value.trim();
    if (normalized.isEmpty() || normalized.length() > 80 || normalized.matches("(?s).*\\p{Cntrl}.*")) {
      throw new BlogException(400, "VALIDATION", "名称应为 1 至 80 个字符，不能包含控制字符。");
    }
    return normalized;
  }

  private static Map<String, String> term(String id, String name) {
    Map<String, String> result = new LinkedHashMap<>();
    result.put("id", id);
    result.put("name", name);
    return result;
  }

  static ImageInfo inspectImage(byte[] bytes, String declaredType) {
    if (bytes == null || bytes.length == 0) throw invalidImage();
    if (bytes.length > MAX_BYTES) throw new BlogException(413, "MEDIA_SIZE", "单张图片不能超过 10 MB。");
    String mime;
    if (starts(bytes, new byte[]{(byte) 0x89, 80, 78, 71, 13, 10, 26, 10})) mime = "image/png";
    else if (starts(bytes, new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff})) mime = "image/jpeg";
    else if (matches(bytes, 0, "RIFF") && matches(bytes, 8, "WEBP")) mime = "image/webp";
    else throw new BlogException(400, "MEDIA_TYPE", "仅支持 JPG、PNG 和 WebP 图片。");
    if (!mime.equals(declaredType)) throw invalidImage();
    int[] dimensions;
    if ("image/webp".equals(mime)) dimensions = webpDimensions(bytes);
    else {
      if ("image/png".equals(mime)) validatePng(bytes);
      else if (bytes.length < 4 || u8(bytes, bytes.length - 2) != 255 || u8(bytes, bytes.length - 1) != 217) throw invalidImage();
      dimensions = imageIoDimensions(bytes);
    }
    int width = dimensions[0], height = dimensions[1];
    if (width < 1 || height < 1) throw invalidImage();
    if (width > 12000 || height > 12000 || (long) width * height > 40000000L) {
      throw new BlogException(400, "MEDIA_DIMENSIONS", "图片宽高不能超过 12000 像素，总像素不能超过 4000 万。");
    }
    return new ImageInfo(mime, width, height);
  }

  private static int[] imageIoDimensions(byte[] bytes) {
    try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
      Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw invalidImage();
      ImageReader reader = readers.next();
      try {
        reader.setInput(input, true, true);
        return new int[]{reader.getWidth(0), reader.getHeight(0)};
      } finally { reader.dispose(); }
    } catch (IOException | IllegalArgumentException exception) { throw invalidImage(); }
  }

  private static void validatePng(byte[] bytes) {
    int cursor = 8;
    boolean data = false;
    while (cursor <= bytes.length - 12) {
      long length = be32(bytes, cursor);
      if (length > bytes.length - cursor - 12) throw invalidImage();
      int size = (int) length;
      if (cursor == 8 && (!matches(bytes, cursor + 4, "IHDR") || size != 13)) throw invalidImage();
      CRC32 crc = new CRC32();
      crc.update(bytes, cursor + 4, size + 4);
      if (crc.getValue() != be32(bytes, cursor + 8 + size)) throw invalidImage();
      if (matches(bytes, cursor + 4, "IDAT")) data = true;
      if (matches(bytes, cursor + 4, "IEND")) {
        if (size != 0 || !data || cursor + 12 != bytes.length) throw invalidImage();
        return;
      }
      cursor += size + 12;
    }
    throw invalidImage();
  }

  private static int[] webpDimensions(byte[] bytes) {
    if (bytes.length < 20 || le32(bytes, 4) != bytes.length - 8L) throw invalidImage();
    int[] canvas = null;
    int[] frame = null;
    boolean animated = false;
    int cursor = 12;
    while (cursor <= bytes.length - 8) {
      long length = le32(bytes, cursor + 4);
      if (length > bytes.length - cursor - 8) throw invalidImage();
      int size = (int) length, body = cursor + 8;
      if (matches(bytes, cursor, "VP8X")) {
        if (cursor != 12 || size != 10 || (u8(bytes, body) & 0xc1) != 0 || le24(bytes, body + 1) != 0) throw invalidImage();
        canvas = new int[]{le24(bytes, body + 4) + 1, le24(bytes, body + 7) + 1};
        animated = (u8(bytes, body) & 2) != 0;
      } else if (matches(bytes, cursor, "VP8 ") || matches(bytes, cursor, "VP8L")) {
        if (frame != null) throw invalidImage();
        frame = webpFrame(bytes, cursor, size);
      } else if (matches(bytes, cursor, "ANMF")) {
        if (!animated || canvas == null || size < 24) throw invalidImage();
        int nested = body + 16, end = body + size;
        int[] actual = null;
        while (nested <= end - 8) {
          long innerLength = le32(bytes, nested + 4);
          if (innerLength > end - nested - 8) throw invalidImage();
          if (matches(bytes, nested, "VP8 ") || matches(bytes, nested, "VP8L")) actual = webpFrame(bytes, nested, (int) innerLength);
          nested += 8 + (int) innerLength + ((int) innerLength & 1);
        }
        if (nested != end || actual == null || actual[0] != le24(bytes, body + 6) + 1 || actual[1] != le24(bytes, body + 9) + 1
            || (long) le24(bytes, body) * 2 + actual[0] > canvas[0] || (long) le24(bytes, body + 3) * 2 + actual[1] > canvas[1]) throw invalidImage();
        frame = actual;
      }
      cursor += 8 + size + (size & 1);
    }
    if (cursor != bytes.length || frame == null) throw invalidImage();
    if (canvas != null && !animated && !Arrays.equals(canvas, frame)) throw invalidImage();
    return canvas == null ? frame : canvas;
  }

  private static int[] webpFrame(byte[] bytes, int chunk, int size) {
    int body = chunk + 8;
    if (matches(bytes, chunk, "VP8L")) {
      if (size < 5 || u8(bytes, body) != 47 || (u8(bytes, body + 4) & 0xe0) != 0) throw invalidImage();
      long bits = le32(bytes, body + 1);
      return new int[]{(int) (bits & 0x3fff) + 1, (int) ((bits >>> 14) & 0x3fff) + 1};
    }
    if (size < 10 || (u8(bytes, body) & 1) != 0 || u8(bytes, body + 3) != 157 || u8(bytes, body + 4) != 1 || u8(bytes, body + 5) != 42) throw invalidImage();
    return new int[]{(u8(bytes, body + 6) | u8(bytes, body + 7) << 8) & 0x3fff,
        (u8(bytes, body + 8) | u8(bytes, body + 9) << 8) & 0x3fff};
  }

  private static boolean starts(byte[] bytes, byte[] prefix) {
    if (bytes.length < prefix.length) return false;
    for (int i = 0; i < prefix.length; i++) if (bytes[i] != prefix[i]) return false;
    return true;
  }

  private static boolean matches(byte[] bytes, int offset, String value) {
    if (offset < 0 || offset + value.length() > bytes.length) return false;
    for (int i = 0; i < value.length(); i++) if (u8(bytes, offset + i) != value.charAt(i)) return false;
    return true;
  }

  private static int u8(byte[] bytes, int offset) { return bytes[offset] & 255; }
  private static int le24(byte[] bytes, int offset) { return u8(bytes, offset) | u8(bytes, offset + 1) << 8 | u8(bytes, offset + 2) << 16; }
  private static long le32(byte[] bytes, int offset) { return (long) le24(bytes, offset) | (long) u8(bytes, offset + 3) << 24; }
  private static long be32(byte[] bytes, int offset) { return (long) u8(bytes, offset) << 24 | (long) u8(bytes, offset + 1) << 16 | u8(bytes, offset + 2) << 8 | u8(bytes, offset + 3); }
  private static BlogException invalidImage() { return new BlogException(400, "MEDIA_INVALID", "图片格式或内容无效，请重新选择 JPG、PNG 或 WebP 图片。"); }

  static final class ImageInfo {
    final String mimeType;
    final int width;
    final int height;
    ImageInfo(String mimeType, int width, int height) { this.mimeType = mimeType; this.width = width; this.height = height; }
  }

  public static final class MediaFile {
    private final String mimeType;
    private final byte[] bytes;
    public MediaFile(String mimeType, byte[] bytes) { this.mimeType = mimeType; this.bytes = bytes; }
    public String getMimeType() { return mimeType; }
    public byte[] getBytes() { return bytes; }
  }
}
