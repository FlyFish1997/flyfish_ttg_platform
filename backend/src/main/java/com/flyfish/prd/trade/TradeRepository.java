package com.flyfish.prd.trade;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 交易主记录查询（`T_TRADE`）。
 *
 * 三条口径写在方法名里，别让调用方记得补条件：
 * 1. **记录查询** = 本人参与的（发起人或对方），**按创建时间倒序、最多 200 条**（契约 §32.4）；
 * 2. **待确认列表** = 只出 `PENDING`，分 incoming（对方 = 我）/ outgoing（发起人 = 我）两个方向；
 * 3. 本批**不提供**管理员审计视图（§32.3），所以没有「查全部」的方法。
 */
public interface TradeRepository extends JpaRepository<TradeEntity, String> {

    /**
     * 本人参与的交易记录：`initiator_user_id = 我 OR counterparty_user_id = 我`，创建时间倒序，最多 200 条。
     *
     * `Top200` 的截断在 SQL 层完成，不在服务层 `limit`——避免把整表读进内存再截。
     */
    List<TradeEntity> findTop200ByInitiatorUserIdOrCounterpartyUserIdOrderByCreatedAtDesc(
            String initiatorUserId, String counterpartyUserId);

    /** 收到的待确认请求：对方 = 我 且状态 = PENDING（§32.4 第 7 行 incoming）。 */
    List<TradeEntity> findByCounterpartyUserIdAndStatusOrderByCreatedAtDesc(
            String counterpartyUserId, String status);

    /** 我发出的待确认请求：发起人 = 我 且状态 = PENDING（outgoing）。 */
    List<TradeEntity> findByInitiatorUserIdAndStatusOrderByCreatedAtDesc(
            String initiatorUserId, String status);
}
