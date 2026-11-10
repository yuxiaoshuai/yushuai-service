package com.yushuai.yushuai_service.emailcode;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/auth/email-code", produces = MediaType.APPLICATION_JSON_VALUE)
public class EmailCodeController {
    private final EmailCodeService service;

    public EmailCodeController(EmailCodeService service) {
        this.service = service;
    }

    @PostMapping
    public EmailCodeResponse send(@Valid @RequestBody SendRequest request) {
        service.send(request.getEmail());
        return EmailCodeResponse.ok();
    }

    @PostMapping("/verify")
    public EmailCodeResponse verify(@Valid @RequestBody VerifyRequest request) {
        service.verify(request.getEmail(), request.getCode());
        return EmailCodeResponse.ok();
    }

    /** 仅接受可投递的普通邮箱；拒绝换行、显示名和本地域名。 */
    public static class SendRequest {
        @NotBlank(message = "邮箱格式不正确")
        @Size(max = 254, message = "邮箱格式不正确")
        @Email(message = "邮箱格式不正确")
        @Pattern(regexp = EmailCodeService.EMAIL_PATTERN,
                message = "邮箱格式不正确")
        private String email;

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }
    }

    /** 不生成 toString，避免请求验证码被意外写入日志。 */
    public static class VerifyRequest extends SendRequest {
        @NotBlank(message = "验证码必须为6位数字")
        @Pattern(regexp = "^[0-9]{6}$", message = "验证码必须为6位数字")
        private String code;

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }
    }
}
