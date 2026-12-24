package com.hedge.api.settings;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.hedge.user.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.LocalTime;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final SettingsService settingsService;

    @GetMapping
    public SettingsResponse get(@AuthenticationPrincipal Long userId) {
        return SettingsResponse.from(settingsService.get(userId));
    }

    // 세 값을 모두 받음
    @PutMapping
    public SettingsResponse change(
        @AuthenticationPrincipal Long userId, @Valid @RequestBody SettingsRequest request
    ) {
        return SettingsResponse.from(settingsService.change(userId,
            request.briefingEnabled(), LocalTime.parse(request.briefingTime()), request.suggestionEnabled()));
    }

    public record SettingsRequest(
        @NotNull(message = "필수예요.") Boolean briefingEnabled,

        // 22시부터 07시 전까지는 알림을 보내지 않음
        @NotNull(message = "필수예요.")
        @Pattern(regexp = "(0[7-9]|1\\d|2[01]):[0-5]\\d", message = "07:00부터 21:59 사이의 HH:mm 형식이어야 해요.")
        String briefingTime,

        @NotNull(message = "필수예요.") Boolean suggestionEnabled
    ) {
    }

    public record SettingsResponse(
        boolean briefingEnabled, @JsonFormat(pattern = "HH:mm") LocalTime briefingTime, boolean suggestionEnabled
    ) {

        static SettingsResponse from(User user) {
            return new SettingsResponse(user.isBriefingEnabled(), user.getBriefingTime(), user.isSuggestionEnabled());
        }
    }
}
