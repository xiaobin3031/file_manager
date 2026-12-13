package com.xiaobin.home.repository;

import com.xiaobin.home.entity.FileMediaStream;
import com.xiaobin.home.entity.FileMediaStreamId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FileMediaStreamDao extends JpaRepository<FileMediaStream, FileMediaStreamId> {
    List<FileMediaStream> findByFileIdOrderByStreamIndexAsc(Long fileId);
    void deleteByFileId(Long fileId);
}
