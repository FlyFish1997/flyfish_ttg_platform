package com.flyfish.prd.characterability;

import java.time.LocalDateTime;

/**
 * 角色状态接口的传输对象（批次 34 / D56，契约 §41.3）。
 *
 * 本期没有「状态列表」端点——`CharacterStateView` 只作为 `SkillCastView.states`
 * （本次施放生成的**新建状态行**）返回；角色卡上「当前生效的来源」通过
 * `effective-attrs` 的 `modifiers`（`sourceType = STATE` + `remainingRounds`）展示。
 */
public final class CharacterStateDtos {

    private CharacterStateDtos() {
    }

    /**
     * 一条角色状态（契约 §41.3 的 `CharacterStateView`，10 项）。
     *
     * - `sourceType` 是**行上的** `source_type`（字典 `BATTLE_BUFF_SOURCE`：`SKILL` / `ITEM`），
     *   与有效属性明细里的 `STATE` 不是同一层：后者是「这一路叫状态」的展示分类；
     * - `sourceName` 是技能名 / 物品名（定义表摊进来的展示字段）；
     * - **已失效（`EXPIRED`）的行也照原状态返回**（行保留，约定 2），由 `remainingRounds` / `status` 区分。
     */
    public record CharacterStateView(
            String stateId,
            String characterId,
            String attrCode,
            Integer modifierValue,
            String sourceType,
            String sourceId,
            String sourceName,
            Integer remainingRounds,
            String status,
            LocalDateTime createdAt) {

        static CharacterStateView of(CharacterStateEntity row, String sourceName) {
            return new CharacterStateView(
                    row.getStateId(), row.getCharacterId(), row.getAttrCode(), row.getModifierValue(),
                    row.getSourceType(), row.getSourceId(), sourceName, row.getRemainingRounds(),
                    row.getStatus(), row.getCreatedAt());
        }
    }
}
