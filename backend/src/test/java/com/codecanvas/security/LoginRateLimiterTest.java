package com.codecanvas.security;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 登录限速：失败次数超阈值后拒绝，成功登录清零。 */
class LoginRateLimiterTest {

    @Test
    @DisplayName("同一 IP+用户连续失败超阈值后被拒")
    void blocksAfterRepeatedFailures() {
        LoginRateLimiter limiter = new LoginRateLimiter(3, 20, 60);

        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.allowed("1.2.3.4", "alice"), "第 " + (i + 1) + " 次应仍允许尝试");
            limiter.recordFailure("1.2.3.4", "alice");
        }
        assertFalse(limiter.allowed("1.2.3.4", "alice"), "超过阈值必须拒绝");
        assertTrue(limiter.allowed("1.2.3.4", "bob"), "换用户名不应被单账号阈值挡住");
        assertTrue(limiter.allowed("5.6.7.8", "alice"), "换 IP 不应被单账号阈值挡住");
    }

    @Test
    @DisplayName("登录成功后清空失败计数")
    void successResetsCounter() {
        LoginRateLimiter limiter = new LoginRateLimiter(2, 20, 60);
        limiter.recordFailure("1.2.3.4", "alice");
        limiter.recordFailure("1.2.3.4", "alice");
        assertFalse(limiter.allowed("1.2.3.4", "alice"));

        limiter.reset("1.2.3.4", "alice");
        assertTrue(limiter.allowed("1.2.3.4", "alice"));
    }

    @Test
    @DisplayName("IP 维度阈值独立生效（挡换用户名遍历）")
    void perIpLimitBlocksUsernameSpraying() {
        LoginRateLimiter limiter = new LoginRateLimiter(5, 3, 60);
        for (String user : new String[] {"a", "b", "c"}) {
            assertTrue(limiter.allowed("9.9.9.9", user));
            limiter.recordFailure("9.9.9.9", user);
        }
        assertFalse(limiter.allowed("9.9.9.9", "d"), "同一 IP 换用户名也应被挡");
    }

    @Test
    @DisplayName("阈值为 0 表示关闭限速")
    void disabledWhenThresholdsAreZero() {
        LoginRateLimiter limiter = new LoginRateLimiter(0, 0, 60);
        for (int i = 0; i < 100; i++) {
            limiter.recordFailure("1.2.3.4", "alice");
        }
        assertTrue(limiter.allowed("1.2.3.4", "alice"));
    }
}
