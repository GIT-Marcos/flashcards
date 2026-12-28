package com.cards.api.security;

import com.cards.api.config.properties.RateLimitingConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;

@Component
public class RateLimitingFilter extends OncePerRequestFilter {

    private static final String TOO_MANY_REQUESTS_TYPE =
        "https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Status/429";

    private final RateLimitingConfig rateLimitingConfig;
    private final ObjectMapper objectMapper;
    private final Cache<String, Bucket> buckets;

    public RateLimitingFilter(RateLimitingConfig rateLimitingConfig, ObjectMapper objectMapper) {
        this.rateLimitingConfig = rateLimitingConfig;
        this.objectMapper = objectMapper;
        this.buckets = Caffeine.newBuilder()
                .maximumSize(rateLimitingConfig.getCache().getMaximumSize())
                .expireAfterAccess(rateLimitingConfig.getCache().getExpireAfterAccess())
                .build();
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return !pathOf(request).startsWith("/auth/");
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        String clientIp = request.getRemoteAddr();
        String path = pathOf(request);
        String bucketKey = clientIp + ":" + path;

        Bucket bucket = buckets.get(bucketKey, k -> createBucket(path));

        if (bucket.tryConsume(1)) {
            filterChain.doFilter(request, response);
        } else {
            int retryAfter = (int) rateLimitingConfig.getAuth().getForPath(path).getRefillPeriod().getSeconds();
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            ProblemDetailWriter.write(
                objectMapper,
                request,
                response,
                HttpStatus.TOO_MANY_REQUESTS,
                "Too Many Requests",
                "Too many requests. Please try again in " + retryAfter + " seconds.",
                URI.create(TOO_MANY_REQUESTS_TYPE)
            );
        }
    }

    private String pathOf(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        return (servletPath == null || servletPath.isBlank()) ? request.getRequestURI() : servletPath;
    }

    private Bucket createBucket(String path) {
        RateLimitingConfig.EndpointConfig config = rateLimitingConfig.getAuth().getForPath(path);

        Bandwidth limit = Bandwidth.builder()
                .capacity(config.getCapacity())
                .refillGreedy(config.getRefillTokens(), config.getRefillPeriod())
                .build();

        return Bucket.builder()
                .addLimit(limit)
                .build();
    }

    Cache<String, Bucket> bucketCache() {
        return buckets;
    }
}
