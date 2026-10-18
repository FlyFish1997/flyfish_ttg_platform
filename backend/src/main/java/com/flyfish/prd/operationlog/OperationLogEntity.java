package com.flyfish.prd.operationlog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 操作日志。对应 {@code T_OPERATION_LOG}（批次 23 / D33 新建，契约 §30.2）。
 *
 * **只写不读**：本批没有日志读接口，这张表的行只能由后端测试用 JDBC 查表证明
 * （§30.7 效力边界 ①）。行一旦写入就是留痕，业务侧没有任何接口能改它。
 *
 * 表结构真源是 {@code tools/schema/designs/t-operation-log.json} →
 * {@code schema.sql}；这里只是 JPA 映射，**不要反向改表**（{@code ddl-auto: none}）。
 *
 * 11 个字段里 {@code reserve_1..3} 是项目统一的备用列，本批不写。
 */
@Entity
@Table(name = "T_OPERATION_LOG")
public class OperationLogEntity {

    /** 日志ID：varchar(32)，由程序生成（与全项目主键同一套 UUID 去横杠）。 */
    @Id
    @Column(name = "LOG_ID", length = 32, nullable = false)
    private String logId;

    /** 操作人（{@code user_id}）。 */
    @Column(name = "OPERATOR_ID", length = 32)
    private String operatorId;

    /** 动作类别（取字典 {@code OPERATION_ACTION}，如 {@code MAP_BUILDING_RESTORE}）。 */
    @Column(name = "ACTION_TYPE", length = 64)
    private String actionType;

    /** 目标类型（如 {@code MAP_BUILDING}）。 */
    @Column(name = "TARGET_TYPE", length = 64)
    private String targetType;

    /** 目标主键（按 {@code target_type} 解释）。 */
    @Column(name = "TARGET_ID", length = 32)
    private String targetId;

    /** 附加说明：JSON 文本（本批写 {@code mapId / mapName / buildingName}）。 */
    @Column(name = "DETAIL", length = 2000)
    private String detail;

    /** 操作发生时间；本批 {@code created_at} 与 {@code updated_at} 同值。 */
    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected OperationLogEntity() {
    }

    /**
     * 造一行日志。时间只收一个参数：{@code created_at = updated_at = 操作时间}
     * 是契约 §30.3 写死的，不留给调用方传错的机会。
     */
    public static OperationLogEntity create(String logId,
                                            String operatorId,
                                            String actionType,
                                            String targetType,
                                            String targetId,
                                            String detail,
                                            LocalDateTime operatedAt) {
        OperationLogEntity row = new OperationLogEntity();
        row.setLogId(logId);
        row.setOperatorId(operatorId);
        row.setActionType(actionType);
        row.setTargetType(targetType);
        row.setTargetId(targetId);
        row.setDetail(detail);
        row.setCreatedAt(operatedAt);
        row.setUpdatedAt(operatedAt);
        return row;
    }

    public String getLogId() {
        return logId;
    }

    public void setLogId(String logId) {
        this.logId = logId;
    }

    public String getOperatorId() {
        return operatorId;
    }

    public void setOperatorId(String operatorId) {
        this.operatorId = operatorId;
    }

    public String getActionType() {
        return actionType;
    }

    public void setActionType(String actionType) {
        this.actionType = actionType;
    }

    public String getTargetType() {
        return targetType;
    }

    public void setTargetType(String targetType) {
        this.targetType = targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public void setTargetId(String targetId) {
        this.targetId = targetId;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
