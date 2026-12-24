package com.hedge.api.auth;

import com.hedge.user.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    // 토큰은 주지 않으므로 앱이 이어서 로그인
    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public SignupResponse signUp(@Valid @RequestBody SignupRequest request) {
        User user = authService.signUp(request.email(), request.password());
        return new SignupResponse(user.getId(), user.getEmail());
    }

    @PostMapping("/login")
    public LoginResponse logIn(@Valid @RequestBody LoginRequest request) {
        return new LoginResponse(authService.logIn(request.email(), request.password()));
    }

    public record SignupRequest(
        @NotBlank(message = "필수예요.")
        @Email(message = "이메일 형식이 아니에요.")
        @Size(max = 254, message = "254자 이하여야 해요.")
        String email,

        // 공백을 뺀 ASCII 문자. BCrypt는 72바이트까지만 쓰므로 한글처럼 여러 바이트인 문자는 받지 않음
        @NotNull(message = "필수예요.")
        @Pattern(regexp = "[!-~]{8,64}", message = "공백 없이 영문, 숫자, 특수문자로 8자 이상 64자 이하여야 해요.")
        String password
    ) {
    }

    public record SignupResponse(Long id, String email) {
    }

    public record LoginRequest(
        @NotBlank(message = "필수예요.") String email,
        @NotBlank(message = "필수예요.") String password
    ) {
    }

    public record LoginResponse(String accessToken) {
    }
}
