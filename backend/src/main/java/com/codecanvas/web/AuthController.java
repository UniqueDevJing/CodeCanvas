package com.codecanvas.web;

import com.codecanvas.security.LoginRateLimiter;
import com.codecanvas.security.SessionAuthInterceptor;
import com.codecanvas.security.UserAuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 登录端点（C7）。共享口令（X-API-Key）之外的真实身份入口。
 *
 * <p>未配置用户列表（codecanvas.auth.users 为空）时，登录如实返回 503
 * 「用户认证未启用」，而不是假装登录成功——降级也要诚实。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserAuthService userAuth;
    private final UserQuota userQuota;
    private final LoginRateLimiter rateLimiter;

    public AuthController(UserAuthService userAuth, UserQuota userQuota, LoginRateLimiter rateLimiter) {
        this.userAuth = userAuth;
        this.userQuota = userQuota;
        this.rateLimiter = rateLimiter;
    }

    public record LoginRequest(String username, String password) {
    }

    @PostMapping("/login")
    public ResponseEntity<Object> login(@RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        if (!userAuth.enabled()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "用户认证未启用：服务端未配置 codecanvas.auth.users"));
        }
        // 限速必须放在校验之前：否则"用户名不存在"与"密码错"的响应差异本身就可被用来探测。
        String ip = clientIp(httpRequest);
        if (!rateLimiter.allowed(ip, request.username())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "登录尝试过于频繁，请稍后再试"));
        }
        return userAuth.login(request.username(), request.password())
                .<ResponseEntity<Object>>map(token -> {
                    rateLimiter.reset(ip, request.username());
                    return ResponseEntity.ok(Map.of(
                            "token", token,
                            "username", request.username(),
                            "expiresInHours", 8,
                            "dailyMax", userQuota.dailyMax(),
                            "costCeiling", userQuota.costCeiling()));
                })
                .orElseGet(() -> {
                    rateLimiter.recordFailure(ip, request.username());
                    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                            .body(Map.of("error", "用户名或密码错误"));
                });
    }

    /**
     * 客户端 IP。
     *
     * <p>优先取反代透传的 X-Forwarded-For 首段（生产部署在 nginx 之后），否则取直连地址。
     * 注意：X-Forwarded-For 可被客户端伪造，只有在可信反代后面才有意义——这里的用途是
     * "给爆破加阻力"，不是"作为身份"，所以可伪造只会削弱限速而不会造成越权。
     */
    private static String clientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr();
    }

    @PostMapping("/logout")
    public ResponseEntity<Object> logout(@RequestHeader(value = "X-Session-Token", required = false) String token) {
        userAuth.logout(token);
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @GetMapping("/me")
    public ResponseEntity<Object> me(@RequestHeader(value = "X-Session-Token", required = false) String token) {
        return userAuth.resolve(token)
                .<ResponseEntity<Object>>map(user -> ResponseEntity.ok(Map.of(
                        "username", user,
                        "chatsUsed", userQuota.chatsUsed(user),
                        "costUsed", userQuota.costUsed(user),
                        "costCeiling", userQuota.costCeiling(),
                        "dailyMax", userQuota.dailyMax())))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("error", "会话无效或已过期")));
    }

    /** 给拦截器/前端调试用：当前请求（按共享口令放行时）身份为空。 */
    @GetMapping("/whoami")
    public ResponseEntity<Object> whoami() {
        return ResponseEntity.ok(Map.of("user", SessionAuthInterceptor.currentUser()));
    }
}
