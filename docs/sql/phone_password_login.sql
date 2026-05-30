SET @column_exists := (
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'sys_user'
    AND column_name = 'password_hash'
);

SET @sql := IF(
  @column_exists = 0,
  'ALTER TABLE `sys_user` ADD COLUMN `password_hash` varchar(255) DEFAULT NULL COMMENT ''BCrypt密码哈希'' AFTER `phone`',
  'SELECT ''password_hash already exists'''
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

ALTER TABLE `sys_user`
  MODIFY COLUMN `register_source` varchar(30) NOT NULL DEFAULT 'phone_password' COMMENT '注册来源：phone_password-手机号密码';
