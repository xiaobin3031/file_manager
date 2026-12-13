package com.xiaobin.home.dto.media;

public record MediaTrackDTO(
        Integer streamIndex,
        String type,
        String codec,
        String language,
        String title,
        boolean isDefault,
        Integer channels,
        String channelLayout,
        boolean requiresBurnIn
) {}
