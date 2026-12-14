package com.xiaobin.home.dto.media;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class MediaPlaybackProgressRequest {
    private Long positionMs;
    private Integer audioStreamIndex;
    private Integer subtitleStreamIndex;
    private Boolean completed;
}
