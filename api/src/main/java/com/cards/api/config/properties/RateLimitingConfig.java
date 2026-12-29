package com.cards.api.config.properties;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Token-bucket rate limiting configuration for authentication endpoints and MCP tool calls.
 * <p>
 * Prefix: {@code rate-limiter.*}. Defines per-endpoint capacity, refill rate, and refill period
 * used by {@link com.cards.api.security.RateLimitingFilter}, plus the per-user MCP tool-call
 * limit used by {@link com.cards.api.mcp.McpRateLimiter}.
 */
@Validated
@ConfigurationProperties(prefix = "rate-limiter")
public class RateLimitingConfig {

    private Auth auth;

    @Valid
    private Mcp mcp = new Mcp();

    private CacheConfig cache = new CacheConfig();

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth;
    }

    public Mcp getMcp() {
        return mcp;
    }

    public void setMcp(Mcp mcp) {
        this.mcp = mcp;
    }

    public CacheConfig getCache() {
        return cache;
    }

    public void setCache(CacheConfig cache) {
        this.cache = cache;
    }

    /**
     * Per-endpoint rate limit settings for each auth operation.
     */
    @Validated
    public static class Auth {

        private EndpointConfig signup;
        private EndpointConfig confirm;
        private EndpointConfig login;
        private EndpointConfig refreshToken;
        private EndpointConfig logout;
        private EndpointConfig forgotPassword;
        private EndpointConfig resetPassword;

        public EndpointConfig getSignup() {
            return signup;
        }

        public void setSignup(EndpointConfig signup) {
            this.signup = signup;
        }

        public EndpointConfig getConfirm() {
            return confirm;
        }

        public void setConfirm(EndpointConfig confirm) {
            this.confirm = confirm;
        }

        public EndpointConfig getLogin() {
            return login;
        }

        public void setLogin(EndpointConfig login) {
            this.login = login;
        }

        public EndpointConfig getRefreshToken() {
            return refreshToken;
        }

        public void setRefreshToken(EndpointConfig refreshToken) {
            this.refreshToken = refreshToken;
        }

        public EndpointConfig getLogout() {
            return logout;
        }

        public void setLogout(EndpointConfig logout) {
            this.logout = logout;
        }

        public EndpointConfig getForgotPassword() {
            return forgotPassword;
        }

        public void setForgotPassword(EndpointConfig forgotPassword) {
            this.forgotPassword = forgotPassword;
        }

        public EndpointConfig getResetPassword() {
            return resetPassword;
        }

        public void setResetPassword(EndpointConfig resetPassword) {
            this.resetPassword = resetPassword;
        }

        public EndpointConfig getForPath(String path) {
            if (path == null) {
                return login;
            }
            if (path.endsWith("/signup")) {
                return signup;
            }
            if (path.endsWith("/confirm")) {
                return confirm;
            }
            if (path.endsWith("/login")) {
                return login;
            }
            if (path.endsWith("/refresh-token")) {
                return refreshToken;
            }
            if (path.endsWith("/logout")) {
                return logout;
            }
            if (path.endsWith("/forgot-password")) {
                return forgotPassword;
            }
            if (path.endsWith("/reset-password")) {
                return resetPassword;
            }
            return login;
        }
    }

    /**
     * Per-user rate limit for MCP tool calls. Bound to {@code rate-limiter.mcp.*}; the yaml
     * resolves {@code per-minute} from {@code MCP_RATE_LIMIT_PER_MINUTE} (default 60).
     */
    @Validated
    public static class Mcp {

        @Min(1)
        private long perMinute = 60;

        public long getPerMinute() {
            return perMinute;
        }

        public void setPerMinute(long perMinute) {
            this.perMinute = perMinute;
        }
    }

    /**
     * Capacity, refill tokens, and refill period for a single rate-limited endpoint.
     */
    @Validated
    public static class EndpointConfig {

        @Min(1)
        private long capacity;
        @Min(1)
        private long refillTokens;
        @NotNull
        private Duration refillPeriod;

        public long getCapacity() {
            return capacity;
        }

        public void setCapacity(long capacity) {
            this.capacity = capacity;
        }

        public long getRefillTokens() {
            return refillTokens;
        }

        public void setRefillTokens(long refillTokens) {
            this.refillTokens = refillTokens;
        }

        public Duration getRefillPeriod() {
            return refillPeriod;
        }

        public void setRefillPeriod(Duration refillPeriod) {
            this.refillPeriod = refillPeriod;
        }
    }

    /**
     * Bounds for the in-memory bucket cache: hard entry cap and idle expiration.
     * <p>
     * Bound to {@code rate-limiter.cache.*}. Defaults keep the TTL above the slowest endpoint's full-refill
     * time, so evicting an idle bucket never grants extra capacity.
     */
    @Validated
    public static class CacheConfig {

        @Min(1)
        private long maximumSize = 100_000;

        @NotNull
        private Duration expireAfterAccess = Duration.ofHours(1);

        public long getMaximumSize() {
            return maximumSize;
        }

        public void setMaximumSize(long maximumSize) {
            this.maximumSize = maximumSize;
        }

        public Duration getExpireAfterAccess() {
            return expireAfterAccess;
        }

        public void setExpireAfterAccess(Duration expireAfterAccess) {
            this.expireAfterAccess = expireAfterAccess;
        }
    }
}
