package com.yushuai.yushuai_service.controller.blog;

import com.fasterxml.jackson.databind.JsonNode;
import com.yushuai.yushuai_service.service.blog.BlogAccessService;
import com.yushuai.yushuai_service.service.blog.BlogAssetService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/blog")
public class BlogAssetController {
  private final BlogAssetService assets;
  private final BlogAccessService access;

  public BlogAssetController(BlogAssetService assets, BlogAccessService access) {
    this.assets = assets;
    this.access = access;
  }

  @GetMapping("/taxonomy")
  public Map<String, List<Map<String, String>>> taxonomy() { return assets.listTaxonomy(); }

  @PostMapping("/taxonomy/{kind}")
  public Map<String, String> createTerm(@PathVariable String kind, @RequestBody JsonNode body, HttpServletRequest request) {
    access.requireAuthor(request);
    return assets.createTerm(kind, body.path("name").asText(null));
  }

  @PutMapping("/taxonomy/{kind}/{id}")
  public Map<String, String> renameTerm(@PathVariable String kind, @PathVariable String id, @RequestBody JsonNode body, HttpServletRequest request) {
    access.requireAuthor(request);
    return assets.renameTerm(kind, id, body.path("name").asText(null));
  }

  @DeleteMapping("/taxonomy/{kind}/{id}")
  public Map<String, Integer> deleteTerm(@PathVariable String kind, @PathVariable String id, HttpServletRequest request) {
    access.requireAuthor(request);
    return assets.deleteTerm(kind, id);
  }

  @PostMapping(value = "/media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public Map<String, Object> upload(@RequestParam("file") MultipartFile file, HttpServletRequest request) {
    return assets.saveMedia(access.requireAuthor(request), file);
  }

  @GetMapping("/media/{id}")
  public ResponseEntity<byte[]> media(@PathVariable String id, HttpServletRequest request) {
    BlogAssetService.MediaFile media = assets.getMedia(id, access.canAuthor(request));
    return ResponseEntity.ok().contentType(MediaType.parseMediaType(media.getMimeType()))
        .header("Cache-Control", "no-store")
        .header("X-Content-Type-Options", "nosniff")
        .header("Content-Disposition", "inline")
        .body(media.getBytes());
  }
}
