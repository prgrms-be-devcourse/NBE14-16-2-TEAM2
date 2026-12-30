package com.hedge.api.user;

import com.hedge.api.auth.AuthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class UserController {

    private final AuthService authService;

    // 성공하면 앱이 앱 안의 브라우저 로그인과 저장한 토큰을 지움
    @PostMapping("/api/users/me/withdraw")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(@AuthenticationPrincipal Long userId, @Valid @RequestBody WithdrawRequest request) {
        authService.withdraw(userId, request.password());
    }

    public record WithdrawRequest(@NotBlank(message = "필수예요.") String password) {
    }
}
