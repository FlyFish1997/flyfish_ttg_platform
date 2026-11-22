package com.flyfish.prd.character;

import com.flyfish.prd.race.RaceAttrService;
import com.flyfish.prd.race.RaceAttrs;
import org.springframework.stereotype.Service;

/**
 * 角色**生命 / 精神 / 心灵点上限**的公式唯一实现（批次 96，契约 §89 / 业务规则 §41）。
 *
 * <h2>公式（2026-11-12 用户拍板）</h2>
 *
 * <pre>
 * 职业等级项 = floor(max(0, 职业等级) / 2)          // 整数除法向下取整
 * 生命上限   = 体质 × 10 + 等级 + 职业等级项
 *              + 种族体质族值 + 体质常驻三路修正
 * 精神上限   = 精神 × 10 + 等级 + 职业等级项
 *              + 种族精神族值 + 精神常驻三路修正
 * 心灵点上限 = floor(max(0, 等级) / 10)             // 按十取整；等级空 / 负按 0（批次 105 起）
 * </pre>
 *
 * <ul>
 *   <li>等级 / 职业等级 NULL 按 **0**（批次 95 / 契约 §88.2）；「向下取整」只作用于 `职业等级 / 2`。</li>
 *   <li>体质 / 精神是**基础值**；「天赋修正 + 技能修正 + 物品修正」是**对应属性的常驻三路修正**，
 *       加在 ×10 之后、**不加倍**（求和实现在 {@link CharacterCapModifierSource}）。</li>
 *   <li>「种族基础值」= 该种族的对应属性族值（{@code T_RACE_ATTR}；缺行 / NULL 按 0）。</li>
 * </ul>
 *
 * <h2>落点</h2>
 *
 * 生命 / 精神上限**重算后写入 `max_health_point` / `max_spirit_point` 列**（用户 2026-11-12 拍板），
 * 所以所有改变公式输入的入口都必须调 {@link #recomputeFor(CharacterEntity)}（或镜像侧对应写法）：
 * 建卡 / NPC 编辑数值 / 升级 / 加点 / 授予或禁用天赋 / 装配或拆下技能 / 装备 / 卸下 / 移除物品 /
 * 拉卡镜像 / 战役内升级、加点 / 复制卡。**任何地方不得再写第二份公式。**
 *
 * <p>上限变化**不补满、不夹取当前值**（沿用业务规则 §21.2）。
 */
@Service
public class CharacterCapService {

    private final RaceAttrService raceAttrService;
    private final CharacterCapModifierSource modifierSource;

    public CharacterCapService(RaceAttrService raceAttrService,
                               CharacterCapModifierSource modifierSource) {
        this.raceAttrService = raceAttrService;
        this.modifierSource = modifierSource;
    }

    /** 两个上限（都是 int，重算后不再为 NULL）。 */
    public record Caps(int maxHealthPoint, int maxSpiritPoint) {
    }

    /**
     * 按公式算两个上限。
     *
     * @param constitution           体质基础值（NULL 按 0）
     * @param spirit                 精神基础值（NULL 按 0）
     * @param level                  等级（NULL / 负按 0）
     * @param professionId           **职业**（批次 100）：空 / 空白 = 无职业 → 职业等级项按 0
     * @param professionLevel        职业等级（NULL / 负按 0；`/2` 向下取整）
     * @param raceId                 种族 id（决定种族族值；NULL / 缺行按 0）
     * @param modifierCharacterId    取常驻三路修正用的**实际角色卡** id；空 = 零修正
     */
    public Caps capsOf(Integer constitution, Integer spirit,
                       Integer level, String professionId, Integer professionLevel,
                       String raceId, String modifierCharacterId) {
        int levelValue = levelValue(level);
        int professionHalf = professionHalfOf(professionId, professionLevel);
        RaceAttrs race = raceAttrService.raceValues(raceId);
        CharacterCapModifierSource.Modifiers mods = modifiersOf(modifierCharacterId);
        int constitutionValue = nonNull(constitution);
        int spiritValue = nonNull(spirit);
        int maxHealth = constitutionValue * 10 + levelValue + professionHalf
                + race.constitution() + mods.constitution();
        int maxSpirit = spiritValue * 10 + levelValue + professionHalf
                + race.spirit() + mods.spirit();
        return new Caps(maxHealth, maxSpirit);
    }

    /**
     * 职业等级项 = `floor(max(0, 职业等级) / 2)`，**无职业时按 0**（批次 100）。
     *
     * <p>为什么必须看 `professionId`：批次 100 的独立验证报告 P3-2 指出，本类原来只读
     * `professionLevel`，而行动点上限（{@code CharacterProgressService#actionPointCapOf}）
     * 看的是 `professionId`——同一个「无职业但列里还留着历史职业等级」的卡，六个上限里会同时
     * 存在两套口径（生命 / 精神带职业项，行动点不带）。「无职业」在全项目只有一个表示
     * （`profession_id` 为空，契约 §80.1 / 业务规则 §36 R1），所以职业等级项也只认这一个判据。
     *
     * <p>正常路径下 `profession_id` 为空时 `profession_level` 也会被写 NULL
     * （{@code CharacterService#updateOfKind}），所以这一条只在历史脏数据上可见；
     * 但它让「界面文案」与「实现」重新对齐（文案一直写的就是「无职业时职业等级项按 0」）。
     */
    private static int professionHalfOf(String professionId, Integer professionLevel) {
        if (professionId == null || professionId.isBlank()) {
            return 0;
        }
        return levelValue(professionLevel) / 2;
    }

    /**
     * 重算一张**实际卡**的两个上限并写回列（调用方负责持久化 / 事务）。
     *
     * <p>常驻三路修正按这张卡自己的 `character_id` 取（天赋 / 被动技能 / 装备）。
     */
    public Caps recomputeFor(CharacterEntity card) {
        Caps caps = capsOf(
                card.getConstitution(), card.getSpirit(),
                card.getLevel(), card.getProfessionId(), card.getProfessionLevel(),
                card.getRaceId(), card.getCharacterId());
        card.setMaxHealthPoint(caps.maxHealthPoint());
        card.setMaxSpiritPoint(caps.maxSpiritPoint());
        return caps;
    }

    /**
     * 心灵点上限 = `floor(max(0, 等级) / 10)`（等级空按 0；整数除法即向下取整）。
     *
     * <p>批次 105（用户 2026-11-18）：由原来的 `max(0, 等级) % 10` 改成按十取整。
     * 例：等级 17 → 1、等级 20 → 2、等级 9 → 0（0 就是 0，不表示无上限）。
     */
    public int mindCapOf(Integer level) {
        return levelValue(level) / 10;
    }

    /**
     * 职业点上限 = `floor(max(0, 职业等级) / 10) + 1`（批次 121 用户口径修订；业务规则 §4.2 / Q-09）。
     *
     * <p>**入参是「职业等级」，不是角色等级**：职业等级 0 / NULL / 负 → 上限 **1**
     * （`+ 1` 这一项就是下限）；9 → 1、10 → 2、19 → 2、20 → 3。
     * 天赋 / 物品修正当前仍恒 **0**（§3.5 口径，{@code BattleModifiers.ZERO}），本批不参与公式。
     *
     * <p>本方法仍是**唯一公式实现**：战斗侧 {@code BattleService#professionCap} 与战役桌面侧
     * {@code CampaignBoardService} 都调用它，不再各写一遍（批次 121 收口）。
     *
     * <p>角色卡详情要显示「职业点 当前 / 上限」（2026-11-13 用户要求），所以这项推导值从这里出，
     * 不在 DTO 或前端另算一份。
     */
    public int professionCapOf(Integer professionLevel) {
        return levelValue(professionLevel) / 10 + 1;
    }

    private CharacterCapModifierSource.Modifiers modifiersOf(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            return CharacterCapModifierSource.Modifiers.ZERO;
        }
        CharacterCapModifierSource.Modifiers mods = modifierSource.residentModifiersOf(characterId);
        return mods == null ? CharacterCapModifierSource.Modifiers.ZERO : mods;
    }

    private static int levelValue(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }

    private static int nonNull(Integer value) {
        return value == null ? 0 : value;
    }
}
