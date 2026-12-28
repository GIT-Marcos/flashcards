package com.cards.api.unit;

import com.cards.api.config.properties.ApplicationProperties;
import com.cards.api.dto.SecurityUser;
import com.cards.api.dto.event.UserLoginEvent;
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
import com.cards.api.service.AuthService;
import com.cards.api.service.JwtService;
import com.cards.api.service.PasswordFingerprintService;
import com.cards.api.service.PendingRegistrationService;
import com.cards.api.service.RefreshTokenService;
import com.cards.api.service.notification.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService")
class AuthServiceTest {

    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private JwtService jwtService;
    @Mock
    private AuthenticationManager authenticationManager;
    @Mock
    private SecurityUserMapper securityUserMapper;
    @Mock
    private EmailService emailService;
    @Mock
    private ApplicationProperties properties;
    @Mock
    private PendingRegistrationService pendingRegistrationService;
    @Mock
    private PasswordFingerprintService passwordFingerprintService;
    @Mock
    private RefreshTokenService refreshTokenService;

    @Captor
    ArgumentCaptor<UserLoginEvent> eventCaptor;

    private AuthService authService;

    private static final String VALID_TOKEN = "access-token";
    private static final String VALID_REFRESH = "refresh-token";
    private static final String ENCODED_PASSWORD = "$2a$12$encodedPassword";
    private static final String RESET_TOKEN = "reset-jwt-token";
    private static final String NEW_PASSWORD = "NewStr0ngP@ss!";
    private static final String NEW_ENCODED = "$2a$12$newEncodedPassword";

    private static final SecurityUser MOCK_SECURITY_USER = new SecurityUser(1L, "testuser", "test@email.com", ENCODED_PASSWORD, "America/Buenos_Aires",
            List.of(new SimpleGrantedAuthority("ROLE_USER")));

    @BeforeEach
    void setUp() {
        var notifications = new ApplicationProperties.Notifications();
        notifications.setApiUrl("http://localhost:8080");
        notifications.setAppUrl("http://localhost:5173");
        lenient().when(properties.getNotifications()).thenReturn(notifications);

        authService = new AuthService(eventPublisher, userRepository, passwordEncoder,
                jwtService, authenticationManager, securityUserMapper, emailService, properties,
                pendingRegistrationService, passwordFingerprintService, refreshTokenService);
    }

    // ======================== HELPERS ========================

    private RegisterRequest validRegisterRequest() {
        return new RegisterRequest("newuser", "new@email.com", "Str0ngP@ss!", "America/Buenos_Aires");
    }

    private LoginRequest validLoginRequest() {
        return new LoginRequest("testuser", "Str0ngP@ss!");
    }

    private User persistedUser() {
        User user = User.builder()
                .username("testuser")
                .email("new@email.com")
                .passwordHash(ENCODED_PASSWORD)
                .zoneInfo("America/Buenos_Aires")
                .addRole(User.UserRole.ROLE_USER)
                .build();
        user.setId(1L);
        return user;
    }

    private ForgotPasswordRequest forgotPasswordRequest() {
        return new ForgotPasswordRequest("new@email.com");
    }

    private ResetPasswordRequest resetPasswordRequest() {
        return new ResetPasswordRequest(RESET_TOKEN, NEW_PASSWORD);
    }

    private void givenNoActivePending() {
        when(pendingRegistrationService.findActiveByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(pendingRegistrationService.findActiveByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
    }

    private PendingRegistration pendingFor(Long id, String username, String email) {
        PendingRegistration pending = PendingRegistration.builder()
                .username(username)
                .email(email)
                .passwordHash(ENCODED_PASSWORD)
                .zoneInfo("America/Buenos_Aires")
                .tokenHash("fixture-token-hash")
                .expiresAt(java.time.Instant.now().plusSeconds(3600))
                .build();
        pending.setId(id);
        return pending;
    }

    // ======================== SIGNUP ========================

    @Nested
    @DisplayName("signup")
    class Signup {

        @Test
        @DisplayName("should send verification email and return SignupResponse")
        void shouldSignupAndReturnResponse() {
            RegisterRequest request = validRegisterRequest();
            when(userRepository.existsByUsernameIgnoreCase("newuser")).thenReturn(false);
            when(userRepository.existsByEmailIgnoreCase("new@email.com")).thenReturn(false);
            givenNoActivePending();
            when(passwordEncoder.encode("Str0ngP@ss!")).thenReturn(ENCODED_PASSWORD);
            when(pendingRegistrationService.createPending("newuser", "new@email.com", ENCODED_PASSWORD, "America/Buenos_Aires"))
                    .thenReturn("opaque-token-abc123");

            SignupResponse response = authService.signup(request);

            assertThat(response.message()).contains("new@email.com");
            verify(emailService).sendVerificationEmail("new@email.com", "newuser",
                    "http://localhost:8080/auth/confirm?token=opaque-token-abc123");
            verify(userRepository, never()).save(any());
        }

        @Test
        @DisplayName("should throw InvalidTimeZoneException for invalid zone")
        void shouldThrowForInvalidTimeZone() {
            RegisterRequest request = new RegisterRequest("user", "a@b.com", "Str0ngP@ss!", "Invalid/Zone");

            assertThatThrownBy(() -> authService.signup(request))
                    .isInstanceOf(InvalidTimeZoneException.class);
            verifyNoInteractions(userRepository);
        }

        @Test
        @DisplayName("should throw DuplicatedUsernameException when username taken")
        void shouldThrowForDuplicatedUsername() {
            RegisterRequest request = validRegisterRequest();
            when(userRepository.existsByUsernameIgnoreCase("newuser")).thenReturn(true);

            assertThatThrownBy(() -> authService.signup(request))
                    .isInstanceOf(DuplicatedUsernameException.class);
            verify(emailService, never()).sendVerificationEmail(any(), any(), any());
        }

        @Test
        @DisplayName("should throw DuplicatedUserEmailException when email taken")
        void shouldThrowForDuplicatedEmail() {
            RegisterRequest request = validRegisterRequest();
            when(userRepository.existsByUsernameIgnoreCase("newuser")).thenReturn(false);
            when(userRepository.existsByEmailIgnoreCase("new@email.com")).thenReturn(true);

            assertThatThrownBy(() -> authService.signup(request))
                    .isInstanceOf(DuplicatedUserEmailException.class);
            verify(emailService, never()).sendVerificationEmail(any(), any(), any());
        }

        @Test
        @DisplayName("should return generic response and skip email when concurrent signup wins the race")
        void shouldReturnGenericResponseWhenConcurrentSignupWinsRace() {
            when(userRepository.existsByUsernameIgnoreCase("newuser")).thenReturn(false);
            when(userRepository.existsByEmailIgnoreCase("new@email.com")).thenReturn(false);
            givenNoActivePending();
            when(passwordEncoder.encode("Str0ngP@ss!")).thenReturn(ENCODED_PASSWORD);
            when(pendingRegistrationService.createPending("newuser", "new@email.com", ENCODED_PASSWORD, "America/Buenos_Aires"))
                    .thenThrow(new DataIntegrityViolationException("uk_pending_email_lower"));

            SignupResponse response = authService.signup(validRegisterRequest());

            assertThat(response.message()).contains("new@email.com");
            verify(emailService, never()).sendVerificationEmail(any(), any(), any());
        }

        @Test
        @DisplayName("should rotate pending token and resend email when signup matches an active pending")
        void shouldResendVerificationWhenExactPendingMatch() {
            RegisterRequest request = validRegisterRequest();
            PendingRegistration pending = pendingFor(10L, "newuser", "new@email.com");

            when(userRepository.existsByUsernameIgnoreCase("newuser")).thenReturn(false);
            when(userRepository.existsByEmailIgnoreCase("new@email.com")).thenReturn(false);
            when(pendingRegistrationService.findActiveByEmailIgnoreCase("new@email.com"))
                    .thenReturn(Optional.of(pending));
            when(pendingRegistrationService.findActiveByUsernameIgnoreCase("newuser"))
                    .thenReturn(Optional.of(pending));
            when(passwordEncoder.matches("Str0ngP@ss!", ENCODED_PASSWORD)).thenReturn(true);
            when(pendingRegistrationService.rotateVerificationToken(pending)).thenReturn("resend-token");

            SignupResponse response = authService.signup(request);

            assertThat(response.message()).contains("new@email.com");
            verify(pendingRegistrationService).rotateVerificationToken(pending);
            verify(emailService).sendVerificationEmail("new@email.com", "newuser",
                    "http://localhost:8080/auth/confirm?token=resend-token");
            verify(pendingRegistrationService, never()).createPending(any(), any(), any(), any());
            verify(passwordEncoder, never()).encode(anyString());
        }

        @Test
        @DisplayName("should not modify pending when username differs (generic 202, no email)")
        void shouldIgnoreConflictingPendingWithDifferentUsername() {
            RegisterRequest request = validRegisterRequest();
            PendingRegistration pending = pendingFor(10L, "otheruser", "new@email.com");

            when(userRepository.existsByUsernameIgnoreCase("newuser")).thenReturn(false);
            when(userRepository.existsByEmailIgnoreCase("new@email.com")).thenReturn(false);
            when(pendingRegistrationService.findActiveByEmailIgnoreCase("new@email.com"))
                    .thenReturn(Optional.of(pending));
            when(pendingRegistrationService.findActiveByUsernameIgnoreCase("newuser"))
                    .thenReturn(Optional.empty());

            SignupResponse response = authService.signup(request);

            assertThat(response.message()).contains("new@email.com");
            verify(pendingRegistrationService, never()).rotateVerificationToken(any());
            verify(pendingRegistrationService, never()).createPending(any(), any(), any(), any());
            verify(emailService, never()).sendVerificationEmail(any(), any(), any());
            verify(passwordEncoder, never()).encode(anyString());
        }

        @Test
        @DisplayName("should not modify pending when password does not match (generic 202, no email)")
        void shouldIgnoreConflictingPendingWithDifferentPassword() {
            RegisterRequest request = validRegisterRequest();
            PendingRegistration pending = pendingFor(10L, "newuser", "new@email.com");

            when(userRepository.existsByUsernameIgnoreCase("newuser")).thenReturn(false);
            when(userRepository.existsByEmailIgnoreCase("new@email.com")).thenReturn(false);
            when(pendingRegistrationService.findActiveByEmailIgnoreCase("new@email.com"))
                    .thenReturn(Optional.of(pending));
            when(pendingRegistrationService.findActiveByUsernameIgnoreCase("newuser"))
                    .thenReturn(Optional.of(pending));
            when(passwordEncoder.matches("Str0ngP@ss!", ENCODED_PASSWORD)).thenReturn(false);

            SignupResponse response = authService.signup(request);

            assertThat(response.message()).contains("new@email.com");
            verify(pendingRegistrationService, never()).rotateVerificationToken(any());
            verify(pendingRegistrationService, never()).createPending(any(), any(), any(), any());
            verify(emailService, never()).sendVerificationEmail(any(), any(), any());
            verify(passwordEncoder, never()).encode(anyString());
        }
    }

    // ======================== LOGIN ========================

    @Nested
    @DisplayName("login")
    class Login {

        @Test
        @DisplayName("should login successfully, return tokens and publish event")
        void shouldLoginAndReturnTokens() {

            LoginRequest request = validLoginRequest();
            User user = persistedUser();

            when(userRepository.findByUsernameIgnoreCase("testuser"))
                    .thenReturn(Optional.of(user));

            when(securityUserMapper.toSecurityUser(any(User.class))).thenReturn(MOCK_SECURITY_USER);
            when(jwtService.generateToken(any(SecurityUser.class)))
                    .thenReturn(VALID_TOKEN);
            when(refreshTokenService.createSession(1L))
                    .thenReturn(new RefreshTokenService.IssuedRefreshToken(1L, VALID_REFRESH));

            AuthResponse response = authService.login(request, null);

            assertThat(response.accessToken()).isEqualTo(VALID_TOKEN);
            assertThat(response.refreshToken()).isEqualTo(VALID_REFRESH);
            assertThat(response.username()).isEqualTo("testuser");

            ArgumentCaptor<Authentication> authCaptor =
                    ArgumentCaptor.forClass(Authentication.class);

            verify(authenticationManager).authenticate(authCaptor.capture());

            UsernamePasswordAuthenticationToken authToken =
                    (UsernamePasswordAuthenticationToken) authCaptor.getValue();

            assertThat(authToken.getPrincipal()).isEqualTo("testuser");
            assertThat(authToken.getCredentials()).isEqualTo("Str0ngP@ss!");

            verify(eventPublisher).publishEvent(eventCaptor.capture());

            assertThat(eventCaptor.getValue().userId()).isEqualTo(1L);
        }

        @Test
        @DisplayName("should propagate BadCredentialsException from AuthenticationManager")
        void shouldPropagateBadCredentials() {
            LoginRequest request = validLoginRequest();
            when(authenticationManager.authenticate(any()))
                    .thenThrow(new BadCredentialsException("Bad credentials"));

            assertThatThrownBy(() -> authService.login(request, null))
                    .isInstanceOf(BadCredentialsException.class);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        @DisplayName("should throw BadCredentialsException when user not found after auth")
        void shouldThrowWhenUserNotFoundAfterAuth() {
            LoginRequest request = validLoginRequest();
            when(userRepository.findByUsernameIgnoreCase("testuser")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.login(request, null))
                    .isInstanceOf(BadCredentialsException.class);
        }
    }

    // ======================== REFRESH TOKEN ========================

    @Nested
    @DisplayName("refreshToken")
    class RefreshToken {

        @Test
        @DisplayName("should rotate refresh token and issue new access token")
        void shouldRefreshTokens() {
            User user = persistedUser();

            when(refreshTokenService.rotate("valid-refresh-token"))
                    .thenReturn(Optional.of(new RefreshTokenService.IssuedRefreshToken(1L, "new-refresh")));
            when(userRepository.findById(1L)).thenReturn(Optional.of(user));
            when(securityUserMapper.toSecurityUser(any(User.class))).thenReturn(MOCK_SECURITY_USER);
            when(jwtService.generateToken(any(SecurityUser.class))).thenReturn("new-access");

            AuthResponse response = authService.refreshToken("valid-refresh-token");

            assertThat(response.accessToken()).isEqualTo("new-access");
            assertThat(response.refreshToken()).isEqualTo("new-refresh");
            assertThat(response.username()).isEqualTo("testuser");
        }

        @Test
        @DisplayName("should throw InvalidRefreshTokenException when token is blank")
        void shouldThrowWhenTokenBlank() {
            assertThatThrownBy(() -> authService.refreshToken(" "))
                    .isInstanceOf(InvalidRefreshTokenException.class)
                    .hasMessage("Refresh token must not be null or empty");
            verifyNoInteractions(refreshTokenService);
        }

        @Test
        @DisplayName("should throw InvalidRefreshTokenException when rotation is rejected")
        void shouldThrowWhenRotationRejected() {
            when(refreshTokenService.rotate("invalid-refresh")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.refreshToken("invalid-refresh"))
                    .isInstanceOf(InvalidRefreshTokenException.class)
                    .hasMessage("Invalid refresh token");
        }

        @Test
        @DisplayName("should throw InvalidRefreshTokenException when user not found")
        void shouldThrowWhenUserNotFound() {
            when(refreshTokenService.rotate("refresh-for-ghost"))
                    .thenReturn(Optional.of(new RefreshTokenService.IssuedRefreshToken(999L, "new-refresh")));
            when(userRepository.findById(999L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.refreshToken("refresh-for-ghost"))
                    .isInstanceOf(InvalidRefreshTokenException.class);
        }
    }

    @Nested
    @DisplayName("logout")
    class Logout {

        @Test
        @DisplayName("should delegate session revocation to RefreshTokenService")
        void shouldDelegateLogout() {
            authService.logout("refresh-token");

            verify(refreshTokenService).logout("refresh-token");
        }
    }

    // ======================== FORGOT PASSWORD ========================

    @Nested
    @DisplayName("forgotPassword")
    class ForgotPassword {

        @Test
        @DisplayName("should send reset email when user exists")
        void shouldSendResetEmailWhenUserExists() {
            ForgotPasswordRequest request = forgotPasswordRequest();
            User user = persistedUser();
            when(userRepository.findByEmailIgnoreCase("new@email.com")).thenReturn(Optional.of(user));
            when(passwordFingerprintService.compute(ENCODED_PASSWORD)).thenReturn("fingerprint-abc");
            when(jwtService.generatePasswordResetToken(1L, "fingerprint-abc"))
                    .thenReturn(RESET_TOKEN);

            ForgotPasswordResponse response = authService.forgotPassword(request);

            assertThat(response.message()).contains("password reset link has been sent");
            verify(emailService).sendPasswordResetEmail("new@email.com", "testuser",
                    "http://localhost:5173/auth/reset-password?token=" + RESET_TOKEN);
        }

        @Test
        @DisplayName("should return generic message when user not found (avoid enumeration)")
        void shouldReturnGenericMessageWhenUserNotFound() {
            ForgotPasswordRequest request = forgotPasswordRequest();
            when(userRepository.findByEmailIgnoreCase("new@email.com")).thenReturn(Optional.empty());

            ForgotPasswordResponse response = authService.forgotPassword(request);

            assertThat(response.message()).contains("password reset link has been sent");
            verify(emailService, never()).sendPasswordResetEmail(any(), any(), any());
            verify(jwtService, never()).generatePasswordResetToken(any(), any());
        }

        @Test
        @DisplayName("should return generic response and log when email service fails")
        void shouldReturnGenericWhenEmailServiceFails() {
            ForgotPasswordRequest request = forgotPasswordRequest();
            User user = persistedUser();
            when(userRepository.findByEmailIgnoreCase("new@email.com")).thenReturn(Optional.of(user));
            when(passwordFingerprintService.compute(any())).thenReturn("fingerprint-abc");
            when(jwtService.generatePasswordResetToken(any(), any())).thenReturn(RESET_TOKEN);
            doThrow(new RuntimeException("Email failed")).when(emailService)
                    .sendPasswordResetEmail(any(), any(), any());

            ForgotPasswordResponse response = authService.forgotPassword(request);

            assertThat(response.message()).contains("password reset link has been sent");
            verify(emailService).sendPasswordResetEmail(any(), any(), any());
        }
    }

    // ======================== RESET PASSWORD ========================

    @Nested
    @DisplayName("resetPassword")
    class ResetPassword {

        @Test
        @DisplayName("should reset password successfully")
        void shouldResetPasswordSuccessfully() {
            ResetPasswordRequest request = resetPasswordRequest();
            User user = persistedUser();
            JwtService.ResetPasswordData data =
                    new JwtService.ResetPasswordData(1L, "fingerprint-abc");

            when(jwtService.isResetPasswordToken(RESET_TOKEN)).thenReturn(true);
            when(jwtService.extractResetPasswordData(RESET_TOKEN)).thenReturn(data);
            when(userRepository.findById(1L)).thenReturn(Optional.of(user));
            when(passwordFingerprintService.matches(ENCODED_PASSWORD, "fingerprint-abc")).thenReturn(true);
            when(passwordEncoder.encode(NEW_PASSWORD)).thenReturn(NEW_ENCODED);

            ResetPasswordResponse response = authService.resetPassword(request);

            assertThat(response.message()).contains("successfully reset");
            verify(userRepository).save(user);
            verify(refreshTokenService).revokeAllForUser(1L);
            assertThat(user.getPasswordHash()).isEqualTo(NEW_ENCODED);
        }

        @Test
        @DisplayName("should throw when token type is not PASSWORD_RESET")
        void shouldThrowWhenTokenTypeIsNotReset() {
            ResetPasswordRequest request = resetPasswordRequest();
            when(jwtService.isResetPasswordToken(RESET_TOKEN)).thenReturn(false);

            assertThatThrownBy(() -> authService.resetPassword(request))
                    .isInstanceOf(InvalidResetPasswordTokenException.class);
        }

        @Test
        @DisplayName("should throw when token extraction fails")
        void shouldThrowWhenExtractDataFails() {
            ResetPasswordRequest request = resetPasswordRequest();
            when(jwtService.isResetPasswordToken(RESET_TOKEN)).thenReturn(true);
            when(jwtService.extractResetPasswordData(RESET_TOKEN)).thenThrow(new RuntimeException());

            assertThatThrownBy(() -> authService.resetPassword(request))
                    .isInstanceOf(InvalidResetPasswordTokenException.class);
        }

        @Test
        @DisplayName("should throw when user not found")
        void shouldThrowWhenUserNotFound() {
            ResetPasswordRequest request = resetPasswordRequest();
            JwtService.ResetPasswordData data =
                    new JwtService.ResetPasswordData(999L, "fingerprint-ghost");

            when(jwtService.isResetPasswordToken(RESET_TOKEN)).thenReturn(true);
            when(jwtService.extractResetPasswordData(RESET_TOKEN)).thenReturn(data);
            when(userRepository.findById(999L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.resetPassword(request))
                    .isInstanceOf(InvalidResetPasswordTokenException.class);
        }

        @Test
        @DisplayName("should throw when password hash has changed (token already used)")
        void shouldThrowWhenPasswordHashMismatch() {
            ResetPasswordRequest request = resetPasswordRequest();
            User user = persistedUser();
            user.setPasswordHash("$2a$12$differentHash");
            JwtService.ResetPasswordData data =
                    new JwtService.ResetPasswordData(1L, "fingerprint-abc");

            when(jwtService.isResetPasswordToken(RESET_TOKEN)).thenReturn(true);
            when(jwtService.extractResetPasswordData(RESET_TOKEN)).thenReturn(data);
            when(userRepository.findById(1L)).thenReturn(Optional.of(user));
            when(passwordFingerprintService.matches("$2a$12$differentHash", "fingerprint-abc")).thenReturn(false);

            assertThatThrownBy(() -> authService.resetPassword(request))
                    .isInstanceOf(InvalidResetPasswordTokenException.class)
                    .hasMessageContaining("already been used");
        }
    }
}
