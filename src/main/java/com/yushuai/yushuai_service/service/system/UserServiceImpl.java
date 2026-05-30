package com.yushuai.yushuai_service.service.system;

import com.yushuai.yushuai_service.service.system.UserService;
import org.springframework.stereotype.Service;

@Service
public class UserServiceImpl implements UserService {
  @Override
  public String login(String username, String password) {
    return "登录成功：" + username;
  }
}
