package com.enterprise.messagecenter.admin.security;

import com.enterprise.messagecenter.common.HashUtils;
import com.enterprise.messagecenter.domain.entity.AdminUser;
import com.enterprise.messagecenter.domain.enums.AdminRole;
import com.enterprise.messagecenter.infrastructure.config.MessageCenterProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * 管理端 JWT。
 * <p>签名密钥优先取 {@code mc.admin.jwt-secret}；未配置时从主密钥派生，
 * 保证「不配置也不能用弱默认值」——与主密钥缺失即拒绝启动的策略一致。
 */
@Component
public class JwtService {

    private final SecretKey key;
    private final int ttlHours;

    public JwtService(MessageCenterProperties properties) {
        String secret = properties.getAdmin().getJwtSecret();
        if (secret == null || secret.isBlank()) {
            // 从主密钥派生，长度足够的 SHA-256 摘要
            secret = HashUtils.sha256Hex(properties.getMasterKey() + "|admin-jwt");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            keyBytes = HashUtils.sha256Hex(secret).getBytes(StandardCharsets.UTF_8);
        }
        this.key = Keys.hmacShaKeyFor(keyBytes);
        this.ttlHours = properties.getAdmin().getTokenTtlHours();
    }

    public String issue(AdminUser user) {
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(user.getUsername())
                .claim("role", user.getRole())
                .claim("uid", user.getId())
                .issuedAt(new Date(now))
                .expiration(new Date(now + ttlHours * 3600_000L))
                .signWith(key)
                .compact();
    }

    public AdminPrincipal parse(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        return new AdminPrincipal(
                claims.getSubject(),
                AdminRole.of(claims.get("role", String.class)),
                claims.get("uid", Number.class) == null ? null : claims.get("uid", Number.class).longValue());
    }

    public record AdminPrincipal(String username, AdminRole role, Long userId) {
    }
}
