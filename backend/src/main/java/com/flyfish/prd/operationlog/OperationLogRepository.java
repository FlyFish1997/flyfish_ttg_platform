package com.flyfish.prd.operationlog;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 操作日志仓库。
 *
 * 本批**只写不读**（契约 §30.1「不做」），所以除 {@code JpaRepository} 自带的方法外
 * 刻意不声明任何查询方法——没有读接口，就没有读需求。D34 复用时按需再加。
 */
public interface OperationLogRepository extends JpaRepository<OperationLogEntity, String> {
}
