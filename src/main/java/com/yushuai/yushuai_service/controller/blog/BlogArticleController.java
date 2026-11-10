package com.yushuai.yushuai_service.controller.blog;

import com.fasterxml.jackson.databind.JsonNode;
import com.yushuai.yushuai_service.service.blog.BlogAccessService;
import com.yushuai.yushuai_service.service.blog.BlogArticleService;
import com.yushuai.yushuai_service.service.blog.BlogException;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/blog")
public class BlogArticleController {
  private final BlogArticleService articles;
  private final BlogAccessService access;

  public BlogArticleController(BlogArticleService articles, BlogAccessService access) {
    this.articles = articles;
    this.access = access;
  }

  @ModelAttribute
  public void cachePolicy(HttpServletResponse response) { response.setHeader("Cache-Control", "no-store"); }

  @GetMapping("/access")
  public Map<String, Boolean> access(HttpServletRequest request) {
    Map<String, Boolean> result = new LinkedHashMap<>();
    result.put("canAuthor", access.canAuthor(request));
    result.put("passwordConfigured", access.passwordConfigured());
    return result;
  }

  @GetMapping("/articles")
  public JsonNode list(@RequestParam(defaultValue="false") boolean publicOnly, @RequestParam(defaultValue="all") String status,
      @RequestParam(defaultValue="") String search, @RequestParam(defaultValue="") String categoryId,
      @RequestParam(defaultValue="") String tagId, @RequestParam(defaultValue="1") int page,
      @RequestParam(defaultValue="10") int pageSize, @RequestParam(defaultValue="updated") String sort, HttpServletRequest request) {
    if (!publicOnly) access.requireAuthor(request);
    return articles.list(publicOnly, status, search, categoryId, tagId, page, pageSize, sort);
  }

  @GetMapping("/articles/{id}")
  public JsonNode get(@PathVariable String id, HttpServletRequest request) {
    access.requireAuthor(request);
    JsonNode article = articles.get(id);
    if (article == null) throw new BlogException(404, "NOT_FOUND", "文章不存在。");
    return article;
  }

  @GetMapping("/published/{slug}")
  public JsonNode published(@PathVariable String slug) {
    JsonNode article = articles.getPublished(slug);
    if (article == null) throw new BlogException(404, "NOT_FOUND", "文章不存在或尚未发布。");
    return article;
  }

  @PostMapping("/articles")
  public JsonNode create(@RequestBody JsonNode body, HttpServletRequest request) {
    return articles.create(access.requireAuthor(request), body.get("working"));
  }

  @PutMapping("/articles/{id}/draft")
  public JsonNode save(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
    access.requireAuthor(request);
    return articles.saveDraft(id, body.get("working"), version(body));
  }

  @PostMapping("/articles/{id}/{action:publish|unpublish|trash|restore}")
  public JsonNode mutate(@PathVariable String id, @PathVariable String action, @RequestBody JsonNode body, HttpServletRequest request) {
    access.requireAuthor(request);
    return articles.mutate(id, action, version(body), false);
  }

  @PutMapping("/articles/{id}/pin")
  public JsonNode pin(@PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
    access.requireAuthor(request);
    if (!body.path("pinned").isBoolean()) throw new BlogException(400, "VALIDATION", "请提供置顶状态。");
    return articles.mutate(id, "pin", version(body), body.path("pinned").asBoolean());
  }

  @DeleteMapping("/articles/{id}")
  public JsonNode remove(@PathVariable String id, @RequestParam Integer expectedVersion, HttpServletRequest request) {
    access.requireAuthor(request);
    return articles.remove(id, expectedVersion);
  }

  private Integer version(JsonNode body) {
    JsonNode version = body.path("expectedVersion");
    if (!version.isIntegralNumber() || !version.canConvertToInt() || version.asInt() < 1) throw new BlogException(400, "VALIDATION", "请提供有效的文章版本号。");
    return version.asInt();
  }
}
