package com.xiaobin.home.repository;

import com.xiaobin.home.entity.FileMediaVariant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface FileMediaVariantDao extends JpaRepository<FileMediaVariant, String> {
    List<FileMediaVariant> findByStatusAndLastAccessedAtBefore(Integer status, LocalDateTime cutoff);
    List<FileMediaVariant> findByStatusAndCompletedAtBefore(Integer status, LocalDateTime cutoff);
}
