package com.hedge.api.security;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.SecurityFilterChain;

// local이 아닌 모든 환경의 보안 설정. 상태 확인, 회원가입, 로그인 외에는 토큰이 있어야 함
@Configuration
@Profile("!local")
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityErrorHandler errorHandler)
        throws Exception {
        return http
            .csrf(AbstractHttpConfigurer::disable) // 쿠키 대신 토큰을 쓰는 API
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/signup", "/api/auth/login").permitAll()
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
    private AbstractAuthenticationToken toAuthentication(Jwt jwt) {
        return UsernamePasswordAuthenticationToken.authenticated(Long.valueOf(jwt.getSubject()), null, List.of());
    }
}
