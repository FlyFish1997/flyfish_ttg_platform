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
 * # （D95 双轨，契约 §72 / 业务规则 §29 R3）：NPC 副本 / 玩家实际卡
 *
 * 战役上下文的读写入口是 {@link #ofByCampaignCharacter} / {@link #deductByCampaignCharacter} /
 * {@link #refillByCampaignCharacter}（按 {@code campaignCharacterId}）：NPC（有副本）读写
 * {@code T_CAMPAIGN_CHARACTER_SNAPSHOT} 的 {@code stamina} / {@code max_stamina} 列（jdbc，
 * 副本表刻意不建 JPA 实体——只有 Manager 一个写口，读口在 {@code CampaignSnapshotReader}）；
 * 玩家卡与旧入口 {@link #of} / {@link #deduct} / {@link #refill} 一样读写实际卡。
 * 分流判据只有一条 SQL（「有没有启用的镜像行」），不在调用方散 if。
 *
 * # 为什么用 {@link JdbcTemplate} 而不是 JPA 实体
 *
 * `T_CHARACTER` 已经有实体 {@code CharacterEntity}，而它**刻意一个数值列都不映射**
 * （"实体上没有字段就没有写入口"）。为了几个数值列再建一个同表的实体，等于把同一张表的映射
 * 变成两份。所以这里按 `ReferenceValidator` 的既有做法，只读写需要的列。
 *
 * # 口径（契约 §60.1 第 2 条，业务规则 §21.2；取代 kickoff §3.5 / Q2 的旧公式）
 *
 * - **上限（cap）= 等级 × 2 + 有效敏捷**；
 *   - 「等级」= `T_CHARACTER.level`，`NULL` 按 **0**（批次 95 / 契约 §88.2：数值空值一律按 0，原按 1）；
 *   - 「有效敏捷」= **基础敏捷**（`T_CHARACTER.agility`，`NULL` 视为 **0**）
 *     ＋ 天赋 `EFFECTIVE` 行 ＋ 已装配的**被动**技能 ＋ 已装备物品（`HELD` 且槽位非空）的
 *     敏捷修正——**不含角色临时状态、不含本场战斗增益**（§21.2 第 2 条：临时来源不计入上限）；
 *   - 常驻三路的求和**不在这里重写**：走 {@link EffectiveAttributeService#residentSumsWithoutState}
 *     （天赋 / 被动技能 / 物品的过滤条件只有那一份实现），本类只负责「等级 × 2 + 基础 + 常驻」。
 *   - （D95）**NPC 副本不重算上限**：上限沿用镜像时刻的 {@code max_stamina} 列——副本与实际卡
 *     已脱钩，实际卡后来改了天赋 / 装备不进战役（「镜像后实际变化不进战役」）。
 * - **上限是推导值**：实际卡每次都按公式算，`max_stamina_point` 只是它的落点列（契约 §60.1 第 2 条
 *   「`max_stamina_point` 只作落点列」）；因此**改了天赋 / 技能 / 装备，下一次读取立即体现**，
 *   没有缓存。上限提高**不补满**当前值（`stamina_point` 一个字节都不动）。
 * - **NULL = 空值 → 按 0**（批次 95 / 契约 §88.2：原「未初始化 = 满值」口径废止，空值与显式 0 不再区分）：
 *   `stamina_point` 为 NULL 时当前值读出 **0**，不是 cap。所以没填数值的卡进战役后体力是 0、
 *   走不动——这与「生命空按 0 → 鬼魂态」是同一条口径，修复入口是 NPC 数值编辑 / 验收种子补数值。
 *   （D95）副本侧同读法：{@code stamina} 为 NULL → 当前值 0。
 * - **扣减**：`cost > 当前值` → **返回 `false` 且一行都不写**（调用方据此给 `40915`）；
 *   够 → 扣减并**把当前值与上限两列一起落库**（未初始化过的角色因此被初始化）；
 * - **永远不为负**：先判后写，非负是判定的结果而不是"夹"出来的；
 * - **回满**走 {@link #refillByCampaignCharacter} / {@link #refill}：
 *   当前值 = 上限 = cap。**调用方只有一个时点：战役回合推进**
 *   （{@code BattleService#advanceCampaignRound}；回合是战役层的统一机制、不区分战斗与非战斗）。
 *   移动**不回满**——本类只提供入口，何时调用由调用方决定。
 *
 * 角色不存在时 {@link #of} 返回 `(0, cap)`（当前值空按 0 的空壳）；可读性由调用方
 * 先判（位置模块里角色存在性是 `40406` / `40302` 那一关的事）。
 */
@Component
public class CharacterStaminaStore {

    /** `level` 为 NULL 时的等级口径（批次 95 / 契约 §88.2：空值按 0；原按 1）。 */
    private static final int DEFAULT_LEVEL = 0;

    /** `agility` 为 NULL 时的敏捷口径（kickoff 修订 3）。 */
    private static final int DEFAULT_AGILITY = 0;

    private final JdbcTemplate jdbc;

    /**
     * （D95 双轨）生效卡面读口：本类的双轨入口（{@code ofByCampaignCharacter} 等）用它判
     * 「这行战役角色是 NPC 副本还是玩家实际卡」。依赖方向 position → campaignsnapshot 单向，
     * Reader 不回依赖 position，不会成环。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader snapshotReader;

    /**
     * 常驻三路（天赋 / 被动技能 / 装备）的求和——**只调用，不改它**。
     * 依赖方向：position → characterability → character（`CharacterUseAccess`），没有回边，
     * 所以不会成环；而「哪些来源计入有效敏捷」只有它一份实现。
     */
    private final EffectiveAttributeService effectiveAttributeService;

    public CharacterStaminaStore(JdbcTemplate jdbc,
                                 EffectiveAttributeService effectiveAttributeService,
                                 com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader snapshotReader) {
        this.jdbc = jdbc;
        this.effectiveAttributeService = effectiveAttributeService;
        this.snapshotReader = snapshotReader;
    }

    /**
     * 归一化后的体力。
     *
     * @param current 「现在还能用多少」——库里为 NULL 时读出 **0**（批次 95 / 契约 §88.2：空按 0）
     * @param cap     上限 = 等级 × 2 + 有效敏捷（等级 / 基础敏捷空按 0）
     */
    public record Stamina(int current, int cap) {
    }

    /** 读一个角色**归一化后**的体力（口径见类注释）。实际卡路径（含「无战役上下文」的旧调用）。 */
    public Stamina of(String characterId) {
        List<Stamina> rows = jdbc.query(
                "select stamina_point, level, agility from public.t_character where character_id = ?",
                (rs, rowNum) -> {
                    Integer stored = (Integer) rs.getObject("stamina_point");
                    int cap = capOf((Integer) rs.getObject("level"), (Integer) rs.getObject("agility"),
                            residentAgilityOf(characterId));
                    return new Stamina(stored == null ? 0 : stored, cap);
                },
                characterId);
        if (!rows.isEmpty()) {
            return rows.get(0);
        }
        int cap = capOf(null, null, effectiveAttributeService.residentSumsWithoutState(characterId));
        return new Stamina(0, cap);
    }

    /**
     * （D95 双轨）按**战役角色**读体力：有启用镜像行 → 读副本列（不回实际卡）；
     * 没有 → 玩家卡 / 无镜像，回实际卡口径（与 {@link #of} 同一读法）。
     *
     * 依赖 note：镜像仓储按包边界注入（position → campaignsnapshot 单向，无回边）。
     */
    public Stamina ofByCampaignCharacter(String campaignCharacterId) {
        com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats stats =
                snapshotReader.statsOf(campaignCharacterId);
        if (stats == null) {
            return of(null);   // 数据被外力改坏：没有镜像也没有实际卡，按"当前 0、上限 0"的空壳处理
        }
        if (stats.source() == com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats.Source.SNAPSHOT) {
            Integer cap = stats.mirror().getMaxStamina();
            int capValue = cap == null ? 0 : cap;
            Integer stored = stats.mirror().getStamina();
            // 当前体力空按 0（批次 95 / 契约 §88.2：不再「未初始化 = 满值」）。
            return new Stamina(stored == null ? 0 : stored, capValue);
        }
        return of(stats.actual().getCharacterId());
    }

    /**
     * 计算**推导上限**（契约 §60.1 第 2 条）：`等级 × 2 + 基础敏捷 + 常驻三路敏捷`。
     *
     * `level` / 基础 `agility` 空按 **0**（批次 95 / 契约 §88.2：数值空值一律按 0，原等级按 1）；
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
     * 扣体力（实际卡路径）。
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
     * （D95 双轨）按**战役角色**扣体力：有镜像行 → 扣副本 {@code stamina} 列（上限沿用镜像列）；
     * 没有 → 玩家卡，扣实际卡。不足时**哪边都不写**（调用方据此给 `40915`）。
     */
    public boolean deductByCampaignCharacter(String campaignCharacterId, int cost) {
        Stamina stamina = ofByCampaignCharacter(campaignCharacterId);
        if (cost > stamina.current()) {
            return false;
        }
        // 分流判据与读侧同一条：有没有启用镜像行。写 SQL 两份但口径一份（当前值 − cost、上限原样）。
        int updated = jdbc.update(
                "update public.t_campaign_character_snapshot"
                        + " set stamina = ?, updated_at = ?"
                        + " where campaign_character_id = ? and status = ?",
                stamina.current() - cost, LocalDateTime.now(), campaignCharacterId, "ENABLED");
        if (updated > 0) {
            return true;
        }
        return deduct(nullSafeCharacterId(campaignCharacterId), cost);
    }

    /**
     * 回满体力：`stamina_point = max_stamina_point = cap`（实际卡路径）。
     *
     * 调用点：战役回合推进（`BattleService#advanceCampaignRound`，而 `rounds/next` 现在也只是
     * 推进**战役回合**的入口——契约 §58 起回合引擎只剩战役层一份）。**没有「进入战斗时回满」这个时点**
     * （该口径随「回合不区分战斗 / 非战斗」一并废止）。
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

    /**
     * （D95 双轨）按**战役角色**回满体力：NPC 回满副本列（上限 = 镜像列）、玩家回满实际卡。
     * 回满值 = 读侧归一化的 cap（NULL 口径已在读侧处理）。
     */
    public void refillByCampaignCharacter(String campaignCharacterId) {
        Stamina stamina = ofByCampaignCharacter(campaignCharacterId);
        int updated = jdbc.update(
                "update public.t_campaign_character_snapshot"
                        + " set stamina = ?, max_stamina = ?, updated_at = ?"
                        + " where campaign_character_id = ? and status = ?",
                stamina.cap(), stamina.cap(), LocalDateTime.now(), campaignCharacterId, "ENABLED");
        if (updated > 0) {
            return;
        }
        String characterId = nullSafeCharacterId(campaignCharacterId);
        if (characterId != null) {
            refill(characterId);
        }
    }

    /**
     * 回退到实际卡 id（玩家卡路径）：走 Reader 取（不自己写 join——双轨读只有 Reader 一份实现）。
     */
    private String nullSafeCharacterId(String campaignCharacterId) {
        com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats stats =
                snapshotReader.statsOf(campaignCharacterId);
        return stats == null
                || stats.source() != com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats.Source.ACTUAL
                ? null : stats.actual().getCharacterId();
    }
}
