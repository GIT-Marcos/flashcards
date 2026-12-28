package com.cards.api.unit;

import com.cards.api.dto.SecurityUser;
import com.cards.api.entity.User;
import com.cards.api.exception.ResourceNotFoundException;
import com.cards.api.infraestructure.mother.UserMother;
import com.cards.api.mapper.SecurityUserMapper;
import com.cards.api.repo.UserRepository;
import com.cards.api.service.CustomUserDetailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("CustomUserDetailService")
class CustomUserDetailServiceTest {

    @Mock
    private UserRepository userRepo;
    @Mock
    private SecurityUserMapper securityUserMapper;

    private CustomUserDetailService service;

    private static final SecurityUser SECURITY_USER = new SecurityUser(
            1L, "testuser", "test@email.com", "hashed", "UTC",
            List.of()
    );

    @BeforeEach
    void setUp() {
        service = new CustomUserDetailService(userRepo, securityUserMapper);
    }

    @Nested
    @DisplayName("loadUserByUsername")
    class LoadUserByUsername {

        @Test
        @DisplayName("should return SecurityUser when user exists")
        void shouldReturnUserWhenFound() {
            User user = UserMother.createMinimal("testuser", "test@email.com");
            when(userRepo.findByUsernameIgnoreCase("testuser")).thenReturn(Optional.of(user));
            when(securityUserMapper.toSecurityUser(user)).thenReturn(SECURITY_USER);

            UserDetails result = service.loadUserByUsername("testuser");

            assertThat(result).isEqualTo(SECURITY_USER);
        }

        @Test
        @DisplayName("should throw UsernameNotFoundException when user does not exist")
        void shouldThrowUsernameNotFound() {
            when(userRepo.findByUsernameIgnoreCase("ghost")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.loadUserByUsername("ghost"))
                    .isInstanceOf(UsernameNotFoundException.class)
                    .hasMessage("User not found");
        }
    }

    @Nested
    @DisplayName("loadByUserId")
    class LoadByUserId {

        @Test
        @DisplayName("should return SecurityUser when user exists")
        void shouldReturnUserWhenFound() {
            User user = UserMother.createMinimal("testuser", "test@email.com");
            when(userRepo.findById(1L)).thenReturn(Optional.of(user));
            when(securityUserMapper.toSecurityUser(user)).thenReturn(SECURITY_USER);

            assertThat(service.loadByUserId(1L)).isEqualTo(SECURITY_USER);
        }

        @Test
        @DisplayName("should throw ResourceNotFoundException when user does not exist")
        void shouldThrowResourceNotFound() {
            when(userRepo.findById(999L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.loadByUserId(999L))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }
}
