package com.cards.api.unit;

import com.cards.api.config.properties.ApplicationProperties;
import com.cards.api.dto.SecurityUser;
import com.cards.api.service.JwtService;
import com.cards.api.util.TokenType;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Date;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
@DisplayName("JwtService")
class JwtServiceTest {

    private JwtService jwtService;
    private final Clock clock = Clock.fixed(
            Instant.parse("2025-01-01T00:00:00Z"),
            ZoneOffset.UTC
    );

    private static final long JWT_EXPIRATION_MS = 900_000L;       // 15 min
    private static final long REFRESH_EXPIRATION_MS = 6_048_000_00L; // 7 days
    private static final long RESET_EXPIRATION_MS = 900_000L;     // 15 min
    private static final String PWD_FINGERPRINT = "fingerprint-abc";

    private SecurityUser securityUser;
    private byte[] keyBytes;

    @BeforeEach
    void setUp() {

        keyBytes = new byte[32];
        Arrays.fill(keyBytes, (byte) 'a');
        String base64Key = Base64.getEncoder().encodeToString(keyBytes);

        var properties = new ApplicationProperties();
        properties.getSecurity().getJwt().setSecretKey(base64Key);
        properties.getSecurity().getJwt().setExpiration(JWT_EXPIRATION_MS);
        properties.getSecurity().getJwt().getRefreshToken().setExpiration(REFRESH_EXPIRATION_MS);
        properties.getSecurity().setResetTokenExpiration(RESET_EXPIRATION_MS);

        jwtService = new JwtService(properties, clock);

        Collection<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        securityUser = new SecurityUser(1L, "testuser", "test@email.com", "hashedPwd", "America/Buenos_Aires", authorities);
    }

    // ======================== CONSTRUCTOR (FAIL FAST) ========================

    @Nested
    @DisplayName("constructor")
    class Constructor {

        @Test
        @DisplayName("should fail fast when secret key is not valid Base64")
        void shouldFailWhenSecretIsNotBase64() {
            var properties = new ApplicationProperties();
            properties.getSecurity().getJwt().setSecretKey("not-a-valid-base64-key");

            assertThatThrownBy(() -> new JwtService(properties, clock))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("valid Base64");
        }

        @Test
        @DisplayName("should fail fast when secret key decodes to less than 32 bytes")
        void shouldFailWhenSecretIsTooShort() {
            var properties = new ApplicationProperties();
            properties.getSecurity().getJwt().setSecretKey(
                    Base64.getEncoder().encodeToString(new byte[16]));

            assertThatThrownBy(() -> new JwtService(properties, clock))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("at least 32 bytes");
        }
    }

    // ======================== TOKEN GENERATION ========================

    @Nested
    @DisplayName("generateToken")
    class GenerateToken {

        @Test
        @DisplayName("should contain ACCESS token type in claims")
        void shouldContainAccessType() {
            String token = jwtService.generateToken(securityUser);
            Claims claims = jwtService.extractAllClaims(token);

            assertThat(claims.get("tokenType", String.class)).isEqualTo(TokenType.ACCESS);
        }

        @Test
        @DisplayName("should contain userId in claims")
        void shouldContainUserId() {
            String token = jwtService.generateToken(securityUser);
            Claims claims = jwtService.extractAllClaims(token);

            assertThat(claims.get("userId", Long.class)).isEqualTo(1L);
        }

        @Test
        @DisplayName("should set subject equal to username")
        void shouldSetSubjectToUsername() {
            String token = jwtService.generateToken(securityUser);

            assertThat(jwtService.extractUsername(token)).isEqualTo("testuser");
        }

        @Test
        @DisplayName("should set issuedAt and future expiration")
        void shouldSetTimestamps() {
            String token = jwtService.generateToken(securityUser);
            Claims claims = jwtService.extractAllClaims(token);

            assertThat(claims.getIssuedAt()).isNotNull();
            assertThat(claims.getExpiration()).isAfter(claims.getIssuedAt());
        }
    }

    @Nested
    @DisplayName("generatePasswordResetToken")
    class GeneratePasswordResetToken {

        @Test
        @DisplayName("should contain PASSWORD_RESET token type, userId subject and pwdFingerprint claim")
        void shouldContainResetClaims() {
            String token = jwtService.generatePasswordResetToken(1L, PWD_FINGERPRINT);
            Claims claims = jwtService.extractAllClaims(token);

            assertThat(claims.get("tokenType", String.class)).isEqualTo(TokenType.PASSWORD_RESET);
            assertThat(claims.getSubject()).isEqualTo("1");
            assertThat(claims.get("pwdFingerprint", String.class)).isEqualTo(PWD_FINGERPRINT);
        }

        @Test
        @DisplayName("should NOT contain passwordHash or email claims")
        void shouldNotContainSensitiveClaims() {
            String token = jwtService.generatePasswordResetToken(1L, PWD_FINGERPRINT);
            Claims claims = jwtService.extractAllClaims(token);

            assertThat(claims).doesNotContainKeys("passwordHash", "email");
        }

        @Test
        @DisplayName("should round-trip via extractResetPasswordData")
        void shouldRoundTripResetPasswordData() {
            String token = jwtService.generatePasswordResetToken(1L, PWD_FINGERPRINT);

            JwtService.ResetPasswordData data = jwtService.extractResetPasswordData(token);

            assertThat(data).isEqualTo(new JwtService.ResetPasswordData(1L, PWD_FINGERPRINT));
        }

        @Test
        @DisplayName("should expire RESET_EXPIRATION_MS after issuance")
        void shouldExpireAfterResetExpiration() {
            String token = jwtService.generatePasswordResetToken(1L, PWD_FINGERPRINT);
            Claims claims = jwtService.extractAllClaims(token);

            assertThat(claims.getExpiration().toInstant())
                    .isEqualTo(Instant.parse("2025-01-01T00:15:00Z"));
        }
    }

    // ======================== EXTRACTION ========================

    @Nested
    @DisplayName("extractClaim")
    class ExtractClaim {

        @Test
        @DisplayName("should extract userId from access token")
        void shouldExtractUserId() {
            String token = jwtService.generateToken(securityUser);

            Long userId = jwtService.extractUserId(token);

            assertThat(userId).isEqualTo(1L);
        }

        @Test
        @DisplayName("should extract username (subject)")
        void shouldExtractUsername() {
            String token = jwtService.generateToken(securityUser);

            String username = jwtService.extractUsername(token);

            assertThat(username).isEqualTo("testuser");
        }

        @Test
        @DisplayName("should extract all claims")
        void shouldExtractAllClaims() {
            String token = jwtService.generateToken(securityUser);
            Claims claims = jwtService.extractAllClaims(token);

            assertThat(claims.getSubject()).isEqualTo("testuser");
            assertThat(claims.get("tokenType", String.class)).isEqualTo(TokenType.ACCESS);
        }

        @Test
        @DisplayName("should extract arbitrary claim via generic extractClaim")
        void shouldExtractArbitraryClaim() {
            String token = jwtService.generateToken(securityUser);

            String tokenType = jwtService.extractClaim(token, c -> c.get("tokenType", String.class));

            assertThat(tokenType).isEqualTo(TokenType.ACCESS);
        }
    }

    // ======================== ACCESS TOKEN VALIDATION ========================

    @Nested
    @DisplayName("extractAccessTokenUserId")
    class ExtractAccessTokenUserId {

        @Test
        @DisplayName("should return userId for a valid ACCESS token")
        void shouldReturnUserIdForAccessToken() {
            String token = jwtService.generateToken(securityUser);

            assertThat(jwtService.extractAccessTokenUserId(token)).isEqualTo(1L);
        }

        @Test
        @DisplayName("should return null for an UNSUBSCRIBE token")
        void shouldReturnNullForUnsubscribeToken() {
            String token = jwtService.generateUnsubscribeToken(1L);

            assertThat(jwtService.extractAccessTokenUserId(token)).isNull();
        }

        @Test
        @DisplayName("should return null for a PASSWORD_RESET token")
        void shouldReturnNullForResetToken() {
            String token = jwtService.generatePasswordResetToken(1L, "fingerprint");

            assertThat(jwtService.extractAccessTokenUserId(token)).isNull();
        }

        @Test
        @DisplayName("should return null for a signed token without tokenType claim")
        void shouldReturnNullWhenTokenTypeMissing() {
            Instant now = clock.instant();
            String token = Jwts.builder()
                    .subject("testuser")
                    .claim("userId", 1L)
                    .issuedAt(Date.from(now))
                    .expiration(Date.from(now.plusSeconds(60)))
                    .signWith(Keys.hmacShaKeyFor(keyBytes), Jwts.SIG.HS256)
                    .compact();

            assertThat(jwtService.extractAccessTokenUserId(token)).isNull();
        }

        @Test
        @DisplayName("should throw ExpiredJwtException when access token has expired")
        void shouldThrowWhenExpired() {
            var props = new ApplicationProperties();
            props.getSecurity().getJwt().setSecretKey(
                    Base64.getEncoder().encodeToString(new byte[32])
            );
            props.getSecurity().getJwt().setExpiration(-1_000L);
            var svc = new JwtService(props, clock);

            String token = svc.generateToken(securityUser);

            assertThatThrownBy(() -> svc.extractAccessTokenUserId(token))
                    .isInstanceOf(ExpiredJwtException.class);
        }
    }
}
