package com.codecanvas.security;

import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 登录限速（防口令爆破）。
 *
 * <p>改造前 {@code POST /api/auth/login} 没有任何限速：口令是配置里的共享明文，
 * 接口又是公开的，等于可以无限次在线猜密码。
 *
 * <p>策略：滑动窗口计数，双维度——
 * <ul>
 *   <li><b>IP + 用户名</b>：默认 5 次失败 / 60 秒（挡针对单个账号的爆破）</li>
 *   <li><b>IP</b>：默认 20 次失败 / 60 秒（挡换着用户名试的遍历）</li>
 * </ul>
 * 只统计<b>失败</b>次数，成功登录立即清空该键的计数——正常用户不会被误伤。
 *
 * <p>单实例内存实现（与 {@code DailyQuota}/{@code UserQuota} 一致），多副本需外置存储。
 * 窗口大小与阈值可通过配置调整；阈值 ≤ 0 表示关闭限速（仅用于本地调试）。
 */
@Component
public class LoginRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(LoginRateLimiter.class);

    /** 内存键上限，防止伪造海量 IP/用户名把 Map 撑爆。 */
    private static final int MAX_KEYS = 10_000;

    private final int maxAttemptsPerUser;
    private final int maxAttemptsPerIp;
    private final long windowSeconds;

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    private static final class Window {
        final long expiresAt;
        int failures;

        Window(long expiresAt) {
            this.expiresAt = expiresAt;
        }
    }

    public LoginRateLimiter(
            @Value("${codecanvas.auth.login-max-attempts:5}") int maxAttemptsPerUser,
            @Value("${codecanvas.auth.login-max-attempts-per-ip:20}") int maxAttemptsPerIp,
            @Value("${codecanvas.auth.login-window-seconds:60}") long windowSeconds) {
        this.maxAttemptsPerUser = maxAttemptsPerUser;
        this.maxAttemptsPerIp = maxAttemptsPerIp;
        this.windowSeconds = Math.max(1, windowSeconds);
    }

    /** 是否允许继续尝试（true=允许）。不消耗额度，只做判定。 */
    public boolean allowed(String ip, String username) {
        if (maxAttemptsPerUser <= 0 && maxAttemptsPerIp <= 0) {
            return true;
        }
        long now = Instant.now().getEpochSecond();
        if (maxAttemptsPerIp > 0 && count(ipKey(ip), now) >= maxAttemptsPerIp) {
            return false;
        }
        return maxAttemptsPerUser <= 0 || count(userKey(ip, username), now) < maxAttemptsPerUser;
    }

    /** 记录一次失败尝试。 */
    public void recordFailure(String ip, String username) {
        if (maxAttemptsPerUser <= 0 && maxAttemptsPerIp <= 0) {
            return;
        }
        long now = Instant.now().getEpochSecond();
        bump(ipKey(ip), now);
        bump(userKey(ip, username), now);
        pruneIfNeeded(now);
        log.warn("[auth] 登录失败：ip={} user={}", ip, username);
    }

    /** 登录成功后清空该 IP+用户名的失败计数。 */
    public void reset(String ip, String username) {
        windows.remove(userKey(ip, username));
    }

    private int count(String key, long now) {
        Window w = windows.get(key);
        if (w == null) {
            return 0;
        }
        if (w.expiresAt <= now) {
            windows.remove(key);
            return 0;
        }
        return w.failures;
    }

    private void bump(String key, long now) {
        windows.compute(key, (k, existing) -> {
            if (existing == null || existing.expiresAt <= now) {
                Window fresh = new Window(now + windowSeconds);
                fresh.failures = 1;
                return fresh;
            }
            existing.failures++;
            return existing;
        });
    }

    /** 过期键清理 + 硬上限保护。 */
    private void pruneIfNeeded(long now) {
        if (windows.size() <= MAX_KEYS) {
            return;
        }
        Iterator<Map.Entry<String, Window>> it = windows.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expiresAt <= now) {
                it.remove();
            }
        }
        if (windows.size() > MAX_KEYS) {
            log.warn("[auth] 登录限速键数量超过 {}，攻击面可能来自伪造来源；已忽略新增键的清理", MAX_KEYS);
        }
    }

    private static String ipKey(String ip) {
        return "ip:" + (ip == null || ip.isBlank() ? "unknown" : ip);
    }

    private static String userKey(String ip, String username) {
        return "user:" + (ip == null || ip.isBlank() ? "unknown" : ip) + "|"
                + (username == null ? "" : username.trim().toLowerCase());
    }
}
