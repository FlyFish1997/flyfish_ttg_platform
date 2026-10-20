package com.flyfish.prd.ability;

import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.talent.TalentDtos;

import java.util.List;

/**
 * 自带能力清单接口的传输对象（批次 29，契约 §36.3）。
 *
 * 读响应把**定义视图直接嵌进来**（`talents:[TalentView]` / `skills:[SkillView]`），
 * 不是只回 id 列表：维护页与卡面板要显示名称 / 类型 / 效果，一次请求就够了；
 * 定义另有自己的 GET 接口（与物品持有列表嵌物品字段同一条口径）。
 *
 * 注意：这里的 `TalentView` / `SkillView` 带**定义自身**的 `status`——清单行启用、
 * 但定义可能已停用，前端要按原状态显示（§36.3 自带清单那一行明文要求）。
 */
public final class AbilityDtos {

    private AbilityDtos() {
    }

    /**
     * 整体替换请求体（种族 / 职业共用）。
     *
     * 两列都**可空**，`null` 与 `[]` 同义 = 清空（§36.3 原文「两列都可空，`[]` = 清空」）。
     * 列表里的 id 必须是已存在且启用的定义（40422 / 40423 / 40000）。
     */
    public record SaveAbilitiesRequest(List<String> talentIds, List<String> skillIds) {
    }

    /** 种族自带能力清单视图：`{raceId, talents:[TalentView], skills:[SkillView]}`。 */
    public record RaceAbilityView(
            String raceId,
            List<TalentDtos.TalentView> talents,
            List<SkillDtos.SkillView> skills) {
    }

    /** 职业自带能力清单视图：`{professionId, talents:[TalentView], skills:[SkillView]}`。 */
    public record ProfessionAbilityView(
            String professionId,
            List<TalentDtos.TalentView> talents,
            List<SkillDtos.SkillView> skills) {
    }
}
