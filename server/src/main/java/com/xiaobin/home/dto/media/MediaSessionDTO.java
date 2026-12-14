package com.xiaobin.home.dto.media;

import java.math.BigDecimal;
import java.util.List;

public record MediaSessionDTO(
        String sessionId,
        String status,
        BigDecimal progress,
        String playlistUrl,
        String subtitleUrl,
        Long durationMs,
        Integer selectedAudioStreamIndex,
        Integer selectedSubtitleStreamIndex,
        List<MediaTrackDTO> audioTracks,
        List<MediaTrackDTO> subtitleTracks,
        String error,
        Long resumePositionMs
) {}
