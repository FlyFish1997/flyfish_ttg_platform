package com.flyfish.prd.item;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 角色持有物品的查询。
 *
 * 三个口径都写在方法名里（不让调用方记得补条件）：
 *
 * 1. **列表只出「持有中」**——已移除的行是对外不存在的（{@link HoldStatuses}）；
 * 2. **可堆叠合并**按 `(character_id, item_id, status = HELD)` 找那一行（应用层校验第 11 条）；
 * 3. **槽位占用**按 `(character_id, equip_slot)` 查，**刻意不带 status**：唯一索引
 *    `uq_t_character_item_slot` 本身就不带 status，这里的查询要与约束口径一致，
 *    否则「已移除但留着槽位的脏行」会让装备走到提交时才炸成 500（40923 应当是前置拦截）。
 */
public interface CharacterItemRepository extends JpaRepository<CharacterItemEntity, String> {

    /** 角色持有的物品（只出持有中），按创建时间升序——与「先放的在前」一致。 */
    List<CharacterItemEntity> findByCharacterIdAndStatusOrderByCreatedAtAscCharacterItemIdAsc(
            String characterId, String status);

    /** 可堆叠合并的落点：同一角色同一物品的「持有中」行（至多一行，历史脏数据取最早的一行）。 */
    Optional<CharacterItemEntity> findFirstByCharacterIdAndItemIdAndStatusOrderByCreatedAtAsc(
            String characterId, String itemId, String status);

    /**
     * 该槽位上已有的行（**任意状态**，与唯一索引同口径）。
     *
     * 装备前用它给 {@code 40923}；约束 `uq_t_character_item_slot` 是并发下的最终防线。
     */
    Optional<CharacterItemEntity> findFirstByCharacterIdAndEquipSlotOrderByCreatedAtAsc(
            String characterId, String equipSlot);

    /**
     * 角色是否还有**散放物品**（`equip_slot` 为空且持有中）。
     *
     * 用途：展示 / 诊断口径（「背包里有东西」这件事本身）。**不再是写动作的守卫**——
     * 批次 103（契约 §95.3）起，卸下 / 移除已装备背包改为「人工确认后把散放物品一并搬走」，
     * 原来那条 `40016` 拒绝已废止。判定实现在 {@code CharacterItemService}。
     */
    boolean existsByCharacterIdAndStatusAndEquipSlotIsNull(String characterId, String status);
}
