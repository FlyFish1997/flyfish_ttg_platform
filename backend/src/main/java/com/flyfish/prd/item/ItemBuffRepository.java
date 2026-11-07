package com.flyfish.prd.item;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 物品增减益行仓储（{@code T_ITEM_BUFF}，契约 §78.1 / §78.2）。
 *
 * 两个用途，各自一组方法：
 *
 * 1. 读：{@link #findByItemIdInOrderByItemIdAscBuffIdAscTargetTypeAscTimingTypeAsc}
 *    （**唯一读法**：列表批量；详情 / 写接口回显也走它——单个物品只是「只有一个 id 的批量」，
 *    所以**不另立单条查询**，避免两个读法各自排序、各自漂移。**不做 N+1**）；
 * 2. 写：{@link #deleteAllOfItem}——`PUT` 整体替换的「先删后插」那一步。
 *
 * ## 排序为什么钉在方法名里
 *
 * 契约 §78.2 明文要求读侧 **`buffId` 升序**。同一增减益允许有多行（作用对象 / 时点不同），
 * 所以再按 `target_type`、`timing_type` 兜底，保证「同一份定义每次读回来顺序一样」。
 *
 * ## 为什么删除写成批量 DML 而不是派生 `deleteByItemId`
 *
 * 派生删除是「先查出来再逐行 `remove`」，而 Hibernate 的动作队列**先执行 insert 再执行 delete**——
 * 同一个 `(item_id, buff_id, target_type, timing_type)` 在整体替换里会「先插新行、后删旧行」，
 * 撞 `uq_t_item_buff` 变成 500。批量 `delete` 是直接下发的 DML（配 `flushAutomatically`
 * 先把事务里未落库的改动刷出去），它在语句执行时就生效，顺序问题从根上不存在
 * （与 {@code ScenarioForbiddenRepository#deleteAllOfScenario} 逐字同一条理由）。
 */
public interface ItemBuffRepository extends JpaRepository<ItemBuffEntity, String> {

    /** 一批物品的全部增减益行（列表页一次取完；调用方按 `item_id` 分组）。 */
    List<ItemBuffEntity> findByItemIdInOrderByItemIdAscBuffIdAscTargetTypeAscTimingTypeAsc(
            Collection<String> itemIds);

    /**
     * 删掉某个物品的**全部**增减益行（保存时整体替换的第一步，同事务内随后按新列表重建）。
     *
     * 返回删除行数：调用方可以据此断言「旧行确实被清掉了」。
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from ItemBuffEntity b where b.itemId = :itemId")
    int deleteAllOfItem(@Param("itemId") String itemId);
}
