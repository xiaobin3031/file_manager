package com.xiaobin.home.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "file_media_stream")
@IdClass(FileMediaStreamId.class)
public class FileMediaStream {
    @Id
    @Column(name = "file_id")
    private Long fileId;
    @Id
    @Column(name = "stream_index")
    private Integer streamIndex;

    @Column(name = "stream_type", nullable = false)
    private String streamType;
    @Column(name = "codec_name")
    private String codecName;
    @Column(name = "codec_long_name")
    private String codecLongName;
    private String profile;
    private String language;
    private String title;
    @Column(name = "is_default")
    private Boolean defaultTrack;
    @Column(name = "is_forced")
    private Boolean forced;
    private Integer width;
    private Integer height;
    @Column(name = "frame_rate")
    private java.math.BigDecimal frameRate;
    @Column(name = "pixel_format")
    private String pixelFormat;
    @Column(name = "sample_rate")
    private Integer sampleRate;
    private Integer channels;
    @Column(name = "channel_layout")
    private String channelLayout;
    @Column(name = "bit_rate")
    private Long bitRate;
    @Column(name = "raw_stream_json", columnDefinition = "longtext")
    private String rawStreamJson;
}
