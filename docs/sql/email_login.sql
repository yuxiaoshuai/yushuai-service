-- Run this additive migration BEFORE deploying the User.email application change.
-- No accounts are created, removed, or automatically bound by this script.
SET @email_column_exists := (
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'sys_user'
    AND column_name = 'email'
);

SET @email_column_sql := IF(
  @email_column_exists = 0,
  'ALTER TABLE `sys_user` ADD COLUMN `email` varchar(254) CHARACTER SET ascii COLLATE ascii_general_ci DEFAULT NULL COMMENT ''管理员绑定的登录邮箱'' AFTER `phone`',
  'SELECT ''email already exists'''
);
PREPARE email_column_stmt FROM @email_column_sql;
EXECUTE email_column_stmt;
DEALLOCATE PREPARE email_column_stmt;

-- If a pre-existing email column contains duplicates, resolve them through a
-- trusted account review before creating the index. Never silently merge users.
SET @email_index_exists := (
  SELECT COUNT(1)
  FROM information_schema.statistics
  WHERE table_schema = DATABASE()
    AND table_name = 'sys_user'
    AND index_name = 'uk_sys_user_email'
);

SET @email_index_sql := IF(
  @email_index_exists = 0,
  'ALTER TABLE `sys_user` ADD UNIQUE INDEX `uk_sys_user_email` (`email`)',
  'SELECT ''uk_sys_user_email already exists'''
);
PREPARE email_index_stmt FROM @email_index_sql;
EXECUTE email_index_stmt;
DEALLOCATE PREPARE email_index_stmt;

-- Trusted administrator binding EXAMPLE ONLY. Replace named parameters in your
-- DB client's parameterized statement after confirming the account and mailbox.
-- Keep unbound accounts as NULL, not an empty string; use lowercase ASCII email.
-- UPDATE sys_user SET email = LOWER(TRIM(:email))
-- WHERE id = :existing_user_id AND status = 1 AND is_deleted = 0;
-- SELECT id, email FROM sys_user WHERE id = :existing_user_id;
