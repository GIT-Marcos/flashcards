package com.cards.api.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthFilter;
    private final AgentTokenAuthenticationFilter agentTokenFilter;
    private final RateLimitingFilter rateLimitingFilter;
    private final ObjectMapper objectMapper;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthFilter,
                          AgentTokenAuthenticationFilter agentTokenFilter,
                          RateLimitingFilter rateLimitingFilter,
                          ObjectMapper objectMapper) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.agentTokenFilter = agentTokenFilter;
        this.rateLimitingFilter = rateLimitingFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, AuthenticationProvider authProvider) throws Exception {
        http
            .cors(Customizer.withDefaults())
            .csrf(AbstractHttpConfigurer::disable) // CSRF not needed: stateless API (access tokens via Authorization header), cookies only for refresh/logout with profile-aware SameSite
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) -> ProblemDetailWriter.write(
                    objectMapper, request, response, HttpStatus.UNAUTHORIZED,
                    "Authentication Required",
                    "The access token is missing or invalid.",
                    null))
                .accessDeniedHandler((request, response, accessDeniedException) -> ProblemDetailWriter.write(
                    objectMapper, request, response, HttpStatus.FORBIDDEN,
                    "Access Denied",
                    "You do not have permission to access this resource.",
                    null))
            )
            .authorizeHttpRequests(auth -> auth
                // Re-dispatches of already-authorized async requests (the app's async endpoints,
                // e.g. the MCP SSE stream) must not be security-rejected: ASYNC re-enters the chain
                // without re-running the auth filters (OncePerRequestFilter skips async by default)
                // and ERROR carries no client-controlled state. Normal requests to /error stay
                // protected — see SecurityBoundaryTest.
                .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                .requestMatchers("/auth/**").permitAll()
                .requestMatchers("/auth/**").permitAll()
                .requestMatchers("/unsubscribe/**").permitAll()
                .requestMatchers("/webhook/**").permitAll()
                .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/actuator/**").hasRole("ADMIN")
                .requestMatchers("/admin/**").hasRole("ADMIN")
                // /mcp/** is not listed: it stays under anyRequest().authenticated(), but its
                // credentials are Agent Tokens (AgentTokenAuthenticationFilter), never JWTs.
                .anyRequest().authenticated()
            )
            .authenticationProvider(authProvider)
            .addFilterBefore(rateLimitingFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(agentTokenFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
