package com.yushuai.yushuai_service.service.blog;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import jakarta.servlet.http.Cookie;

import static org.junit.jupiter.api.Assertions.*;

class BlogAccessServiceTest {
    private static final String PASSWORD = "independent-blog-access-test-password";
    private static final String HASH = new BCryptPasswordEncoder(4).encode(PASSWORD);
    private BlogSessionService sessions;
    private BlogAccessService access;

    @BeforeEach
    void setUp() {
        sessions = new BlogSessionService(HASH);
        access = new BlogAccessService(sessions);
    }

    @Test
    void websiteIdentityAndAuthorizationHeaderCannotGrantBlogAccess() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("userId", 17);
        request.addHeader("Authorization", "Bearer website-account-token");
        assertFalse(access.canAuthor(request));
        BlogException failure = assertThrows(BlogException.class, () -> access.requireAuthor(request));
        assertEquals(401, failure.getStatus());
        assertEquals("UNAUTHORIZED", failure.getCode());
    }

    @Test
    void onlyPasswordSessionGrantsTheSystemAuthorIdentity() {
        MockHttpServletRequest request = login();
        assertTrue(access.canAuthor(request));
        assertEquals(0, access.requireAuthor(request).intValue());
    }

    @Test
    void forgedCookiesAreRejected() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("BLOG_ADMIN_SESSION", "unissued-session-token"));
        assertFalse(access.canAuthor(request));
        assertEquals(401, assertThrows(BlogException.class, () -> access.requireAuthor(request)).getStatus());
    }

    @Test
    void logoutRevokesAccessForTheSameCookie() {
        MockHttpServletRequest request = login();
        sessions.logout(request, new MockHttpServletResponse());
        assertFalse(access.canAuthor(request));
        assertEquals(401, assertThrows(BlogException.class, () -> access.requireAuthor(request)).getStatus());
    }

    @Test
    void passwordConfigurationIsExposedWithoutGrantingAccess() {
        assertTrue(access.passwordConfigured());
        BlogAccessService unconfigured = new BlogAccessService(new BlogSessionService(""));
        assertFalse(unconfigured.passwordConfigured());
        assertFalse(unconfigured.canAuthor(new MockHttpServletRequest()));
    }

    private MockHttpServletRequest login() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        sessions.login(PASSWORD, request, response);
        String header = response.getHeader("Set-Cookie");
        assertNotNull(header);
        String[] cookie = header.split(";", 2)[0].split("=", 2);
        assertEquals("BLOG_ADMIN_SESSION", cookie[0]);
        request.setCookies(new Cookie(cookie[0], cookie[1]));
        return request;
    }
}