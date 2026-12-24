package com.hedge.api.settings;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.user.User;
import com.hedge.user.UserRepository;
import java.time.LocalTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SettingsService {

    private final UserRepository userRepository;

    @Transactional(readOnly = true)
    public User get(Long userId) {
        // 토큰은 유효하지만 계정이 없으면 다시 로그인하게 함
        return userRepository.findById(userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHORIZED));
    }

    @Transactional
    public User change(Long userId, boolean briefingEnabled, LocalTime briefingTime, boolean suggestionEnabled) {
        User user = get(userId);
        user.changeSettings(briefingEnabled, briefingTime, suggestionEnabled);
        return user;
    }
}
