package com.yushuai.yushuai_service.service.ai;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.yushuai.yushuai_service.entity.ai.AiChatMessageEntity;
import com.yushuai.yushuai_service.mapper.ai.AiChatMessageMapper;
import com.yushuai.yushuai_service.mapper.ai.AiChatSessionMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.sql.Connection;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AiSessionHistoryTest {

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void retryReplaceAndClearPreserveOwnershipAndHistory(boolean reasoningColumn) throws Exception {
    JdbcDataSource db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE");
    try (Connection keepAlive = db.getConnection()) {
      JdbcTemplate jdbc = new JdbcTemplate(db);
      jdbc.execute("""
          CREATE TABLE ai_chat_session (id BIGINT PRIMARY KEY, project_id BIGINT, owner_key VARCHAR(128),
            title VARCHAR(80), is_deleted INT, create_time TIMESTAMP, update_time TIMESTAMP)
          """);
      jdbc.execute("""
          CREATE TABLE ai_chat_message (id BIGINT AUTO_INCREMENT PRIMARY KEY, project_id BIGINT, session_id BIGINT,
            owner_key VARCHAR(128), role VARCHAR(20), content TEXT, quoted_message_id BIGINT,
            quoted_content TEXT, is_deleted INT, create_time TIMESTAMP)
          """);
      if (reasoningColumn) jdbc.execute("ALTER TABLE ai_chat_message ADD COLUMN reasoning TEXT");
      jdbc.update("INSERT INTO ai_chat_session (id,project_id,owner_key,title,is_deleted) VALUES (1,2,'alice','chat',0)");
      AiSessionService sessions = sessionService(db);
      AiChatMessageEntity user = sessions.saveUserMessage("alice", 2L, 1L, "hello", null, null);
      assertEquals(user.getId(), sessions.requireLastTurn("alice", 1L, null, user.getId()).user().getId());
      sessions.saveAssistantReply("alice", user, "first", "reason one");
      assertThrows(IllegalArgumentException.class, () -> sessions.saveAssistantReply("alice", user, "duplicate", null));

      Long assistantId = sessions.listMessages("alice", 1L).get(1).getId();
      AiSessionService.LastTurn first = sessions.requireLastTurn("alice", 1L, assistantId, null);
      assertEquals(reasoningColumn ? "reason one" : null, first.assistant().getReasoning());
      assertEquals(reasoningColumn ? "reason one" : null, sessions.listMessages("alice", 1L).get(1).getReasoning());
      assertThrows(IllegalArgumentException.class, () -> sessions.requireLastTurn("bob", 1L, assistantId, null));
      assertThrows(IllegalArgumentException.class, () -> sessions.clearMessages("bob", 1L));
      sessions.replaceLastReply("alice", first, "second", null);
      assertThrows(IllegalArgumentException.class, () -> sessions.replaceLastReply("alice", first, "stale", null));
      var messages = sessions.listMessages("alice", 1L);
      assertEquals(2, messages.size());
      assertEquals(assistantId, messages.get(1).getId());
      assertEquals("second", messages.get(1).getContent());
      assertNull(messages.get(1).getReasoning());

      AiChatMessageEntity pending = sessions.saveUserMessage("alice", 2L, 1L, "again", null, null);
      assertThrows(IllegalArgumentException.class, () -> sessions.requireLastTurn("alice", 1L, assistantId, null));
      sessions.clearMessages("alice", 1L);
      sessions.clearMessages("alice", 1L);
      assertTrue(sessions.listMessages("alice", 1L).isEmpty());
      assertEquals("chat", sessions.requireActiveSession("alice", 1L).getTitle());
      assertThrows(IllegalArgumentException.class, () -> sessions.saveAssistantReply("alice", pending, "late", null));
    }
  }

  private AiSessionService sessionService(JdbcDataSource db) throws Exception {
    MybatisConfiguration configuration = new MybatisConfiguration();
    configuration.setMapUnderscoreToCamelCase(true);
    MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
    factory.setConfiguration(configuration);
    factory.setDataSource(db);
    factory.setTransactionFactory(new SpringManagedTransactionFactory());
    factory.afterPropertiesSet();
    configuration.addMapper(AiChatMessageMapper.class);
    configuration.addMapper(AiChatSessionMapper.class);
    SqlSessionTemplate template = new SqlSessionTemplate(factory.getObject());
    AiSessionService target = new AiSessionService(null, template.getMapper(AiChatMessageMapper.class), new JdbcTemplate(db));
    ReflectionTestUtils.setField(target, "baseMapper", template.getMapper(AiChatSessionMapper.class));
    ProxyFactory proxy = new ProxyFactory(target);
    proxy.setProxyTargetClass(true);
    proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(db), new AnnotationTransactionAttributeSource()));
    return (AiSessionService) proxy.getProxy();
  }
}
