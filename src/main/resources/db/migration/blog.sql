-- Additive and idempotent. Run manually when the runtime DB account cannot create tables.
CREATE TABLE IF NOT EXISTS blog_write_lock (
  id INT PRIMARY KEY
) ENGINE=InnoDB;
INSERT IGNORE INTO blog_write_lock (id) VALUES (1);

CREATE TABLE IF NOT EXISTS blog_article (
  id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  owner_id INT NOT NULL,
  working_json LONGTEXT NOT NULL,
  published_json LONGTEXT NULL,
  version INT NOT NULL,
  created_at VARCHAR(30) NOT NULL,
  updated_at VARCHAR(30) NOT NULL,
  first_published_at VARCHAR(30) NULL,
  deleted_at VARCHAR(30) NULL,
  pinned BOOLEAN NOT NULL DEFAULT FALSE,
  KEY idx_blog_updated (deleted_at, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS blog_term (
  id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  kind VARCHAR(16) NOT NULL,
  name VARCHAR(80) NOT NULL,
  UNIQUE KEY uk_blog_term_name (kind, name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS blog_media (
  id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  owner_id INT NOT NULL,
  mime_type VARCHAR(32) NOT NULL,
  width INT NOT NULL,
  height INT NOT NULL,
  data LONGBLOB NOT NULL,
  created_at VARCHAR(30) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
