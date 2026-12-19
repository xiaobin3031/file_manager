package com.xiaobin.home.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "recycle_bin")
public class RecycleBin {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Integer userId;

    @Column(name = "item_type", nullable = false)
    private String itemType;

    @Column(name = "original_id", nullable = false)
    private Long originalId;

    @Column(name = "original_parent_id", nullable = false)
    private Long originalParentId;

    @Column(name = "original_name", nullable = false)
    private String originalName;

    @Column(name = "original_path")
    private String originalPath;

    @Column(name = "original_size")
    private Long originalSize;

    @Column(name = "original_file_type")
    private String originalFileType;

    @Column(name = "original_sort")
    private Integer originalSort;

    @Column(name = "deleted_at", nullable = false)
    private LocalDateTime deletedAt;

    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    @Column(name = "batch_id", nullable = false)
    private String batchId;

    @Column(nullable = false)
    private Boolean deleted = false;

    @Column(nullable = false)
    private String status = "active";
}
