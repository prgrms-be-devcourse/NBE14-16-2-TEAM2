package com.hedge.api.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

// local이 아닌 모든 환경의 보안 설정. 상태 확인 외에는 모두 차단
// 로그인 담당이 할 일: JWT 검증 추가, 회원가입과 로그인 주소 허용
// 로그인 정보의 principal은 LocalUserFilter와 같은 Long 타입 사용자 ID로 맞춤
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
                .anyRequest().authenticated())
            .exceptionHandling(handling -> handling
                .authenticationEntryPoint(errorHandler)
                .accessDeniedHandler(errorHandler))
            .build();
    }
}
