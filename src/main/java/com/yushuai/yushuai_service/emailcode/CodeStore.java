package com.yushuai.yushuai_service.emailcode;

/** 验证码存储边界：预占发送额度、消费验证码均须保证原子性。 */
public interface CodeStore {
    enum SendResult { ACCEPTED, TOO_FREQUENT, DAILY_LIMIT }

    /** 成功时同时保存验证码摘要、60 秒窗口及当日次数。 */
    SendResult reserve(String emailKey, String codeHash, String reservationId);

    /** 匹配成功后立即删除；连续输错达到上限也会使验证码失效。 */
    boolean consume(String emailKey, String codeHash);

    /** SMTP 失败时只删除本次验证码，不影响其他请求或已占用的发送额度。 */
    void invalidate(String emailKey, String reservationId);
}
