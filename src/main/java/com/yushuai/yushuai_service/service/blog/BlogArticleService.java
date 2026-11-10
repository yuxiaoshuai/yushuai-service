package com.yushuai.yushuai_service.service.blog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class BlogArticleService {
  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
  private final JdbcTemplate jdbc;
  private final ObjectMapper json;
  private final BlogContent content;
  private final BlogAssetService assets;

  public BlogArticleService(JdbcTemplate jdbc, ObjectMapper json, BlogContent content, BlogAssetService assets) {
    this.jdbc = jdbc;
    this.json = json;
    this.content = content;
    this.assets = assets;
  }

  // A DB row lock covers slug reservations and taxonomy edits across processes, not just JVM threads.
  private void lock() { jdbc.queryForObject("SELECT id FROM blog_write_lock WHERE id = 1 FOR UPDATE", Integer.class); }
  private String now() { return TIME.format(Instant.now()); }

  private JsonNode parse(String value) {
    if (value == null) return json.nullNode();
    try { return json.readTree(value); }
    catch (JsonProcessingException ex) { throw new IllegalStateException("文章存储内容损坏", ex); }
  }

  private ObjectNode record(ResultSet row, boolean publicOnly) throws SQLException {
    ObjectNode out = json.createObjectNode();
    JsonNode published = parse(row.getString("published_json"));
    out.put("id", row.getString("id"));
    out.set("published", published);
    out.put("pinned", row.getBoolean("pinned"));
    out.put("firstPublishedAt", row.getString("first_published_at"));
    if (publicOnly) {
      out.set("createdAt", published.path("publishedAt"));
      out.set("updatedAt", published.path("updatedAt"));
      out.putNull("deletedAt");
    } else {
      out.set("working", parse(row.getString("working_json")));
      out.put("version", row.getInt("version"));
      out.put("createdAt", row.getString("created_at"));
      out.put("updatedAt", row.getString("updated_at"));
      out.put("deletedAt", row.getString("deleted_at"));
    }
    return out;
  }

  public ObjectNode get(String id) {
    List<ObjectNode> rows = jdbc.query("SELECT * FROM blog_article WHERE id = ?", (row, index) -> record(row, false), id);
    return rows.isEmpty() ? null : rows.get(0);
  }

  private List<ObjectNode> publicRecords() {
    return jdbc.query("SELECT id,published_json,pinned,first_published_at FROM blog_article WHERE deleted_at IS NULL AND published_json IS NOT NULL",
        (row, index) -> record(row, true));
  }

  public ObjectNode getPublished(String slug) {
    for (ObjectNode item : publicRecords()) if (slug.equals(item.path("published").path("slug").asText())) return item;
    return null;
  }

  public ObjectNode list(boolean publicOnly, String status, String search, String categoryId, String tagId, int page, int pageSize, String sort) {
    List<ObjectNode> records = publicOnly ? publicRecords() : jdbc.query("SELECT * FROM blog_article", (row, index) -> record(row, false));
    String query = search.trim().toLowerCase(Locale.ROOT);
    Map<String, String> termNames = new HashMap<>();
    if (publicOnly && !query.isEmpty()) jdbc.query("SELECT id,name FROM blog_term", row -> { termNames.put(row.getString("id"), row.getString("name")); });
    List<ObjectNode> result = new ArrayList<>();
    for (ObjectNode record : records) {
      boolean deleted = !record.path("deletedAt").isNull();
      if (!publicOnly && ("trash".equals(status) != deleted)) continue;
      if (!publicOnly && "draft".equals(status) && !record.path("published").isNull()) continue;
      if (!publicOnly && "published".equals(status) && record.path("published").isNull()) continue;
      JsonNode working = record.path(publicOnly ? "published" : "working");
      if (!categoryId.isEmpty() && !categoryId.equals(working.path("categoryId").asText())) continue;
      if (!tagId.isEmpty() && !includes(working.path("tagIds"), tagId)) continue;
      String searchable = working.path("title").asText();
      if (publicOnly) {
        searchable += " " + (working.path("summary").asText().isEmpty() ? BlogContent.plainText(working.path("content")) : working.path("summary").asText());
        for (JsonNode tag : working.path("tagIds")) searchable += " " + termNames.getOrDefault(tag.asText(), "");
      }
      if (!query.isEmpty() && !searchable.toLowerCase(Locale.ROOT).contains(query)) continue;
      result.add(record);
    }
    result.sort((left, right) -> {
      if (publicOnly && left.path("pinned").asBoolean() != right.path("pinned").asBoolean()) return left.path("pinned").asBoolean() ? -1 : 1;
      String leftDate = date(left, publicOnly, sort);
      String rightDate = date(right, publicOnly, sort);
      int comparison = !publicOnly && "updated-asc".equals(sort) ? leftDate.compareTo(rightDate) : rightDate.compareTo(leftDate);
      return comparison == 0 ? right.path("id").asText().compareTo(left.path("id").asText()) : comparison;
    });
    int size = Math.max(1, Math.min(100, pageSize));
    int start = (int) Math.min(result.size(), (long) Math.max(0, page - 1) * size);
    ObjectNode response = json.createObjectNode().put("total", result.size());
    response.set("items", json.valueToTree(result.subList(start, Math.min(result.size(), start + size))));
    return response;
  }

  private String date(ObjectNode record, boolean publicOnly, String sort) {
    String publishedAt = record.path("published").path("publishedAt").asText("");
    return (publicOnly || "published".equals(sort)) && !publishedAt.isEmpty() ? publishedAt : record.path("updatedAt").asText();
  }
  private boolean includes(JsonNode array, String value) { for (JsonNode item : array) if (value.equals(item.asText())) return true; return false; }

  @Transactional
  public ObjectNode create(Integer userId, JsonNode working) {
    ObjectNode normalized = content.normalize(working, true);
    lock();
    assertSlug(normalized.path("slug").asText(), null);
    assets.assertReferences(normalized);
    String id = UUID.randomUUID().toString();
    String time = now();
    jdbc.update("INSERT INTO blog_article (id,owner_id,working_json,published_json,version,created_at,updated_at,first_published_at,deleted_at,pinned) VALUES (?,?,?,NULL,1,?,?,NULL,NULL,FALSE)",
        id, userId, normalized.toString(), time, time);
    return get(id);
  }

  private ObjectNode require(String id, Integer expectedVersion) {
    ObjectNode record = get(id);
    if (record == null) throw new BlogException(404, "NOT_FOUND", "文章不存在。");
    if (expectedVersion == null || expectedVersion != record.path("version").asInt()) throw BlogException.conflict(record.path("version").asInt());
    return record;
  }
  private void active(ObjectNode record) {
    if (!record.path("deletedAt").isNull()) throw new BlogException(409, "IN_TRASH", "文章已在回收站，请先恢复。");
  }

  @Transactional
  public ObjectNode saveDraft(String id, JsonNode working, Integer expectedVersion) {
    ObjectNode normalized = content.normalize(working, false);
    lock();
    ObjectNode record = require(id, expectedVersion);
    active(record);
    assertSlug(normalized.path("slug").asText(), id);
    assets.assertReferences(normalized);
    record.set("working", normalized);
    return persist(record);
  }

  @Transactional
  public ObjectNode mutate(String id, String action, Integer expectedVersion, boolean pinned) {
    lock();
    ObjectNode record = require(id, expectedVersion);
    ObjectNode working = (ObjectNode) record.path("working");
    if (!"restore".equals(action)) active(record);
    switch (action) {
      case "publish":
        content.validatePublication(working);
        assertSlug(working.path("slug").asText(), id);
        assets.assertReferences(working);
        String time = now();
        if (record.path("firstPublishedAt").isNull()) record.put("firstPublishedAt", time);
        ObjectNode snapshot = working.deepCopy();
        snapshot.set("publishedAt", record.path("firstPublishedAt"));
        snapshot.put("updatedAt", time);
        record.set("published", snapshot);
        break;
      case "unpublish": record.putNull("published"); record.put("pinned", false); break;
      case "pin":
        if (record.path("published").isNull()) throw new BlogException(400, "VALIDATION", "只能置顶已发布的文章。");
        record.put("pinned", pinned); break;
      case "trash": record.put("deletedAt", now()); record.put("pinned", false); break;
      case "restore":
        if (record.path("deletedAt").isNull()) throw new BlogException(400, "VALIDATION", "文章不在回收站。");
        try { assertSlug(working.path("slug").asText(), id); }
        catch (BlogException ex) { if (!"SLUG_CONFLICT".equals(ex.getCode())) throw ex; working.put("slug", ""); }
        record.putNull("deletedAt"); record.putNull("published"); record.put("pinned", false); break;
      default: throw new BlogException(400, "VALIDATION", "不支持的文章操作。");
    }
    return persist(record);
  }

  @Transactional
  public ObjectNode remove(String id, Integer expectedVersion) {
    lock();
    ObjectNode record = require(id, expectedVersion);
    if (record.path("deletedAt").isNull()) throw new BlogException(400, "VALIDATION", "请先将文章移入回收站，再永久删除。");
    jdbc.update("DELETE FROM blog_article WHERE id = ? AND version = ?", id, expectedVersion);
    return json.createObjectNode().put("id", id);
  }

  private ObjectNode persist(ObjectNode record) {
    int version = record.path("version").asInt();
    String time = now();
    int updated = jdbc.update("UPDATE blog_article SET working_json=?,published_json=?,version=?,updated_at=?,first_published_at=?,deleted_at=?,pinned=? WHERE id=? AND version=?",
        record.path("working").toString(), record.path("published").isNull() ? null : record.path("published").toString(), version + 1, time,
        record.path("firstPublishedAt").asText(null), record.path("deletedAt").asText(null), record.path("pinned").asBoolean(), record.path("id").asText(), version);
    if (updated != 1) throw BlogException.conflict(version);
    record.put("version", version + 1);
    record.put("updatedAt", time);
    return record;
  }

  private void assertSlug(String slug, String currentId) {
    if (slug.isEmpty()) return;
    List<ObjectNode> records = jdbc.query("SELECT * FROM blog_article WHERE deleted_at IS NULL", (row, index) -> record(row, false));
    for (ObjectNode record : records) {
      if (record.path("id").asText().equals(currentId)) continue;
      if (slug.equals(record.path("working").path("slug").asText()) || slug.equals(record.path("published").path("slug").asText()))
        throw new BlogException(409, "SLUG_CONFLICT", "此文章标识已被使用，请换一个。");
    }
  }
}
