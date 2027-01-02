package com.hedge.api.auth;

import com.hedge.api.security.TokenIssuer;
import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.user.User;
import com.hedge.user.UserDeletionService;
import com.hedge.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenIssuer tokenIssuer;
    private final UserDeletionService userDeletionService;

    public User signUp(String email, String password) {
        // DB의 중복 오류는 로그에 이메일을 남기므로 먼저 확인
        if (userRepository.existsByEmail(email)) {
            throw new BusinessException(AuthErrorCode.EMAIL_ALREADY_EXISTS);
        }
        try {
            return userRepository.saveAndFlush(new User(email, passwordEncoder.encode(password)));
        } catch (DataIntegrityViolationException e) {
            // 같은 이메일로 동시에 가입한 경우
            throw new BusinessException(AuthErrorCode.EMAIL_ALREADY_EXISTS, e);
        }
    }

    public String logIn(String email, String password) {
        return userRepository.findByEmail(email)
            .filter(user -> passwordEncoder.matches(password, user.getPasswordHash()))
            .map(user -> tokenIssuer.issue(user.getId()))
            .orElseThrow(() -> new BusinessException(AuthErrorCode.INVALID_CREDENTIALS));
    }

    // 로그인한 채로 둔 폰을 다른 사람이 써도 지울 수 없게 비밀번호를 다시 확인
    public void withdraw(Long userId, String password) {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHORIZED));
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new BusinessException(AuthErrorCode.INVALID_CREDENTIALS);
        }
        userDeletionService.delete(userId);
    }
}
