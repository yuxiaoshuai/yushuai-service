package com.yushuai.yushuai_service.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

@Component
public class AiSchemaInitializer implements InitializingBean {

  private static final Logger log = LoggerFactory.getLogger(AiSchemaInitializer.class);

  private static final String CREATE_AI_PROJECT = "CREATE TABLE IF NOT EXISTS ai_project ("
      + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
      + "owner_key VARCHAR(128) NOT NULL,"
      + "name VARCHAR(80) NOT NULL,"
      + "memory_summary MEDIUMTEXT NULL,"
      + "is_deleted TINYINT NOT NULL DEFAULT 0,"
      + "create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
      + "update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
      + "KEY idx_owner_deleted (owner_key, is_deleted)"
      + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

  private static final String CREATE_AI_CHAT_SESSION = "CREATE TABLE IF NOT EXISTS ai_chat_session ("
      + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
      + "project_id BIGINT NOT NULL,"
      + "owner_key VARCHAR(128) NOT NULL,"
      + "title VARCHAR(80) NOT NULL,"
      + "is_deleted TINYINT NOT NULL DEFAULT 0,"
      + "create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
      + "update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
      + "KEY idx_project_deleted (project_id, is_deleted),"
      + "KEY idx_owner_deleted (owner_key, is_deleted)"
      + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

  private static final String CREATE_AI_CHAT_MESSAGE = "CREATE TABLE IF NOT EXISTS ai_chat_message ("
      + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
      + "project_id BIGINT NOT NULL,"
      + "session_id BIGINT NOT NULL,"
      + "owner_key VARCHAR(128) NOT NULL,"
      + "role VARCHAR(20) NOT NULL,"
      + "content MEDIUMTEXT NOT NULL,"
      + "quoted_message_id BIGINT NULL,"
      + "quoted_content MEDIUMTEXT NULL,"
      + "is_deleted TINYINT NOT NULL DEFAULT 0,"
      + "create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
      + "KEY idx_session_time (session_id, create_time),"
      + "KEY idx_project_time (project_id, create_time),"
      + "KEY idx_owner_deleted (owner_key, is_deleted)"
      + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

  private final DataSource dataSource;
  private final boolean enabled;

  public AiSchemaInitializer(DataSource dataSource,
                             @Value("${yushuai.ai.schema-auto-init:true}") boolean enabled) {
    this.dataSource = dataSource;
    this.enabled = enabled;
  }

  @Override
  public void afterPropertiesSet() {
    if (!enabled) {
      return;
    }
    try (Connection connection = dataSource.getConnection()) {
      execute(connection, CREATE_AI_PROJECT);
      execute(connection, CREATE_AI_CHAT_SESSION);
      execute(connection, CREATE_AI_CHAT_MESSAGE);
      ensureAiProjectColumns(connection);
      ensureAiChatSessionColumns(connection);
      ensureAiChatMessageColumns(connection);
      log.info("AI chat schema is ready");
    } catch (SQLException ex) {
      log.error("Failed to initialize AI chat schema", ex);
    }
  }

  private void ensureAiProjectColumns(Connection connection) throws SQLException {
    ensureColumn(connection, "ai_project", "owner_key",
        "ALTER TABLE ai_project ADD COLUMN owner_key VARCHAR(128) NOT NULL DEFAULT '' AFTER id");
    ensureColumn(connection, "ai_project", "name",
        "ALTER TABLE ai_project ADD COLUMN name VARCHAR(80) NOT NULL DEFAULT '' AFTER owner_key");
    ensureColumn(connection, "ai_project", "memory_summary",
        "ALTER TABLE ai_project ADD COLUMN memory_summary MEDIUMTEXT NULL AFTER name");
    ensureColumn(connection, "ai_project", "is_deleted",
        "ALTER TABLE ai_project ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0 AFTER memory_summary");
    ensureColumn(connection, "ai_project", "create_time",
        "ALTER TABLE ai_project ADD COLUMN create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP AFTER is_deleted");
    ensureColumn(connection, "ai_project", "update_time",
        "ALTER TABLE ai_project ADD COLUMN update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER create_time");
  }

  private void ensureAiChatSessionColumns(Connection connection) throws SQLException {
    ensureColumn(connection, "ai_chat_session", "project_id",
        "ALTER TABLE ai_chat_session ADD COLUMN project_id BIGINT NOT NULL DEFAULT 0 AFTER id");
    ensureColumn(connection, "ai_chat_session", "owner_key",
        "ALTER TABLE ai_chat_session ADD COLUMN owner_key VARCHAR(128) NOT NULL DEFAULT '' AFTER project_id");
    ensureColumn(connection, "ai_chat_session", "title",
        "ALTER TABLE ai_chat_session ADD COLUMN title VARCHAR(80) NOT NULL DEFAULT '' AFTER owner_key");
    ensureColumn(connection, "ai_chat_session", "is_deleted",
        "ALTER TABLE ai_chat_session ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0 AFTER title");
    ensureColumn(connection, "ai_chat_session", "create_time",
        "ALTER TABLE ai_chat_session ADD COLUMN create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP AFTER is_deleted");
    ensureColumn(connection, "ai_chat_session", "update_time",
        "ALTER TABLE ai_chat_session ADD COLUMN update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER create_time");
  }

  private void ensureAiChatMessageColumns(Connection connection) throws SQLException {
    ensureColumn(connection, "ai_chat_message", "project_id",
        "ALTER TABLE ai_chat_message ADD COLUMN project_id BIGINT NOT NULL DEFAULT 0 AFTER id");
    ensureColumn(connection, "ai_chat_message", "session_id",
        "ALTER TABLE ai_chat_message ADD COLUMN session_id BIGINT NOT NULL DEFAULT 0 AFTER project_id");
    ensureColumn(connection, "ai_chat_message", "owner_key",
        "ALTER TABLE ai_chat_message ADD COLUMN owner_key VARCHAR(128) NOT NULL DEFAULT '' AFTER session_id");
    ensureColumn(connection, "ai_chat_message", "role",
        "ALTER TABLE ai_chat_message ADD COLUMN role VARCHAR(20) NOT NULL DEFAULT '' AFTER owner_key");
    ensureColumn(connection, "ai_chat_message", "content",
        "ALTER TABLE ai_chat_message ADD COLUMN content MEDIUMTEXT NOT NULL AFTER role");
    ensureColumn(connection, "ai_chat_message", "quoted_message_id",
        "ALTER TABLE ai_chat_message ADD COLUMN quoted_message_id BIGINT NULL AFTER content");
    ensureColumn(connection, "ai_chat_message", "quoted_content",
        "ALTER TABLE ai_chat_message ADD COLUMN quoted_content MEDIUMTEXT NULL AFTER quoted_message_id");
    ensureColumn(connection, "ai_chat_message", "is_deleted",
        "ALTER TABLE ai_chat_message ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0 AFTER quoted_content");
    ensureColumn(connection, "ai_chat_message", "create_time",
        "ALTER TABLE ai_chat_message ADD COLUMN create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP AFTER is_deleted");
  }

  private void ensureColumn(Connection connection, String tableName, String columnName, String alterSql)
      throws SQLException {
    if (!columnExists(connection, tableName, columnName)) {
      execute(connection, alterSql);
      log.info("Added missing column {}.{}", tableName, columnName);
    }
  }

  private boolean columnExists(Connection connection, String tableName, String columnName) throws SQLException {
    DatabaseMetaData metaData = connection.getMetaData();
    if (columnExists(metaData, connection.getCatalog(), tableName, columnName)) {
      return true;
    }
    return columnExists(metaData, null, tableName, columnName);
  }

  private boolean columnExists(DatabaseMetaData metaData, String catalog, String tableName, String columnName)
      throws SQLException {
    try (ResultSet columns = metaData.getColumns(catalog, null, tableName, columnName)) {
      return columns.next();
    }
  }

  private void execute(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
