package com.flyfish.prd.operationlog;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 操作日志仓库。
 *
 * 本批**只写不读**（契约 §30.1「不做」），所以除 {@code JpaRepository} 自带的方法外
 * 刻意不声明任何查询方法——没有读接口，就没有读需求。D34 复用时按需再加。
 *
 * 批次 45（D71，契约 §51.5）加了一条**进程内读**（不是对外接口）：`GET ai/config` 要回
 * `lastAutoPause`，取该战役最近一条**由系统写入**的暂停日志。仍然没有 HTTP 读接口。
 */
public interface OperationLogRepository extends JpaRepository<OperationLogEntity, String> {

    /**
     * 某个目标上、某个操作者的某一类日志（新的在前）——批次 45 的 `lastAutoPause` 用它。
     *
     * 四个条件全是等值，排序只用 `created_at`；同一毫秒的多行不保证顺序，但暂停日志
     * 天然一条（失败即暂停、托管已关后不再重复写），所以不需要第二排序键。
     */
    List<OperationLogEntity> findByTargetTypeAndTargetIdAndOperatorIdAndActionTypeOrderByCreatedAtDesc(
            String targetType, String targetId, String operatorId, String actionType);
}
