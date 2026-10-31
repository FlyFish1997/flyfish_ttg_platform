package com.flyfish.prd.position;

import com.flyfish.prd.characterability.EffectiveAttrsDtos;
import com.flyfish.prd.characterability.EffectiveAttributeService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色**体力点**的读写（`T_CHARACTER.stamina_point` / `max_stamina_point`）。
 *
 * **本类是体力读写的唯一实现**（Lead 裁定，kickoff §9 修订 3）：位置模块与战斗模块都走这里，
 * 谁都不许再写第二份体力 SQL——否则"同一个事实两个来源"，两边的扣减口径迟早分叉。
 *
 * # 为什么用 {@link JdbcTemplate} 而不是 JPA 实体
 *
 * `T_CHARACTER` 已经有实体 {@code CharacterEntity}，而它**刻意一个数值列都不映射**
 * （"实体上没有字段就没有写入口"）。为了几个数值列再建一个同表的实体，等于把同一张表的映射
 * 变成两份。所以这里按 `ReferenceValidator` 的既有做法，只读写需要的列。
 *
 * # 口径（批次 56 / 契约 §60.1 第 2 条，业务规则 §21.2；取代 kickoff §3.5 / Q2 的旧公式）
 *
 * - **上限（cap）= 等级 × 2 + 有效敏捷**；
 *   - 「等级」= `T_CHARACTER.level`，`NULL` 视为 **1**；
 *   - 「有效敏捷」= **基础敏捷**（`T_CHARACTER.agility`，`NULL` 视为 **0**）
 *     ＋ 天赋 `EFFECTIVE` 行 ＋ 已装配的**被动**技能 ＋ 已装备物品（`HELD` 且槽位非空）的
 *     敏捷修正——**不含角色临时状态、不含本场战斗增益**（§21.2 第 2 条：临时来源不计入上限）；
 *   - 常驻三路的求和**不在这里重写**：走 {@link EffectiveAttributeService#residentSumsWithoutState}
 *     （天赋 / 被动技能 / 物品的过滤条件只有那一份实现），本类只负责「等级 × 2 + 基础 + 常驻」。
 * - **上限是推导值**：每次都按公式算，`max_stamina_point` 只是它的落点列（契约 §60.1 第 2 条
 *   「`max_stamina_point` 只作落点列」）；因此**改了天赋 / 技能 / 装备，下一次读取立即体现**，
 *   没有缓存。上限提高**不补满**当前值（`stamina_point` 一个字节都不动）。
 * - **NULL = 未初始化 → 视为满值**：`stamina_point` 为 NULL 时，当前值 = cap。
 *   这不是"体力是 0"——角色卡的数值列本批没有任何写入口，把 NULL 读成 0 会让所有角色一步都走不动；
 * - **扣减**：`cost > 当前值` → **返回 `false` 且一行都不写**（调用方据此给 `40915`）；
 *   够 → 扣减并**把当前值与上限两列一起落库**（未初始化过的角色因此被初始化）；
 * - **永远不为负**：先判后写，非负是判定的结果而不是"夹"出来的；
 * - **回满**（进入战斗 / 每回合）走 {@link #refill}：当前值 = 上限 = cap。
 *   探索移动**不回满**——本类只提供入口，何时调用由调用方决定。
 *
 * 角色不存在时 {@link #of} 返回 `(cap, cap)`（等价于一个"未初始化"的空壳）；可读性由调用方
 * 先判（位置模块里角色存在性是 `40406` / `40302` 那一关的事）。
 */
@Component
public class CharacterStaminaStore {

    /** `level` 为 NULL 时的等级口径（kickoff 修订 3）。 */
    private static final int DEFAULT_LEVEL = 1;

    /** `agility` 为 NULL 时的敏捷口径（kickoff 修订 3）。 */
    private static final int DEFAULT_AGILITY = 0;

    private final JdbcTemplate jdbc;

    /**
     * 常驻三路（天赋 / 被动技能 / 装备）的求和——**只调用，不改它**。
     * 依赖方向：position → characterability → character（`CharacterUseAccess`），没有回边，
     * 所以不会成环；而「哪些来源计入有效敏捷」只有它一份实现。
     */
    private final EffectiveAttributeService effectiveAttributeService;

    public CharacterStaminaStore(JdbcTemplate jdbc,
                                 EffectiveAttributeService effectiveAttributeService) {
        this.jdbc = jdbc;
        this.effectiveAttributeService = effectiveAttributeService;
    }

    /**
     * 归一化后的体力。
     *
     * @param current 「现在还能用多少」——库里为 NULL 时已经是 cap（未初始化 = 满值）
     * @param cap     上限 = 等级 × 2 + 有效敏捷（等级 NULL 按 1、基础敏捷 NULL 按 0）
     */
    public record Stamina(int current, int cap) {
    }

    /** 读一个角色**归一化后**的体力（口径见类注释）。 */
    public Stamina of(String characterId) {
        List<Stamina> rows = jdbc.query(
                "select stamina_point, level, agility from public.t_character where character_id = ?",
                (rs, rowNum) -> {
                    Integer stored = (Integer) rs.getObject("stamina_point");
                    int cap = capOf((Integer) rs.getObject("level"), (Integer) rs.getObject("agility"),
                            residentAgilityOf(characterId));
                    return new Stamina(stored == null ? cap : stored, cap);
                },
                characterId);
        if (!rows.isEmpty()) {
            return rows.get(0);
        }
        int cap = capOf(null, null, effectiveAttributeService.residentSumsWithoutState(characterId));
        return new Stamina(cap, cap);
    }

    /**
     * 计算**推导上限**（批次 56 / 契约 §60.1 第 2 条）：`等级 × 2 + 基础敏捷 + 常驻三路敏捷`。
     *
     * `level` NULL → 1、基础 `agility` NULL → 0（kickoff 修订 3 的读法不变）；
     * 「常驻三路敏捷」= 天赋 `EFFECTIVE` + 已装配被动技能 + 已装备物品（不含角色状态 / 战斗增益）。
     * 私有实现细节：调用方只经 {@link #of} 读推导值，不直接调这里。
     */
    private int capOf(Integer level, Integer agility, EffectiveAttrsDtos.AttrValues resident) {
        int levelValue = level == null ? DEFAULT_LEVEL : level;
        int agilityValue = agility == null ? DEFAULT_AGILITY : agility;
        int residentAgility = resident == null ? 0 : resident.agility();
        return levelValue * 2 + agilityValue + residentAgility;
    }

    /**
     * 只取**常驻三路的敏捷**（天赋 / 被动技能 / 装备；不含角色状态与战斗增益）。
     * 单独一个方法是为了让 {@link #of} 的读法一眼看清"上限里到底加了几路"。
     */
    private EffectiveAttrsDtos.AttrValues residentAgilityOf(String characterId) {
        return effectiveAttributeService.residentSumsWithoutState(characterId);
    }

    /**
     * 扣体力。
     *
     * @return `true` = 已扣（`stamina_point` 与 `max_stamina_point` 两列一起落库）；
     *         `false` = **体力不足，一行都没写**（调用方据此给 `40915`，所以体力不可能被扣成负数）
     */
    public boolean deduct(String characterId, int cost) {
        Stamina stamina = of(characterId);
        if (cost > stamina.current()) {
            return false;
        }
        jdbc.update("update public.t_character"
                        + " set stamina_point = ?, max_stamina_point = ?, updated_at = ?"
                        + " where character_id = ?",
                stamina.current() - cost, stamina.cap(), LocalDateTime.now(), characterId);
        return true;
    }

    /**
     * 回满体力：`stamina_point = max_stamina_point = cap`。
     *
     * 供战斗侧调用（加参战者「进入战斗时回满」与 `rounds/next`「每回合回满」）。
     * 职业点等其他资源不在这里——那不是体力。
     *
     * @return 受影响行数（1 = 落库）
     */
    public int refill(String characterId) {
        Stamina stamina = of(characterId);
        return jdbc.update("update public.t_character"
                        + " set stamina_point = ?, max_stamina_point = ?, updated_at = ?"
                        + " where character_id = ?",
                stamina.cap(), stamina.cap(), LocalDateTime.now(), characterId);
    }
}
