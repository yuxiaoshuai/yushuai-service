CREATE TABLE IF NOT EXISTS `sys_user_wechat` (
  `id` int(11) NOT NULL AUTO_INCREMENT,
  `user_id` int(11) NOT NULL COMMENT '关联 sys_user.id',
  `app_id` varchar(64) NOT NULL COMMENT '微信开放平台 AppID',
  `openid` varchar(128) NOT NULL COMMENT '微信 openid',
  `unionid` varchar(128) DEFAULT NULL COMMENT '微信 unionid，可能为空',
  `nickname` varchar(100) NOT NULL DEFAULT '' COMMENT '微信昵称',
  `avatar_url` varchar(500) NOT NULL DEFAULT '' COMMENT '微信头像',
  `raw_json` text COMMENT '微信用户信息原始 JSON，可选',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wechat_app_openid` (`app_id`, `openid`),
  KEY `idx_wechat_unionid` (`unionid`),
  KEY `idx_wechat_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='微信开放平台用户身份表';
