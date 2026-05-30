CREATE TABLE IF NOT EXISTS ai_project (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  owner_key VARCHAR(128) NOT NULL COMMENT '客户端唯一标识',
  name VARCHAR(80) NOT NULL COMMENT '项目名称',
  memory_summary MEDIUMTEXT NULL COMMENT '项目共享记忆摘要',
  is_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '是否删除',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_owner_deleted (owner_key, is_deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI项目';

CREATE TABLE IF NOT EXISTS ai_chat_session (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL COMMENT '项目ID',
  owner_key VARCHAR(128) NOT NULL COMMENT '客户端唯一标识',
  title VARCHAR(80) NOT NULL COMMENT '会话名称',
  is_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '是否删除',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project_deleted (project_id, is_deleted),
  KEY idx_owner_deleted (owner_key, is_deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI会话';

CREATE TABLE IF NOT EXISTS ai_chat_message (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL COMMENT '项目ID',
  session_id BIGINT NOT NULL COMMENT '会话ID',
  owner_key VARCHAR(128) NOT NULL COMMENT '客户端唯一标识',
  role VARCHAR(20) NOT NULL COMMENT '角色：user/assistant/system',
  content MEDIUMTEXT NOT NULL COMMENT '消息内容',
  quoted_message_id BIGINT NULL COMMENT '引用的消息ID',
  quoted_content MEDIUMTEXT NULL COMMENT '引用内容',
  is_deleted TINYINT NOT NULL DEFAULT 0 COMMENT '是否删除',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_session_time (session_id, create_time),
  KEY idx_project_time (project_id, create_time),
  KEY idx_owner_deleted (owner_key, is_deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI聊天消息';
