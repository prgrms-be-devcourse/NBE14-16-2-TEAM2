package com.hedge.api.security;

import com.hedge.user.UserRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.SecurityFilterChain;

// local이 아닌 모든 환경의 보안 설정. 상태 확인, 회원가입, 로그인 외에는 토큰이 있어야 함
@Configuration
@Profile("!local")
@RequiredArgsConstructor
public class SecurityConfig {

    private final UserRepository userRepository;

    // 토큰을 검사하면 만료된 토큰이 함께 왔을 때 다시 로그인할 수 없어, 두 주소만 따로 둠
    @Bean
    @Order(1)
    public SecurityFilterChain authFilterChain(HttpSecurity http) throws Exception {
        return http
            .securityMatcher("/api/auth/signup", "/api/auth/login")
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
            .build();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityErrorHandler errorHandler)
        throws Exception {
        return http
            .csrf(AbstractHttpConfigurer::disable) // 쿠키 대신 토큰을 쓰는 API
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(resourceServer -> resourceServer
                .jwt(jwt -> jwt.jwtAuthenticationConverter(this::toAuthentication))
                .authenticationEntryPoint(errorHandler)) // 토큰이 틀리거나 만료된 경우
            .exceptionHandling(handling -> handling
                .authenticationEntryPoint(errorHandler)
                .accessDeniedHandler(errorHandler))
            .build();
    }

    // principal은 LocalUserFilter와 같은 Long 타입 사용자 ID. 컨트롤러에서는 @AuthenticationPrincipal Long userId로 받음
    // 탈퇴한 사용자의 토큰은 만료 전이라도 거절해야 해서 요청마다 사용자가 있는지 확인. 지운 사용자의 ID는 다시 쓰이지 않음
    private AbstractAuthenticationToken toAuthentication(Jwt jwt) {
        Long userId = Long.valueOf(jwt.getSubject());
        if (!exists(userId)) {
            throw new InvalidBearerTokenException("User no longer exists");
        }
        return UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of());
    }

    private boolean exists(Long userId) {
        try {
            return userRepository.existsById(userId);
        } catch (RuntimeException e) {
            throw new UserLookupException(e);
        }
    }

    // DB 장애처럼 토큰이 맞는지 알 수 없는 경우. 401로 답하면 앱이 토큰을 지우고 로그인 화면으로 가므로 500으로 응답
    static class UserLookupException extends AuthenticationException {

        UserLookupException(RuntimeException cause) {
            super("User lookup failed", cause);
        }
    }
}
