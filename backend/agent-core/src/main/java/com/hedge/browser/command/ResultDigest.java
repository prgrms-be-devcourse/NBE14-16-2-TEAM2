package com.hedge.browser.command;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import tools.jackson.databind.json.JsonMapper;

final class ResultDigest {

    // 앱 설정이 바뀌어도 해시가 달라지지 않도록 따로 만듦
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private ResultDigest() {
    }

    static String of(CommandResult result) {
        try {
            byte[] json = JSON_MAPPER.writeValueAsString(result).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
