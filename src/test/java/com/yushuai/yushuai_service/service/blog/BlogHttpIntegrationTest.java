package com.yushuai.yushuai_service.service.blog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.config.JwtAuthFilter;
import com.yushuai.yushuai_service.config.JwtProperties;
import com.yushuai.yushuai_service.controller.blog.BlogArticleController;
import com.yushuai.yushuai_service.controller.blog.BlogAssetController;
import com.yushuai.yushuai_service.controller.blog.BlogExceptionHandler;
import com.yushuai.yushuai_service.controller.blog.BlogSessionController;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.util.StreamUtils;

import javax.imageio.ImageIO;
import jakarta.servlet.http.Cookie;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Real JDBC, transaction proxies, password sessions, controllers, and HTTP serialization.
 * Each test uses a fresh in-memory database; no application properties or external DB are loaded.
 */
class BlogHttpIntegrationTest {
    private static final String TEST_PASSWORD = "independent-blog-http-test-password-2026";
    private static final String TEST_HASH = new BCryptPasswordEncoder(4).encode(TEST_PASSWORD);
    private final ObjectMapper json = new ObjectMapper();
    private JdbcTemplate jdbc;
    private Connection keepAlive;
    private DataSourceTransactionManager transactions;
    private BlogArticleService articles;
    private BlogAssetService assets;
    private MockMvc mvc;
    private Cookie adminSession;
    private String websiteToken;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource database = new JdbcDataSource();
        database.setURL("jdbc:h2:mem:blog_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=0;LOCK_TIMEOUT=10000");
        // Hold one connection until teardown; closing it lets H2 dispose the isolated DB.
        keepAlive = database.getConnection();
        jdbc = new JdbcTemplate(database);
        transactions = new DataSourceTransactionManager(database);
        // H2's MySQL mode does not implement MySQL charset/collation declarations.
        // Everything else, including the production table shape and write lock, is kept.
        String schema = StreamUtils.copyToString(new ClassPathResource("db/migration/blog.sql").getInputStream(), StandardCharsets.UTF_8)
                .replaceAll("(?i)CHARACTER SET ascii COLLATE ascii_bin", "")
                .replaceAll("(?i)DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci", "");
        new ResourceDatabasePopulator(new ByteArrayResource(schema.getBytes(StandardCharsets.UTF_8))).execute(database);

        assets = transactional(new BlogAssetService(jdbc, json));
        articles = newArticleInstance();
        SysUserService users = mock(SysUserService.class);
        User regular = user(18, 1);
        when(users.getById(18)).thenReturn(regular);
        JwtProperties properties = new JwtProperties();
        properties.setSecret("blog-http-test-only-signing-key-at-least-32-bytes");
        JwtService jwt = new JwtService(properties);
        websiteToken = jwt.generateToken(regular);
        BlogSessionService sessions = new BlogSessionService(TEST_HASH);
        BlogAccessService access = new BlogAccessService(sessions);
        mvc = MockMvcBuilders.standaloneSetup(new BlogArticleController(articles, access), new BlogAssetController(assets, access), new BlogSessionController(sessions))
                .setControllerAdvice(new BlogExceptionHandler())
                .addFilters(new JwtAuthFilter(jwt, users)).build();
        MvcResult login = mvc.perform(post("/api/blog/session").contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("password", TEST_PASSWORD).toString())).andReturn();
        assertEquals(200, login.getResponse().getStatus(), login.getResponse().getContentAsString());
        adminSession = sessionCookie(login);
    }

    @AfterEach
    void closeDatabase() throws Exception {
        if (keepAlive != null) keepAlive.close();
    }

    @Test
    void accessAndPrivateEndpointsRequirePasswordSessionEvenWithWebsiteJwt() throws Exception {
        assertFalse(call(get("/api/blog/access"), null, 200).path("canAuthor").asBoolean());
        assertTrue(call(get("/api/blog/access"), null, 200).path("passwordConfigured").asBoolean());
        assertFalse(call(get("/api/blog/access").header("Authorization", "Bearer " + websiteToken), null, 200).path("canAuthor").asBoolean());
        assertTrue(call(get("/api/blog/access"), adminSession, 200).path("canAuthor").asBoolean());
        call(get("/api/blog/articles").header("Authorization", "Bearer unrelated-expired-website-token"), adminSession, 200);
        call(get("/api/blog/articles"), null, 401);
        call(get("/api/blog/articles").header("Authorization", "Bearer " + websiteToken), null, 401);
        call(post("/api/blog/articles").header("Authorization", "Bearer " + websiteToken)
                .content(body(working("Secret", "secret", "private"), null)), null, 401);
        call(post("/api/blog/articles").content(body(working("Secret", "secret", "private"), null)), null, 401);
        call(post("/api/blog/articles").content(body(working("Secret", "secret", "private"), null)), new Cookie("BLOG_ADMIN_SESSION", "invented-session"), 401);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM blog_article", Integer.class));
    }

    @Test
    void passwordLoginSetsProtectedCookieAndLogoutInvalidatesPreviouslyIssuedSession() throws Exception {
        JsonNode denied = call(post("/api/blog/session").content("{\"password\":\"wrong-test-password\"}"), null, 401);
        assertEquals("PASSWORD_INVALID", denied.path("code").asText());
        MvcResult login = mvc.perform(post("/api/blog/session").secure(true).contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("password", TEST_PASSWORD).toString())).andReturn();
        assertEquals(200, login.getResponse().getStatus());
        String header = login.getResponse().getHeader("Set-Cookie");
        assertNotNull(header);
        assertTrue(header.contains("HttpOnly"));
        assertTrue(header.contains("Secure"));
        assertTrue(header.contains("SameSite=Lax"));
        assertTrue(header.contains("Path=/api/blog"));
        assertTrue(header.contains("Max-Age=28800"));
        Cookie issued = sessionCookie(login);
        assertTrue(call(get("/api/blog/access"), issued, 200).path("canAuthor").asBoolean());
        MvcResult logout = mvc.perform(delete("/api/blog/session").cookie(issued)).andReturn();
        assertEquals(200, logout.getResponse().getStatus());
        assertTrue(logout.getResponse().getHeader("Set-Cookie").contains("Max-Age=0"));
        assertFalse(call(get("/api/blog/access"), issued, 200).path("canAuthor").asBoolean());
        call(get("/api/blog/articles"), issued, 401);
        call(post("/api/blog/articles").content(body(working("After logout", "after-logout", "private"), null)), issued, 401);
    }

    @Test
    void publicParametersCannotBypassAuthorChecksOnAnyArticleMutation() throws Exception {
        JsonNode record = create("Protected", "protected", "draft only");
        String id = record.path("id").asText();
        int version = record.path("version").asInt();
        call(get("/api/blog/articles/" + id).param("publicOnly", "true"), null, 401);
        call(get("/api/blog/articles/" + id).param("publicOnly", "true").header("Authorization", "Bearer " + websiteToken), null, 401);
        call(put("/api/blog/articles/" + id + "/draft").param("publicOnly", "true").header("Authorization", "Bearer " + websiteToken)
                .content(body(working("Hacked", "hacked", "unauthorized change"), version)), null, 401);
        for (String action : new String[] { "publish", "unpublish", "trash", "restore" }) {
            call(post("/api/blog/articles/" + id + "/" + action).param("publicOnly", "true").header("Authorization", "Bearer " + websiteToken)
                    .content(versionBody(version)), null, 401);
        }
        call(put("/api/blog/articles/" + id + "/pin").header("Authorization", "Bearer " + websiteToken).content("{\"expectedVersion\":" + version + ",\"pinned\":true}"), null, 401);
        call(delete("/api/blog/articles/" + id).header("Authorization", "Bearer " + websiteToken).param("expectedVersion", String.valueOf(version)), null, 401);
        assertEquals("Protected", articles.get(id).path("working").path("title").asText());
        assertEquals(version, articles.get(id).path("version").asInt());
    }

    @Test
    void persistenceAndOptimisticConflictSurviveIndependentServiceInstances() throws Exception {
        JsonNode created = create("Original", "persistent", "saved body");
        String id = created.path("id").asText();
        assertEquals(0, jdbc.queryForObject("SELECT owner_id FROM blog_article WHERE id = ?", Integer.class, id).intValue());
        int initialVersion = created.path("version").asInt();
        BlogArticleService secondInstance = newArticleInstance();
        assertEquals("saved body", BlogContent.plainText(secondInstance.get(id).path("working").path("content")));
        JsonNode saved = secondInstance.saveDraft(id, working("Second instance", "persistent", "next body"), initialVersion);
        assertEquals(initialVersion + 1, saved.path("version").asInt());
        assertEquals("Second instance", articles.get(id).path("working").path("title").asText());
        JsonNode conflict = call(put("/api/blog/articles/" + id + "/draft")
                .content(body(working("Stale tab", "persistent", "must not overwrite"), initialVersion)), adminSession, 409);
        assertEquals("VERSION_CONFLICT", conflict.path("code").asText());
        assertEquals(initialVersion + 1, conflict.path("currentVersion").asInt());
        assertEquals("Second instance", newArticleInstance().get(id).path("working").path("title").asText());
    }

    @Test
    void concurrentInstancesCannotBothSaveTheSameVersion() throws Exception {
        JsonNode created = create("Concurrent", "concurrent", "before");
        String id = created.path("id").asText();
        int version = created.path("version").asInt();
        BlogArticleService second = newArticleInstance();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> firstResult = pool.submit(() -> concurrentSave(articles, id, version, "first", start));
            Future<Integer> secondResult = pool.submit(() -> concurrentSave(second, id, version, "second", start));
            start.countDown();
            int firstStatus = firstResult.get(15, TimeUnit.SECONDS);
            int secondStatus = secondResult.get(15, TimeUnit.SECONDS);
            assertTrue((firstStatus == 200 && secondStatus == 409) || (firstStatus == 409 && secondStatus == 200));
            assertEquals(version + 1, articles.get(id).path("version").asInt());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void malformedMissingVersionAndIncompletePublicationAreRejectedWithoutChangingRecord() throws Exception {
        call(post("/api/blog/articles").content("{"), adminSession, 400);
        JsonNode draft = call(post("/api/blog/articles").content(body(working("", "", ""), null)), adminSession, 200);
        String id = draft.path("id").asText();
        int version = draft.path("version").asInt();
        call(post("/api/blog/articles/" + id + "/publish").content(versionBody(version)), adminSession, 400);
        call(put("/api/blog/articles/" + id + "/draft").content(body(working("Updated", "updated", "body"), null)), adminSession, 400);
        assertEquals(version, articles.get(id).path("version").asInt());
        assertTrue(articles.get(id).path("published").isNull());
    }

    @Test
    void publicReadsExposeOnlyThePublishedSnapshotUntilExplicitRepublish() throws Exception {
        JsonNode article = create("Public title", "original-slug", "public body");
        String id = article.path("id").asText();
        assertEquals(0, call(get("/api/blog/articles").param("publicOnly", "true"), null, 200).path("total").asInt());
        call(get("/api/blog/published/original-slug"), null, 404);
        article = action(id, "publish", article.path("version").asInt());
        JsonNode firstPublic = call(get("/api/blog/published/original-slug"), null, 200);
        assertFalse(firstPublic.has("working"));
        assertFalse(firstPublic.has("version"));
        assertFalse(firstPublic.has("ownerId"));
        assertEquals("Public title", firstPublic.path("published").path("title").asText());
        article = call(put("/api/blog/articles/" + id + "/draft")
                .content(body(working("private revision unique", "future-slug", "draft text must stay private"), article.path("version").asInt())), adminSession, 200);
        JsonNode unchangedPublic = call(get("/api/blog/published/original-slug"), null, 200);
        assertEquals(firstPublic, unchangedPublic);
        call(get("/api/blog/published/future-slug"), null, 404);
        JsonNode publicList = call(get("/api/blog/articles").param("publicOnly", "true").param("status", "draft"), null, 200);
        assertEquals(1, publicList.path("total").asInt());
        assertFalse(publicList.toString().contains("private revision unique"));
        assertFalse(publicList.toString().contains("draft text must stay private"));
        assertEquals(0, call(get("/api/blog/articles").param("publicOnly", "true").param("search", "private revision unique"), null, 200).path("total").asInt());
        article = action(id, "publish", article.path("version").asInt());
        call(get("/api/blog/published/original-slug"), null, 404);
        JsonNode republished = call(get("/api/blog/published/future-slug"), null, 200);
        assertEquals("private revision unique", republished.path("published").path("title").asText());
        assertEquals(firstPublic.path("firstPublishedAt"), republished.path("firstPublishedAt"));
        action(id, "unpublish", article.path("version").asInt());
        call(get("/api/blog/published/future-slug"), null, 404);
        assertEquals(0, call(get("/api/blog/articles").param("publicOnly", "true"), null, 200).path("total").asInt());
    }

    @Test
    void slugsReserveWorkingAndPublishedVersionsAndRestoreSafelyAfterReuse() throws Exception {
        JsonNode original = create("Original", "original-slug", "body");
        String id = original.path("id").asText();
        original = action(id, "publish", original.path("version").asInt());
        original = call(put("/api/blog/articles/" + id + "/draft")
                .content(body(working("Updated", "future-slug", "updated body"), original.path("version").asInt())), adminSession, 200);
        for (String reserved : new String[] { "original-slug", "future-slug" }) {
            JsonNode conflict = call(post("/api/blog/articles").content(body(working("Duplicate", reserved, "body"), null)), adminSession, 409);
            assertEquals("SLUG_CONFLICT", conflict.path("code").asText());
        }
        original = action(id, "trash", original.path("version").asInt());
        call(get("/api/blog/published/original-slug"), null, 404);
        assertEquals(0, call(get("/api/blog/articles").param("publicOnly", "true").param("status", "trash"), null, 200).path("total").asInt());
        assertEquals(1, call(get("/api/blog/articles").param("status", "trash"), adminSession, 200).path("total").asInt());
        create("Replacement", "future-slug", "replacement body");
        original = action(id, "restore", original.path("version").asInt());
        assertTrue(original.path("deletedAt").isNull());
        assertTrue(original.path("published").isNull());
        assertEquals("", original.path("working").path("slug").asText());
        assertEquals("Updated", original.path("working").path("title").asText());
        call(post("/api/blog/articles/" + id + "/publish").content(versionBody(original.path("version").asInt())), adminSession, 400);
    }

    @Test
    void permanentDeleteRequiresTrashAndCurrentVersionAndPinnedStateDoesNotLeak() throws Exception {
        JsonNode article = create("Lifecycle", "lifecycle", "body");
        String id = article.path("id").asText();
        call(delete("/api/blog/articles/" + id).param("expectedVersion", article.path("version").asText()), adminSession, 400);
        call(put("/api/blog/articles/" + id + "/pin")
                .content("{\"expectedVersion\":" + article.path("version").asInt() + ",\"pinned\":true}"), adminSession, 400);
        article = action(id, "publish", article.path("version").asInt());
        article = call(put("/api/blog/articles/" + id + "/pin")
                .content("{\"expectedVersion\":" + article.path("version").asInt() + ",\"pinned\":true}"), adminSession, 200);
        assertTrue(call(get("/api/blog/published/lifecycle"), null, 200).path("pinned").asBoolean());
        int previousVersion = article.path("version").asInt();
        article = action(id, "trash", previousVersion);
        assertFalse(article.path("pinned").asBoolean());
        call(put("/api/blog/articles/" + id + "/draft")
                .content(body(working("Trashed edit", "lifecycle", "forbidden"), article.path("version").asInt())), adminSession, 409);
        call(delete("/api/blog/articles/" + id).param("expectedVersion", String.valueOf(previousVersion)), adminSession, 409);
        call(delete("/api/blog/articles/" + id).param("expectedVersion", article.path("version").asText()), adminSession, 200);
        call(get("/api/blog/articles/" + id), adminSession, 404);
        assertNull(newArticleInstance().get(id));
    }

    @Test
    void taxonomyDeletionCleansBothSnapshotsAndInvalidatesOpenEditors() throws Exception {
        String category = assets.createTerm("categories", "Database tests").get("id");
        ObjectNode working = working("Tagged", "tagged", "body");
        working.put("categoryId", category);
        JsonNode article = call(post("/api/blog/articles").content(body(working, null)), adminSession, 200);
        String id = article.path("id").asText();
        article = action(id, "publish", article.path("version").asInt());
        int staleVersion = article.path("version").asInt();
        JsonNode result = call(delete("/api/blog/taxonomy/categories/" + category), adminSession, 200);
        assertEquals(1, result.path("affectedArticles").asInt());
        JsonNode updated = articles.get(id);
        assertEquals(staleVersion + 1, updated.path("version").asInt());
        assertEquals("", updated.path("working").path("categoryId").asText());
        assertEquals("", updated.path("published").path("categoryId").asText());
        call(put("/api/blog/articles/" + id + "/draft").content(body(working, staleVersion)), adminSession, 409);
        assertEquals("", call(get("/api/blog/published/tagged"), null, 200).path("published").path("categoryId").asText());
    }

    @Test
    void uploadedImagesPersistAndBecomePublicOnlyWhileTheirArticleIsPublished() throws Exception {
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB), "png", encoded));
        byte[] imageBytes = encoded.toByteArray();
        MockMultipartFile file = new MockMultipartFile("file", "test-cover.png", "image/png", imageBytes);
        assertEquals(401, mvc.perform(multipart("/api/blog/media").file(file)).andReturn().getResponse().getStatus());
        assertEquals(401, mvc.perform(multipart("/api/blog/media").file(file).header("Authorization", "Bearer " + websiteToken))
                .andReturn().getResponse().getStatus());
        MvcResult upload = mvc.perform(multipart("/api/blog/media").file(file).cookie(adminSession)).andReturn();
        assertEquals(200, upload.getResponse().getStatus());
        JsonNode media = json.readTree(upload.getResponse().getContentAsString());
        String mediaId = media.path("mediaId").asText();
        assertEquals(2, media.path("width").asInt());
        assertEquals(3, media.path("height").asInt());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM blog_media", Integer.class));
        assertArrayEquals(imageBytes, new BlogAssetService(jdbc, json).getMedia(mediaId, true).getBytes());

        String mediaPath = "/api/blog/media/" + mediaId;
        call(get(mediaPath), null, 404);
        call(get(mediaPath).header("Authorization", "Bearer " + websiteToken), null, 404);
        MvcResult privateImage = mvc.perform(get(mediaPath).cookie(adminSession)).andReturn();
        assertEquals(200, privateImage.getResponse().getStatus());
        assertArrayEquals(imageBytes, privateImage.getResponse().getContentAsByteArray());

        ObjectNode snapshot = working("Picture article", "picture-article", "Picture caption");
        snapshot.putObject("cover").put("mediaId", mediaId).put("width", 2).put("height", 3).put("alt", "Cover");
        JsonNode article = call(post("/api/blog/articles").content(body(snapshot, null)), adminSession, 200);
        String id = article.path("id").asText();
        call(get(mediaPath), null, 404);
        article = action(id, "publish", article.path("version").asInt());
        MvcResult publicImage = mvc.perform(get(mediaPath)).andReturn();
        assertEquals(200, publicImage.getResponse().getStatus());
        assertEquals("image/png", publicImage.getResponse().getContentType());
        assertEquals("no-store", publicImage.getResponse().getHeader("Cache-Control"));
        assertEquals("nosniff", publicImage.getResponse().getHeader("X-Content-Type-Options"));
        assertArrayEquals(imageBytes, publicImage.getResponse().getContentAsByteArray());
        action(id, "unpublish", article.path("version").asInt());
        call(get(mediaPath), null, 404);
        call(get(mediaPath).header("Authorization", "Bearer " + websiteToken), null, 404);
        assertEquals(200, mvc.perform(get(mediaPath).cookie(adminSession)).andReturn().getResponse().getStatus());
    }

    private JsonNode action(String id, String action, int version) throws Exception {
        return call(post("/api/blog/articles/" + id + "/" + action).content(versionBody(version)), adminSession, 200);
    }

    private int concurrentSave(BlogArticleService instance, String id, int version, String title, CountDownLatch start) throws Exception {
        assertTrue(start.await(5, TimeUnit.SECONDS));
        try {
            instance.saveDraft(id, working(title, "concurrent", title), version);
            return 200;
        } catch (BlogException ex) {
            return ex.getStatus();
        }
    }

    private BlogArticleService newArticleInstance() {
        return transactional(new BlogArticleService(jdbc, json, new BlogContent(json), assets));
    }

    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }

    private JsonNode create(String title, String slug, String text) throws Exception {
        return call(post("/api/blog/articles").content(body(working(title, slug, text), null)), adminSession, 200);
    }

    private JsonNode call(MockHttpServletRequestBuilder request, Cookie session, int status) throws Exception {
        request.contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON);
        if (session != null) request.cookie(session);
        MvcResult result = mvc.perform(request).andReturn();
        String response = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(status, result.getResponse().getStatus(), response);
        return response.isEmpty() ? json.nullNode() : json.readTree(response);
    }

    private Cookie sessionCookie(MvcResult result) {
        String header = result.getResponse().getHeader("Set-Cookie");
        assertNotNull(header, "A successful password login must set its session cookie");
        String pair = header.split(";", 2)[0];
        String[] parts = pair.split("=", 2);
        assertEquals("BLOG_ADMIN_SESSION", parts[0]);
        assertEquals(2, parts.length);
        assertFalse(parts[1].isEmpty());
        return new Cookie(parts[0], parts[1]);
    }

    private String body(ObjectNode working, Integer version) {
        ObjectNode body = json.createObjectNode();
        body.set("working", working);
        if (version != null) body.put("expectedVersion", version);
        return body.toString();
    }

    private String versionBody(int version) {
        return json.createObjectNode().put("expectedVersion", version).toString();
    }

    private ObjectNode working(String title, String slug, String text) {
        ObjectNode snapshot = json.createObjectNode().put("title", title).put("slug", slug).put("summary", "Test summary").put("categoryId", "");
        snapshot.putArray("tagIds");
        snapshot.putNull("cover");
        ObjectNode paragraph = snapshot.putObject("content").put("type", "doc").putArray("content")
                .addObject().put("type", "paragraph");
        // Tiptap represents an empty paragraph without an empty text node.
        if (!text.isEmpty()) paragraph.putArray("content").addObject().put("type", "text").put("text", text);
        return snapshot;
    }

    private static User user(int id, int status) {
        User user = new User();
        user.setId(id);
        user.setStatus(status);
        user.setIsDeleted(0);
        user.setUserName("blog-http-test-user");
        return user;
    }
}
