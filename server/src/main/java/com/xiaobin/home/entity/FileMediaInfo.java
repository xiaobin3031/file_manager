package com.xiaobin.home.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "file_media_info")
public class FileMediaInfo {
    @Id
    @Column(name = "file_id")
    private Long fileId;

    @Column(name = "format_name")
    private String formatName;
    @Column(name = "duration_ms")
    private Long durationMs;
    @Column(name = "bit_rate")
    private Long bitRate;

    @Column(name = "video_stream_index")
    private Integer videoStreamIndex;
    @Column(name = "video_codec_name")
    private String videoCodecName;
    @Column(name = "video_profile")
    private String videoProfile;
    private Integer width;
    private Integer height;
    @Column(name = "frame_rate")
    private BigDecimal frameRate;
    @Column(name = "pixel_format")
    private String pixelFormat;

    @Column(name = "source_size", nullable = false)
    private Long sourceSize;
    @Column(name = "source_mtime_ms", nullable = false)
    private Long sourceMtimeMs;
    @Column(name = "probe_status", nullable = false)
    private Integer probeStatus;
    @Column(name = "probe_error")
    private String probeError;
    @Column(name = "probe_version")
    private String probeVersion;
    @Column(name = "probed_at")
    private LocalDateTime probedAt;
    @Column(name = "raw_probe_json", columnDefinition = "longtext")
    private String rawProbeJson;

    @Column(name = "hls_path")
    private String hlsPath;
    @Column(name = "hls_completed")
    private Boolean hlsCompleted = Boolean.FALSE;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at", insertable = false, updatable = false)
    private LocalDateTime updatedAt;
}
