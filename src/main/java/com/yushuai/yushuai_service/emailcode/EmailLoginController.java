package com.yushuai.yushuai_service.emailcode;

import com.yushuai.yushuai_service.service.system.EmailLoginService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping(value = "/api/auth/email-login", produces = MediaType.APPLICATION_JSON_VALUE)
public class EmailLoginController {
    private final EmailLoginService service;

    public EmailLoginController(EmailLoginService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> login(
            @Valid @RequestBody EmailCodeController.VerifyRequest request,
            HttpServletRequest servletRequest) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.login(request.getEmail(), request.getCode(), servletRequest.getRemoteAddr()));
    }
}
