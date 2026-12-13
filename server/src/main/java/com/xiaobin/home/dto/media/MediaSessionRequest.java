package com.xiaobin.home.dto.media;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class MediaSessionRequest {
    private Long fileId;
    private Integer audioStreamIndex;
    private Integer subtitleStreamIndex;
}
