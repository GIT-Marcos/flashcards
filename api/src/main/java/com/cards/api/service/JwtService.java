package com.cards.api.service;

import com.cards.api.config.properties.ApplicationProperties;
import com.cards.api.dto.SecurityUser;
import com.cards.api.util.TokenType;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.io.DecodingException;
import io.jsonwebtoken.security.Keys;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

@Service
public class JwtService {

    private final ApplicationProperties properties;
    private final Clock clock;
    private final SecretKey signInKey;

    public JwtService(ApplicationProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.signInKey = createSignInKey(properties.getSecurity().getJwt().getSecretKey());
    }

    private static SecretKey createSignInKey(String secret) {
        byte[] keyBytes;
        try {
            keyBytes = Decoders.BASE64.decode(secret);
        } catch (DecodingException ex) {
            throw new IllegalStateException("JWT_SECRET_KEY must be valid Base64", ex);
        }
        if (keyBytes.length < 32) {
            throw new IllegalStateException(
                    "JWT_SECRET_KEY must decode to at least 32 bytes, got " + keyBytes.length);
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }

    private String buildToken(Map<String, Object> extraClaims, UserDetails userDetails, long expiration) {
        Date now = Date.from(clock.instant());

        return Jwts.builder()
                .claims(extraClaims)
                .subject(userDetails.getUsername())
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expiration))
                .signWith(signInKey, Jwts.SIG.HS256)
                .compact();
    }

    public String generateToken(SecurityUser securityUser) {
        Map<String, Object> extraClaims = new HashMap<>();
        extraClaims.put("userId", securityUser.userId());
        extraClaims.put("tokenType", TokenType.ACCESS); // Para evitar que sea validado como el otro tipo de token

        return buildToken(extraClaims, securityUser, properties.getSecurity().getJwt().getExpiration());
    }

    public String generateUnsubscribeToken(Long userId) {
        Map<String, Object> extraClaims = new HashMap<>();
        extraClaims.put("tokenType", TokenType.UNSUBSCRIBE);
        extraClaims.put("userId", userId);

        Date now = Date.from(clock.instant());
        return Jwts.builder()
                .claims(extraClaims)
                .subject("unsubscribe:" + userId)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + properties.getNotifications().getUnsubscribeTokenExpiration()))
                .signWith(signInKey, Jwts.SIG.HS256)
                .compact();
    }

    public String generatePasswordResetToken(Long userId, String pwdFingerprint) {
        Map<String, Object> extraClaims = new HashMap<>();
        extraClaims.put("tokenType", TokenType.PASSWORD_RESET);
        extraClaims.put("pwdFingerprint", pwdFingerprint);

        Date now = Date.from(clock.instant());
        return Jwts.builder()
                .claims(extraClaims)
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiration(new Date(now.getTime() + properties.getSecurity().getResetTokenExpiration()))
                .signWith(signInKey, Jwts.SIG.HS256)
                .compact();
    }

    public record ResetPasswordData(Long userId, String pwdFingerprint) {
    }

    public ResetPasswordData extractResetPasswordData(String token) {
        Claims claims = extractAllClaims(token);
        return new ResetPasswordData(
                Long.valueOf(claims.getSubject()),
                claims.get("pwdFingerprint", String.class)
        );
    }

    /**
     * Extracts the userId from an access token. Returns {@code null} when the token is valid but is not
     * an ACCESS token (e.g. unsubscribe or password reset tokens). Signature and expiration are validated
     * by the parser and result in a {@link io.jsonwebtoken.JwtException} when invalid.
     */
    public Long extractAccessTokenUserId(String token) {
        Claims claims = extractAllClaims(token);
        if (!TokenType.ACCESS.equals(claims.get("tokenType", String.class))) {
            return null;
        }
        return claims.get("userId", Long.class);
    }

    public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = extractAllClaims(token);
        return claimsResolver.apply(claims);
    }

    public String extractUsername(String token) {
        return extractClaim(token, Claims::getSubject);
    }

    public Long extractUserId(String token) {
        return extractClaim(token, claims -> claims.get("userId", Long.class));
    }

    public Claims extractAllClaims(String token) {
        return buildParser()
                .parseSignedClaims(token)
                .getPayload();
    }

    public boolean isTokenType(String token, String expectedType) {
        try {
            Claims claims = extractAllClaims(token);
            return expectedType.equals(claims.get("tokenType", String.class));
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isResetPasswordToken(String token) {
        return isTokenType(token, TokenType.PASSWORD_RESET);
    }

    private JwtParser buildParser() {
        return Jwts.parser()
                .clock(() -> Date.from(clock.instant()))
                .verifyWith(signInKey)
                .build();
    }
}
