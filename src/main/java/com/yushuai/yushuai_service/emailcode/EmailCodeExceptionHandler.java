package com.yushuai.yushuai_service.emailcode;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 范围仅限验证码接口，统一响应且不回显异常或请求正文。 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {EmailCodeController.class, EmailLoginController.class})
public class EmailCodeExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(EmailCodeExceptionHandler.class);

    @ExceptionHandler(EmailCodeException.class)
    public ResponseEntity<EmailCodeResponse> business(EmailCodeException ex) {
        return ResponseEntity.status(ex.getStatus()).body(new EmailCodeResponse(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class,
            HttpMessageNotReadableException.class})
    public ResponseEntity<EmailCodeResponse> invalid(Exception ex) {
        String message = "请求参数格式不正确";
        if (ex instanceof MethodArgumentNotValidException validation
                && validation.getBindingResult().getFieldError() != null) {
            message = validation.getBindingResult().getFieldError().getDefaultMessage();
        }
        return ResponseEntity.badRequest().body(new EmailCodeResponse(400, message));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<EmailCodeResponse> unsupportedMediaType() {
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(new EmailCodeResponse(415, "请使用 JSON 格式提交请求"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<EmailCodeResponse> unexpected(Exception ex) {
        // 原始异常可能包含邮件正文/密码，因此只记录异常类型。
        log.error("验证码接口异常，错误类型={}", ex.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new EmailCodeResponse(500, "服务器内部错误，请稍后再试"));
    }
}
