package com.xiaobin.home.repository;

import com.xiaobin.home.entity.RecycleBin;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

public interface RecycleBinDao extends JpaRepository<RecycleBin, Long> {
    List<RecycleBin> findByUserIdAndBatchIdAndDeletedFalse(Integer userId, String batchId);

    List<RecycleBin> findByUserIdAndDeletedFalseAndStatusOrderByDeletedAtDescIdDesc(Integer userId, String status);

    List<RecycleBin> findByUserIdAndItemTypeAndOriginalParentIdAndDeletedFalseOrderByIdAsc(
            Integer userId, String itemType, Long originalParentId);

    @Query("select r from RecycleBin r where r.deleted = false and r.expiresAt <= :now order by r.id asc")
    List<RecycleBin> findExpired(@Param("now") LocalDateTime now);

    List<RecycleBin> findByDeletedTrueAndStatusOrderByIdAsc(String status);

    List<RecycleBin> findByUserIdAndItemTypeAndOriginalId(Integer userId, String itemType, Long originalId);

    @Modifying
    @Transactional
    @Query("update RecycleBin r set r.deleted = true where r.id in :ids")
    void markDeleted(@Param("ids") List<Long> ids);
}
