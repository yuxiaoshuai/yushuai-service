package com.yushuai.yushuai_service.controller.system;

import com.yushuai.yushuai_service.dto.auth.CaptchaResp;
import com.yushuai.yushuai_service.dto.auth.ChangePasswordReq;
import com.yushuai.yushuai_service.dto.auth.LoginReq;
import com.yushuai.yushuai_service.dto.auth.RegisterReq;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.service.system.CaptchaService;
import com.yushuai.yushuai_service.service.system.LoginResultService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class LoginController {

  private final CaptchaService captchaService;
  private final SysUserService sysUserService;
  private final LoginResultService loginResultService;
  private final PasswordEncoder passwordEncoder;

  public LoginController(CaptchaService captchaService,
                         SysUserService sysUserService,
                         LoginResultService loginResultService,
                         PasswordEncoder passwordEncoder) {
    this.captchaService = captchaService;
    this.sysUserService = sysUserService;
    this.loginResultService = loginResultService;
    this.passwordEncoder = passwordEncoder;
  }

  @GetMapping("/captcha")
  public CaptchaResp captcha() {
    return captchaService.generate();
  }

  @PostMapping("/login")
  public ResponseEntity<?> login(@RequestBody LoginReq req, HttpServletRequest request) {
    String phone = req == null ? null : firstNotBlank(req.getPhone(), req.getUserName());
    ResponseEntity<?> validation = validatePhonePasswordCaptcha(phone, req == null ? null : req.getPassword(),
        req == null ? null : req.getCaptchaId(), req == null ? null : req.getCaptchaCode());
    if (validation != null) {
      return validation;
    }

    User user = findByPhoneCompatible(phone);
    if (user == null) {
      return ResponseEntity.badRequest().body(error("手机号或密码错误"));
    }
    if (!Integer.valueOf(1).equals(user.getStatus()) || Integer.valueOf(1).equals(user.getIsDeleted())) {
      return ResponseEntity.badRequest().body(error("账号已被禁用"));
    }

    if (isBlank(user.getPasswordHash())) {
      user.setPasswordHash(passwordEncoder.encode(req.getPassword()));
    } else if (!passwordEncoder.matches(req.getPassword(), user.getPasswordHash())) {
      return ResponseEntity.badRequest().body(error("手机号或密码错误"));
    }

    if (isBlank(user.getPhone())) {
      user.setPhone(phone);
    }
    if (isBlank(user.getRegisterSource())) {
      user.setRegisterSource("phone_password");
    }
    user.setLastLoginTime(LocalDateTime.now());
    user.setLastLoginIp(getClientIp(request));
    sysUserService.updateById(user);

    return ResponseEntity.ok(loginResultService.buildLoginResult(user));
  }

  @PostMapping("/register")
  public ResponseEntity<?> register(@RequestBody RegisterReq req, HttpServletRequest request) {
    String phone = req == null ? null : req.getPhone();
    ResponseEntity<?> validation = validatePhonePasswordCaptcha(phone, req == null ? null : req.getPassword(),
        req == null ? null : req.getCaptchaId(), req == null ? null : req.getCaptchaCode());
    if (validation != null) {
      return validation;
    }

    if (findByPhoneCompatible(phone) != null) {
      return ResponseEntity.badRequest().body(error("手机号已注册"));
    }

    User user = new User();
    user.setUserName(phone);
    user.setPhone(phone);
    user.setPasswordHash(passwordEncoder.encode(req.getPassword()));
    user.setNickName("用户" + phone.substring(phone.length() - 4));
    user.setAvatarUrl("");
    user.setStatus(1);
    user.setIsDeleted(0);
    user.setRegisterSource("phone_password");
    user.setLastLoginTime(LocalDateTime.now());
    user.setLastLoginIp(getClientIp(request));
    sysUserService.save(user);

    return ResponseEntity.ok(loginResultService.buildLoginResult(user));
  }

  @PostMapping("/change-password")
  public ResponseEntity<?> changePassword(@RequestBody ChangePasswordReq req, HttpServletRequest request) {
    Integer userId = (Integer) request.getAttribute("userId");
    if (userId == null) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error("未登录"));
    }
    if (req == null || isBlank(req.getOldPassword()) || isBlank(req.getNewPassword())) {
      return ResponseEntity.badRequest().body(error("参数不完整"));
    }
    if (req.getNewPassword().length() < 8) {
      return ResponseEntity.badRequest().body(error("密码长度不能少于8位"));
    }

    User user = sysUserService.getById(userId);
    if (!canLogin(user)) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error("未登录"));
    }
    if (isBlank(user.getPasswordHash()) || !passwordEncoder.matches(req.getOldPassword(), user.getPasswordHash())) {
      return ResponseEntity.badRequest().body(error("旧密码错误"));
    }

    user.setPasswordHash(passwordEncoder.encode(req.getNewPassword()));
    user.setUpdateTime(LocalDateTime.now());
    sysUserService.updateById(user);

    Map<String, String> body = new HashMap<String, String>();
    body.put("message", "密码修改成功");
    return ResponseEntity.ok(body);
  }

  @GetMapping("/me")
  public ResponseEntity<?> me(HttpServletRequest request) {
    Integer userId = (Integer) request.getAttribute("userId");
    if (userId == null) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error("未登录"));
    }
    User user = sysUserService.getById(userId);
    if (!canLogin(user)) {
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error("未登录"));
    }
    return ResponseEntity.ok(loginResultService.buildMe(user, null));
  }

  private ResponseEntity<?> validatePhonePasswordCaptcha(String phone, String password, String captchaId, String captchaCode) {
    if (isBlank(phone) || isBlank(password) || isBlank(captchaId) || isBlank(captchaCode)) {
      return ResponseEntity.badRequest().body(error("参数不完整"));
    }
    if (!phone.matches("^1\\d{10}$")) {
      return ResponseEntity.badRequest().body(error("手机号格式不正确"));
    }
    if (password.length() < 8) {
      return ResponseEntity.badRequest().body(error("密码长度不能少于8位"));
    }
    if (!captchaService.verify(captchaId, captchaCode)) {
      return ResponseEntity.badRequest().body(error("验证码错误或已过期"));
    }
    return null;
  }

  private User findByPhoneCompatible(String phone) {
    User user = sysUserService.lambdaQuery()
        .eq(User::getPhone, phone)
        .last("limit 1")
        .one();
    if (user != null) {
      return user;
    }
    return sysUserService.lambdaQuery()
        .eq(User::getUserName, phone)
        .last("limit 1")
        .one();
  }

  private boolean canLogin(User user) {
    return user != null && Integer.valueOf(1).equals(user.getStatus()) && !Integer.valueOf(1).equals(user.getIsDeleted());
  }

  private Map<String, String> error(String message) {
    Map<String, String> body = new HashMap<String, String>();
    body.put("message", message);
    return body;
  }

  private String firstNotBlank(String first, String second) {
    return isBlank(first) ? second : first;
  }

  private boolean isBlank(String s) {
    return s == null || s.trim().length() == 0;
  }

  private String getClientIp(HttpServletRequest request) {
    String forwardedFor = request.getHeader("X-Forwarded-For");
    if (!isBlank(forwardedFor)) {
      return forwardedFor.split(",")[0].trim();
    }
    String realIp = request.getHeader("X-Real-IP");
    if (!isBlank(realIp)) {
      return realIp.trim();
    }
    return request.getRemoteAddr();
  }
}
