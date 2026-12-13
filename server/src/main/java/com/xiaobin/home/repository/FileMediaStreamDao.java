package com.xiaobin.home.repository;

import com.xiaobin.home.entity.FileMediaStream;
import com.xiaobin.home.entity.FileMediaStreamId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface FileMediaStreamDao extends JpaRepository<FileMediaStream, FileMediaStreamId> {
    List<FileMediaStream> findByFileIdOrderByStreamIndexAsc(Long fileId);
    @Transactional
    void deleteByFileId(Long fileId);
}
