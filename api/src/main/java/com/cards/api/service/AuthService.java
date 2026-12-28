package com.cards.api.service;

import com.cards.api.config.properties.ApplicationProperties;
import com.cards.api.dto.SecurityUser;
import com.cards.api.dto.event.UserLoginEvent;
import com.cards.api.dto.event.UserTimeZoneUpdateEvent;
import com.cards.api.dto.request.ForgotPasswordRequest;
import com.cards.api.dto.request.LoginRequest;
import com.cards.api.dto.request.RegisterRequest;
import com.cards.api.dto.request.ResetPasswordRequest;
import com.cards.api.dto.response.AuthResponse;
import com.cards.api.dto.response.ForgotPasswordResponse;
import com.cards.api.dto.response.ResetPasswordResponse;
import com.cards.api.dto.response.SignupResponse;
import com.cards.api.entity.PendingRegistration;
import com.cards.api.entity.User;
import com.cards.api.exception.domain.*;
import com.cards.api.mapper.SecurityUserMapper;
import com.cards.api.repo.UserRepository;
import com.cards.api.service.notification.EmailService;
import com.cards.api.util.TimeZoneUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final ApplicationEventPublisher eventPublisher;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final SecurityUserMapper securityUserMapper;
    private final EmailService emailService;
    private final ApplicationProperties properties;
    private final PendingRegistrationService pendingRegistrationService;
    private final PasswordFingerprintService passwordFingerprintService;
    private final RefreshTokenService refreshTokenService;

    public AuthService(ApplicationEventPublisher eventPublisher, UserRepository userRepository, PasswordEncoder passwordEncoder, JwtService jwtService,
                       AuthenticationManager authenticationManager, SecurityUserMapper securityUserMapper,
                       EmailService emailService, ApplicationProperties properties,
                       PendingRegistrationService pendingRegistrationService, PasswordFingerprintService passwordFingerprintService,
                       RefreshTokenService refreshTokenService) {
        this.eventPublisher = eventPublisher;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.authenticationManager = authenticationManager;
        this.securityUserMapper = securityUserMapper;
        this.emailService = emailService;
        this.properties = properties;
        this.pendingRegistrationService = pendingRegistrationService;
        this.passwordFingerprintService = passwordFingerprintService;
        this.refreshTokenService = refreshTokenService;
    }

    public SignupResponse signup(RegisterRequest request) {
        if (request.zoneInfo() == null || request.zoneInfo().isBlank()) {
            throw new InvalidTimeZoneException("Zone info must not be null or empty");
        }

        String zone = request.zoneInfo().strip();
        TimeZoneUtils.parseOrThrow(zone);

        if (userRepository.existsByUsernameIgnoreCase(request.username()))
            throw new DuplicatedUsernameException(request.username());

        if (userRepository.existsByEmailIgnoreCase(request.email().toLowerCase(Locale.ROOT)))
            throw new DuplicatedUserEmailException(request.email());

        Optional<PendingRegistration> pendingByEmail =
                pendingRegistrationService.findActiveByEmailIgnoreCase(request.email());
        Optional<PendingRegistration> pendingByUsername =
                pendingRegistrationService.findActiveByUsernameIgnoreCase(request.username());

        if (pendingByEmail.isPresent() || pendingByUsername.isPresent()) {
            boolean exactMatch = pendingByEmail.isPresent()
                    && pendingByUsername.isPresent()
                    && pendingByEmail.get().getId().equals(pendingByUsername.get().getId())
                    && pendingByEmail.get().getEmail().equalsIgnoreCase(request.email())
                    && pendingByEmail.get().getUsername().equalsIgnoreCase(request.username())
                    && passwordEncoder.matches(request.password(), pendingByEmail.get().getPasswordHash());

            if (exactMatch) {
                try {
                    String token = pendingRegistrationService.rotateVerificationToken(pendingByEmail.get());
                    String verificationUrl =
                            properties.getNotifications().getApiUrl() + "/auth/confirm?token=" + token;
                    emailService.sendVerificationEmail(
                            pendingByEmail.get().getEmail(),
                            pendingByEmail.get().getUsername(),
                            verificationUrl
                    );
                } catch (DataIntegrityViolationException ex) {
                    log.warn("Failed to resend pending verification for email={}; no email sent for this request",
                            pendingByEmail.get().getEmail(), ex);
                }
            }
            // Conflicto (datos distintos o password no coincide): respuesta genérica sin modificar ni enviar nada.
            return new SignupResponse(
                    "Se ha enviado un email de verificación a " + request.email()
                            + ". Revisa tu bandeja de entrada."
            );
        }

        String passwordHash = passwordEncoder.encode(request.password());
        try {
            String token = pendingRegistrationService.createPending(
                    request.username(), request.email(), passwordHash, zone);
            String verificationUrl = properties.getNotifications().getApiUrl() + "/auth/confirm?token=" + token;
            emailService.sendVerificationEmail(request.email(), request.username(), verificationUrl);
        } catch (DataIntegrityViolationException ex) {
            log.warn("Concurrent signup won the pending registration race for email={}; no email sent for this request",
                    request.email(), ex);
        }

        return new SignupResponse(
                "Se ha enviado un email de verificación a " + request.email()
                        + ". Revisa tu bandeja de entrada."
        );
    }

    @Transactional(readOnly = true)
    public ForgotPasswordResponse forgotPassword(ForgotPasswordRequest request) {
        Optional<User> userOpt = userRepository.findByEmailIgnoreCase(request.email());
        if (userOpt.isEmpty()) {
            return new ForgotPasswordResponse(
                    "If an account with that email exists, a password reset link has been sent."
            );
        }

        User user = userOpt.get();
        String fingerprint = passwordFingerprintService.compute(user.getPasswordHash());
        String token = jwtService.generatePasswordResetToken(user.getId(), fingerprint);

        String resetUrl = properties.getNotifications().getAppUrl() + "/auth/reset-password?token=" + token;
        try {
            emailService.sendPasswordResetEmail(user.getEmail(), user.getUsername(), resetUrl);
        } catch (Exception ex) {
            log.warn("Failed to send password reset email to user {}: {}",
                    user.getUsername(), ex.getMessage(), ex);
        }

        return new ForgotPasswordResponse(
                "If an account with that email exists, a password reset link has been sent."
        );
    }

    @Transactional
    public ResetPasswordResponse resetPassword(ResetPasswordRequest request) {
        String rawToken = request.token().strip();

        if (!jwtService.isResetPasswordToken(rawToken)) {
            throw new InvalidResetPasswordTokenException(
                    "The reset link is invalid or has expired. Please request a new one."
            );
        }

        JwtService.ResetPasswordData data;
        try {
            data = jwtService.extractResetPasswordData(rawToken);
        } catch (Exception ex) {
            throw new InvalidResetPasswordTokenException(
                    "The reset link is invalid or has expired. Please request a new one."
            );
        }

        User user = userRepository.findById(data.userId())
                .orElseThrow(() -> new InvalidResetPasswordTokenException(
                        "The reset link is invalid or has expired. Please request a new one."
                ));

        if (!passwordFingerprintService.matches(user.getPasswordHash(), data.pwdFingerprint())) {
            throw new InvalidResetPasswordTokenException(
                    "This reset link has already been used. Please request a new one."
            );
        }

        String newHash = passwordEncoder.encode(request.newPassword());
        user.setPasswordHash(newHash);
        userRepository.save(user);
        refreshTokenService.revokeAllForUser(user.getId());

        return new ResetPasswordResponse(
                "Your password has been successfully reset. You can now log in with your new password."
        );
    }

    @Transactional
    public AuthResponse login(LoginRequest request, String zoneInfo) {
        // 1. Autenticar usando el AuthenticationManager de Spring
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.username(), request.password())
        );

        // 2. Si llegamos aquí, las credenciales son correctas
        User user = userRepository.findByUsernameIgnoreCase(request.username())
                .orElseThrow(() -> new BadCredentialsException("Bad credentials"));

        // 3. Generar el accessToken con el userId incluido
        SecurityUser securityUser = securityUserMapper.toSecurityUser(user);
        String jwt = jwtService.generateToken(securityUser);
        String refreshToken = refreshTokenService.createSession(user.getId()).rawToken();

        // 4. Publicar evento de login (síncrono, pero el listener es asíncrono)
        eventPublisher.publishEvent(new UserLoginEvent(user.getId()));

        // 5. Si el header Time-Zone viene y es distinto al actual, publicar evento de actualización
        if (zoneInfo != null && !zoneInfo.isBlank() && TimeZoneUtils.isValid(zoneInfo)
                && !zoneInfo.equals(user.getZoneInfo())) {
            eventPublisher.publishEvent(new UserTimeZoneUpdateEvent(user.getUsername(), zoneInfo));
        }

        return new AuthResponse(jwt, refreshToken, user.getUsername());
    }

    public AuthResponse refreshToken(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new InvalidRefreshTokenException("Refresh token must not be null or empty");
        }

        RefreshTokenService.IssuedRefreshToken issued = refreshTokenService.rotate(refreshToken)
                .orElseThrow(() -> new InvalidRefreshTokenException("Invalid refresh token"));

        User user = userRepository.findById(issued.userId())
                .orElseThrow(() -> new InvalidRefreshTokenException("Invalid refresh token"));

        SecurityUser securityUser = securityUserMapper.toSecurityUser(user);
        String accessToken = jwtService.generateToken(securityUser);
        return new AuthResponse(accessToken, issued.rawToken(), user.getUsername());
    }

    public void logout(String refreshToken) {
        refreshTokenService.logout(refreshToken);
    }
}
