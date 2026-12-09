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
      + "reasoning MEDIUMTEXT NULL,"
      + "quoted_message_id BIGINT NULL,"
      + "quoted_content MEDIUMTEXT NULL,"
      + "is_deleted TINYINT NOT NULL DEFAULT 0,"
      + "create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
      + "KEY idx_session_time (session_id, create_time),"
      + "KEY idx_project_time (project_id, create_time),"
      + "KEY idx_owner_deleted (owner_key, is_deleted)"
      + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

  private static final String CREATE_AI_MODEL3D_JOB = "CREATE TABLE IF NOT EXISTS ai_model3d_job ("
      + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
      + "job_id VARCHAR(64) NOT NULL,"
      + "owner_key VARCHAR(128) NOT NULL,"
      + "project_id BIGINT NOT NULL,"
      + "session_id BIGINT NOT NULL,"
      + "prompt MEDIUMTEXT NOT NULL,"
      + "status VARCHAR(32) NOT NULL,"
      + "percent INT NOT NULL DEFAULT 0,"
      + "seq INT NOT NULL DEFAULT 0,"
      + "plan_json MEDIUMTEXT NULL,"
      + "preview_image_url VARCHAR(512) NULL,"
      + "preview_model_url VARCHAR(512) NULL,"
      + "final_model_url VARCHAR(512) NULL,"
      + "error_message VARCHAR(500) NULL,"
      + "is_deleted TINYINT NOT NULL DEFAULT 0,"
      + "create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
      + "update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,"
      + "UNIQUE KEY uk_job_id (job_id),"
      + "KEY idx_owner_deleted (owner_key, is_deleted),"
      + "KEY idx_project_session (project_id, session_id)"
      + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

  private static final String CREATE_AI_MODEL3D_JOB_EVENT = "CREATE TABLE IF NOT EXISTS ai_model3d_job_event ("
      + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
      + "job_id VARCHAR(64) NOT NULL,"
      + "owner_key VARCHAR(128) NOT NULL,"
      + "seq INT NOT NULL,"
      + "type VARCHAR(64) NOT NULL,"
      + "status VARCHAR(32) NOT NULL,"
      + "percent INT NOT NULL DEFAULT 0,"
      + "message VARCHAR(300) NULL,"
      + "payload_json MEDIUMTEXT NULL,"
      + "create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,"
      + "KEY idx_job_seq (job_id, seq),"
      + "KEY idx_owner_job (owner_key, job_id)"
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
      execute(connection, CREATE_AI_MODEL3D_JOB);
      execute(connection, CREATE_AI_MODEL3D_JOB_EVENT);
      ensureAiProjectColumns(connection);
      ensureAiChatSessionColumns(connection);
      ensureAiChatMessageColumns(connection);
      ensureAiModel3dJobColumns(connection);
      ensureAiModel3dJobEventColumns(connection);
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
    ensureColumn(connection, "ai_chat_message", "reasoning",
        "ALTER TABLE ai_chat_message ADD COLUMN reasoning MEDIUMTEXT NULL AFTER content");
    ensureColumn(connection, "ai_chat_message", "quoted_message_id",
        "ALTER TABLE ai_chat_message ADD COLUMN quoted_message_id BIGINT NULL AFTER content");
    ensureColumn(connection, "ai_chat_message", "quoted_content",
        "ALTER TABLE ai_chat_message ADD COLUMN quoted_content MEDIUMTEXT NULL AFTER quoted_message_id");
    ensureColumn(connection, "ai_chat_message", "is_deleted",
        "ALTER TABLE ai_chat_message ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0 AFTER quoted_content");
    ensureColumn(connection, "ai_chat_message", "create_time",
        "ALTER TABLE ai_chat_message ADD COLUMN create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP AFTER is_deleted");
  }

  private void ensureAiModel3dJobColumns(Connection connection) throws SQLException {
    ensureColumn(connection, "ai_model3d_job", "job_id",
        "ALTER TABLE ai_model3d_job ADD COLUMN job_id VARCHAR(64) NOT NULL DEFAULT '' AFTER id");
    ensureColumn(connection, "ai_model3d_job", "owner_key",
        "ALTER TABLE ai_model3d_job ADD COLUMN owner_key VARCHAR(128) NOT NULL DEFAULT '' AFTER job_id");
    ensureColumn(connection, "ai_model3d_job", "project_id",
        "ALTER TABLE ai_model3d_job ADD COLUMN project_id BIGINT NOT NULL DEFAULT 0 AFTER owner_key");
    ensureColumn(connection, "ai_model3d_job", "session_id",
        "ALTER TABLE ai_model3d_job ADD COLUMN session_id BIGINT NOT NULL DEFAULT 0 AFTER project_id");
    ensureColumn(connection, "ai_model3d_job", "prompt",
        "ALTER TABLE ai_model3d_job ADD COLUMN prompt MEDIUMTEXT NOT NULL AFTER session_id");
    ensureColumn(connection, "ai_model3d_job", "status",
        "ALTER TABLE ai_model3d_job ADD COLUMN status VARCHAR(32) NOT NULL DEFAULT 'created' AFTER prompt");
    ensureColumn(connection, "ai_model3d_job", "percent",
        "ALTER TABLE ai_model3d_job ADD COLUMN percent INT NOT NULL DEFAULT 0 AFTER status");
    ensureColumn(connection, "ai_model3d_job", "seq",
        "ALTER TABLE ai_model3d_job ADD COLUMN seq INT NOT NULL DEFAULT 0 AFTER percent");
    ensureColumn(connection, "ai_model3d_job", "plan_json",
        "ALTER TABLE ai_model3d_job ADD COLUMN plan_json MEDIUMTEXT NULL AFTER seq");
    ensureColumn(connection, "ai_model3d_job", "preview_image_url",
        "ALTER TABLE ai_model3d_job ADD COLUMN preview_image_url VARCHAR(512) NULL AFTER plan_json");
    ensureColumn(connection, "ai_model3d_job", "preview_model_url",
        "ALTER TABLE ai_model3d_job ADD COLUMN preview_model_url VARCHAR(512) NULL AFTER preview_image_url");
    ensureColumn(connection, "ai_model3d_job", "final_model_url",
        "ALTER TABLE ai_model3d_job ADD COLUMN final_model_url VARCHAR(512) NULL AFTER preview_model_url");
    ensureColumn(connection, "ai_model3d_job", "error_message",
        "ALTER TABLE ai_model3d_job ADD COLUMN error_message VARCHAR(500) NULL AFTER final_model_url");
    ensureColumn(connection, "ai_model3d_job", "is_deleted",
        "ALTER TABLE ai_model3d_job ADD COLUMN is_deleted TINYINT NOT NULL DEFAULT 0 AFTER error_message");
    ensureColumn(connection, "ai_model3d_job", "create_time",
        "ALTER TABLE ai_model3d_job ADD COLUMN create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP AFTER is_deleted");
    ensureColumn(connection, "ai_model3d_job", "update_time",
        "ALTER TABLE ai_model3d_job ADD COLUMN update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER create_time");
  }

  private void ensureAiModel3dJobEventColumns(Connection connection) throws SQLException {
    ensureColumn(connection, "ai_model3d_job_event", "job_id",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN job_id VARCHAR(64) NOT NULL DEFAULT '' AFTER id");
    ensureColumn(connection, "ai_model3d_job_event", "owner_key",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN owner_key VARCHAR(128) NOT NULL DEFAULT '' AFTER job_id");
    ensureColumn(connection, "ai_model3d_job_event", "seq",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN seq INT NOT NULL DEFAULT 0 AFTER owner_key");
    ensureColumn(connection, "ai_model3d_job_event", "type",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN type VARCHAR(64) NOT NULL DEFAULT 'progress' AFTER seq");
    ensureColumn(connection, "ai_model3d_job_event", "status",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN status VARCHAR(32) NOT NULL DEFAULT 'running' AFTER type");
    ensureColumn(connection, "ai_model3d_job_event", "percent",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN percent INT NOT NULL DEFAULT 0 AFTER status");
    ensureColumn(connection, "ai_model3d_job_event", "message",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN message VARCHAR(300) NULL AFTER percent");
    ensureColumn(connection, "ai_model3d_job_event", "payload_json",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN payload_json MEDIUMTEXT NULL AFTER message");
    ensureColumn(connection, "ai_model3d_job_event", "create_time",
        "ALTER TABLE ai_model3d_job_event ADD COLUMN create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP AFTER payload_json");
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
