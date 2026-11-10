package com.yushuai.yushuai_service.service.system;

import com.yushuai.yushuai_service.entity.system.User;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

@Service
public class LoginResultService {

  private final JwtService jwtService;

  public LoginResultService(JwtService jwtService) {
    this.jwtService = jwtService;
  }

  public Map<String, Object> buildLoginResult(User user) {
    return buildLoginResult(user, null);
  }

  public Map<String, Object> buildLoginResult(User user, Map<String, Object> extraMe) {
    Map<String, Object> resp = new HashMap<String, Object>();
    resp.put("token", createToken(user));
    resp.put("me", buildMe(user, extraMe));
    return resp;
  }

  public String createToken(User user) {
    return jwtService.generateToken(user);
  }

  public Map<String, Object> buildMe(User user, Map<String, Object> extraMe) {
    Map<String, Object> me = new HashMap<String, Object>();
    me.put("id", user.getId());
    me.put("userName", user.getUserName());
    me.put("phone", user.getPhone());
    me.put("email", user.getEmail());
    me.put("nickName", user.getNickName());
    me.put("avatarUrl", user.getAvatarUrl());
    me.put("registerSource", user.getRegisterSource());

    if (extraMe != null) {
      me.putAll(extraMe);
    }

    return me;
  }
}
