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
@Table(name = "file_media_variant")
public class FileMediaVariant {
    @Id
    @Column(name = "variant_key", length = 64)
    private String variantKey;
    @Column(name = "file_id", nullable = false)
    private Long fileId;
    @Column(name = "audio_stream_index", nullable = false)
    private Integer audioStreamIndex;
    @Column(name = "subtitle_stream_index", nullable = false)
    private Integer subtitleStreamIndex;
    @Column(name = "profile_key", nullable = false)
    private String profileKey;
    @Column(nullable = false)
    private Integer status;
    @Column(name = "progress_percent")
    private BigDecimal progressPercent;
    @Column(name = "manifest_path")
    private String manifestPath;
    @Column(name = "cache_bytes")
    private Long cacheBytes;
    @Column(name = "error_message", columnDefinition = "text")
    private String errorMessage;
    @Column(name = "started_at")
    private LocalDateTime startedAt;
    @Column(name = "completed_at")
    private LocalDateTime completedAt;
    @Column(name = "last_accessed_at")
    private LocalDateTime lastAccessedAt;
    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at", insertable = false, updatable = false)
    private LocalDateTime updatedAt;
}
