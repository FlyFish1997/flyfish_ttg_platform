package com.flyfish.prd.buff;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 增减益效果行仓储（批次 71 / D74，契约 §70.2 / §70.3）。
 *
 * 两个用途，各自一组方法：
 *
 * 1. 读：{@link #findByBuffIdOrderByEffectTargetAscAttrCodeAsc}（单条定义）与
 *    {@link #findByBuffIdInOrderByBuffIdAscEffectTargetAscAttrCodeAsc}（列表批量，**不做 N+1**）；
 * 2. 写：{@link #deleteAllOfBuff}——`PUT` 整体替换效果的「先删后插」那一步。
 *
 * ## 排序为什么要钉在方法名里
 *
 * 「按 `(effect_target, attr_code)` 升序」是读响应的**确定性**要求（同一份定义每次读回来的 `effects`
 * 顺序必须一样）：顺序放在方法名里，服务层的视图装配就不必再排一次，也不会出现「列表顺序与详情顺序不同」。
 * 排序交给 SQL 而不交给服务层内存排序，是因为这里已经不差一次 `order by`（与
 * `CampaignCharacterRepository` 的类注释同一条理由：NULL 排前还是排后由方言说了算，
 * 而本表 `attr_code` 的 NULL 只出现在非 ATTR 行、同一目标内最多一行，不存在「NULL 与 NULL 谁先」的问题）。
 *
 * ## 为什么删除写成批量 DML 而不是派生 `deleteByBuffId`
 *
 * 派生删除是「先查出来再逐行 `remove`」，而 Hibernate 的动作队列**先执行 insert 再执行 delete**——
 * 同一个 `(buff_id, effect_target, attr_code)` 在整体替换里会「先插新行、后删旧行」，
 * 撞 `uq_t_buff_effect` 变成 500。批量 `delete` 是直接下发的 DML（配 `flushAutomatically`
 * 先把事务里未落库的改动刷出去），它在语句执行时就生效，顺序问题从根上不存在
 * （与 `ScenarioForbiddenRepository#deleteAllOfScenario` 逐字同一条理由）。
 *
 * `clearAutomatically` 刻意**不开**：本方法之后读的是刚插入的新行与定义本体，
 * 而本表被删的行服务层一行都没加载过，没有需要失效的旧状态。
 */
public interface BuffEffectRepository extends JpaRepository<BuffEffectEntity, String> {

    /** 一条定义的全部效果行，按 `(effect_target, attr_code)` 升序（读响应的确定顺序）。 */
    List<BuffEffectEntity> findByBuffIdOrderByEffectTargetAscAttrCodeAsc(String buffId);

    /** 一批定义的全部效果行（列表页一次取完，顺序同上；调用方按 `buff_id` 分组）。 */
    List<BuffEffectEntity> findByBuffIdInOrderByBuffIdAscEffectTargetAscAttrCodeAsc(
            Collection<String> buffIds);

    /**
     * 删掉某条定义的**全部**效果行（`PUT` 整体替换的第一步，同事务内随后按新列表重建）。
     *
     * 返回删除行数：调用方可以据此断言「旧行确实被清掉了」，比"删了但不知道删了什么"更可查。
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from BuffEffectEntity e where e.buffId = :buffId")
    int deleteAllOfBuff(@Param("buffId") String buffId);
}
