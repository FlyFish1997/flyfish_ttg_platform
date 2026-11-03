package com.flyfish.prd.scenario.forbidden;

/**
 * 禁用清单的类型码值，对应字典 {@code FORBIDDEN_TYPE}（批次 70 / 契约 §69.2 / 业务规则 §27）。
 *
 * 与 {@code ItemTypes} / {@code CharacterKinds} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码引用它时的名字。
 *
 * ## 为什么「物品」一类要单独说明（契约 §69.2 表格原文）
 *
 * `ITEM` 覆盖**全部物品类型**——装备、消耗品、材料、货币都算。用户原话是
 * 「不可携带的物品（含装备）」，而本项目的物品模型是「武器 / 防具 / 背包 / 消耗品 / 材料 / 货币 /
 * 其他」七类共用 {@code T_ITEM}，所以清单只留一个粗类，不按 {@code ITEM_TYPE} 细分：
 * 再细分一层等于把「这个剧本不许带什么」的判定拆成两处（清单 + 物品类型），
 * 而用户要的是一句「这些物品带不进来」。
 *
 * ## 类别词为什么写成常量而不是每次去查字典
 *
 * 契约 §69.5 把消息里的三个类别词**逐字钉死**为「技能」「天赋」「物品」（并与字典
 * `itemLabel` 一致）。这是一句对外文案的一部分，不是可随时改的管理数据——查一次字典再拼
 * 只是多一次查询与一处空值分支，改不了任何东西。所以这里给编译期名字，
 * 字典仍是码值真源（`forbidden_type` 列的取值仍由 {@code DictService} 校验）。
 */
public final class ScenarioForbiddenTypes {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "FORBIDDEN_TYPE";

    /** 技能（指向 {@code T_SKILL.skill_id}）。 */
    public static final String SKILL = "SKILL";

    /** 天赋（指向 {@code T_TALENT.talent_id}）。 */
    public static final String TALENT = "TALENT";

    /** 物品（指向 {@code T_ITEM.item_id}），含装备 / 消耗品 / 材料 / 货币等全部物品类型。 */
    public static final String ITEM = "ITEM";

    /** 消息里的类别词（契约 §69.5 逐字；与字典 `FORBIDDEN_TYPE` 的 `itemLabel` 一致）。 */
    public static final String LABEL_SKILL = "技能";
    public static final String LABEL_TALENT = "天赋";
    public static final String LABEL_ITEM = "物品";

    private ScenarioForbiddenTypes() {
    }
}
