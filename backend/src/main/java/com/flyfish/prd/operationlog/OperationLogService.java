package com.flyfish.prd.operationlog;

import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 操作日志写入（批次 23 / D33，契约 §30.3）。
 *
 * **本批唯一写入点**是「整栋复原」；本批**没有读接口**——日志行只能由后端测试用 JDBC 查表证明。
 *
 * **事务边界在调用方**：这里**故意不加** {@code @Transactional}，也不加
 * {@code REQUIRES_NEW}——日志必须与业务写操作在**同一个事务**里（§30.3「日志写入与复原在同一事务：
 * 日志写失败 → 复原回滚」）。{@code saveAndFlush} 是为了让写失败**当场**抛出来，而不是拖到
 * 提交时才炸：两种情况都会回滚调用方事务，但当场抛出的堆栈好查。
 */
@Service
public class OperationLogService {

    private final OperationLogRepository repository;
    private final ObjectMapper objectMapper;

    public OperationLogService(OperationLogRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /**
     * 记一次关键写操作。
     *
     * @param operatorId 操作人 {@code user_id}（取当前登录用户，不由请求体传）
     * @param actionType 动作类别，取 {@link OperationLogActions}（字典 {@code OPERATION_ACTION}）
     * @param targetType 目标类型，如 {@code MAP_BUILDING}
     * @param targetId   目标主键
     * @param detail     附加说明，序列化成 JSON 文本落库；字段顺序按传入 Map 的迭代顺序
     *                   （调用方传 {@link LinkedHashMap} 即可得到稳定顺序）
     */
    public void record(String operatorId, String actionType, String targetType, String targetId,
                       Map<String, Object> detail) {
        // 复制成有序表：契约把 detail 的字段名写死了（mapId / mapName / buildingName），
        // 顺序稳定之后测试才能对 JSON 文本做确定性断言。
        String detailJson = objectMapper.writeValueAsString(new LinkedHashMap<>(detail));
        repository.saveAndFlush(OperationLogEntity.create(
                UserService.newId(), operatorId, actionType, targetType, targetId,
                detailJson, LocalDateTime.now()));
    }
}
