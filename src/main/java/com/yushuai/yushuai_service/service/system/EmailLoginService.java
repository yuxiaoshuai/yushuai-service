package com.yushuai.yushuai_service.service.system;

import com.yushuai.yushuai_service.emailcode.EmailCodeException;
import com.yushuai.yushuai_service.emailcode.EmailCodeService;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.mapper.system.SysUserMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Redeems an email code for an existing account; this flow never creates users. */
@Service
public class EmailLoginService {
    private final EmailCodeService emailCodes;
    private final SysUserMapper users;
    private final LoginResultService loginResults;

    public EmailLoginService(EmailCodeService emailCodes, SysUserMapper users, LoginResultService loginResults) {
        this.emailCodes = emailCodes;
        this.users = users;
        this.loginResults = loginResults;
    }

    @Transactional
    public Map<String, Object> login(String email, String code, String clientIp) {
        // Prove mailbox ownership before disclosing whether an account is bound.
        // Redis/memory consumption is intentionally not restored on a later DB failure.
        emailCodes.verify(email, code);
        String recipient = email.toLowerCase(Locale.ROOT);
        User user = users.selectByEmailForUpdate(recipient);
        if (user == null) {
            throw new EmailCodeException(HttpStatus.BAD_REQUEST, 40003, "该邮箱尚未绑定账号，请联系管理员");
        }
        if (!Integer.valueOf(1).equals(user.getStatus()) || Integer.valueOf(1).equals(user.getIsDeleted())) {
            throw new EmailCodeException(HttpStatus.FORBIDDEN, 40301, "账号已被禁用");
        }

        // The row lock keeps email binding and account status stable until commit.
        user.setLastLoginTime(LocalDateTime.now());
        user.setLastLoginIp(clientIp);
        if (users.updateById(user) != 1) {
            throw new EmailCodeException(HttpStatus.SERVICE_UNAVAILABLE, 50303, "登录信息保存失败，请稍后重试");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", 0);
        result.put("msg", "ok");
        result.putAll(loginResults.buildLoginResult(user));
        return result;
    }
}
