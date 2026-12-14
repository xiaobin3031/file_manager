package com.xiaobin.home.repository;

import com.xiaobin.home.entity.FileMediaPlayHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface FileMediaPlayHistoryDao extends JpaRepository<FileMediaPlayHistory, Long> {
    Optional<FileMediaPlayHistory> findByUserIdAndFileId(Integer userId, Long fileId);
}
