package com.yushuai.yushuai_service;

import com.yushuai.yushuai_service.online.transport.OnlinePresenceCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.test.annotation.DirtiesContext;

import javax.sql.DataSource;
import jakarta.websocket.server.ServerContainer;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

// The default MOCK context has no JSR-356 ServerContainer. Use the real servlet
// lifecycle on a loopback random port, without occupying the developer's 9090.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.profiles.active=dev",
    "server.address=127.0.0.1",
    "yushuai.ai.schema-auto-init=false",
    "yushuai.blog.schema-auto-init=false",
    "spring.sql.init.mode=never"
})
// Release the embedded server and online-owned schedulers after this class.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class YuShuaiApplicationTests {

    // This is an application wiring smoke test, not a database migration test.
    // Keep real application beans, but make database access impossible here.
    @MockBean
    private DataSource dataSource;

    @Autowired
    private ServletWebServerApplicationContext context;

    @Test
    void contextLoads() throws SQLException {
        assertNotNull(context.getServletContext().getFilterRegistration("blogCorsFilter"));
        assertTrue(context.getServletContext().getFilterRegistration("blogCorsFilter")
                .getUrlPatternMappings().contains("/api/blog/*"));
        assertTrue(context.getWebServer().getPort() > 0);
        ServerContainer container = (ServerContainer) context.getServletContext()
                .getAttribute(ServerContainer.class.getName());
        assertNotNull(container, "The real servlet container must initialize WebSocket support");
        assertSame(container, context.getBean("onlineWebSocketContainer"));
        assertEquals(32768, container.getDefaultMaxTextMessageBufferSize());
        assertEquals(1, container.getDefaultMaxBinaryMessageBufferSize());
        assertEquals(OnlinePresenceCoordinator.SEND_TIMEOUT_MS, container.getDefaultAsyncSendTimeout());
        verify(dataSource, never()).getConnection();
        verify(dataSource, never()).getConnection(anyString(), anyString());
    }
}
