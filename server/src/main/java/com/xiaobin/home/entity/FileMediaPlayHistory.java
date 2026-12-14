package com.xiaobin.home.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "file_media_play_history", uniqueConstraints =
        @UniqueConstraint(name = "uk_user_file", columnNames = {"user_id", "file_id"}))
public class FileMediaPlayHistory {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Integer userId;
    @Column(name = "file_id", nullable = false)
    private Long fileId;
    @Column(name = "position_ms", nullable = false)
    private Long positionMs;
    @Column(name = "duration_ms")
    private Long durationMs;
    @Column(name = "last_played_at", nullable = false)
    private LocalDateTime lastPlayedAt;
    @Column(name = "is_completed", nullable = false)
    private Boolean completed;
    @Column(name = "audio_stream_index")
    private Integer audioStreamIndex;
    @Column(name = "subtitle_stream_index")
    private Integer subtitleStreamIndex;
    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at", insertable = false, updatable = false)
    private LocalDateTime updatedAt;
}
