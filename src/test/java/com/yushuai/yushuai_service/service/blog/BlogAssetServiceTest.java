package com.yushuai.yushuai_service.service.blog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BlogAssetServiceTest {
  private static final String MEDIA_ID = "160acb8c-b891-4c7f-b6ed-c83ef2335560";
  private static final String PUBLIC_QUERY = "SELECT published_json FROM blog_article WHERE deleted_at IS NULL AND published_json IS NOT NULL";
  private final ObjectMapper mapper = new ObjectMapper();
  private JdbcTemplate jdbc;
  private BlogAssetService assets;

  @BeforeEach
  void setUp() {
    jdbc = mock(JdbcTemplate.class);
    assets = new BlogAssetService(jdbc, mapper);
  }

  @Test
  void verifiesJpegAndPngMagicDimensionsAndDeclaredMime() throws Exception {
    for (String format : Arrays.asList("jpeg", "png")) {
      byte[] bytes = image(format);
      BlogAssetService.ImageInfo info = BlogAssetService.inspectImage(bytes, "image/" + format);
      assertEquals(2, info.width);
      assertEquals(3, info.height);
      assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(bytes, "image/svg+xml"));
      assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(Arrays.copyOf(bytes, bytes.length - 2), "image/" + format));
    }
    assertThrows(BlogException.class, () -> BlogAssetService.inspectImage("<svg onload='alert(1)'/>".getBytes(StandardCharsets.UTF_8), "image/png"));
    assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(new byte[BlogAssetService.MAX_BYTES + 1], "image/png"));
  }

  @Test
  void rejectsPngWithCorruptChunkCrc() throws Exception {
    byte[] bytes = image("png");
    bytes[20] ^= 1;
    assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(bytes, "image/png"));
  }

  @Test
  void readsWebpLossyLosslessAndExtendedDimensionsWithoutDecodingHugePixels() {
    byte[] lossy = webp("VP8 ", new byte[]{0, 0, 0, (byte) 157, 1, 42, 2, 0, 3, 0});
    assertEquals(2, BlogAssetService.inspectImage(lossy, "image/webp").width);
    assertEquals(3, BlogAssetService.inspectImage(lossy, "image/webp").height);
    byte[] lossless = webp("VP8L", new byte[]{47, 1, (byte) 128, 0, 0});
    assertEquals(2, BlogAssetService.inspectImage(lossless, "image/webp").width);
    assertEquals(3, BlogAssetService.inspectImage(lossless, "image/webp").height);
    byte[] extended = webpChunks(chunk("VP8X", new byte[]{0, 0, 0, 0, 1, 0, 0, 2, 0, 0}), chunk("VP8 ", new byte[]{0, 0, 0, (byte) 157, 1, 42, 2, 0, 3, 0}));
    assertEquals(3, BlogAssetService.inspectImage(extended, "image/webp").height);
    byte[] wrongCanvas = extended.clone();
    wrongCanvas[24] = 9;
    assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(wrongCanvas, "image/webp"));
    byte[] oversized = webp("VP8 ", new byte[]{0, 0, 0, (byte) 157, 1, 42, (byte) 0xff, 0x3f, 3, 0});
    assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(oversized, "image/webp"));
    lossless[4] = 0;
    assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(lossless, "image/webp"));
    assertThrows(BlogException.class, () -> BlogAssetService.inspectImage(webp("VP8L", new byte[]{47}), "image/webp"));
  }

  @Test
  void storesValidatedBlobWithServerGeneratedId() throws Exception {
    byte[] bytes = image("png");
    Map<String, Object> saved = assets.saveMedia(7, new MockMultipartFile("file", "../../evil.svg", "image/png", bytes));
    assertTrue(saved.get("mediaId").toString().matches("[a-f0-9-]{36}"));
    assertEquals(2, saved.get("width"));
    assertEquals(3, saved.get("height"));
    verify(jdbc).update(eq("INSERT INTO blog_media (id, owner_id, mime_type, width, height, data, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)"),
        eq(saved.get("mediaId")), eq(7), eq("image/png"), eq(2), eq(3), eq(bytes), anyString());
  }

  @Test
  void invalidUploadsNeverReachDatabase() {
    assertThrows(BlogException.class, () -> assets.saveMedia(7, new MockMultipartFile("file", "picture.svg", "image/svg+xml", "<svg/>".getBytes(StandardCharsets.UTF_8))));
    assertThrows(BlogException.class, () -> assets.saveMedia(7, new MockMultipartFile("file", new byte[0])));
    verifyNoInteractions(jdbc);
  }

  @Test
  void publicMediaRequiresExactStructuredReferenceInPublishedSnapshot() throws Exception {
    ObjectNode snapshot = mapper.createObjectNode().put("title", MEDIA_ID);
    snapshot.putObject("content").put("type", "doc").putArray("content").addObject().put("type", "paragraph").put("text", MEDIA_ID);
    when(jdbc.queryForList(PUBLIC_QUERY, String.class)).thenReturn(Collections.singletonList(snapshot.toString()));
    assertThrows(BlogException.class, () -> assets.getMedia(MEDIA_ID, false));
    verify(jdbc, never()).query(eq("SELECT mime_type, data FROM blog_media WHERE id = ?"), any(RowMapper.class), anyString());
    snapshot.putObject("cover").put("mediaId", MEDIA_ID);
    when(jdbc.queryForList(PUBLIC_QUERY, String.class)).thenReturn(Collections.singletonList(snapshot.toString()));
    BlogAssetService.MediaFile media = new BlogAssetService.MediaFile("image/png", new byte[]{1});
    when(jdbc.query(eq("SELECT mime_type, data FROM blog_media WHERE id = ?"), any(RowMapper.class), eq(MEDIA_ID))).thenReturn(Collections.singletonList(media));
    assertSame(media, assets.getMedia(MEDIA_ID, false));
  }

  @Test
  void administratorsCanReadDraftImagesButPathsAreRejected() {
    BlogAssetService.MediaFile media = new BlogAssetService.MediaFile("image/png", new byte[]{1});
    when(jdbc.query(eq("SELECT mime_type, data FROM blog_media WHERE id = ?"), any(RowMapper.class), eq(MEDIA_ID))).thenReturn(Collections.singletonList(media));
    assertSame(media, assets.getMedia(MEDIA_ID, true));
    verify(jdbc, never()).queryForList(PUBLIC_QUERY, String.class);
    assertThrows(BlogException.class, () -> assets.getMedia("../../application.yml", true));
  }

  @Test
  void checksTermsAndAllStructuredMediaReferencesBeforeSaving() throws Exception {
    ObjectNode working = (ObjectNode) mapper.readTree("{\"categoryId\":\"category\",\"tagIds\":[\"tag\"],\"cover\":{\"mediaId\":\"cover\"},\"content\":{\"type\":\"doc\",\"content\":[{\"type\":\"mediaText\",\"content\":[{\"type\":\"mediaImage\",\"attrs\":{\"mediaId\":\"body\"}},{\"type\":\"mediaImage\",\"attrs\":{\"mediaId\":null,\"state\":\"processing\"}}]}]}}");
    when(jdbc.queryForObject("SELECT COUNT(*) FROM blog_term WHERE id = ? AND kind = ?", Integer.class, "category", "categories")).thenReturn(1);
    when(jdbc.queryForObject("SELECT COUNT(*) FROM blog_term WHERE id = ? AND kind = ?", Integer.class, "tag", "tags")).thenReturn(1);
    when(jdbc.queryForObject("SELECT COUNT(*) FROM blog_media WHERE id = ?", Integer.class, "cover")).thenReturn(1);
    when(jdbc.queryForObject("SELECT COUNT(*) FROM blog_media WHERE id = ?", Integer.class, "body")).thenReturn(1);
    assets.assertReferences(working);
    verify(jdbc).queryForObject("SELECT COUNT(*) FROM blog_media WHERE id = ?", Integer.class, "body");
    when(jdbc.queryForObject("SELECT COUNT(*) FROM blog_media WHERE id = ?", Integer.class, "body")).thenReturn(0);
    assertThrows(BlogException.class, () -> assets.assertReferences(working));
    when(jdbc.queryForObject("SELECT COUNT(*) FROM blog_term WHERE id = ? AND kind = ?", Integer.class, "tag", "tags")).thenReturn(0);
    assertThrows(BlogException.class, () -> assets.assertReferences(working));
  }

  @Test
  void termDeletionCleansBothSnapshotsAndIncrementsVersionOnce() throws Exception {
    when(jdbc.queryForObject("SELECT COUNT(*) FROM blog_term WHERE id = ? AND kind = ?", Integer.class, "tag", "tags")).thenReturn(1);
    Map<String, Object> record = new LinkedHashMap<>();
    record.put("id", "article");
    record.put("working_json", "{\"tagIds\":[\"tag\",\"keep\"]}");
    record.put("published_json", "{\"tagIds\":[\"tag\"],\"publishedAt\":\"old\"}");
    when(jdbc.queryForList("SELECT id, working_json, published_json FROM blog_article")).thenReturn(Collections.singletonList(record));
    assertEquals(1, assets.deleteTerm("tag", "tag").get("affectedArticles"));
    ArgumentCaptor<String> working = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> published = ArgumentCaptor.forClass(String.class);
    verify(jdbc).update(eq("UPDATE blog_article SET working_json = ?, published_json = ?, version = version + 1, updated_at = ? WHERE id = ?"), working.capture(), published.capture(), anyString(), eq("article"));
    assertEquals("keep", mapper.readTree(working.getValue()).path("tagIds").get(0).asText());
    assertEquals(0, mapper.readTree(published.getValue()).path("tagIds").size());
    assertEquals("old", mapper.readTree(published.getValue()).path("publishedAt").asText());
    org.mockito.InOrder order = inOrder(jdbc);
    order.verify(jdbc).queryForObject("SELECT id FROM blog_write_lock WHERE id = 1 FOR UPDATE", Integer.class);
    order.verify(jdbc).queryForObject("SELECT COUNT(*) FROM blog_term WHERE id = ? AND kind = ?", Integer.class, "tag", "tags");
    verify(jdbc).update("DELETE FROM blog_term WHERE id = ? AND kind = ?", "tag", "tags");
  }

  @Test
  void removesCategoryAndPreservesUnrelatedTaxonomy() throws Exception {
    ObjectNode snapshot = (ObjectNode) mapper.readTree("{\"categoryId\":\"category\",\"tagIds\":[\"keep\"]}");
    assertTrue(BlogAssetService.removeTerm(snapshot, "categories", "category"));
    assertEquals("", snapshot.path("categoryId").asText());
    assertFalse(BlogAssetService.removeTerm(snapshot, "tags", "other"));
    assertEquals("keep", snapshot.path("tagIds").get(0).asText());
  }

  @Test
  void validatesNamesAndTranslatesUniquenessConflict() {
    assertThrows(BlogException.class, () -> assets.createTerm("categories", " "));
    assertThrows(BlogException.class, () -> assets.createTerm("anything", "name"));
    assertThrows(BlogException.class, () -> assets.createTerm("tags", "a\nb"));
    verifyNoInteractions(jdbc);
    when(jdbc.update(eq("INSERT INTO blog_term (id, kind, name) VALUES (?, ?, ?)"), anyString(), eq("categories"), eq("same"))).thenThrow(new DuplicateKeyException("duplicate"));
    assertThrows(BlogException.class, () -> assets.createTerm("category", " same "));
  }

  private static byte[] image(String format) throws Exception {
    BufferedImage image = new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    assertTrue(ImageIO.write(image, format, bytes));
    return bytes.toByteArray();
  }

  private static byte[] webp(String type, byte[] data) { return webpChunks(chunk(type, data)); }

  private static byte[] webpChunks(byte[]... chunks) {
    int length = 12;
    for (byte[] chunk : chunks) length += chunk.length;
    byte[] result = new byte[length];
    System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, result, 0, 4);
    put32(result, 4, length - 8);
    System.arraycopy("WEBP".getBytes(StandardCharsets.US_ASCII), 0, result, 8, 4);
    int offset = 12;
    for (byte[] chunk : chunks) { System.arraycopy(chunk, 0, result, offset, chunk.length); offset += chunk.length; }
    return result;
  }

  private static byte[] chunk(String type, byte[] data) {
    byte[] result = new byte[8 + data.length + (data.length & 1)];
    System.arraycopy(type.getBytes(StandardCharsets.US_ASCII), 0, result, 0, 4);
    put32(result, 4, data.length);
    System.arraycopy(data, 0, result, 8, data.length);
    return result;
  }

  private static void put32(byte[] bytes, int offset, int value) {
    for (int i = 0; i < 4; i++) bytes[offset + i] = (byte) (value >>> (8 * i));
  }
}
