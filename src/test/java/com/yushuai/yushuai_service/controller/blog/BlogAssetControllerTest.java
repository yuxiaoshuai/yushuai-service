package com.yushuai.yushuai_service.controller.blog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.service.blog.BlogAccessService;
import com.yushuai.yushuai_service.service.blog.BlogAssetService;
import com.yushuai.yushuai_service.service.blog.BlogException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BlogAssetControllerTest {
  private BlogAssetService assets;
  private BlogAccessService access;
  private BlogAssetController controller;
  private MockHttpServletRequest request;

  @BeforeEach
  void setUp() {
    assets = mock(BlogAssetService.class);
    access = mock(BlogAccessService.class);
    controller = new BlogAssetController(assets, access);
    request = new MockHttpServletRequest();
  }

  @Test
  void everyAssetMutationRequiresAuthorBeforeCallingStorage() {
    when(access.requireAuthor(request)).thenThrow(new BlogException(401, "UNAUTHORIZED", "请先输入文章管理密码。"));
    ObjectNode body = new ObjectMapper().createObjectNode().put("name", "技术");
    assertThrows(BlogException.class, () -> controller.createTerm("categories", body, request));
    assertThrows(BlogException.class, () -> controller.renameTerm("tags", "id", body, request));
    assertThrows(BlogException.class, () -> controller.deleteTerm("tags", "id", request));
    assertThrows(BlogException.class, () -> controller.upload(new MockMultipartFile("file", new byte[]{1}), request));
    verifyNoInteractions(assets);
  }

  @Test
  void uploadUsesPasswordSessionSystemAuthorIdentity() {
    when(access.requireAuthor(request)).thenReturn(0);
    MockMultipartFile file = new MockMultipartFile("file", new byte[]{1});
    controller.upload(file, request);
    verify(assets).saveMedia(0, file);
  }

  @Test
  void taxonomyIsPublicAndMediaIsUncacheableWithNosniff() {
    controller.taxonomy();
    verify(assets).listTaxonomy();
    verifyNoInteractions(access);
    when(access.canAuthor(request)).thenReturn(false);
    when(assets.getMedia("id", false)).thenReturn(new BlogAssetService.MediaFile("image/png", new byte[]{1, 2}));
    ResponseEntity<byte[]> response = controller.media("id", request);
    assertEquals("no-store", response.getHeaders().getCacheControl());
    assertEquals("nosniff", response.getHeaders().getFirst("X-Content-Type-Options"));
    assertEquals("image/png", response.getHeaders().getContentType().toString());
    assertArrayEquals(new byte[]{1, 2}, response.getBody());
    verify(assets).getMedia("id", false);
  }
}
