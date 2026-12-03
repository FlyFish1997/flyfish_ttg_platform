package com.flyfish.prd.battle;

import com.flyfish.prd.building.BuildingZoneLookup;
import com.flyfish.prd.building.MapBuildingStatuses;
import com.flyfish.prd.campaign.CampaignVisibilityGuard;
import com.flyfish.prd.campaignevent.CampaignCharacterEventService;
import com.flyfish.prd.common.SearchKeywords;
import com.flyfish.prd.dialogue.CampaignDialogueService;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterProgressService;
import com.flyfish.prd.characterability.CharacterStates;
import com.flyfish.prd.characterability.EffectiveAttrsDtos;
import com.flyfish.prd.characterability.EffectiveAttributeService;
import com.flyfish.prd.characterability.SkillCastService;
import com.flyfish.prd.characterability.SkillHoldStatuses;
import com.flyfish.prd.characterability.TalentHoldStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.item.CharAttrs;
import com.flyfish.prd.item.EquipSlots;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemStatuses;
import com.flyfish.prd.item.ItemTypes;
import com.flyfish.prd.item.ItemUseService;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.movement.MovementDtos;
import com.flyfish.prd.movement.MovementManager;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentStatuses;
import com.flyfish.prd.user.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 战斗模块（契约 §16，规则正本 `业务规则契约.md` §3.5，用户 2026-10-12 逐字口径）。
 *
 * # 六个"最容易做错的地方"在这里怎么落地
 *
 * 1. **掷骰可复现**：骰值是 `(本场战斗的 random_seed,第几次掷骰)` 的**纯函数**
 *    （{@link BattleDice}），序号来自**已落库的 `hit_roll` 条数**。所以「重放同一串请求」与
 *    「对账历史骰值」都不依赖进程内状态；
 * 2. **本批恒为 0 的修正**：天赋 / 物品修正与技能基础伤害统一从
 *    {@link BattleModifiers#ZERO} 进来（§16.2 第 5 步），算式里留着位置；
 *    **武器修正是例外**——（契约 §44）起 `WEAPON_DAMAGE` 从所选武器的 `T_ITEM.weapon_damage` 取值
 *    （空手 0），`SKILL_DAMAGE` 的武器修正仍按 0（§44.7 效力边界 ⑤：技能公式一字不改）；
 * 3. **格子加成真的被读**：出手方格读 `HIT` / `DAMAGE`、目标格读 `DODGE` / `DAMAGE_REDUCTION` / `DEFENSE`
 *    （`T_ATTR_VALUE`，`owner_type` = `MAP_CELL` 或 `MAP_BUILDING_CELL`，校验第 36 条）——
 *    有落位物化格用落位格，否则用地图底色格；目标格减免 = `DAMAGE_REDUCTION + DEFENSE`
 *    （契约 §52.4）；
 * 4. **不可战斗按战役记**：生命值归零写 `T_CAMPAIGN_CHARACTER.combat_status = UNFIGHTABLE`，
 *    **不动 `T_CHARACTER.status`**、**不新增阵亡 / 退役码值**（决策 34）；
 * 5. **体力不会被扣成负数**：不足直接 `40915`，先判后写（校验第 27 条）。
 *    **体力读写只有一份实现**——`position/CharacterStaminaStore`（Lead 裁定 Q2）：
 *    `NULL` 读出按 **0**（批次 95 / 契约 §88.2：数值空值一律按 0；上限 = 等级 × 2 + 敏捷，
 *    `level` / `agility` NULL 都按 0），扣减时把当前值与上限一起落库，所以本类**一行体力 SQL 都没有**；
 * 6. **跨界引用拦在查询条件里**：参战者查询一律带 `battle_id` 条件、角色卡查询一律判
 *    「属于本战役且在用」，所以"拿别场战斗的参战者 / 别场战役的卡"根本查不出来 → `40413` / `40400`。
 *
 * # 权限（契约 §16.1 + §16.5 的逐端点表）
 *
 * - **写** = 该战役的店家（含管理员）；玩家账号在 Controller 上就被 `40300` 挡掉；
 * - **读** = 该战役的店家 ∪ **在团成员**（沿用 §14.1 的战役可见性）；
 * - 判定分三类：**不可见 → `40412`**（不承认它存在）、**是店家但不是这个战役的店家 → `40302`**、
 *   **角色不允许 → `40300`**。§16.5 的逐端点表把 `40302` 明确写成「店家但不是这个战役的」，
 *   本类照该表实现（与战役端点的 `40411` 读法不同，已在完成报告里点名）。
 *
 * # 刻意不发明的东西
 *
 * - （契约 §16）的「不判胜负 / 不做中途退出 / 不提供恢复可战斗 / 不做增益」（Q-70 ~ Q-73）
 *   **已在契约 §38 由 §38 落地**（见下节）；契约 §39 起本类**加** `ITEM_USE` / `SKILL_CAST`
 *   两种行动（§39）；契约 §40 起**把天赋 / 被动技能效果并进常驻公式**（D54，§40，见下节）；
 * - **战斗移动不重复建筑内外判定**（§12.4 的 `40909`–`40911`）：契约给 `actions` 的错误码表里
 *   没有它们，本批只做「越界 / 不可通行 / 同格占位 / 体力」（§16.2 的字段表逐条）。
 *
 * # （契约 §52）在这份实现上的增量
 *
 * - **先手第 1 步转正**：{@link #hasGuaranteedInitiative} 从占位变成四路真查询——
 *   天赋（持有且 `EFFECTIVE` + 定义启用）/ 技能（`EQUIPPED` + 定义启用，主动被动都算）/
 *   物品（`HELD` + 槽位非空 + 定义启用）/ 本场等待生效增益（`remaining_rounds > 0`），
 *   任一路 `first_strike = 1` 即成立（§52.3）；**每个参战者只查一次**（在
 *   {@link #resolveInitiative} 排序前先算成 map，比较器只读结果、不再重复发 SQL）；
 * - **先手排序**：先按「是否必然先手」分组（有者在前），**组内继续**逐项比较五项属性 →
 *   加入时间 → `participant_id`；双方都有必然先手时就是「继续逐项比较」，不重掷、不报错（§52.1 第 2 条）；
 * - **`DEFENSE` 落进目标减免**：目标格减免合计 = `DAMAGE_REDUCTION + DEFENSE`（同一读取路径
 *   {@link CellBonus#targetReduction()}），`SKILL_DAMAGE` 与 `WEAPON_DAMAGE` 两种伤害都读；
 *   `DODGE` / `HIT` / `DAMAGE` 的既有口径一字不改（§52.4）；
 * - **增益**：`ApplyBuffRequest` / `BattleBuffView` 加 `firstStrike`（可选、缺省 0、只收 0/1，
 *   非 0/1 → `40000`，校验第 68 条）；增益行只在**重算先手**时影响顺序（§52.10）。
 *
 * # （D65，契约 §45）在这份实现上的增量
 *
 * - 经验结算不再直接写 `T_CHARACTER.exp`：每人算出的 `expAwarded` 交给
 *   {@link CharacterProgressService#applyExperience} 落库（**批次 84 起只累加经验**——自动升级已废止，
 *   等级不变、`levelsGained` 恒 0；升级改由 `CharacterGrowthService#levelUp` 手动触发）；
 * - `ExpAwardView` 追加升级回执 4 项（`levelAfter` / `levelsGained` /
 *   `professionLevelAfter` / `professionLevelsGained`），`BATTLE_EXP_GRANT` 日志 `detail` 追加
 *   `levelBefore` / `levelAfter` / `professionLevelBefore` / `professionLevelAfter`
 *   （批次 84 起前后等级恒相同，字段保留给历史日志与回执形状）；
 * - `expAwarded = 0`（等级差修正把经验压到 0）时升级服务**什么都不写**，
 *   战斗仍照常写日志（「发了 0 点」也是一条事实）。
 *
 * # （契约 §44）在这份实现上的增量
 *
 * - `execute` 的 `actionType` 再扩一个 `WEAPON_DAMAGE`：`targetCampaignCharacterId` 必填
 *   （`40000` / `40413` / `40935`），`characterItemId` **可省**（省 = 空手、武器修正 0）；
 *   给了则必须是行动者角色卡身上 `HELD` 的**启用武器、且已装备在左右手槽**
 *   （行不存在 / 不属于行动者 → `40416`，其余不合格 → `40000`，§44.3 第 1 步）；
 * - 命中与 `SKILL_DAMAGE` **同一公式、同一 1d20 序列**（命中判定收拢在 {@link #resolveHit} 一份实现）；
 * - 伤害 = 武器修正（`weapon_damage`，空手 0）+ 力量 + 精神 − 目标体质 − **目标力量**
 *   − 目标减伤(0) + 出手格 `DAMAGE` − 目标格 `DAMAGE_REDUCTION`（契约 §52 起再加目标格 `DEFENSE`，
 *   §52.4）；天赋修正仍按 0。
 *   与技能伤害的差异只有两处：目标端减项是**目标力量**（技能用目标魅力）、且**没有**「技能情况」基数项；
 * - **胜负自动判定**的触发条件从「只 `SKILL_DAMAGE`」扩为「`SKILL_DAMAGE` 或 `WEAPON_DAMAGE`」
 *   （§44.3 第 6 步，含未命中）；判定逻辑本身一字不改，`SKILL_DAMAGE` 行为不变。
 *
 * # （D54，契约 §40）在这份实现上的增量
 *
 * - **有效属性扩到四路**：先手 / 命中 / 伤害里的五项属性改读
 *   「角色卡有效属性（基础 + 天赋 `EFFECTIVE` 行 + 已装配 `PASSIVE` 技能 + 已装备物品）
 *   + 本场生效增益」；常驻三路只有一份实现——{@link EffectiveAttributeService}（本类不再自己查），
 *   **§3.5 公式结构一个字不改**；增益仍是临时来源（`remaining_rounds > 0`，到期不再加成）；
 * - **被动技能不得施放**：`SKILL_CAST` 的定义 `skill_type = PASSIVE` → `40938`
 *   （判定在 {@link SkillCastService#prepareCast}，战斗内外共用；本类不重复判）。
 *
 * # （D53，契约 §39）在这份实现上的增量
 *
 * - `execute` 的 `actionType` 扩到 `{MOVE,SKILL_DAMAGE,ITEM_USE,SKILL_CAST}`；
 * - `ITEM_USE`：物品结算（校验 / 消耗 / 治疗）走 {@link ItemUseService#applyUse} 这一份实现，
 *   本类只补「恢复本战役可战斗」与 `T_BATTLE_ACTION`（`item_id` + 目标治疗前后生命值）；
 * - `SKILL_CAST`：前置 + 扣点走 {@link SkillCastService#prepareCast}；战斗内额外要求
 *   `buff_duration_rounds ≥ 1` 与可施放效果行（`40938`），按效果行生成 `T_BATTLE_BUFF`
 *   （`source_type = SKILL`、`remaining_rounds` = 定义值；**重复施放叠加新行**）；
 * - 行动者的可战斗 / 可行动 / 在战判定与移动 / 技能伤害**完全一致**（40413 → 40935 → 40936 → 40916）；
 *   目标额外允许「不可战斗者」（救人的场景），但仍不得是已退出者（`40935`）。
 *
 * # （D42，契约 §38）在这份实现上的增量
 *
 * - 参战者 `join_round` / `participant_status` / `left_round`：中途加入的回合门槛（`40936`）、
 *   中途退出（`40935`，行动记录保留）；
 * - `T_BATTLE_BUFF`：店家手动施加的增益（五属性），`nextRound` 同事务递减（下限 0，行保留）；
 * - **有效属性**（契约 §38 的版本，契约 §40 已扩为四路、见上节）：先手 / 命中 / 伤害里的五项属性
 *   改读「卡属性 + 已装备物品 `CHAR_ATTR` 修正 + 本场生效增益」，
 *   **§3.5 公式本身一个字不改**；
 * - **胜负自动判定**：按参战者角色卡的 `CHARACTER_KIND` 分方，只算在战者；一方在战者全部
 *   `UNFIGHTABLE` → 另一方胜（同时全灭 → `DRAW`），**同事务**结束战斗并按 §38.7 结算经验；
 * - `finish` 加可选 `result`（缺省 / 空 → `ABORTED`，不结算经验），响应 `BattleFinishView`。
 *
 * # （契约 §75 / 业务规则 §32）在这份实现上的增量：生命值 ≤ 0 的鬼魂态
 *
 * - **鬼魂闸**（§75.4 第 2 条 / 契约 §88.2 第 4 条）：行动者**生效生命值 ≤ 0（空按 0）**时，
 *   战役层动作端点只接受 `END_TURN`，
 *   其余 6 种 → `40916`（{@link #requireGhostCanOnlyEndTurn}，两个分支共用一份实现）；
 *   战斗内既有的 `requireFightable`（`40916`）**对 `END_TURN` 放行**——否则倒下的角色
 *   永远结束不掉自己的回合。判定用生命值（`CampaignSnapshotReader` 唯一读口）而不是
 *   `combat_status`：店家人工「恢复可战斗」会把状态置 `FIGHTABLE` 而生命值仍是 0。
 * - **归 0 时点清空增减益**（§75.4 第 1 条）：三条伤害路径（技能 / 武器 / 战役层）在
 *   `healthAfter ≤ 0` 分支里与置 `UNFIGHTABLE` 同事务调
 *   {@code CampaignBuffService#clearCharacterBuffs}；`T_BATTLE_BUFF` 不清（§75.6）。
 * - **0 血角色仍在回合顺序里**（§75.4 第 3 条，口径变更）：{@link #currentActorCampaignCharacterId}
 *   **不再跳过** `UNFIGHTABLE`——轮到它时它就是当前行动者，只能结束回合。
 */
@Service
public class BattleService {

    /** 固定命中值（§3.3 逐字：命中 = **10** + 各修正）。 */
    private static final int BASE_HIT_VALUE = 10;

    /**
     * `level` 为 NULL 时的等级口径 = **0**（批次 95 / 契约 §88.2：等级读空按 0，原按 1）。
     * 体力那半由 {@code CharacterStaminaStore} 按同一口径算，本类只用于职业点上限与经验等级差。
     */
    private static final int DEFAULT_LEVEL = 0;

    /** 格子加成：`T_ATTR_VALUE.attr_code`（字典 `MAP_ATTR`）。 */
    private static final String ATTR_HIT = "HIT";
    private static final String ATTR_DAMAGE = "DAMAGE";
    private static final String ATTR_DODGE = "DODGE";
    private static final String ATTR_DAMAGE_REDUCTION = "DAMAGE_REDUCTION";
    /**
     * 目标格防御修正（契约 §52.4）：与 `DAMAGE_REDUCTION` **同向叠加**成「目标减免」，
     * 只进伤害公式、不进命中公式。
     */
    private static final String ATTR_DEFENSE = "DEFENSE";

    /** 角色五项属性（字典 `CHAR_ATTR`）：有效属性计算里逐项引用。 */
    private static final String ATTR_STRENGTH = "STRENGTH";
    private static final String ATTR_CONSTITUTION = "CONSTITUTION";
    private static final String ATTR_SPIRIT = "SPIRIT";
    private static final String ATTR_AGILITY = "AGILITY";
    private static final String ATTR_CHARM = "CHARM";

    /**
     * （契约 §70.9）：**战役增减益**的读取口径两个码值。
     *
     * - `CAMPAIGN_BUFF_TARGET_CHARACTER`：只有挂在角色身上的实例行才进有效属性
     *   （`MAP_CELL` 的增减益**本批不挂到角色**，契约 §70.12 第 1 条）；
     * - `ATTR_EFFECT_TARGET`：只有 `ATTR` 类效果并入有效属性；另外五类是即时结算，
     *   施加时已经写进角色卡，再叠一次就是重复结算（业务规则 §28 R2）。
     *
     * 从 `campaignbuff.CampaignBuffTypes` / `buff.BuffEffectTargets` 引用而不是在这里
     * 再写一遍字符串：码值的真源只有一份。
     */
    private static final String CAMPAIGN_BUFF_TARGET_CHARACTER =
            com.flyfish.prd.campaignbuff.CampaignBuffTypes.CHARACTER;
    private static final String ATTR_EFFECT_TARGET =
            com.flyfish.prd.buff.BuffEffectTargets.ATTR;

    /** 格子加成主体：地图底色格 / 落位物化格（字典 `ATTR_OWNER_TYPE`）。 */
    private static final String OWNER_MAP_CELL = "MAP_CELL";
    private static final String OWNER_MAP_BUILDING_CELL = "MAP_BUILDING_CELL";

    /** 字典 `CAMPAIGN_CHARACTER_STATUS` 的「在用」。 */
    private static final String CAMPAIGN_CHARACTER_ACTIVE = "ACTIVE";
    /** 字典 `SKILL_HOLD_STATUS` 的「已装配」。 */
    private static final String SKILL_EQUIPPED = "EQUIPPED";
    /** 字典 `ENABLE_STATUS` 的「启用」（物品 / 技能定义、`T_ATTR_VALUE` 共用）。 */
    private static final String STATUS_ENABLED = "ENABLED";
    /** 字典 `POSITION_STATUS` 的「在图中」。 */
    private static final String POSITION_ON_MAP = "ON_MAP";
    /** 字典 `MAP_BUILDING_STATUS` 的「生效落位」= 完好 ∪ 已摧毁。 */
    private static final List<String> ACTIVE_PLACEMENT_STATUSES = List.of("INTACT", "DESTROYED");

    /** 增益取值边界（契约 §38.3）：`modifierValue` 非 0 且 |v| ≤ 999；`remainingRounds` 1 ~ 99。 */
    private static final int MAX_BUFF_MODIFIER = 999;
    private static final int MIN_BUFF_ROUNDS = 1;
    private static final int MAX_BUFF_ROUNDS = 99;

    /** 经验结算（契约 §38.7）：基数 10 × 胜负系数（胜 1.5 / 平 1 / 负 0.5）；等级差修正夹 ±5。 */
    private static final int EXP_BASE_WIN = 15;
    private static final int EXP_BASE_DRAW = 10;
    private static final int EXP_BASE_LOSE = 5;
    private static final int MAX_LEVEL_DIFF = 5;

    /**
     * 对话内容上限（契约 §54.2 / §54.6；批次 147 用户口径④由 500 收紧到 **100**）：
     * trim 后 1~100 字。
     *
     * 为什么只改常量、不改列宽：`T_CAMPAIGN_ACTION.say_text` 仍是 varchar(500)——收紧的是一条
     * **业务规则**（角色一回合只能说一句短台词，气泡才放得下），不是存储容量。
     * 改列宽要 -Reset 重建库，代价高且对历史数据无意义；宽度大于上限只是「不再写满」，不冲突。
     */
    private static final int MAX_SAY_TEXT = 100;

    private final BattleRepository battleRepository;
    private final BattleParticipantRepository participantRepository;
    private final CampaignActionRepository actionRepository;
    private final BattleBuffRepository buffRepository;
    private final JdbcTemplate jdbc;
    /**
     * （契约 §70.8 / 业务规则 §28 R6 / R7）：**地图格增减益管理器的唯一实现**。
     *
     * 本类只用它的 {@code tickCampaignRound}——战役回合推进时递减实例行剩余回合、归零即删。
     * 依赖方向是单向的：它只依赖仓储（战役 / 章节 / 地图 / 两张增减益表），**不依赖本类**，
     * 所以注入它不会成环。
     */
    private final com.flyfish.prd.campaignbuff.MapCellBuffManager mapCellBuffManager;
    /**
     * **体力的唯一实现**（Lead 裁定 Q2）：本类不写任何体力 SQL，只调它的
     * `of` / `deduct` / `refill`；口径是「数值空值一律按 0」（批次 95 / 契约 §88.2）。
     */
    private final CharacterStaminaStore staminaStore;
    /** 字典码值校验（`attrCode` / `sourceType` 必须是启用项 → 否则 `40000`）。 */
    private final DictService dictService;
    /** 操作日志（契约 §38：经验结算 / 手调经验 / 恢复可战斗）。事务边界在调用方。 */
    private final OperationLogService operationLogService;
    /** 使用物品的唯一结算实现（§39.4）：战斗外端点与这里共用 {@code applyUse}。 */
    private final ItemUseService itemUseService;
    /** 施放技能的前置 + 扣点唯一实现（§39.5）：战斗外端点与这里共用 {@code prepareCast}。 */
    private final SkillCastService skillCastService;
    /**
     * 战役技能冷却（契约 §128.4 / 业务规则 §75）：SKILL_CAST / SKILL_DAMAGE 两条使用技能的路径
     * 都在**产生任何副作用之前**判 40965，施放成功后按「战役角色卡 × 技能」起冷却。
     * 冷却走战役层回合号（T_CAMPAIGN.round_no）——战斗内也按战役回合算，§57.3 同一真源。
     */
    private final com.flyfish.prd.campaignskillcooldown.CampaignSkillCooldownService campaignSkillCooldownService;
    /**
     * **角色卡有效属性**的唯一实现（D54，契约 §40.4）：天赋 + 被动技能 + 物品三路。
     * 本类只把它的读数加上「本场生效增益」，不自己写这三路的 SQL。
     */
    private final EffectiveAttributeService effectiveAttributeService;
    /**
     * **经验到账 → 两轨升级 → 重算上限**的唯一实现（D65，契约 §45.2）。
     * 战斗结算只负责算「本次发多少」，发下去之后的升级 / 上限 / 经验落库全交给它。
     */
    private final CharacterProgressService characterProgressService;
    /**
     * 「待审窗口」闸门（D28，契约 §46.3）：该战役还有 `PENDING_REVIEW` 决策时，
     * 后续战斗行动一律 `40942`——依据业务规则 §18.1「前位角色未完成行动时，后位角色不能行动」。
     */
    private final com.flyfish.prd.ai.AiPendingGuard aiPendingGuard;
    /**
     * （契约 §72 / 业务规则 §29 R3，D95）：**数值双轨的唯一分流点**——HP 写、经验到账、
     * 职业点回满都先过 {@code CampaignSnapshotManager.requireCard / assertWritePath}，
     * NPC（有副本的）落副本表、玩家卡落实际卡。本类**不许**再按 character_kind 散着判。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager;
    /**
     * （契约 §75.4 第 1 条 / 业务规则 §32 R2）：生命值归 0 时**清空该角色增减益**的唯一实现
     * （{@code CampaignBuffService#clearCharacterBuffs}）。
     *
     * 本类只在三条伤害路径的「生命 ≤ 0」分支里调它（与置 `UNFIGHTABLE` 同一事务）：
     * 「哪些行算角色身上的增减益」是那一处的判定，本类不自己写删除 SQL——否则
     * 「伤害清一次、即时结算清一次」会变成两份过滤条件。
     */
    private final com.flyfish.prd.campaignbuff.CampaignBuffService campaignBuffService;
    /**
     * （契约 §75.4 第 2 条 / 业务规则 §32 R1）：**生效生命值**的唯一读口，
     * 鬼魂闸（行动者生命值 ≤ 0 只能结束回合）用它判定——不用 {@code combat_status}：
     * 店家人工「恢复可战斗」会把状态置 `FIGHTABLE`，但生命值可能仍是 0。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader;
    /**
     * **职业点上限的唯一公式实现**（批次 121 收口）：本类只调用，不复制公式。
     * 依赖方向 battle → character 单向（它只依赖 RaceAttrService + CharacterCapModifierSource）。
     */
    private final com.flyfish.prd.character.CharacterCapService capService;

    /**
     * **移动管理器**（批次 77 / D97 契约 §1 的唯一实现）：解析 / 校验移动路径 + 按途经格触发增减益。
     *
     * 本类只负责「权限 / 目标检查 / 扣体力 / 写位置与行动」；路径与格触发都在这里。
     * 依赖方向单向：它只依赖 `JdbcTemplate` + `CampaignBuffService`，**不依赖本类**，所以注入不成环。
     */
    private final MovementManager movementManager;

    /**
     * **增减益管理器**（批次 81 / D102，契约 §78.3 的唯一实现）：技能 / 物品的增减益行在
     * 「战役开始 / 战役回合开始 / 角色回合开始 / 施放 / 使用」五个时点的挂载与结算。
     *
     * 本类只在既有事务里的固定位置调它的五个入口（契约 §78.4 表格），不自己写增减益 SQL；
     * 依赖方向单向：它只依赖 `CampaignBuffService` + `JdbcTemplate`，**不依赖本类**，注入不成环。
     */
    private final com.flyfish.prd.campaignbuff.CampaignBuffManager campaignBuffManager;

    /**
     * **伤害结算管理器**（契约 §110，业务规则 §62）：扣血 / 归零 / 不可战斗 / 清增减益的唯一实现，
     * 按战役隔离。本类只把「算好的伤害值」交给它，不再自己写生命值列。
     *
     * 依赖方向单向：它只依赖 `CampaignSnapshotManager` + `CampaignBuffService` + `JdbcTemplate`，
     * **不依赖本类**，注入不成环。
     */
    private final com.flyfish.prd.damage.DamageManager damageManager;

    /**
     * （D162，契约 §132）：固定物建筑的类别判定——不参与行动 / 不可被对话 / 不参战。
     * 依赖方向单向：它只依赖 JdbcTemplate，不依赖本类。
     */
    private final com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport;

    /**
     * 「这一格属于哪一栋完好落位」的唯一实现（D150 收口）：本类只转调，不写 SQL。
     * 依赖方向单向：它只依赖 JdbcTemplate，不依赖本类。
     */
    private final BuildingZoneLookup buildingZoneLookup;

    /**
     * 战役可见性的唯一实现（D150 收口）：对话 / 角色事件两个读端点要用同一份判定，
     * 所以本类的读权限也改走它（错误码与判序不变）。依赖方向单向。
     */
    private final CampaignVisibilityGuard campaignVisibilityGuard;

    /**
     * 对话记录的唯一写口（D150 / 契约 §54.6 扩展）：SAY 落库之后调用它写「一句 + 逐听者」。
     *
     * <p>依赖方向单向：它只依赖两个 dialogue 仓储 + 建筑落位 + 固定物建筑判定，**不依赖本类**
     * （本类是它的调用方），所以注入不成环。
     */
    private final CampaignDialogueService campaignDialogueService;

    /**
     * 角色事件的唯一写口（D150 口径④）：每个行动落库之后记「发起」与逐目标「被波及」。
     *
     * <p>依赖方向单向：它只依赖事件仓储 + 可见性 + 取名，**不依赖本类**，注入不成环。
     */
    private final CampaignCharacterEventService campaignCharacterEventService;

    public BattleService(BattleRepository battleRepository,
                         BattleParticipantRepository participantRepository,
                         CampaignActionRepository actionRepository,
                         BattleBuffRepository buffRepository,
                         JdbcTemplate jdbc,
                         CharacterStaminaStore staminaStore,
                         DictService dictService,
                         OperationLogService operationLogService,
                         ItemUseService itemUseService,
                         SkillCastService skillCastService,
                         EffectiveAttributeService effectiveAttributeService,
                         CharacterProgressService characterProgressService,
                         com.flyfish.prd.ai.AiPendingGuard aiPendingGuard,
                         com.flyfish.prd.campaignbuff.MapCellBuffManager mapCellBuffManager,
                         com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager,
                         com.flyfish.prd.campaignbuff.CampaignBuffService campaignBuffService,
                         com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader,
                         MovementManager movementManager,
                         com.flyfish.prd.campaignbuff.CampaignBuffManager campaignBuffManager,
                         com.flyfish.prd.damage.DamageManager damageManager,
                         com.flyfish.prd.character.CharacterCapService capService,
                         com.flyfish.prd.campaignskillcooldown.CampaignSkillCooldownService campaignSkillCooldownService,
                         com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport,
                         BuildingZoneLookup buildingZoneLookup,
                         CampaignVisibilityGuard campaignVisibilityGuard,
                         CampaignDialogueService campaignDialogueService,
                         CampaignCharacterEventService campaignCharacterEventService) {
        this.battleRepository = battleRepository;
        this.participantRepository = participantRepository;
        this.actionRepository = actionRepository;
        this.buffRepository = buffRepository;
        this.jdbc = jdbc;
        this.staminaStore = staminaStore;
        this.dictService = dictService;
        this.operationLogService = operationLogService;
        this.itemUseService = itemUseService;
        this.skillCastService = skillCastService;
        this.effectiveAttributeService = effectiveAttributeService;
        this.characterProgressService = characterProgressService;
        this.aiPendingGuard = aiPendingGuard;
        this.mapCellBuffManager = mapCellBuffManager;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.campaignBuffService = campaignBuffService;
        this.campaignSnapshotReader = campaignSnapshotReader;
        this.movementManager = movementManager;
        this.campaignBuffManager = campaignBuffManager;
        this.damageManager = damageManager;
        this.capService = capService;
        this.campaignSkillCooldownService = campaignSkillCooldownService;
        this.fixedBuildingSupport = fixedBuildingSupport;
        this.buildingZoneLookup = buildingZoneLookup;
        this.campaignVisibilityGuard = campaignVisibilityGuard;
        this.campaignDialogueService = campaignDialogueService;
        this.campaignCharacterEventService = campaignCharacterEventService;
    }

    // ==================== 建战斗 / 查战斗 ====================

    /**
     * 建一场战斗：`mapId` 必须是**该战役所用剧本**下章节的地图（否则 `40407`）；
     * `randomSeed` 可选，不传由服务端生成，**两种都落库**（§16.3）。
     */
    @Transactional
    public BattleDtos.BattleView create(String campaignId, String viewerId, BattleDtos.CreateBattleRequest request) {
        CampaignRef campaign = requireCampaign(campaignId);              // 40411
        requireCampaignWritable(campaign, viewerId);                     // 40302（别的店家）
        Integer randomSeed = resolveSeed(request.randomSeed());          // 40000
        requireMapOfScenario(request.mapId(), campaign.scenarioId());    // 40407

        LocalDateTime now = LocalDateTime.now();
        BattleEntity battle = new BattleEntity();
        battle.setBattleId(UserService.newId());
        battle.setCampaignId(campaignId);
        battle.setMapId(request.mapId());
        battle.setStatus(BattleStatuses.ONGOING);
        // （批次 121）展示回合同步「战役回合」真源（契约 §57.2：T_CAMPAIGN.round_no 是唯一真源）。
        // 否则「战役已推进到第 N 回合后新建的战斗」会把 round_no=1 的武器行动写进流水，
        // 让「每角色每战役回合最多一次武器攻击」按当前战役回合统计时漏拦。
        battle.setRoundNo(campaignRoundNo(campaignId));
        battle.setRandomSeed(randomSeed);
        battle.setStartedAt(now);
        battle.setCreatedAt(now);
        battle.setUpdatedAt(now);
        battleRepository.save(battle);
        return BattleDtos.BattleView.of(battle);
    }

    /** 该战役的战斗列表（店家或在团成员可见）。 */
    @Transactional(readOnly = true)
    public List<BattleDtos.BattleView> listOfCampaign(String campaignId, String viewerId) {
        CampaignRef campaign = requireCampaign(campaignId);              // 40411
        requireCampaignReadable(campaign, viewerId);                     // 40302 / 40411
        return battleRepository.findByCampaignIdOrderByCreatedAtDesc(campaignId).stream()
                .map(BattleDtos.BattleView::of)
                .toList();
    }

    /** 详情 = 战斗 + 参战者（含先手顺序）。 */
    @Transactional(readOnly = true)
    public BattleDtos.BattleDetailView detail(String battleId, String viewerId) {
        BattleEntity battle = requireBattleReadable(battleId, viewerId);   // 40412 / 40302
        return BattleDtos.BattleDetailView.of(battle, participantViews(battleId));
    }

    // ==================== 参战者 ====================

    /**
     * 加参战者：`campaignCharacterId` 必须是**本战役**里**在用**的角色卡
     * ——不存在 / 不属于这个战役 / 不是「在用」都是 `40400`；重复加 → `40918`（校验第 38 条）。
     *
     * ⚠️ **不再回满体力**（2026-11-16 用户重申「回合在战役层、不区分战斗与非战斗」后删除）。
     * 旧实现曾在「加入战斗」这一刻 `refillByCampaignCharacter`，等价于「进入战斗时回满」——
     * 那是批次 8 的旧口径（§16.2 第 6 步），已被 §18.1 推翻：回合与资源回满都只挂在**战役回合推进**
     * （{@link #advanceCampaignRound}）一个时点上。留着它会让「打一场仗」凭空多一次回满，
     * 即把「有没有开战」重新变成资源规则的前提。删掉后 `staminaStore.refill*` 在业务代码里
     * **只剩回合推进一处调用**。
     *
     * **中途加入规则（契约 §38.3）**：
     * - 战斗**尚未产生任何行动记录且 `round_no = 1`** → `join_round = 0`（初始名单，第 1 回合即可行动）；
     * - 否则 → `join_round = 当前 round_no`（**从下一回合起**可行动，本回合发起行动 → `40936`）。
     *
     * 新参战者 `participant_status = ACTIVE`、`left_round = null`；**已退出后不能重新加入**
     * （唯一约束 `uq_t_battle_participant` + 上面的 `exists` 判重 → `40918`，契约 §38.9 效力边界 ⑤）。
     */
    @Transactional
    public BattleDtos.BattleParticipantView addParticipant(String battleId, String viewerId,
                                                            BattleDtos.AddParticipantRequest request) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917

        String campaignCharacterId = request.campaignCharacterId();
        CampaignCharacterRef campaignCharacter = findCampaignCharacter(campaignCharacterId);
        if (campaignCharacter == null
                || !battle.getCampaignId().equals(campaignCharacter.campaignId())
                || !CAMPAIGN_CHARACTER_ACTIVE.equals(campaignCharacter.status())) {
            throw new BizException(ErrorCode.NOT_FOUND,
                    "战役角色卡不存在 / 不属于这个战役 / 不是「在用」，不能参战");
        }
        // （D162，契约 §132）：固定物建筑不参战——它不参与行动顺序，也不该出现在花名册里。
        if (fixedBuildingSupport.isFixedBuildingCampaignCharacter(campaignCharacterId)) {
            throw new BizException(ErrorCode.FIXED_BUILDING_NOT_ACTABLE);   // 40966
        }
        if (participantRepository.existsByBattleIdAndCampaignCharacterId(battleId, campaignCharacterId)) {
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_EXISTS);
        }

        LocalDateTime now = LocalDateTime.now();
        int roundNo = battle.getRoundNo() == null ? 1 : battle.getRoundNo();
        BattleParticipantEntity participant = new BattleParticipantEntity();
        participant.setParticipantId(UserService.newId());
        participant.setBattleId(battleId);
        participant.setCampaignCharacterId(campaignCharacterId);
        participant.setJoinRound(joinRoundOf(battleId, roundNo));
        participant.setParticipantStatus(BattleParticipantStatuses.ACTIVE);
        participant.setLeftRound(null);
        participant.setCreatedAt(now);
        participant.setUpdatedAt(now);
        try {
            participantRepository.saveAndFlush(participant);
        } catch (DataIntegrityViolationException ex) {
            // 并发下"先查后插"可能双双通过：唯一约束 uq_t_battle_participant 才是最终防线
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_EXISTS);
        }

        // 参数顺序说明：这里**不回满体力**（2026-11-16 删除「进入战斗时回满」）。
        // 回满只在战役回合推进（advanceCampaignRound）一个时点发生——回合在战役层、不区分战斗与非战斗。
        return participantViews(battleId).stream()
                .filter(view -> campaignCharacterId.equals(view.campaignCharacterId()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL, "参战者刚写入却查不到"));
    }

    /**
     * 中途加入的 `join_round`（契约 §38.3）：
     * **没有任何行动记录且 `round_no = 1`** → {@code 0}；否则 = 当前回合号
     * （下一回合才可行动：可行动判据是 `round_no > join_round`）。
     */
    private int joinRoundOf(String battleId, int roundNo) {
        Integer actions = jdbc.queryForObject(
                "select count(*) from public.t_campaign_action where battle_id = ?", Integer.class, battleId);
        boolean noActionYet = actions == null || actions == 0;
        return (noActionYet && roundNo == 1) ? 0 : roundNo;
    }

    // ==================== 先手 ====================

    /**
     * 结算先手顺序（§3.2 契约 §52.3 把第 1 步转正）：
     *
     * 1. 先按**是否必然先手**分组：有者（{@link #hasGuaranteedInitiative} 命中）在前。
     *    四路来源 = 天赋 / 技能 / 物品 / 本场增益，**任一命中即成立**；每个参战者只查一次；
     * 2. **组内**按 `agility` → `strength` → `constitution` → `charm` → `spirit` **逐项比较，大者优先**
     *    ——双方都有必然先手时就是「继续逐项比较」，不重掷、不报错（§52.1 第 2 条）；
     * 3. 五项全同 → 按加入时间、再按 `participant_id` 定序（**确定性**：同一批参战者与属性
     *    必定得到同一个顺序，重算可重放）。
     *
     * **可以重复调用**：重算并覆盖 `initiative_order`，不报错（契约 §16.1 的契约推定）；
     * 战斗已结束 → `40917`。
     */
    @Transactional
    public List<BattleDtos.BattleParticipantView> resolveInitiative(String battleId, String viewerId) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917

        List<InitiativeRow> rows = initiativeRows(battleId);
        // 第 1 步的**唯一计算点**：每个参战者只查一次四路来源（§52.3），排序器只读结果。
        // 放在 sort 外是因为比较器会被反复调用——直接在里面查库会把四路查询放大成 O(n log n) 次。
        Map<String, Boolean> guaranteed = new HashMap<>();
        for (InitiativeRow row : rows) {
            guaranteed.put(row.participantId(),
                    hasGuaranteedInitiative(battleId, row.campaignCharacterId(), row.characterId()));
        }
        rows.sort(Comparator
                // 第 1 步：必然先手（0 在前）；有者整组在前
                .comparingInt((InitiativeRow row) -> Boolean.TRUE.equals(guaranteed.get(row.participantId())) ? 0 : 1)
                // 第 2 步：组内五项属性逐项比较，数值大者优先（双方都有必然先手时走这里）
                .thenComparing(Comparator.comparingInt(InitiativeRow::agility).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::strength).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::constitution).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::charm).reversed())
                .thenComparing(Comparator.comparingInt(InitiativeRow::spirit).reversed())
                // 全同的兜底：确定性，不靠数据库返回顺序
                .thenComparing(row -> row.createdAt() == null ? LocalDateTime.MIN : row.createdAt())
                .thenComparing(InitiativeRow::participantId));

        Map<String, BattleParticipantEntity> byParticipantId = new HashMap<>();
        for (BattleParticipantEntity entity : participantRepository.findByBattleIdOrderByCreatedAtAsc(battleId)) {
            byParticipantId.put(entity.getParticipantId(), entity);
        }
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < rows.size(); i++) {
            BattleParticipantEntity entity = byParticipantId.get(rows.get(i).participantId());
            if (entity != null) {
                entity.setInitiativeOrder(i + 1);
                entity.setUpdatedAt(now);
            }
            // （契约 §57.5）：结算先手后把顺序**同事务同步**进战役层行动顺序
            // （`T_CAMPAIGN_CHARACTER.turn_order`，同参战者、同值）。回合真源在战役层，
            // 战斗层的 `initiative_order` 只是战斗内展示；两处必须同值，否则「谁先动」有两个答案。
            jdbc.update("update public.t_campaign_character set turn_order = ?, updated_at = ?"
                    + " where campaign_character_id = ?", i + 1, now, rows.get(i).campaignCharacterId());
        }
        // （契约 §78.4 第 5 条 / 业务规则 §35 R4）：先手结算写 `turn_order` 之后 →
        // 「当前行动者」的回合开始，结算它身上的全部 CHARACTER 级增减益。
        campaignBuffManager.settleTurnStartBuffs(battle.getCampaignId(),
                currentActorCampaignCharacterId(battle.getCampaignId()));
        // 顺序由 JPA 脏检查落库，而下面的视图装配走的是 JDBC 直读**同一个事务**——
        // 不先 flush，读回来的仍是旧值（`initiative_order` 会显示成 null）。
        participantRepository.flush();
        return participantViews(battleId);
    }

    // ==================== 战役级结算行动顺序（契约 §1） ====================

    /**
     * **主持人结算战役行动顺序**（`POST /api/campaigns/{campaignId}/initiative`，契约 §65）。
     *
     * 为什么不在 {@link #resolveInitiative} 里补一个分支：那个方法的入口是「某一场战斗」
     * （`battleId` 必填、写 `T_BATTLE_PARTICIPANT.initiative_order`），而验收/真实战役**没有战斗**。
     * 本方法只写战役层 `T_CAMPAIGN_CHARACTER.turn_order`，是「不建战斗也能排顺序」的那个入口。
     * 两处同值同源：战斗里点「结算先手」仍会覆盖 `turn_order`，允许（契约 §1 效力边界 ②）。
     *
     * 判定顺序（与既有写端点一致，契约 §1.1 表格逐行）：
     * 归属（战役不存在 / 不可见 `40411`；别的店家 `40302`，玩家在 Controller 上被挡成 `40300`）
     * → 待审窗口（`40942`）→ 战役必须 `ONGOING`（`40902`）
     * → 本战役必须至少有一张 `status = 在用` 的角色卡（`40902`）。
     *
     * 算法与 {@link #resolveInitiative} **逐字同序**，差别只有「无战斗增益路」（没有战斗 → 没有
     * 本场增益）：
     * 1. 必然先手三路（{@link #hasFirstStrikeTalent} / {@link #hasFirstStrikeSkill} /
     *    {@link #hasFirstStrikeItem}）命中者整组在前（`0` 在前）；
     * 2. 组内 `agility` → `strength` → `constitution` → `charm` → `spirit` 逐项**大者优先**；
     * 3. 全同兜底：`created_at` → `campaign_character_id`（确定性，不靠数据库返回顺序）。
     *
     * 属性取**有效值** = `T_CHARACTER` 五列基础值 ＋ {@link EffectiveAttributeService#residentSums}
     * （天赋 / 被动技能 / 物品 / 角色状态；不含战斗增益）。
     * ⚠️ **刻意不用 {@link #campaignEffectiveAttrs}**：它只返回 `residentSums`、缺基础值
     * （本批登记为待办 D87，未修）；用它会算出「敏捷 0 的角色比敏捷 9 的先动」。
     *
     * 写库（同一事务）：`turn_order = i + 1`、`updated_at = now`。**可以重复调用**——每次重算并覆盖，
     * 不报错（与 §16.1 对战斗先手的契约推定同一条）。
     */
    @Transactional
    public BattleDtos.CampaignInitiativeView settleCampaignInitiative(String campaignId, String viewerId) {
        // ---- 1. 归属（契约 §1.1 #1 #2）：战役不存在 40411；别的店家 40302
        //        （玩家在 Controller 上就被 Roles.SHOP_OR_ADMIN 挡成 40300）
        CampaignRef campaign = requireCampaign(campaignId);                        // 40411
        requireCampaignWritable(campaign, viewerId);                               // 40302 / 40411
        // ---- 2. 待审窗口（契约 §1.1 #3）：与其它会改变「谁先动」的写端点同一条闸门
        aiPendingGuard.requireClear(campaignId);                                   // 40942
        // ---- 3. 战役必须 ONGOING（契约 §1.1 #4）→ 40902
        if (!CampaignStatuses.ONGOING.equals(campaign.status())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役当前状态是 " + campaign.status() + "，不能结算行动顺序");
        }
        // ---- 4. 候选 = 本战役 status = 在用 的角色卡（契约 §1.1 #5）→ 40902
        List<CampaignInitiativeRow> rows = campaignInitiativeRows(campaignId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "本战役没有在用的角色卡，无法结算行动顺序");
        }
        // 必然先手三路（无战斗增益路）：与 resolveInitiative 同源；每个候选只查一次，
        // 排序器只读结果（原因同 resolveInitiative：比较器会被反复调用）。
        Map<String, Boolean> guaranteed = new HashMap<>();
        for (CampaignInitiativeRow row : rows) {
            guaranteed.put(row.campaignCharacterId(), hasFirstStrikeTalent(row.characterId())
                    || hasFirstStrikeSkill(row.characterId())
                    || hasFirstStrikeItem(row.characterId()));
        }
        rows.sort(Comparator
                // 第 1 步：必然先手（0 在前）；有者整组在前
                .comparingInt((CampaignInitiativeRow row) ->
                        Boolean.TRUE.equals(guaranteed.get(row.campaignCharacterId())) ? 0 : 1)
                // 第 2 步：组内五项属性逐项比较，数值大者优先（与 resolveInitiative 逐字同序）
                .thenComparing(Comparator.comparingInt(CampaignInitiativeRow::agility).reversed())
                .thenComparing(Comparator.comparingInt(CampaignInitiativeRow::strength).reversed())
                .thenComparing(Comparator.comparingInt(CampaignInitiativeRow::constitution).reversed())
                .thenComparing(Comparator.comparingInt(CampaignInitiativeRow::charm).reversed())
                .thenComparing(Comparator.comparingInt(CampaignInitiativeRow::spirit).reversed())
                // 全同的兜底：确定性，不靠数据库返回顺序
                .thenComparing(row -> row.createdAt() == null ? LocalDateTime.MIN : row.createdAt())
                .thenComparing(CampaignInitiativeRow::campaignCharacterId));

        // 同一事务写 turn_order = 1..N + updated_at（可重复调用：重算覆盖）
        LocalDateTime now = LocalDateTime.now();
        List<BattleDtos.InitiativeEntry> order = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            CampaignInitiativeRow row = rows.get(i);
            jdbc.update("update public.t_campaign_character set turn_order = ?, updated_at = ?"
                    + " where campaign_character_id = ?", i + 1, now, row.campaignCharacterId());
            order.add(new BattleDtos.InitiativeEntry(
                    row.campaignCharacterId(), row.characterName(), i + 1));
        }
        // （契约 §78.4 第 5 条 / 业务规则 §35 R4）：先手结算写 `turn_order` 之后 →
        // 「当前行动者」的回合开始，结算它身上的全部 CHARACTER 级增减益。
        campaignBuffManager.settleTurnStartBuffs(campaignId, currentActorCampaignCharacterId(campaignId));
        // 当前行动者在**写库之后**重算（同事务读得到刚写的 turn_order；不可战斗 / 已 END_TURN 的会被跳过）
        return new BattleDtos.CampaignInitiativeView(
                campaignId, campaignRoundNo(campaignId),
                currentActorCampaignCharacterId(campaignId), order);
    }

    /**
     * 战役级先手候选：本战役 `status = 在用` 的战役角色卡 + **有效五项属性**。
     *
     * 有效值 = `T_CHARACTER` 五列基础值（NULL 按 0）＋ {@link EffectiveAttributeService#residentSums}
     * （天赋 / 被动技能 / 物品 / 角色状态；**不含**战斗增益——本端点没有战斗上下文）。
     *
     * 属性数值在读行时**不嵌套查询**（同一连接上边读 ResultSet 边发新查询不可移植），
     * 所以先取基础行，再逐行叠加常驻修正（与 {@link #initiativeRows} 同一手法）。
     *
     * 排序兜底用的 `created_at` 在这里一并取出；`characterName` 从 `T_CHARACTER` 派生，
     * 给响应里的 {@link BattleDtos.InitiativeEntry} 直接用（前端不必为了名字多请求一次）。
     */
    private List<CampaignInitiativeRow> campaignInitiativeRows(String campaignId) {
        List<CampaignInitiativeBaseRow> bases = jdbc.query(
                "select cc.campaign_character_id, cc.character_id, cc.created_at,"
                        + " c.character_name,"
                        + " coalesce(c.agility, 0) as agility, coalesce(c.strength, 0) as strength,"
                        + " coalesce(c.constitution, 0) as constitution, coalesce(c.charm, 0) as charm,"
                        + " coalesce(c.spirit, 0) as spirit"
                        + " from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        // （D162，契约 §132）：固定物建筑**不参与行动顺序结算**——从候选集就排除，
                        // 所以它连 turn_order 都不会被写（不只是读侧过滤）。
                        + " and coalesce(c.character_kind, '') <> ?"
                        // （批次 125 / 契约 §118）**候选集不按位置过滤**：开始战役给全部在用卡排序号，
                        // 「谁在这一轮里」由读侧按当时位置动态过滤（见 campaignActors）。这样 NPC 走进
                        // 已解锁章节时不必重排也能加入轮转——这正是用户口径「动态判定」的实现方式。

                        + " order by cc.created_at, cc.campaign_character_id",
                (rs, rowNum) -> new CampaignInitiativeBaseRow(
                        rs.getString("campaign_character_id"), rs.getString("character_id"),
                        rs.getString("character_name"), rs.getObject("created_at", LocalDateTime.class),
                        rs.getInt("agility"), rs.getInt("strength"), rs.getInt("constitution"),
                        rs.getInt("charm"), rs.getInt("spirit")),
                campaignId, CAMPAIGN_CHARACTER_ACTIVE, CharacterKinds.FIXED_BUILDING);
        List<CampaignInitiativeRow> rows = new ArrayList<>(bases.size());
        for (CampaignInitiativeBaseRow base : bases) {
            // （D106）：战役级先手同样取**生效卡面**的基础五项（NPC 副本 / 玩家卡实际卡）。
            CharacterStats effectiveBase = effectiveStats(base.campaignCharacterId(), base.characterId());
            int agility = effectiveBase == null ? base.agility() : effectiveBase.agility();
            int strength = effectiveBase == null ? base.strength() : effectiveBase.strength();
            int constitution = effectiveBase == null ? base.constitution() : effectiveBase.constitution();
            int charm = effectiveBase == null ? base.charm() : effectiveBase.charm();
            int spirit = effectiveBase == null ? base.spirit() : effectiveBase.spirit();
            // （D161）：战役内常驻四路读**能力副本**（天赋 / 技能 / 物品 / 状态），不读实际卡。
            EffectiveAttrsDtos.AttrValues resident = effectiveAttributeService
                    .residentSumsForCampaign(base.campaignCharacterId(), base.characterId());
            rows.add(new CampaignInitiativeRow(base.campaignCharacterId(), base.characterId(),
                    base.characterName(), base.createdAt(),
                    agility + resident.agility(),
                    strength + resident.strength(),
                    constitution + resident.constitution(),
                    charm + resident.charm(),
                    spirit + resident.spirit()));
        }
        return rows;
    }

    // ==================== 行动（契约 §58：唯一入口在战役层） ====================
    //
    // 契约 §57 建了战役层动作端点后，这里曾保留一份**战斗层**的行动入口与回合引擎。
    // （契约 §58）把它删掉：动作一律走 {@link #executeCampaignAction}，
    // 战斗只作为动作的上下文（命中 / 伤害需要它），不再有自己的回合引擎。

    /** 调用方的账号类型（`T_USER.user_type`）；查不到返回 `null`。 */
    private String userTypeOf(String userId) {
        List<String> types = jdbc.queryForList(
                "select user_type from public.t_user where user_id = ?", String.class, userId);
        return types.isEmpty() ? null : types.get(0);
    }

    /** 角色卡的卡主（`T_CHARACTER.user_id`）；卡不存在返回 `null`。 */
    private String cardOwnerOf(String characterId) {
        if (characterId == null) {
            return null;
        }
        List<String> ids = jdbc.queryForList(
                "select user_id from public.t_character where character_id = ?", String.class, characterId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 这张角色卡是不是这个用户名下的（`T_CHARACTER.user_id`）；卡不存在按"不是"读。 */
    private boolean isCardOwner(String characterId, String userId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_character where character_id = ? and user_id = ?",
                Integer.class, characterId, userId);
        return count != null && count > 0;
    }

    // ==================== 回合引擎（契约 §58：唯一实现在战役层，见本节末尾） ====================

    /** 参战者的 `join_round`（历史行 `NULL` 按 0 读，与 {@link #requireActable} 同一口径）。 */
    private int joinRoundValueOf(ParticipantRef participant) {
        return participant.joinRound() == null ? 0 : participant.joinRound();
    }

    /**
     * 战斗中移动：越界 `40003` → 不可通行 `40009` → 同格占位 `40913` →（路径校验，见下）→ 体力 `40915`。
     *
     * （契约 §59 / §60.1）体力按**路径**累计（8 邻、允许斜走、0 权正确）。
     * （批次 77 / D97 契约 §1~§3）路径解析与校验由 {@link MovementManager#resolveMove} 负责：
     * 前端上送 `pathCells` 就**以它为准**（校验后允许更长绕行，体力按该路径和），未传则后端算最短路径。
     * 途经格的格增减益由同一份实现触发（`triggeredBuffs` 回执）；为让即时结算读到移动前的生效卡面，
     * 触发排在**扣体力之前**（同一事务、失败整体回滚，最终状态与顺序无关，见方法内注释）。
     */
    private BattleDtos.BattleActionView move(BattleEntity battle, ParticipantRef actor,
                                             BattleDtos.BattleActionRequest request) {
        Integer toRowNo = request.toRowNo();
        Integer toColNo = request.toColNo();
        if (toRowNo == null || toColNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "MOVE 必须给 toRowNo / toColNo");
        }

        MapRef map = requireMap(battle.getMapId());                        // 40407
        if (toRowNo < 0 || toRowNo >= map.rowCount() || toColNo < 0 || toColNo >= map.colCount()) {
            throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                    "坐标 (" + toRowNo + "," + toColNo + ") 超出地图范围 "
                            + map.rowCount() + "×" + map.colCount());       // 40003
        }
        CellRef targetCell = mapCell(battle.getMapId(), toRowNo, toColNo);
        if (targetCell == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标格不在这张图的网格里");
        }
        // （D162，契约 §132）：已死亡的固定物建筑所在格视为可通行。
        boolean deadBuildingCell = fixedBuildingSupport.isCellOfDeadFixedBuilding(
                battle.getMapId(), toRowNo, toColNo, battle.getCampaignId());
        if (targetCell.passable() != 1 && !deadBuildingCell) {
            throw new BizException(ErrorCode.TARGET_CELL_NOT_PASSABLE,
                    "目标格 (" + toRowNo + "," + toColNo + ") 不可通行");   // 40009
        }

        PositionRef from = positionOf(actor.characterId(), battle.getMapId());
        if (from == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "行动者在这张战斗地图上没有「在图中」的位置记录，无法结算移动");
        }
        if (occupiedByOther(battle.getMapId(), toRowNo, toColNo, actor.characterId(), battle.getCampaignId())) {
            throw new BizException(ErrorCode.CELL_OCCUPIED_BY_CHARACTER,
                    "(" + toRowNo + "," + toColNo + ") 已经有别的角色了");   // 40913
        }

        // 角色卡必须存在（否则 40400）
        requireStats(actor.characterId());
        // （批次 77）路径解析 / 校验：未传 pathCells → 后端 8 邻最短路径（与改造前同口径）；
        // 传了 → 按契约 §3 判序校验后以它为准。不可达 / 非法路径在这里抛 40000 / 40913。
        MovementDtos.MoveResolution resolution = movementManager.resolveMove(
                battle.getMapId(), actor.characterId(), from.rowNo(), from.colNo(),
                toRowNo, toColNo, request.pathCells());
        int staminaCost = resolution.staminaCost();
        // （批次 77 D97 P1 修复）**先触发格增减益、再扣体力**：即时结算必须读「移动前的生效卡面」——
        // 体力扣减是 jdbc 写、而结算读走 JPA 实体（同一事务一级缓存），先扣再结算会读到**扣减前的旧实体**，
        // 把刚扣的体力写回旧值（NPC 副本尤其明显）。顺序对最终状态没有影响（同一事务、原子回滚）：
        // 体力不足仍然整体回滚、不落位置 / 行动 / 增减益。
        List<MovementDtos.TriggeredBuffView> triggered = movementManager.triggerCellBuffs(
                battle.getCampaignId(), actor.campaignCharacterId(), battle.getMapId(), resolution.path());
        if (!staminaStore.deductByCampaignCharacter(actor.campaignCharacterId(), staminaCost)) {
            // 先判后写：体力**不会被扣成负数**（§16.6 的钉子 / 校验第 27 条）。
            // （D95 双轨）NPC 扣副本、玩家卡扣实际卡——分流只有 CampaignSnapshotManager 一处实现。
            throw new BizException(ErrorCode.STAMINA_NOT_ENOUGH,
                    "体力点不足：本次移动共需 " + staminaCost + " 点");        // 40915
        }

        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_character_position set row_no = ?, col_no = ?, updated_at = ?"
                        + " where character_id = ? and map_id = ?",
                toRowNo, toColNo, now, actor.characterId(), battle.getMapId());

        CampaignActionEntity action = newAction(battle, BattleActionTypes.MOVE, actor, now);
        action.setFromRowNo(from.rowNo());
        action.setFromColNo(from.colNo());
        action.setToRowNo(toRowNo);
        action.setToColNo(toColNo);
        action.setStaminaCost(staminaCost);
        actionRepository.save(action);
        // （D150 口径④）移动也是行动：记一条 ACTOR（角色名不进文本，只带坐标）。
        campaignCharacterEventService.recordActor(action,
                "移动到 (" + action.getToRowNo() + ", " + action.getToColNo() + ")");
        return BattleDtos.BattleActionView.of(action, triggered);
    }

    /**
     * 技能伤害（§16.2 第 1–4 步；契约 §38 起五项属性改读**有效属性**，§38.6）：
     *
     * 1. 命中值 = 10 + 敏捷修正 + 力量修正 + 魅力修正 − 目标敏捷修正 + 出手方格 `HIT` − 目标格 `DODGE`；
     * 2. 掷 1d20（本场种子）→ `hitRoll ≤ hitValue` 即命中；
     * 3. 命中才算伤害 = 技能基础伤害(0) + 天赋修正(0) + 武器修正(0) + 力量修正 + 精神修正
     *    − 目标体质修正 − 目标魅力修正 − 目标减伤(0) + 出手方格 `DAMAGE`
     *    − 目标格减免（`DAMAGE_REDUCTION + DEFENSE` 契约 §52.4）；
     * 4. 写 `healthBefore` / `healthAfter`；归零 ⇒ 目标在本战役进入「不可战斗」。
     *
     * **公式一个字不改**：只是把式子里的五项属性换成有效属性
     * （角色卡有效属性 = 基础 + 天赋 + 被动技能 + 物品；再加本场生效增益，§40.4 第 6 条）。
     *
     * **未命中 → 伤害相关字段全 `null`、不扣生命**（§16.2 第 3 步）。
     * 目标**已退出** → `40935`（校验第 54 条：已退出者不得作为目标）。
     */
    private BattleDtos.BattleActionView skillDamage(BattleEntity battle, ParticipantRef actor,
                                                    BattleDtos.BattleActionRequest request) {
        String skillId = request.skillId();
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "SKILL_DAMAGE 必须给 skillId");
        }
        requireEquippedSkill(actor.characterId(), skillId);                                          // 40400
        // 契约 §128.4：SKILL_DAMAGE 也是「使用技能」，与 SKILL_CAST 共用同一份冷却闸。
        int cooldownRoundNo = campaignRoundNo(battle.getCampaignId());
        campaignSkillCooldownService.requireReady(battle.getCampaignId(),
                actor.campaignCharacterId(), skillId, cooldownRoundNo);
        // （契约 §109）：单体技能只能选角色作为施放目标；范围技能可选地图格或角色作为施放点。
        String rangeType = skillRangeType(skillId);
        boolean area = "AREA".equals(rangeType);
        String targetCampaignCharacterId = request.targetCampaignCharacterId();
        boolean explicitRelease = request.releaseRowNo() != null && request.releaseColNo() != null;
        if (!area && explicitRelease) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "单体技能不能指定地图格作为施放点：只能选择角色作为施放目标");
        }
        ParticipantRef primaryTarget = null;
        if (targetCampaignCharacterId != null && !targetCampaignCharacterId.isBlank()) {
            primaryTarget = requireParticipant(battle.getBattleId(), targetCampaignCharacterId);      // 40413
            requireNotLeft(primaryTarget);                                                            // 40935
        } else if (!area || !explicitRelease) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "SKILL_DAMAGE 必须给 targetCampaignCharacterId；范围技能也可以改给 releaseRowNo / releaseColNo");
        }
        // （契约 §76.3 第 3~4 条）：释放点解析 + 释放距离。单体技能的释放点恒为角色所在格。
        int useRange = skillUseRange(skillId);
        int effectRange = area ? skillEffectRange(skillId) : 0;
        ReleasePoint release = resolveReleasePoint(battle.getMapId(), "技能伤害", useRange,
                actor.characterId(), primaryTarget == null ? null : primaryTarget.characterId(),
                primaryTarget == null ? null : positionOf(primaryTarget.characterId(), battle.getMapId()),
                request.releaseRowNo(), request.releaseColNo());                                 // 40003 / 40000 / 40949
        List<EffectTarget> targets = resolveEffectTargets(battle.getMapId(), false,
                battle.getBattleId(), battle.getCampaignId(), actor.characterId(), release, effectRange,
                primaryTarget == null ? null : effectTargetOfParticipant(primaryTarget));        // 40000（显式点空集合）

        // 本批恒为 0 的修正项统一从这里进来（接口留位）
        BattleModifiers modifiers = BattleModifiers.ZERO;
        CharacterStats attackerStats = requireEffectiveStats(actor.campaignCharacterId(), actor.characterId());
        EffectiveAttrs attacker = effectiveAttrs(battle.getBattleId(), actor.participantId(),
                actor.characterId(), attackerStats,
                new CampaignBuffScope(battle.getCampaignId(), actor.campaignCharacterId()));
        CellBonus attackerCell = cellBonus(actor.characterId(), battle.getMapId());

        // 契约 §109.3：范围技能把「攻击侧伤害池」按作用目标数分摊（向上取整）；
        // 单体技能目标数 = 1，池值全额。目标侧减伤在分摊值之后逐目标扣除，下限 0。
        // （批次 118）整条公式收拢成三个 helper：SKILL_DAMAGE / SKILL_CAST 共用同一份实现。
        int pool = skillDamagePool(skillId, modifiers, attacker, attackerCell);
        int share = skillDamageShare(pool, area, targets.size());

        LocalDateTime now = LocalDateTime.now();
        BattleDtos.BattleActionView firstView = null;
        // 契约 §76.4 第 1 条：每个作用对象**独立**走一遍命中；伤害按 §109 的分摊值结算。
        for (int index = 0; index < targets.size(); index++) {
            EffectTarget target = targets.get(index);
            CharacterStats defenderStats =
                    requireEffectiveStats(target.campaignCharacterId(), target.characterId());
            EffectiveAttrs defender = effectiveAttrs(battle.getBattleId(), target.participantId(),
                    target.characterId(), defenderStats,
                    new CampaignBuffScope(battle.getCampaignId(), target.campaignCharacterId()));
            CellBonus defenderCell = cellBonus(target.characterId(), battle.getMapId());

            // ---- 第 1–2 步：命中值 + 掷 1d20 ----
            // 与 WEAPON_DAMAGE 共用同一份实现（{@link #resolveHit}）：契约 §44.3 第 2 步要求两者
            // **同一公式、同一 1d20 序列**；公式本身一个字不改。骰序号 = 已落库 hit_roll 条数 + 1，
            // 所以循环内**算一个、存一个**（下面立刻 actionRepository.save），不能先算完再落库。
            HitResult hit = resolveHit(battle, attacker, defender, attackerCell, defenderCell);

            // 结算时刻按作用对象递增（1ms/个）：同一行动的多条记录因此**按排序稳定读回**
            // （`GET /actions` 的排序是 created_at, action_id；不递增就退化成按随机主键排）。
            LocalDateTime actionTime = now.plusNanos(1_000_000L * index);
            CampaignActionEntity action = newAction(battle, BattleActionTypes.SKILL_DAMAGE, actor, actionTime);
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
            action.setSkillId(skillId);
            action.setHitValue(hit.hitValue());
            action.setHitRoll(hit.hitRoll());
            action.setIsHit(hit.hit() ? 1 : 0);

            if (hit.hit()) {
                // ---- 第 3 步：伤害（分摊值 − 目标侧减伤，下限 0）----
                int damageValue = skillDamageOnTarget(share, modifiers, defender, defenderCell);

                // ---- 第 4 步：扣血与不可战斗 ----
                // 扣血 / 归零 / 不可战斗 / 清增减益统一走伤害结算管理器（契约 §110），本类不再写 HP 列。
                com.flyfish.prd.damage.DamageManager.DamageApplied applied = damageManager.apply(
                        battle.getCampaignId(), target.campaignCharacterId(), damageValue,
                        com.flyfish.prd.damage.DamageSource.SKILL, now);
                action.setDamageValue(damageValue);
                action.setHealthBefore(applied.healthBefore());
                action.setHealthAfter(applied.healthAfter());
            }

            // 逐条 save：下一圈的骰序号 = 本次已落库条数 + 1（契约 §76.4 第 1 条）
            actionRepository.save(action);
            // （D150 口径④）技能伤害也是行动：本条行动记录行记一条 ACTOR + 目标 ACTOR 时再记 AFFECTED。
            recordDamageEvents(action, "发起技能伤害", hit.hit(), action.getDamageValue(),
                    action.getHealthBefore(), action.getHealthAfter(), defenderStats.healthPoint());
            if (firstView == null) {
                firstView = BattleDtos.BattleActionView.of(action);     // 契约 §76.2：回执 = 排序第一条
            }
        }
        campaignSkillCooldownService.startCooldown(battle.getCampaignId(),
                actor.campaignCharacterId(), skillId, cooldownRoundNo);
        return firstView;
    }

    /**
     * 技能伤害的**攻击侧伤害池**（契约 §44 第 3 步 / §109.3）：技能基础伤害 + 天赋修正 + 武器修正
     * + 力量修正 + 精神修正 + 出手格 `DAMAGE`。
     *
     * 把式子从 `SKILL_DAMAGE` 里抽出来的理由只有一个：批次 118 起 `SKILL_CAST` 同一次施放也要结算
     * 技能伤害，公式**不能出现第二份**（两份实现迟早会改岔，而且改的人不会知道另一份在哪）。
     */
    private int skillDamagePool(String skillId, BattleModifiers modifiers,
                                EffectiveAttrs attacker, CellBonus attackerCell) {
        return skillBaseDamage(skillId) + modifiers.talentModifier() + modifiers.weaponModifier()
                + attacker.strength() + attacker.spirit() + attackerCell.damage();
    }

    /** 单体 / 范围技能的攻击侧分摊值（§109.3）：范围按目标数**向上取整**分摊，单体全额。 */
    private int skillDamageShare(int pool, boolean area, int targetCount) {
        return area ? com.flyfish.prd.damage.DamageManager.splitShare(pool, targetCount) : pool;
    }

    /**
     * 命中后落到**单个目标**上的技能伤害（§44 第 3 步）：分摊值 − 目标体质 − 目标魅力
     * − 目标减伤 − 目标格减免，下限 0。
     */
    private int skillDamageOnTarget(int share, BattleModifiers modifiers,
                                    EffectiveAttrs defender, CellBonus defenderCell) {
        int damageValue = share
                - defender.constitution() - defender.charm()   // 目标体质 / 魅力修正
                - modifiers.targetDamageReduction()            // 目标减伤（本批 0）
                - defenderCell.targetReduction();
        return Math.max(0, damageValue);
    }

    // ==================== 武器伤害（§44.3） ====================

    /**
     * 武器伤害（契约 §44.3，规则正本 §3.5 的「武器伤害」行）：
     *
     * 1. `targetCampaignCharacterId` 必填（`40000`）；目标必须是本战斗参战者（`40413`）且未退出（`40935`）；
     * 2. `characterItemId` **可省** = 空手（武器修正按 0，用户 2026-10-24 拍板）；给了则必须是
     *    行动者角色卡身上的 `HELD` 行（不存在 / 不属于行动者 → `40416`），且定义**启用**、
     *    **类型武器**、**已装备在左右手槽**（其余不合格 → `40000`，{@link #requireHeldWeapon}）；
     * 3. 命中与 `SKILL_DAMAGE` **同一公式、同一 1d20 序列**（{@link #resolveHit}）；
     * 4. 伤害 = 天赋修正(0) + **武器修正（`weapon_damage`，空手 0）** + 力量 + 精神
     *    − 目标体质 − **目标力量** − 目标减伤(0) + 出手格 `DAMAGE`
     *    − 目标格减免（`DAMAGE_REDUCTION + DEFENSE` 契约 §52.4）。
     *    与技能伤害的差异只有两处：目标端减项是**目标力量**（技能用目标魅力）、且**没有**
     *    「技能情况」基数项；
     * 5. 写 `T_BATTLE_ACTION`（`item_id` = 武器定义 ID，空手留空）；命中才扣血、
     *    生命 ≤ 0 → 本战役 `UNFIGHTABLE`；未命中时伤害 / 生命字段全 `null`；
     * 6. 结算完成后（**含未命中**）由调用方触发胜负自动判定（§44.3 第 6 步）。
     */
    private BattleDtos.BattleActionView weaponDamage(BattleEntity battle, ParticipantRef actor,
                                                     BattleDtos.BattleActionRequest request) {
        String targetCampaignCharacterId = request.targetCampaignCharacterId();
        if (targetCampaignCharacterId == null || targetCampaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "WEAPON_DAMAGE 必须给 targetCampaignCharacterId");
        }
        ParticipantRef target = requireParticipant(battle.getBattleId(), targetCampaignCharacterId);   // 40413
        requireNotLeft(target);                                                                        // 40935

        // 「省略 = 空手」：只有 NULL 算省略；空串是"给了但查不到这条持有行"，按契约落 40416。
        String characterItemId = request.characterItemId();
        WeaponRef weapon = characterItemId == null
                ? WeaponRef.EMPTY_HAND
                : requireHeldWeapon(actor.campaignCharacterId(), actor.characterId(), characterItemId);   // 40416 / 40000
        // （契约 §59）：武器伤害受武器攻击距离限制（≤ item.attack_range；空手 = 1）；
        // 判在「武器行 / 装备槽 / 启用」校验之后——可用性先于距离。
        requireTargetInRange(battle.getMapId(), "武器伤害",
                weapon.attackRange(), actor.characterId(), target.characterId());                     // 40949

        // （批次 121）每角色每战役回合最多一次武器攻击：本场战斗内与战役层同一口径。
        // 排在伤害结算与行动落库之前——被拒时不写行动行、生命不变。
        requireWeaponAttackAvailable(battle.getCampaignId(), actor.campaignCharacterId());

        // 天赋修正 / 目标减伤仍按本批口径取 0（接口留位）；武器修正从所选武器定义来，空手按 0
        BattleModifiers modifiers = BattleModifiers.ZERO;
        CharacterStats attackerStats = requireEffectiveStats(actor.campaignCharacterId(), actor.characterId());
        CharacterStats defenderStats = requireEffectiveStats(target.campaignCharacterId(), target.characterId());
        EffectiveAttrs attacker = effectiveAttrs(battle.getBattleId(), actor.participantId(),
                actor.characterId(), attackerStats,
                new CampaignBuffScope(battle.getCampaignId(), actor.campaignCharacterId()));
        EffectiveAttrs defender = effectiveAttrs(battle.getBattleId(), target.participantId(),
                target.characterId(), defenderStats,
                new CampaignBuffScope(battle.getCampaignId(), target.campaignCharacterId()));
        CellBonus attackerCell = cellBonus(actor.characterId(), battle.getMapId());
        CellBonus defenderCell = cellBonus(target.characterId(), battle.getMapId());

        HitResult hit = resolveHit(battle, attacker, defender, attackerCell, defenderCell);

        LocalDateTime now = LocalDateTime.now();
        CampaignActionEntity action = newAction(battle, BattleActionTypes.WEAPON_DAMAGE, actor, now);
        action.setTargetCampaignCharacterId(target.campaignCharacterId());
        action.setItemId(weapon.itemId());   // 空手留空；未命中也要记下用的是哪把武器
        action.setHitValue(hit.hitValue());
        action.setHitRoll(hit.hitRoll());
        action.setIsHit(hit.hit() ? 1 : 0);

        if (hit.hit()) {
            int damageValue = modifiers.talentModifier()                   // 天赋修正（本批 0）
                    + weapon.damage()                                      // 武器修正（weapon_damage；空手 0）
                    + attacker.strength() + attacker.spirit()              // 力量修正 + 精神修正
                    - defender.constitution() - defender.strength()        // 目标体质 / **目标力量**（技能是魅力）
                    - modifiers.targetDamageReduction()                    // 目标减伤（本批 0）
                    + attackerCell.damage() - defenderCell.targetReduction();

            // 与技能伤害同一条结算：统一走伤害结算管理器（契约 §110）。
            com.flyfish.prd.damage.DamageManager.DamageApplied applied = damageManager.apply(
                    battle.getCampaignId(), target.campaignCharacterId(), damageValue,
                    com.flyfish.prd.damage.DamageSource.WEAPON, now);
            action.setDamageValue(damageValue);
            action.setHealthBefore(applied.healthBefore());
            action.setHealthAfter(applied.healthAfter());
        }

        actionRepository.save(action);
        // （D150 口径④）武器伤害：ACTOR + （目标 ≠ 行动者时）AFFECTED。
        recordDamageEvents(action, "发起武器攻击", hit.hit(), action.getDamageValue(),
                action.getHealthBefore(), action.getHealthAfter(), defenderStats.healthPoint());
        return BattleDtos.BattleActionView.of(action);
    }

    /**
     * 命中判定：`10 + 敏捷 + 力量 + 魅力 − 目标敏捷 + 出手格 HIT − 目标格 DODGE`，
     * 再按「本场种子 + 已落库命中骰条数 + 1」掷 1d20，`hitRoll ≤ hitValue` 即命中。
     *
     * 技能伤害与武器伤害**共用这一份**（契约 §44.3 第 2 步要求两者同一公式、同一 1d20 序列）；
     * 只把「算命中值」与「取第几次骰值」这两步从两个方法里收拢到一处，公式与比较方向一字不改。
     */
    private HitResult resolveHit(BattleEntity battle, EffectiveAttrs attacker, EffectiveAttrs defender,
                                 CellBonus attackerCell, CellBonus defenderCell) {
        int hitValue = BASE_HIT_VALUE
                + attacker.agility() + attacker.strength() + attacker.charm()      // 敏捷 / 力量 / 魅力修正
                - defender.agility()                                              // 目标敏捷修正（躲避）
                + attackerCell.hit() - defenderCell.dodge();                      // 格子加成

        // 骰值 = (本场战斗的 random_seed, 第几次掷骰) 的纯函数；序号取已落库的 hit_roll 条数 + 1
        int seed = battle.getRandomSeed() == null ? 0 : battle.getRandomSeed();
        int rollIndex = (int) actionRepository.countByBattleIdAndHitRollIsNotNull(battle.getBattleId()) + 1;
        int hitRoll = BattleDice.roll(seed, rollIndex);
        return new HitResult(hitValue, hitRoll, hitRoll <= hitValue);
    }

    /**
     * 校验 `characterItemId` 指向的是**行动者角色卡身上、已装备在左右手槽的启用武器**
     * （契约 §44.3 第 1 步）。
     *
     * 判定顺序固定：行不存在 / 不属于行动者 → `40416`；其余（不是持有中、定义停用或不存在、
     * 不是武器、不在左右手槽）→ `40000`——契约只给了这两个码，不另造 `40415` / `40018`。
     */
    private WeaponRef requireHeldWeapon(String campaignCharacterId, String characterId, String characterItemId) {
        WeaponRow row;
        if (campaignCharacterId != null && !campaignCharacterId.isBlank()
                && campaignSnapshotManager.hasSnapshot(campaignCharacterId)) {
            // （D161）：战役内 NPC 的武器校验读**物品副本**（按来源持有行 id 映射）；
            // 实际卡后续调整不进战役，镜像卡在战役内不可调整。
            row = jdbc.query(
                    "select ? as character_id, ci.item_id, ci.equip_slot, ci.status,"
                            + " i.item_type, i.status as item_status, i.weapon_damage, i.attack_range"
                            + " from public.t_campaign_character_item_snapshot ci"
                            + " left join public.t_item i on i.item_id = ci.item_id"
                            + " where ci.campaign_character_id = ? and ci.source_character_item_id = ?",
                    rs -> rs.next() ? new WeaponRow(
                            rs.getString("character_id"), rs.getString("item_id"),
                            rs.getString("equip_slot"), rs.getString("status"),
                            rs.getString("item_type"), rs.getString("item_status"),
                            rs.getObject("weapon_damage", Integer.class),
                            rs.getObject("attack_range", Integer.class)) : null,
                    characterId, campaignCharacterId, characterItemId);
        } else {
            row = jdbc.query(
                "select ci.character_id, ci.item_id, ci.equip_slot, ci.status,"
                        + " i.item_type, i.status as item_status, i.weapon_damage, i.attack_range"
                        + " from public.t_character_item ci"
                        + " left join public.t_item i on i.item_id = ci.item_id"
                        + " where ci.character_item_id = ?",
                rs -> rs.next() ? new WeaponRow(
                        rs.getString("character_id"), rs.getString("item_id"),
                        rs.getString("equip_slot"), rs.getString("status"),
                        rs.getString("item_type"), rs.getString("item_status"),
                        rs.getObject("weapon_damage", Integer.class),
                        rs.getObject("attack_range", Integer.class)) : null,
                characterItemId);
        }
        if (row == null || characterId == null || !characterId.equals(row.characterId())) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND,
                    "characterItemId 指向的物品记录不存在，或不属于行动者");                     // 40416
        }
        if (!HoldStatuses.HELD.equals(row.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "选中的物品不是「持有中」状态");      // 40000
        }
        if (!STATUS_ENABLED.equals(row.itemStatus())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "选中的武器定义不存在或已停用");       // 40000
        }
        if (!ItemTypes.WEAPON.equals(row.itemType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "选中的物品不是武器");                // 40000
        }
        if (!EquipSlots.LEFT_HAND.equals(row.equipSlot())
                && !EquipSlots.RIGHT_HAND.equals(row.equipSlot())) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "选中的武器没有装备在左手 / 右手槽");                                        // 40000
        }
        // （契约 §59）：武器攻击距离，历史行 / 未填 → 1（与「空手 = 1」同一兜底）
        int attackRange = row.attackRange() == null ? 1 : row.attackRange();
        return new WeaponRef(row.itemId(), row.weaponDamage() == null ? 0 : row.weaponDamage(),
                attackRange);
    }

    // ==================== 使用物品 / 施放技能（§39.3） ====================

    /**
     * 战斗内使用消耗品（契约 §39.3 的 `ITEM_USE` / §39.4）：
     *
     * 1. `targetCampaignCharacterId` / `characterItemId` 缺 → `40000`；
     * 2. 目标必须是本战斗参战者（`40413`）且未退出（`40935`），**允许不可战斗者**（救人的场景）；
     * 3. 物品必须是**行动者角色卡**身上的消耗品（`applyUse` 判 `40416` / `40415` / `40018`）；
     * 4. 治疗后生命值 > 0 → 把**本战斗所属战役**的该角色行置 `FIGHTABLE`（§39.4 第 5 条）；
     * 5. 同事务写 `T_BATTLE_ACTION`：`item_id` + 目标治疗前后生命值（`damage` / `hit*` 留空）。
     *
     * **满血使用允许**（治疗量为 0，物品仍消耗）；生命为 0 时从 0 起算（§39.4 第 7 条）。
     */
    private BattleDtos.BattleActionView itemUse(BattleEntity battle, ParticipantRef actor,
                                                BattleDtos.BattleActionRequest request) {
        String targetCampaignCharacterId = requireText(request.targetCampaignCharacterId(),
                "targetCampaignCharacterId");                                                // 40000
        ParticipantRef primaryTarget = requireParticipant(battle.getBattleId(), targetCampaignCharacterId);  // 40413
        requireNotLeft(primaryTarget);                                                              // 40935
        String characterItemId = requireText(request.characterItemId(), "characterItemId");  // 40000
        if (primaryTarget.characterId() == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "目标参战者的角色卡不存在");
        }

        // 契约 §76.4 第 2 条：**物品只校验一次、只消耗 1 件**（一次行动 = 一件物品）。
        // 校验 + 消耗与逐目标治疗拆成两步（ItemUseService），这里只做战斗侧的派生与审计；
        // （D95 双轨）治疗目标的读写按战役角色分流（NPC → 副本、玩家 → 实际卡）。
        ItemUseService.PreparedUse prepared =
                itemUseService.prepareUse(actor.characterId(), characterItemId);       // 40416 / 40415 / 40018
        // （契约 §54.7 / §76.3 第 4 条）起「距离」判在物品校验之后：物品根本不能用比释放点太远更该先说。
        // 物品已扣，但抛出会回滚整笔事务（executeCampaignAction 是 @Transactional），所以不消耗。
        // （契约 §77 / 业务规则 §34）`use_range = 0` → 只允许目标 = 使用者本人（距离 0），
        // 邻格同伴 → 距离 1 > 0 → 40949。
        int useRange = itemUseRange(prepared.itemId());
        int effectRange = itemEffectRange(prepared.itemId());
        ReleasePoint release = resolveReleasePoint(battle.getMapId(), "使用物品", useRange,
                actor.characterId(), primaryTarget.characterId(), positionOf(primaryTarget.characterId(), battle.getMapId()),
                request.releaseRowNo(), request.releaseColNo());                        // 40003 / 40000 / 40949
        List<EffectTarget> targets = resolveEffectTargets(battle.getMapId(), false,
                battle.getBattleId(), battle.getCampaignId(), actor.characterId(), release, effectRange,
                effectTargetOfParticipant(primaryTarget));                              // 40000（显式点空集合）

        // 逐目标治疗：被作用但治疗量为 0 的对象也写一条行动记录（healthBefore = healthAfter）。
        List<ItemUseService.UseTarget> useTargets = new ArrayList<>(targets.size());
        for (EffectTarget target : targets) {
            useTargets.add(new ItemUseService.UseTarget(target.characterId(), target.campaignCharacterId()));
        }
        List<ItemUseService.AppliedUse> outcomes = itemUseService.applyUseToMany(prepared, useTargets);

        // （契约 §78.4 第 7 条 / 业务规则 §35 R5 / R6）：多目标治疗之后、写行动记录之前——
        // 物品 SELF + USE 行挂使用者并立即结算一次；目标行挂主目标，或按显式释放点扩散。
        campaignBuffManager.applyFromItemUse(battle.getCampaignId(),
                actor.campaignCharacterId(), prepared.itemId(), primaryTarget.campaignCharacterId(),
                request.releaseRowNo() != null && request.releaseColNo() != null,
                request.releaseRowNo(), request.releaseColNo(), battle.getMapId(), effectRange);

        LocalDateTime now = LocalDateTime.now();
        BattleDtos.BattleActionView firstView = null;
        for (int index = 0; index < targets.size(); index++) {
            EffectTarget target = targets.get(index);
            ItemUseService.AppliedUse applied = outcomes.get(index);
            if (applied.healthAfter() != null && applied.healthAfter() > 0) {
                // 只动**本战斗所属战役**的这一行（§39.4 第 5 条的战斗内口径），
                // 战斗外那半（所有未结束战役）由 ItemUseService 处理
                jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                                + " where campaign_character_id = ?",
                        CombatStatuses.FIGHTABLE, now, target.campaignCharacterId());
            }

            CampaignActionEntity action = newAction(battle, BattleActionTypes.ITEM_USE, actor,
                    now.plusNanos(1_000_000L * index));
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
            action.setItemId(applied.itemId());
            action.setHealthBefore(applied.healthBefore());
            action.setHealthAfter(applied.healthAfter());
            actionRepository.save(action);
            // （D150 口径④）物品使用：ACTOR 只记一次（按第一条行动记录行），
            // 每个目标 ≠ 行动者再记 AFFECTED（治疗前后生命值随行）。
            recordItemUseEvents(action, action.getHealthBefore(), action.getHealthAfter(), index == 0);
            if (firstView == null) {
                firstView = BattleDtos.BattleActionView.of(action);     // 契约 §76.2：回执 = 排序第一条
            }
        }
        return firstView;
    }

    /**
     * 战斗内施放技能（契约 §39.3 的 `SKILL_CAST` / §39.5）：
     *
     * 1. `targetCampaignCharacterId` / `skillId` 缺 → `40000`；目标参战 + 未退出同上（`40413` / `40935`）；
     * 2. 前置与扣点走 {@link SkillCastService#prepareCast}（定义停用 / 不存在 → `40423`；
     *    **被动技能** → `40938`（§40.4 第 7 条，装配即生效、不得施放）；
     *    未装配 → `40000`；点数不足 → `40937`）；
     * 3. 战斗内额外要求：`buff_duration_rounds ≥ 1` 且有可施放效果行，否则 `40938`；
     * 4. 按每条效果行生成一条 `T_BATTLE_BUFF`（`source_type = SKILL`、`source_id = skill_id`、
     *    `remaining_rounds` = 定义值；**同一技能重复施放叠加新行、不合并**）；
     * 5. 写 `T_BATTLE_ACTION`：`action_type = SKILL_CAST`、`skill_id`、`actor/target`；
     *    （批次 118）技能 `damage_value > 0` 时**同一次施放**逐目标掷命中并结算技能伤害，
     *    该目标的这一行再写 `hitValue` / `hitRoll` / `isHit` / `damageValue` / `healthBefore` / `healthAfter`
     *    （未命中时伤害 / 生命留空，与 `SKILL_DAMAGE` 同形）。
     *
     * **胜负自动判定**（§38.6 / §44.3）：带伤害的 `SKILL_CAST` 由 `executeCampaignAction` 在动作后
     * 触发（回执 `damageValue` 非空即视为攻击动作）；纯增益施放不触发。
     */
    private BattleDtos.BattleActionView skillCast(BattleEntity battle, ParticipantRef actor,
                                                  BattleDtos.BattleActionRequest request) {
        String skillId = requireText(request.skillId(), "skillId");                          // 40000
        // （批次 118 / 契约 §109）：范围技能可以只给释放点、不选目标角色——主目标锚点缺省为
        // 施放者本人（与战役层 `campaignSkillCast` 同一口径）；单体技能仍必须给目标。
        boolean explicitRelease = request.releaseRowNo() != null && request.releaseColNo() != null;
        String targetCampaignCharacterId = request.targetCampaignCharacterId();
        if (targetCampaignCharacterId == null || targetCampaignCharacterId.isBlank()) {
            if ("AREA".equals(skillRangeType(skillId)) && explicitRelease) {
                targetCampaignCharacterId = actor.campaignCharacterId();
            } else {
                throw new BizException(ErrorCode.PARAM_INVALID, "targetCampaignCharacterId 必填");   // 40000
            }
        }
        ParticipantRef primaryTarget = requireParticipant(battle.getBattleId(), targetCampaignCharacterId);  // 40413
        requireNotLeft(primaryTarget);                                                              // 40935
        // （契约 §109）：单体技能只能选角色作为施放目标，不接受地图格释放点。
        requireAreaForExplicitRelease(skillId, request);

        // 契约 §128.4：冷却闸在扣点之前；施放成功后起冷却（同一事务，后面任何一步失败都一起回滚）。
        int cooldownRoundNo = campaignRoundNo(battle.getCampaignId());
        campaignSkillCooldownService.requireReady(battle.getCampaignId(),
                actor.campaignCharacterId(), skillId, cooldownRoundNo);
        // 契约 §76.4 第 3 条：**点数只扣一次**（prepareCast 一次），逐对象生成增益行。
        SkillCastService.CastInfo cast = skillCastService.prepareCast(
                actor.characterId(), skillId, actor.campaignCharacterId(), request.costItems());
        campaignSkillCooldownService.startCooldown(battle.getCampaignId(),
                actor.campaignCharacterId(), skillId, cooldownRoundNo);
        int remainingRounds = cast.buffDurationRounds() == null ? 0 : cast.buffDurationRounds();
        // （契约 §78.6 / 业务规则 §35 R7）：有 `T_SKILL_BUFF` 行即放行——旧属性效果行 /
        // `buff_duration_rounds` 都可以为空；没有增减益行时旧口径逐字不变（40938）。
        // （批次 118）：`T_SKILL.damage_value > 0` 的纯伤害技能同样放行（同一次施放结算伤害）。
        List<SkillCastService.SkillEffect> effects;
        if (remainingRounds < MIN_BUFF_ROUNDS) {
            if (!skillCastService.hasBuffRows(skillId) && !skillCastService.hasDamageValue(skillId)) {
                throw new BizException(ErrorCode.SKILL_NOT_CASTABLE,
                        "技能定义没有配置增益持续回合（buff_duration_rounds ≤ 0）");            // 40938
            }
            effects = List.of();   // 纯增减益 / 纯伤害技能：不生成 T_BATTLE_BUFF（没有就不生成）
        } else {
            effects = skillCastService.requireBattleEffects(skillId);                        // 40938
        }
        // （契约 §54.7 / §76.3 第 4 条）起「距离」判在技能可用性之后：释放点解析与作用集合见下。
        // （契约 §77 / 业务规则 §34）`use_range = 0` → 目标只能是施放者本人（距离 0）。
        int useRange = skillUseRange(skillId);
        int effectRange = skillEffectRange(skillId);
        ReleasePoint release = resolveReleasePoint(battle.getMapId(), "施放技能", useRange,
                actor.characterId(), primaryTarget.characterId(), positionOf(primaryTarget.characterId(), battle.getMapId()),
                request.releaseRowNo(), request.releaseColNo());                             // 40003 / 40000 / 40949
        List<EffectTarget> targets = resolveEffectTargets(battle.getMapId(), false,
                battle.getBattleId(), battle.getCampaignId(), actor.characterId(), release, effectRange,
                effectTargetOfParticipant(primaryTarget));                                   // 40000（显式点空集合）

        // （批次 118）：`damage_value > 0` 的技能在**同一次施放**里逐目标结算技能伤害——
        // 命中 / 伤害公式与 `SKILL_DAMAGE` 共用 {@link #resolveHit} 与三个 skillDamage* helper；
        // 骰序仍按已落库 `hit_roll` 条数递增（循环内逐目标 save 保证）。
        boolean dealsDamage = skillCastService.hasDamageValue(skillId);
        BattleModifiers modifiers = BattleModifiers.ZERO;
        EffectiveAttrs damageAttacker = null;
        CellBonus damageAttackerCell = null;
        int damageShare = 0;
        if (dealsDamage) {
            CharacterStats attackerStats = requireEffectiveStats(actor.campaignCharacterId(), actor.characterId());
            damageAttacker = effectiveAttrs(battle.getBattleId(), actor.participantId(),
                    actor.characterId(), attackerStats,
                    new CampaignBuffScope(battle.getCampaignId(), actor.campaignCharacterId()));
            damageAttackerCell = cellBonus(actor.characterId(), battle.getMapId());
            // 契约 §109.3：范围技能按作用目标数分摊（向上取整）；单体技能目标数 = 1，池值全额。
            damageShare = skillDamageShare(
                    skillDamagePool(skillId, modifiers, damageAttacker, damageAttackerCell),
                    "AREA".equals(skillRangeType(skillId)), targets.size());
        }

        // （契约 §78.4 第 6 条 / 业务规则 §35 R5 / R6）：多目标结算之后、写行动记录之前——
        // 自身行挂施放者并立即结算一次；目标行挂主目标，或按显式释放点扩散到格 + 范围内角色。
        campaignBuffManager.applyFromSkillCast(battle.getCampaignId(),
                actor.campaignCharacterId(), skillId, primaryTarget.campaignCharacterId(),
                request.releaseRowNo() != null && request.releaseColNo() != null,
                request.releaseRowNo(), request.releaseColNo(), battle.getMapId(), effectRange);

        LocalDateTime now = LocalDateTime.now();
        BattleDtos.BattleActionView firstView = null;
        for (int index = 0; index < targets.size(); index++) {
            EffectTarget target = targets.get(index);
            for (SkillCastService.SkillEffect effect : effects) {
                BattleBuffEntity buff = new BattleBuffEntity();
                buff.setBuffId(UserService.newId());
                buff.setBattleId(battle.getBattleId());
                buff.setParticipantId(target.participantId());
                buff.setAttrCode(effect.attrCode());
                buff.setModifierValue(effect.numValue());
                buff.setSourceType(BattleBuffSources.SKILL);
                buff.setSourceId(skillId);
                buff.setRemainingRounds(remainingRounds);
                // first_strike 不在施放路径生成：它是「施加增益」请求的可选字段（§52.5）；
                // 技能自身是否必然先手走 T_SKILL.first_strike（§52.3 技能路），不复制到增益行。
                buff.setFirstStrike(0);
                buff.setCreatedAt(now);
                buff.setUpdatedAt(now);
                buffRepository.save(buff);
            }

            CampaignActionEntity action = newAction(battle, BattleActionTypes.SKILL_CAST, actor,
                    now.plusNanos(1_000_000L * index));
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
            action.setSkillId(skillId);
            if (dealsDamage) {
                // 契约 §76.4 第 1 条：每个作用对象**独立**掷一次命中；未命中时伤害 / 生命字段留空。
                CharacterStats defenderStats =
                        requireEffectiveStats(target.campaignCharacterId(), target.characterId());
                EffectiveAttrs defender = effectiveAttrs(battle.getBattleId(), target.participantId(),
                        target.characterId(), defenderStats,
                        new CampaignBuffScope(battle.getCampaignId(), target.campaignCharacterId()));
                CellBonus defenderCell = cellBonus(target.characterId(), battle.getMapId());
                HitResult hit = resolveHit(battle, damageAttacker, defender,
                        damageAttackerCell, defenderCell);
                action.setHitValue(hit.hitValue());
                action.setHitRoll(hit.hitRoll());
                action.setIsHit(hit.hit() ? 1 : 0);
                if (hit.hit()) {
                    int damageValue = skillDamageOnTarget(damageShare, modifiers, defender, defenderCell);
                    com.flyfish.prd.damage.DamageManager.DamageApplied applied = damageManager.apply(
                            battle.getCampaignId(), target.campaignCharacterId(), damageValue,
                            com.flyfish.prd.damage.DamageSource.SKILL, now);
                    action.setDamageValue(damageValue);
                    action.setHealthBefore(applied.healthBefore());
                    action.setHealthAfter(applied.healthAfter());
                }
            }
            actionRepository.save(action);
            // （D150 口径④）施放技能：ACTOR 一次；每个目标 ≠ 行动者记 AFFECTED
            // （带伤害时按伤害写、纯增益按前后生命值写）。
            recordSkillCastEvents(action, index == 0);
            if (firstView == null) {
                firstView = BattleDtos.BattleActionView.of(action);     // 契约 §76.2：回执 = 排序第一条
            }
        }
        return firstView;
    }

    // ==================== 对话行动（契约 §54.6） ====================

    /**
     * 对话行动（`SAY`，契约 §54.6）：
     *
     * 1. `sayText` 必填、**trim 后** 1~100（否则 `40000`；批次 147 用户口径④把上限从 500 收到 100，
     *    列宽仍是 500——理由见 {@code MAX_SAY_TEXT} 的注释）；
     *    本回合已经说过话 → `40969`（口径③，见 {@link #requireSayAvailable}）；
     * 2. `targetCampaignCharacterId` **可选**：不给 = 自言自语（也算一次行动）；
     *    给了就必须是本战斗参战者（`40413`）且未退出（`40935`），并**在邻格**（`40949`）；
     * 3. 写 `T_BATTLE_ACTION`：`action_type = SAY` + `say_text`；其余字段全 `null`
     *    （`skill_id` / `item_id` / 伤害 / 生命都不该有值）；
     * 4. **算一次行动**（与移动同级）——本回合的行动记录就是这么来的，「谁动过」因此不需要额外指针。
     *
     * 战斗内公开可见（§54.12 本批不做私密频道）：读行动流水即可见。
     */
    private BattleDtos.BattleActionView say(BattleEntity battle, ParticipantRef actor,
                                            BattleDtos.BattleActionRequest request) {
        String sayText = requireText(request.sayText(), "sayText");                            // 40000
        if (sayText.length() > MAX_SAY_TEXT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "sayText trim 后必须在 1 ~ " + MAX_SAY_TEXT + " 之间，收到 " + sayText.length() + " 字");
        }

        LocalDateTime now = LocalDateTime.now();
        CampaignActionEntity action = newAction(battle, BattleActionTypes.SAY, actor, now);
        action.setSayText(sayText);
        // 目标可选：给了才校验（参战 / 未退出 / 邻格），不给就只是一句独白
        String targetCampaignCharacterId = request.targetCampaignCharacterId();
        if (targetCampaignCharacterId != null && !targetCampaignCharacterId.isBlank()) {
            ParticipantRef target = requireParticipant(battle.getBattleId(), targetCampaignCharacterId);  // 40413
            requireNotLeft(target);                                                                    // 40935
            requireSayTargetInteractable(target.campaignCharacterId());                                // 40967
            requireAdjacentTarget(battle, actor, target);                                              // 40949
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
        }
        // （批次 147 口径③）一回合一次：排在目标校验之后、写库之前——被拒的 SAY 一行都不落。
        requireSayAvailable(battle.getCampaignId(), actor.campaignCharacterId());             // 40969
        actionRepository.save(action);
        // （D150 口径③）AI 托管与人类发起的 SAY 都走这一条：对话记录因此天然覆盖两者，
        // 不需要另写 AI 分支。NARRATE 旁白不走 SAY，也就不会进对话记录（它不是对话）。
        // 顺序：行动落库之后——本行要引用 action_id，且"被挡掉的 SAY 不该留一句对话"。
        campaignDialogueService.recordSay(battle.getCampaignId(), action.getRoundNo(),
                action.getActionId(), actor.campaignCharacterId(), action.getTargetCampaignCharacterId(),
                sayText, battle.getMapId());
        // （D150 口径④）对话也是行动：一条 ACTOR 事件说明"我说了什么"（角色名不进文本）。
        campaignCharacterEventService.recordActor(action,
                action.getTargetCampaignCharacterId() == null ? "自言自语" : "对目标说了一句话");
        return BattleDtos.BattleActionView.of(action);
    }

    /**
     * **结束回合**（契约 §55.3）：把本回合交给下一位。
     *
     * 为什么需要它是独立动作：契约 §54 用「本回合有没有行动记录」当回合结束判据，导致
     * **一个角色一回合只能做一个动作**（用户 2026-10-29 手测发现，待办 D76 ①）。
     * 改成「多次动作 + 显式交棒」后，只有这一步会让**战役层**当前行动者前进（§58 起
     * 回合引擎只剩战役层一份）。
     *
     * 三条口径：
     * 1. **不消耗任何资源**（体力 / 职业点 / 心灵点都不动，也不写目标 / 坐标）；
     * 2. **只有当前行动者能结束自己的回合**——`executeCampaignAction` 里
     *    `requireCampaignCurrentActor` 已经保证，所以这里不再重复判定；
     * 3. 全员都 `END_TURN` 之后由 `maybeAdvanceCampaignRound` 自动推进到下一**战役**回合（同事务）。
     */
    private BattleDtos.BattleActionView endTurn(BattleEntity battle, ParticipantRef actor) {
        LocalDateTime now = LocalDateTime.now();
        CampaignActionEntity action = newAction(battle, BattleActionTypes.END_TURN, actor, now);
        actionRepository.save(action);
        // （D150 口径④）结束回合也是行动：记一条 ACTOR（没有对端，counterpart 留空）。
        campaignCharacterEventService.recordActor(action, "结束回合");
        // （契约 §78.4 第 4 条 / 业务规则 §35 R4）：结束回合之后 → **新的当前行动者**的回合开始，
        // 结算它身上的全部 CHARACTER 级增减益。先 flush：当前行动者判据读的是 `T_CAMPAIGN_ACTION`
        // 的 END_TURN 行（JDBC 直读），不落库会读到刚结束回合的自己。
        actionRepository.flush();
        campaignBuffManager.settleTurnStartBuffs(battle.getCampaignId(),
                currentActorCampaignCharacterId(battle.getCampaignId()));
        return BattleDtos.BattleActionView.of(action);
    }

    // ==================== 建筑交互范围（D149 / 契约 §122） ====================

    /**
     * 行动者脚下那一格所属的完好落位；不在建筑内 → `null`。
     *
     * <p>（D150 / 批次 146）判定本身搬到 {@link BuildingZoneLookup}：对话的听觉规则
     * （`CampaignDialogueService`）要用同一套「完好落位」口径，而它原本是本类的私有实现。
     * 两份 SQL 迟早会改岔，所以只留一份，这里只剩一次转调——**行为一个字没变**。
     */
    private BuildingZoneLookup.Zone buildingZoneAt(String mapId, int rowNo, int colNo) {
        return buildingZoneLookup.zoneAt(mapId, rowNo, colNo);
    }

    /**
     * 建筑交互范围内？**行动者不在建筑内 → 恒 `true`**（既有距离规则不变）。
     *
     * - 非入口格：只允许**本建筑**的格子（含角色站的那一格）；
     * - 入口格：本建筑格 ∪ 与入口格**切比雪夫 ≤ 1 且不属于任何完好建筑**的格子（建筑外邻格）。
     */
    private boolean buildingInteractionAllowed(String mapId, PositionRef actorPos,
                                               BuildingZoneLookup.Zone zone,
                                               int rowNo, int colNo) {
        BuildingZoneLookup.Zone target = buildingZoneAt(mapId, rowNo, colNo);
        if (zone == null) {
            // 规则 2（2026-11-27）：建筑外的角色不能与建筑内（非入口格）的对象交互；入口格可交互。
            return target == null || target.entrance();
        }
        if (target != null && target.mapBuildingId().equals(zone.mapBuildingId())) {
            return true;
        }
        return zone.entrance() && target == null
                && chebyshev(actorPos.rowNo(), actorPos.colNo(), rowNo, colNo) <= 1;
    }

    /**
     * 行动者不在本图、但在**别的图**上有 `ON_MAP` 行 → 不能与本图对象交互（规则 3 的另一半）。
     * 完全没有任何位置行时仍按「判不了不判」放行（与既有夹具兼容）。
     */
    private void requireActorOnMap(String mapId, String actorCharacterId, String actionLabel) {
        if (mapId == null || mapId.isBlank() || actorCharacterId == null) {
            return;
        }
        if (positionOf(actorCharacterId, mapId) != null) {
            return;
        }
        if (hasPositionOnOtherMap(actorCharacterId, mapId)) {
            throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                    actionLabel + "当前行动者不在这张地图上（不能与本图对象交互）");   // 40949
        }
    }

    /** 目标在本图没有位置行、但在**别的**地图上有 ON_MAP 行 → 视为「不在所处地图」。 */
    private boolean hasPositionOnOtherMap(String characterId, String mapId) {
        if (characterId == null || mapId == null || mapId.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_character_position"
                        + " where character_id = ? and status = ? and map_id <> ?",
                Integer.class, characterId, POSITION_ON_MAP, mapId);
        return count != null && count > 0;
    }

    /** 建筑交互闸门：不在范围内 → `40949`（message 写清建筑规则；错误码沿用 §60.1）。 */
    private void requireBuildingInteraction(String mapId, String actorCharacterId, String actionLabel,
                                            int rowNo, int colNo) {
        if (mapId == null || mapId.isBlank() || actorCharacterId == null) {
            return;
        }
        PositionRef actorPos = positionOf(actorCharacterId, mapId);
        if (actorPos == null) {
            return;   // 判不了就不判（与距离同一条「能判才判」）
        }
        BuildingZoneLookup.Zone zone = buildingZoneAt(mapId, actorPos.rowNo(), actorPos.colNo());
        if (buildingInteractionAllowed(mapId, actorPos, zone, rowNo, colNo)) {
            return;
        }
        String rule = zone == null
                ? "角色在建筑外，不能与建筑内（非入口格）的对象交互"
                : zone.entrance()
                        ? "角色在建筑入口格，只能交互本建筑内对象、或入口格的建筑外邻格对象"
                        : "角色在建筑内，只能交互本建筑内对象";
        throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE, actionLabel + "目标不在可交互范围：" + rule);   // 40949
    }

    /**
     * **邻格**校验，只给 `SAY` 用（契约 §54.6 的「给了目标就必须邻格」）。
     *
     * （契约 §59）把物品 / 技能的距离判据换成了「≤ use_range / attack_range」
     * （见 {@link #requireTargetInRange}）（契约 §60.1 / 业务规则 §21.1）起
     * **邻格 = 8 邻，距离 = 切比雪夫 `max(|行差|,|列差|)`**，判据是「**≤ 1**」——
     * 对角相邻合法、同格（距离 0）也合法（§21.1 第 4 条逐字写的是「≤ 1」）。
     * 错误码沿用 **40949**（枚举名从「不在邻格」改成「超出距离」）。
     */
    private void requireAdjacentTarget(BattleEntity battle, ParticipantRef actor, ParticipantRef target) {
        requireActorOnMap(battle.getMapId(), actor.characterId(), "对话");
        PositionRef from = positionOf(actor.characterId(), battle.getMapId());
        PositionRef to = positionOf(target.characterId(), battle.getMapId());
        if (from == null) {
            return;   // 行动者没有这张图的位置：判不了就不判
        }
        if (to == null) {
            if (hasPositionOnOtherMap(target.characterId(), battle.getMapId())) {
                throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                        "对话目标不在所处地图上（不能与其它地图的对象交互）");   // 40949
            }
            return;   // 没有位置行：判不了就不判
        }
        int distance = chebyshev(from.rowNo(), from.colNo(), to.rowNo(), to.colNo());
        if (distance > 1) {
            throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                    "目标超出距离（对话目标必须在邻格=8 邻，切比雪夫距离 ≤ 1），实际距离 " + distance);   // 40949
        }
        requireBuildingInteraction(battle.getMapId(), actor.characterId(), "对话", to.rowNo(), to.colNo());
    }

    /**
     * **距离限制**校验（契约 §59）：目标的距离必须 ≤ `range`。
     *
     * 现在**只剩 `WEAPON_DAMAGE` 用它**（`range` = 武器 `attack_range`，空手 = 1）；
     * 物品 / 技能的目标选择自契约 §76.3 起走 {@link #resolveReleasePoint} →
     * {@link #requireReleaseInRange}（按释放点与行动者的距离判，`use_range = 0` 见 §77）。
     *
     * 三条口径：
     * 1. **目标 = 施放者本人 → 跳过**（对自身使用 / 施放恒合法，药品自用、增益自施都走这里）；
     * 2. **任一方没有位置行 → 不判**（沿用契约 §54 的「能判才判」：战斗里的角色不一定都放过位）；
     * 3. （契约 §60.1 / 业务规则 §21.1）起**距离 = 切比雪夫 `max(|行差|,|列差|)`**
     *    （邻格 = 8 邻，四正四斜），不再用曼哈顿；
     * 判不过 → `40949`（message 带实际距离与允许距离，方便前端提示）。
     */
    private void requireTargetInRange(String mapId, String actionLabel, int range,
                                      String actorCharacterId, String targetCharacterId) {
        if (actorCharacterId == null || targetCharacterId == null) {
            return;
        }
        if (actorCharacterId.equals(targetCharacterId)) {
            return;   // 目标是自己：恒合法（距离 0）
        }
        if (mapId == null || mapId.isBlank()) {
            return;
        }
        requireActorOnMap(mapId, actorCharacterId, actionLabel);
        PositionRef from = positionOf(actorCharacterId, mapId);
        PositionRef to = positionOf(targetCharacterId, mapId);
        if (from == null) {
            return;   // 行动者没有这张图的位置：判不了就不判
        }
        if (to == null) {
            if (hasPositionOnOtherMap(targetCharacterId, mapId)) {
                throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                        "目标不在所处地图上（不能与其它地图的对象交互）");   // 40949
            }
            return;   // 没有位置行：判不了就不判（既有「能判才判」）
        }
        int distance = chebyshev(from.rowNo(), from.colNo(), to.rowNo(), to.colNo());
        if (distance > range) {
            throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                    actionLabel + "目标超出距离：实际距离 " + distance + "，允许 " + range);   // 40949
        }
        requireBuildingInteraction(mapId, actorCharacterId, actionLabel, to.rowNo(), to.colNo());
    }

    /**
     * **切比雪夫距离** `max(|行差|,|列差|)`（契约 §60.1 / 业务规则 §21.1）。
     *
     * 这是本批**唯一**的距离算法：邻格 = 8 邻（距离 1 含对角），对角隔两格 = 2。
     * 战斗内、战役层、对话邻格三处判定都走这一处，免得三份「距离」各算各的。
     */
    private static int chebyshev(int fromRow, int fromCol, int toRow, int toCol) {
        return Math.max(Math.abs(fromRow - toRow), Math.abs(fromCol - toCol));
    }

    /**
     * 物品的使用距离（契约 §59 / §77）：`T_ITEM.use_range`，空 / `NULL` = 1，**0~99**。
     *
     * `0` 是合法值 = **只可以作用于自身**（契约 §77 / 业务规则 §34）：
     * 释放点只能是使用者所在格（距离 0），距离 ≥ 1 → `40949`。
     * 这里**不需要**任何新分支：`0` 原样返回，交给 {@link #requireReleaseInRange}
     * 的「`distance == 0` 先放行、其余 `distance > useRange`」两段判即可。
     */
    private int itemUseRange(String itemId) {
        Integer range = jdbc.queryForObject(
                "select use_range from public.t_item where item_id = ?", Integer.class, itemId);
        return range == null ? 1 : range;
    }

    /**
     * 技能的释放距离（契约 §59 / §77）：`T_SKILL.use_range`，空 / `NULL` = 1，**0~99**。
     *
     * `0` = **只可以作用于自身**（契约 §77 / 业务规则 §34），语义与
     * {@link #itemUseRange} 逐字一致：使用距离 0 时只允许「释放点 = 行动者所在格」。
     */
    private int skillUseRange(String skillId) {
        Integer range = jdbc.queryForObject(
                "select use_range from public.t_skill where skill_id = ?", Integer.class, skillId);
        return range == null ? 1 : range;
    }

    // ==================== 作用距离 / 释放点（批次 79 / D99，契约 §76.3） ====================

    /** 受「作用距离」影响的三类动作（契约 §76.3 第 1 条 / 业务规则 §33 R5）：其余动作给释放点 → `40000`。 */
    private static final Set<String> RELEASE_AWARE_ACTIONS = Set.of(
            BattleActionTypes.SKILL_DAMAGE, BattleActionTypes.SKILL_CAST, BattleActionTypes.ITEM_USE);

    /**
     * 释放点字段的**适用性与成对性**（契约 §76.3 第 1 条）：只允许
     * `SKILL_DAMAGE` / `SKILL_CAST` / `ITEM_USE` 三类动作；两个字段**成对**给或都不给。
     *
     * 任一不满足 → `40000`（业务规则 §33 R5 末条：**不静默忽略**）。
     * 排位在 `actionType` 合法性之后、动作派发之前：它是请求形状的校验，与具体动作的必填字段无关。
     */
    private void requireReleaseFieldsAppropriate(String actionType,
                                                 BattleDtos.BattleActionRequest request) {
        boolean rowGiven = request.releaseRowNo() != null;
        boolean colGiven = request.releaseColNo() != null;
        if (!rowGiven && !colGiven) {
            return;
        }
        if (!RELEASE_AWARE_ACTIONS.contains(actionType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "releaseRowNo / releaseColNo 只对 " + RELEASE_AWARE_ACTIONS + " 生效，收到 " + actionType);
        }
        if (rowGiven != colGiven) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "releaseRowNo / releaseColNo 必须成对给（只收到其中一个）");
        }
    }

    /**
     * 解析后的释放点：`cell = null` = **不可知**（目标与行动者都没有位置）——此时作用集合退化为
     * 「只有主目标一人」（契约 §76.3 第 5 条，兼容旧行为、不做范围扩散）；
     * `explicit = true` = 前端显式指定的格——此时作用集合为空 → `40000`。
     */
    private record ReleasePoint(PositionRef cell, boolean explicit) {

        static ReleasePoint unknown() {
            return new ReleasePoint(null, false);
        }
    }

    /**
     * **释放点解析**（契约 §76.3 第 2~4 条，顺序本身是判据）：
     *
     * 1. 显式给了 `releaseRowNo` / `releaseColNo` → 释放点 = 该格：地图不可用 → `40000`、
     *    坐标越界 → `40003`、该图网格里查不到这一格 → `40000`；**不要求该格可通行**
     *    （本批不做视野 / 遮挡，§76.7）；
     * 2. 否则目标有位置 → **目标所在格**；目标没有位置 → **不可知**（不回退到行动者，§76.3 第 3.2 款）；
     *    缺省目标 = 行动者的调用方请把**行动者位置**当主目标位置传进来，
     *    这样第 2 款自然覆盖「目标缺省 = 自己」（§76.3 第 3.3 款）；
     * 3. 释放点已知时判「与行动者的切比雪夫距离 ≤ `use_range`」→ `40949`；
     *    行动者没有位置 → **不判**（「能判才判」，§76.3 第 4 条）。
     *
     * @param mapId                 本动作的地图（战斗内 = 该场战斗的 `map_id`；战役层 = 进度章节图）
     * @param primaryTargetPosition 主目标在**本动作地图**上的位置（没有 = `null`）
     */
    private ReleasePoint resolveReleasePoint(String mapId, String actionLabel, int useRange,
                                             String actorCharacterId,
                                             String primaryTargetCharacterId,
                                             PositionRef primaryTargetPosition,
                                             Integer releaseRowNo, Integer releaseColNo) {
        requireActorOnMap(mapId, actorCharacterId, actionLabel);
        // 规则 3（2026-11-27）：目标在本图没有位置、但在别的图上有位置 → 40949。
        if (primaryTargetCharacterId != null && primaryTargetPosition == null
                && hasPositionOnOtherMap(primaryTargetCharacterId, mapId)) {
            throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                    actionLabel + "目标不在所处地图上（不能与其它地图的对象交互）");   // 40949
        }
        if (releaseRowNo != null && releaseColNo != null) {
            MapRef map = findMap(mapId);
            if (map == null) {
                // 契约 §76.3 第 2 条：地图为空 / 不存在时不接受显式释放点
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "本动作没有可用地图，不接受显式释放点");                          // 40000
            }
            if (releaseRowNo < 0 || releaseRowNo >= map.rowCount()
                    || releaseColNo < 0 || releaseColNo >= map.colCount()) {
                throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                        "释放点 (" + releaseRowNo + "," + releaseColNo + ") 超出地图范围 "
                                + map.rowCount() + "×" + map.colCount());                 // 40003
            }
            if (mapCell(mapId, releaseRowNo, releaseColNo) == null) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "释放点 (" + releaseRowNo + "," + releaseColNo + ") 不在这张图的网格里");   // 40000
            }
            PositionRef release = new PositionRef(releaseRowNo, releaseColNo);
            requireReleaseInRange(actionLabel, useRange, mapId, actorCharacterId, release);  // 40949
            requireBuildingInteraction(mapId, actorCharacterId, actionLabel, release.rowNo(), release.colNo());
            return new ReleasePoint(release, true);
        }
        if (primaryTargetPosition == null) {
            return ReleasePoint.unknown();
        }
        requireReleaseInRange(actionLabel, useRange, mapId, actorCharacterId, primaryTargetPosition);
        requireBuildingInteraction(mapId, actorCharacterId, actionLabel,
                primaryTargetPosition.rowNo(), primaryTargetPosition.colNo());
        return new ReleasePoint(primaryTargetPosition, false);
    }

    /**
     * **释放距离校验**（契约 §76.3 第 4 条，沿用批次 55 / 56 口径；`use_range = 0` 见契约 §77 /
     * 业务规则 §34）：释放点与行动者的切比雪夫距离 ≤ `use_range`
     * （技能读 `T_SKILL.use_range`、物品读 `T_ITEM.use_range`，空 = 1）。
     *
     * - 释放点 = 行动者所在格（距离 0）**恒合法**——这正是 `use_range = 0` 的全部合法情形
     *   （契约 §77：0 = 只可以作用于自身）；距离 ≥ 1 且 `use_range = 0` → `40949`，
     *   走下面第二段 `distance > useRange` 的同一行，**不需要新错误码、不需要新分支**；
     * - 行动者没有位置 → **不判**（「能判才判」）。
     */
    private void requireReleaseInRange(String actionLabel, int useRange, String mapId,
                                       String actorCharacterId, PositionRef release) {
        if (release == null || actorCharacterId == null || mapId == null || mapId.isBlank()) {
            return;
        }
        PositionRef actor = positionOf(actorCharacterId, mapId);
        if (actor == null) {
            return;
        }
        int distance = chebyshev(actor.rowNo(), actor.colNo(), release.rowNo(), release.colNo());
        // 契约 §76.3 第 4 条逐字：「释放点 = 行动者所在格恒合法（距离 0）」——先放行再比上限，
        // 这样即使定义行的 use_range 是脏数据（负数）也不会把「对自己 / 在自己格」判失败。
        // （契约 §77 / 业务规则 §34）`use_range = 0` 的**全部**合法情形就是这一行：
        // 距离 0 放行、距离 ≥ 1 落到下面第二段比上限 → 40949。逻辑零改动，只换注释。
        if (distance == 0) {
            return;
        }
        if (distance > useRange) {
            throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                    actionLabel + "释放点超出距离：实际距离 " + distance + "，允许 " + useRange);   // 40949
        }
    }

    /**
     * 作用集合里的一条对象（契约 §76.3 第 5~6 条）：
     * 战斗内分支带 `participantId`（战斗增益挂在参战者上），战役层分支为 `null`（状态挂在角色卡上）。
     */
    private record EffectTarget(String campaignCharacterId, String characterId, String participantId,
                                int rowNo, int colNo, int distance) {
    }

    private static EffectTarget effectTargetOfParticipant(ParticipantRef participant) {
        return new EffectTarget(participant.campaignCharacterId(), participant.characterId(),
                participant.participantId(), 0, 0, 0);
    }

    private static EffectTarget effectTargetOfCard(CampaignCharacterRef card) {
        return new EffectTarget(card.campaignCharacterId(), card.characterId(), null, 0, 0, 0);
    }

    /**
     * **作用集合解析**（契约 §76.3 第 5~6 条 / 业务规则 §33 R3 / R4）：
     *
     * - 释放点不可知 → **只有主目标一人**（兼容旧行为，不做范围扩散）；
     * - 释放点已知 → 该地图上「在图中」的角色里与释放点**切比雪夫距离 ≤ `effect_range`** 的
     *   **全部角色**（**含施放者、不分敌我**）；战斗内分支只取本场**未退出**的参战者，
     *   战役层分支只取本战役**在用**角色卡；
     * - 显式释放点下集合为空 → `40000`（message「释放点作用范围内没有角色」）；
     * - 主目标**不再被单独保留**：显式释放点下主目标不在范围内就不被作用。
     *
     * 排序见 {@link #orderEffectTargets}。
     */
    private List<EffectTarget> resolveEffectTargets(String mapId, boolean campaignBranch,
                                                    String battleId, String campaignId,
                                                    String actorCharacterId,
                                                    ReleasePoint release, int effectRange,
                                                    EffectTarget primaryTarget) {
        if (release.cell() == null) {
            return List.of(primaryTarget);
        }
        List<EffectTarget> inRange = new ArrayList<>();
        if (campaignBranch) {
            for (CampaignCharacterRef card : activeCampaignCharacters(campaignId)) {
                includeIfInRange(inRange, mapId, release.cell(), effectRange, effectTargetOfCard(card));
            }
        } else {
            for (ParticipantRef participant : participantsOf(battleId)) {
                if (!BattleParticipantStatuses.isActive(participant.participantStatus())) {
                    continue;                                       // 已退出的参战者不在作用范围里
                }
                includeIfInRange(inRange, mapId, release.cell(), effectRange,
                        effectTargetOfParticipant(participant));
            }
        }
        // D149 / 契约 §122：建筑内行动者的作用集合**只保留允许交互的对象**（用户 2026-11-27 拍板）。
        PositionRef actorPos = actorCharacterId == null ? null : positionOf(actorCharacterId, mapId);
        BuildingZoneLookup.Zone zone = actorPos == null ? null
                : buildingZoneAt(mapId, actorPos.rowNo(), actorPos.colNo());
        if (actorPos != null) {
            inRange.removeIf(target -> !buildingInteractionAllowed(mapId, actorPos, zone,
                    target.rowNo(), target.colNo()));
        }
        if (inRange.isEmpty()) {
            if (release.explicit()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "释放点作用范围内没有角色");   // 40000
            }
            // 释放点来自目标所在格（非显式）：目标本身必在范围内；走到这里只能是脏数据
            // （例如目标参战者的角色卡缺失），按旧行为只作用主目标，不写空行动。
            if (primaryTarget == null) {
                // 范围技能只给了显式释放点（没有主目标）却解析不出集合：不能写空行动。
                throw new BizException(ErrorCode.PARAM_INVALID, "释放点不可知，无法确定作用对象");
            }
            return List.of(primaryTarget);
        }
        return orderEffectTargets(inRange,
                primaryTarget == null ? null : primaryTarget.campaignCharacterId());
    }

    /** 位置在图中、且与释放点切比雪夫距离 ≤ `effectRange` → 收进作用集合（契约 §76.3 第 5 条）。 */
    private void includeIfInRange(List<EffectTarget> sink, String mapId, PositionRef release,
                                  int effectRange, EffectTarget candidate) {
        if (candidate.characterId() == null || candidate.campaignCharacterId() == null) {
            return;                                             // 角色卡缺失的行不参与结算
        }
        PositionRef position = positionOf(candidate.characterId(), mapId);
        if (position == null) {
            return;                                             // 只取「在图中」的角色
        }
        int distance = chebyshev(release.rowNo(), release.colNo(), position.rowNo(), position.colNo());
        if (distance > effectRange) {
            return;
        }
        sink.add(new EffectTarget(candidate.campaignCharacterId(), candidate.characterId(),
                candidate.participantId(), position.rowNo(), position.colNo(), distance));
    }

    /**
     * **确定性排序**（契约 §76.3 第 6 条，回执取第一条）：主目标（若在作用集合里）第一；
     * 其余按（与释放点距离升序 → `rowNo` → `colNo` → `campaignCharacterId`）。
     */
    private List<EffectTarget> orderEffectTargets(List<EffectTarget> targets, String primaryCcId) {
        List<EffectTarget> ordered = new ArrayList<>(targets);
        ordered.sort(Comparator
                .<EffectTarget, Boolean>comparing(
                        target -> primaryCcId != null && !target.campaignCharacterId().equals(primaryCcId))
                .thenComparingInt(EffectTarget::distance)
                .thenComparingInt(EffectTarget::rowNo)
                .thenComparingInt(EffectTarget::colNo)
                .thenComparing(EffectTarget::campaignCharacterId));
        return ordered;
    }

    /** 本战役**在用**角色卡（契约 §76.3 第 5 条：战役层分支的作用集合候选集）。 */
    private List<CampaignCharacterRef> activeCampaignCharacters(String campaignId) {
        return jdbc.query(
                "select campaign_character_id, campaign_id, character_id, status, combat_status, turn_order"
                        + " from public.t_campaign_character where campaign_id = ? and status = ?",
                (rs, rowNum) -> new CampaignCharacterRef(
                        rs.getString("campaign_character_id"), rs.getString("campaign_id"),
                        rs.getString("character_id"), rs.getString("status"),
                        rs.getString("combat_status"), rs.getObject("turn_order", Integer.class)),
                campaignId, CAMPAIGN_CHARACTER_ACTIVE);
    }

    /** 技能的作用距离（契约 §76.1）：`T_SKILL.effect_range`，`NULL` / 负数按 0 读。 */
    private int skillEffectRange(String skillId) {
        Integer range = jdbc.queryForObject(
                "select effect_range from public.t_skill where skill_id = ?", Integer.class, skillId);
        return range == null ? 0 : Math.max(0, range);
    }

    /**
     * 技能范围类型（契约 §109）：`T_SKILL.range_type`；`NULL`（历史行 / 未填）按作用距离推断
     * （`0` → 单体、`> 0` → 范围）。作用距离为 0 时单体技能不会再走范围扩散。
     */
    private String skillRangeType(String skillId) {
        List<String> rows = jdbc.queryForList(
                "select range_type from public.t_skill where skill_id = ?", String.class, skillId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        String raw = rows.get(0);
        if (raw != null && !raw.isBlank()) {
            return raw;
        }
        return skillEffectRange(skillId) > 0 ? "AREA" : "SINGLE";
    }

    /** 单体技能不接受显式释放点（契约 §109.2）：只能选角色作为施放目标。 */
    private void requireAreaForExplicitRelease(String skillId, BattleDtos.BattleActionRequest request) {
        if (request.releaseRowNo() != null && request.releaseColNo() != null
                && !"AREA".equals(skillRangeType(skillId))) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "单体技能不能指定地图格作为施放点：只能选择角色作为施放目标");
        }
    }

    /** 物品的作用距离（契约 §76.1）：`T_ITEM.effect_range`，`NULL` / 负数按 0 读。 */
    private int itemEffectRange(String itemId) {
        Integer range = jdbc.queryForObject(
                "select effect_range from public.t_item where item_id = ?", Integer.class, itemId);
        return range == null ? 0 : Math.max(0, range);
    }

    /**
     * 本场战斗里**当前行动者对应的 `participant_id`**（契约 §58：回合引擎只剩战役层一份）。
     *
     * 口径：先取战役层当前行动者（战役角色卡 ID），再在本场参战名单里找它；
     * 当前行动者不在本场、或先手未结算 / 全员已结束回合 → `null`。
     * 包内可见：战役桌面聚合（`CampaignBoardService`）用它拼 `battle.currentActorParticipantId`（兼容字段）。
     */
    String currentActorParticipantId(String battleId) {
        BattleEntity battle = requireBattle(battleId);        // 40412
        String currentCampaignCharacterId = currentActorCampaignCharacterId(battle.getCampaignId());
        if (currentCampaignCharacterId == null) {
            return null;
        }
        ParticipantRef current = findParticipant(battleId, currentCampaignCharacterId);
        return current == null ? null : current.participantId();
    }

    /**
     * 把一行 `T_CAMPAIGN_ACTION` 读回实体（只为复用 {@link BattleDtos.BattleActionView#of}：
     * 视图装配只有一处，读端和写端不会因为漏一列而分叉）。
     */
    private CampaignActionEntity mapActionRow(java.sql.ResultSet rs) {
        try {
            CampaignActionEntity action = new CampaignActionEntity();
            action.setActionId(rs.getString("action_id"));
            action.setCampaignId(rs.getString("campaign_id"));
            action.setRoundNo(rs.getObject("round_no", Integer.class));
            action.setBattleId(rs.getString("battle_id"));
            action.setActionType(rs.getString("action_type"));
            action.setActorCampaignCharacterId(rs.getString("actor_campaign_character_id"));
            action.setTargetCampaignCharacterId(rs.getString("target_campaign_character_id"));
            action.setFromRowNo(rs.getObject("from_row_no", Integer.class));
            action.setFromColNo(rs.getObject("from_col_no", Integer.class));
            action.setToRowNo(rs.getObject("to_row_no", Integer.class));
            action.setToColNo(rs.getObject("to_col_no", Integer.class));
            action.setStaminaCost(rs.getObject("stamina_cost", Integer.class));
            action.setSkillId(rs.getString("skill_id"));
            action.setItemId(rs.getString("item_id"));
            action.setHitValue(rs.getObject("hit_value", Integer.class));
            action.setHitRoll(rs.getObject("hit_roll", Integer.class));
            action.setIsHit(rs.getObject("is_hit", Integer.class));
            action.setDamageValue(rs.getObject("damage_value", Integer.class));
            action.setHealthBefore(rs.getObject("health_before", Integer.class));
            action.setHealthAfter(rs.getObject("health_after", Integer.class));
            action.setSayText(rs.getString("say_text"));
            action.setCreatedAt(rs.getObject("created_at", LocalDateTime.class));
            action.setUpdatedAt(rs.getObject("updated_at", LocalDateTime.class));
            return action;
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("读取 T_CAMPAIGN_ACTION 行失败", ex);
        }
    }

    // ==================== 回合 / 结束 ====================

    /**
     * 进入下一回合：`round_no + 1`，并在**回合边界回满**全体参战者的**体力点**与**职业点**。
     *
     * 上限公式（开工清单 §3.5 逐字，后三项本批取 0）：
     * 体力点上限 = `等级 × 2 + 敏捷修正 + 天赋修正 + 物品修正`（**由 `CharacterStaminaStore` 实现**）；
     * 职业点上限 = `floor(职业等级 / 10) + 1`（批次 121 起；唯一公式在 CharacterCapService；职业点不是体力，仍在本类算）。
     * **心灵点不回满**（§3.5：店家手动发放、不回满）。
     *
     * 契约 §38 起**同事务**对本场**全部**增益 `remaining_rounds − 1`（下限 0，行保留不删，§38.4 第 3 条）。
     * （D56，契约 §41.4 第 3 条）起**再同事务**对参战名单里**全部角色卡**（含已退出者）
     * 的 `ACTIVE` 角色状态 `remaining_rounds − 1`，减到 0 → `EXPIRED`（行保留）；**只在战役回合推进时递减**
     * （2026-11-16 改写：原文写「战斗外不递减」，仍把玩法分区了）。
     */
    @Transactional
    public BattleDtos.BattleView nextRound(String battleId, String viewerId) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917
        // （D28，契约 §46.3）：待审窗口内不推进回合。
        aiPendingGuard.requireClear(battle.getCampaignId());

        // （契约 §58）：回合引擎只剩战役层一份——`rounds/next` 保留路径，语义 = 推进**战役回合**，
        // 战斗内的展示回合同事务抬到同一个值（`advanceCampaignRound` 里做）。
        advanceCampaignRound(battle.getCampaignId());
        battle.setRoundNo(campaignRoundNo(battle.getCampaignId()));
        battle.setUpdatedAt(LocalDateTime.now());
        return BattleDtos.BattleView.of(battle);
    }

    // ==================== 战役层回合（契约 §57.3 读口） ====================

    /**
     * 战役层回合号（`T_CAMPAIGN.round_no`，空按 1 读）——回合号的**唯一真源**（契约 §57.2）。
     *
     * 桌面与行动端点都读这一个方法；`T_BATTLE.round_no` 只是战斗内展示字段（§57.5）。
     */
    public int campaignRoundNo(String campaignId) {
        Integer roundNo = jdbc.queryForObject(
                "select round_no from public.t_campaign where campaign_id = ?", Integer.class, campaignId);
        return roundNo == null ? 1 : roundNo;
    }

    /**
     * （批次 121）**每角色每战役回合最多一次武器攻击**。
     *
     * <p>统计口径：`T_CAMPAIGN_ACTION` 上 `campaign_id + actor_campaign_character_id +
     * round_no = 当前战役回合（T_CAMPAIGN.round_no，唯一真源）+ action_type = 'WEAPON_DAMAGE'`
     * 的行数；≥ 1 → `40000`（不新增错误码）。
     *
     * <p>战斗内 `weaponDamage` 与战役层 `campaignWeaponDamage` **都调本方法**；两者都在
     * 「参数 / 目标 / 距离 / 命中都已校验完、尚未写库」的位置调用，所以被拒的行动既不落行动行，
     * 也不改生命值。战斗内行动的 `round_no` 由 `advanceCampaignRound` 与战役回合同步。
     */
    private void requireWeaponAttackAvailable(String campaignId, String actorCampaignCharacterId) {
        int roundNo = campaignRoundNo(campaignId);
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and actor_campaign_character_id = ?"
                        + " and round_no = ? and action_type = ?",
                Integer.class, campaignId, actorCampaignCharacterId, roundNo,
                BattleActionTypes.WEAPON_DAMAGE);
        if (count != null && count >= 1) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "本回合已经进行过武器攻击：每个角色每回合最多一次");
        }
    }

    /**
     * （批次 147 用户口径③）**每角色每战役回合最多一次对话**（`SAY`）。
     *
     * <p>与 {@link #requireWeaponAttackAvailable} 同构：统计口径同样是
     * `campaign_id + actor_campaign_character_id + round_no = 当前战役回合 + action_type`，
     * 只是 `action_type` 换成 `SAY`；≥ 1 → `40969`。
     *
     * <p>为什么一回合只能说一次：桌面立绘头顶的气泡同一时刻只显示**一句**话（气泡由
     * 「本回合该角色最后一条行动是不是 SAY」派生，见 `CampaignBoardService#charactersOf`），
     * 一回合里连说多次既放不下，也让「说完话再行动、气泡随即消失」这条规则失去意义。
     * 所以这条限制是**读侧展示口径的写侧保证**，不消耗任何额外资源。
     *
     * <p>调用位置：战斗内 `say()` 与战役层 `campaignSay()` 都在「台词长度 / 目标参战 / 未退出 /
     * 邻格都校验完、尚未 `actionRepository.save`」处调用——被拒的行动因此既不落行动行，
     * 也不进对话记录与角色事件。
     */
    private void requireSayAvailable(String campaignId, String actorCampaignCharacterId) {
        int roundNo = campaignRoundNo(campaignId);
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and actor_campaign_character_id = ?"
                        + " and round_no = ? and action_type = ?",
                Integer.class, campaignId, actorCampaignCharacterId, roundNo,
                BattleActionTypes.SAY);
        if (count != null && count >= 1) {
            throw new BizException(ErrorCode.SAY_ONCE_PER_ROUND);   // 40969
        }
    }

    /**
     * 战役层「当前行动者」（契约 §57.3 / §75.4 第 3 条）：本战役**在用** + `turn_order` 非空者，
     * 按 `turn_order` 升序取**本回合尚无 `END_TURN` 记录**的第一个。
     *
     * **不跳过 `UNFIGHTABLE`**（契约 §75.4 第 3 条 / 业务规则 §32 R3，口径变更）：
     * 生命值归 0 的角色**仍在回合顺序里**——轮到它时它就是当前行动者，
     * 它只能 `END_TURN`（鬼魂闸见 {@link #requireGhostCanOnlyEndTurn}），它不结束回合，回合不推进。
     * 旧口径「不可战斗者跳过、不堵后位」在此废止：跳过会让倒下的 NPC 永远不需要有人替它结束回合，
     * 与用户口径「轮到生命值归 0 的角色行动时，它只可以结束回合」直接冲突。
     *
     * 返回 `null` 有三种语义，调用方必须区分：
     * 1. `turn_order` 全为空（先手未结算）→ **不强制顺序**（沿用 §54.13 边界）；
     * 2. 全员本回合都已结束回合 → 该推进回合了；
     * 3. 本战役没有可行动的在用卡（空战役 / 全部已停用）。
     */
    public String currentActorCampaignCharacterId(String campaignId) {
        List<CampaignActorRow> candidates = campaignActors(campaignId);
        if (candidates.isEmpty()) {
            return null;
        }
        Set<String> ended = campaignEndedActorIds(campaignId, campaignRoundNo(campaignId));
        for (CampaignActorRow candidate : candidates) {
            if (!ended.contains(candidate.campaignCharacterId())) {
                return candidate.campaignCharacterId();
            }
        }
        return null;
    }

    /** 本回合已显式「结束回合」的战役角色卡（`T_CAMPAIGN_ACTION`，战役 + 回合过滤）。 */
    private Set<String> campaignEndedActorIds(String campaignId, int roundNo) {
        return new LinkedHashSet<>(jdbc.queryForList(
                "select distinct actor_campaign_character_id from public.t_campaign_action"
                        + " where campaign_id = ? and round_no = ? and action_type = ?",
                String.class, campaignId, roundNo, BattleActionTypes.END_TURN));
    }

    /**
     * 回合顺序候选集（契约 §118 / 批次 125 的口径变更点）。
     *
     * 候选 = `status = 在用`、`turn_order` 非空，**并且参与行动排序**的战役角色卡，按 `turn_order` 升序；
     * 同值兜底用创建时间 + 主键（确定性，与先手结算同一条做法）。
     *
     * 「参与行动排序」的范围（用户 2026-11-26 口径）：
     * 1. **全部玩家角色**（`T_CHARACTER.character_kind = PLAYER`）——不看站位，永远参与；
     * 2. **NPC**——只有「现在位置在**已解锁章节**（`chapter_no <= current_chapter_no`）的地图上」才参与；
     *    不在图上 / 站未解锁章节的图 → 不参与（它既不是当前行动者，也不会被算作「本回合待行动」）。
     *
     * 这是**读侧动态过滤**：`turn_order` 仍是「开始战役」那一刻排出的 1..N（不因进出地图重排），
     * 但「谁在这一轮里」每次读都按当时位置算——NPC 走进已解锁章节即自动加入，走出即自动退出。
     * 排序键与写入时机都不变，只收窄了「谁算数」。
     */
    private List<CampaignActorRow> campaignActors(String campaignId) {
        CampaignTurnScope scope = campaignTurnScope(campaignId);
        return jdbc.query(
                "select cc.campaign_character_id, cc.character_id, cc.combat_status, cc.turn_order"
                        + " from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and cc.status = ? and cc.turn_order is not null"
                        // （D162，契约 §132）：固定物建筑不参与行动顺序——它永远不是当前行动者。
                        + " and coalesce(c.character_kind, '') <> ?"
                        // ① 玩家角色：全部参与（不看站位）
                        + " and (coalesce(c.character_kind, '') = ?"
                        // ② NPC：看**现在的位置**——还没有任何位置行（还没上岗）时放行；有位置行时，
                        //    必须有一条落在**已解锁章节**（本剧本、chapter_no <= 当前进度章）的 ON_MAP 行上；
                        //    位置全在未解锁章 / 别组剧本 → 不参与本轮行动。
                        + "   or not exists (select 1 from public.t_character_position p0"
                        + "                   where p0.character_id = cc.character_id)"
                        + "   or exists (select 1 from public.t_character_position p"
                        + "                join public.t_map m on m.map_id = p.map_id"
                        + "                join public.t_chapter ch on ch.chapter_id = m.chapter_id"
                        + "               where p.character_id = cc.character_id"
                        + "                 and p.status = ?"
                        + "                 and ch.scenario_id = ?"
                        + "                 and ch.chapter_no <= ?))"
                        + " order by cc.turn_order, cc.created_at, cc.campaign_character_id",
                (rs, rowNum) -> new CampaignActorRow(
                        rs.getString("campaign_character_id"), rs.getString("character_id"),
                        rs.getString("combat_status"), rs.getObject("turn_order", Integer.class)),
                campaignId, CAMPAIGN_CHARACTER_ACTIVE, CharacterKinds.FIXED_BUILDING,
                CharacterKinds.PLAYER,
                POSITION_ON_MAP, scope.scenarioId(), scope.currentChapterNo());
    }

    /**
     * 行动排序范围的两个解析输入：战役的剧本（图归属靠它过滤）与当前进度章节号（「已解锁」的上界）。
     * 战役行不存在时降级为「没有剧本 + 第 1 章」——此时只有玩家角色参与排序，不抛新错误码。
     */
    private CampaignTurnScope campaignTurnScope(String campaignId) {
        return jdbc.query(
                "select scenario_id, current_chapter_no from public.t_campaign where campaign_id = ?",
                rs -> rs.next()
                        ? new CampaignTurnScope(rs.getString("scenario_id"),
                                rs.getObject("current_chapter_no", Integer.class) == null
                                        ? 1 : rs.getObject("current_chapter_no", Integer.class))
                        : new CampaignTurnScope(null, 1),
                campaignId);
    }

    // ==================== 战役层行动端点（契约 §57.4） ====================

    /**
     * 战役层执行一次行动（`POST /api/campaigns/{campaignId}/actions`，契约 §57.4）。
     *
     * 判定顺序（§57.4）：战役可见（`40411` / `40302`）→ 行动者是本战役在用角色卡（`40414`）
     * → 操作者是否有权操作这张卡（`40302`）→（战斗内额外）`40935` / `40936` / `40916`
     * → 是否当前行动者（`40948`）。战斗内动作由**服务端**按「该战役进行中的战斗」判定，
     * 请求体带了 `battleId` 就只校验它确实是那一场（否则 `40000`）。
     *
     * **鬼魂闸**（契约 §75.4 第 2 条）在**两个分支各调用一次**、实现只有
     * {@link #requireGhostCanOnlyEndTurn} 一份：0 血行动者只放行 `END_TURN`，其余 6 种 →
     * `40916`（与 §57.4 的判序一致：`40916` 先于 `40948`）。
     */
    @Transactional
    public BattleDtos.BattleActionView executeCampaignAction(
            String campaignId, String viewerId, BattleDtos.BattleActionRequest request) {
        return executeCampaignAction(campaignId, viewerId, request, null);
    }

    /**
     * 同上，外加「放行正在被 AI 审核执行的那一条决策」（见契约 §46 / 验证者 F-21）。
     *
     * AI 侧执行走 REQUIRES_NEW 内层事务，内层读不到外层尚未提交的 `APPROVED`，该决策在库里仍是
     * `PENDING_REVIEW`；不放行就会自己挡自己。（契约 §58）起 AI 也走**这一条**动作通道，
     * 人类发起的行动传 `ignore = null`，闸门语义不变。
     */
    @Transactional
    public BattleDtos.BattleActionView executeCampaignAction(
            String campaignId, String viewerId, BattleDtos.BattleActionRequest request,
            String ignorePendingDecisionId) {
        CampaignRef campaign = requireCampaign(campaignId);                     // 40411
        requireCampaignReadable(campaign, viewerId);                            // 40302 / 40411
        String actionType = request.actionType() == null ? "" : request.actionType().trim();
        if (!BattleActionTypes.ALL.contains(actionType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "actionType 只接受 " + BattleActionTypes.ALL + "，收到 " + request.actionType());
        }
        // （契约 §76.3 第 1 条）释放点字段只对三类动作生效、且必须成对：判定在动作派发之前，
        // 两个分支（战斗内 / 战役层）同一口径。
        requireReleaseFieldsAppropriate(actionType, request);                   // 40000
        aiPendingGuard.requireClear(campaignId, ignorePendingDecisionId);       // 40942

        CampaignCharacterRef actor = findCampaignCharacter(request.actorCampaignCharacterId());
        if (actor == null || !campaignId.equals(actor.campaignId())
                || !CAMPAIGN_CHARACTER_ACTIVE.equals(actor.status())) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);     // 40414
        }
        // （D162，契约 §132）：固定物建筑不参与行动——不发起动作、不写回合动作记录。
        // 判在 40414 之后、权限之前：先确认「这张卡在本战役里」，再说明「它的类别不适用」。
        if (fixedBuildingSupport.isFixedBuildingCampaignCharacter(actor.campaignCharacterId())) {
            throw new BizException(ErrorCode.FIXED_BUILDING_NOT_ACTABLE);       // 40966
        }
        requireCampaignActionPermission(campaign, viewerId, actor, Boolean.TRUE.equals(request.hosting()));

        String battleId = resolveActionBattleId(campaignId, request.battleId(),
                request.actorCampaignCharacterId());

        // 战斗内：行动者就是这一场的参战者 → 战斗语义（命中 / 伤害需要它）
        if (battleId != null && findParticipant(battleId, actor.campaignCharacterId()) != null) {
            BattleEntity battle = requireBattle(battleId);
            requireOngoing(battle);                                            // 40917
            ParticipantRef participant = requireParticipant(battleId, actor.campaignCharacterId());
            requireActable(participant, battle);                                // 40935 / 40936
            // （契约 §75.4 第 2 条）鬼魂闸：生效生命值 ≤ 0 的行动者只可 END_TURN（40916）。
            // 排在 requireFightable **之前**：0 血行动者因此拿到「只能结束回合」这条明确提示，
            // 而不是笼统的「不可战斗」——两者同一错误码，判序仍与契约 §57.4（40916 先于 40948）一致。
            requireGhostCanOnlyEndTurn(campaignId, actor.campaignCharacterId(), actionType);
            requireFightable(participant, actionType);                          // 40916（END_TURN 放行）
            requireCampaignCurrentActor(campaignId, actor.campaignCharacterId()); // 40948
            BattleDtos.BattleActionView view = switch (actionType) {
                case BattleActionTypes.MOVE -> move(battle, participant, request);
                case BattleActionTypes.SKILL_DAMAGE -> skillDamage(battle, participant, request);
                case BattleActionTypes.WEAPON_DAMAGE -> weaponDamage(battle, participant, request);
                case BattleActionTypes.ITEM_USE -> itemUse(battle, participant, request);
                case BattleActionTypes.SKILL_CAST -> skillCast(battle, participant, request);
                case BattleActionTypes.SAY -> say(battle, participant, request);
                case BattleActionTypes.END_TURN -> endTurn(battle, participant);
                default -> throw new BizException(ErrorCode.PARAM_INVALID,
                        "actionType 只接受 " + BattleActionTypes.ALL + "，收到 " + actionType);
            };
            // （批次 118）：`SKILL_CAST` 一次施放可能带伤害——带伤害的技能即使本次多目标里第一条
            // 未命中（回执 `damageValue` 为空）也要让胜负判定跑一遍，否则范围技能首目标未命中、
            // 其余目标命中时战斗不会收尾；纯增益施放（damage_value = 0）仍不触发。
            boolean skillCastDealsDamage = BattleActionTypes.SKILL_CAST.equals(actionType)
                    && (view.damageValue() != null || skillCastService.hasDamageValue(request.skillId()));
            boolean damageAction = BattleActionTypes.SKILL_DAMAGE.equals(actionType)
                    || BattleActionTypes.WEAPON_DAMAGE.equals(actionType)
                    || skillCastDealsDamage;
            if (damageAction) {
                tryAutoFinish(battle, viewerId);                                // §38.6 / §44.3
            }
            maybeAdvanceCampaignRound(campaignId);
            return view;
        }

        // 无进行中的战斗（或行动者不在这一场里）：动作落在战役层，`battle_id` 落 `null`
        // （契约 §75.4 第 2 条）鬼魂闸在本分支同样成立（两个分支都要有，且只有这一份实现）
        requireGhostCanOnlyEndTurn(campaignId, actor.campaignCharacterId(), actionType);  // 40916
        requireCampaignCurrentActor(campaignId, actor.campaignCharacterId());   // 40948
        CampaignActionContext context = campaignActionContext(campaignId, actor.campaignCharacterId());
        BattleDtos.BattleActionView view = switch (actionType) {
            case BattleActionTypes.MOVE -> campaignMove(context, actor, request);
            case BattleActionTypes.SKILL_DAMAGE -> campaignSkillDamage(context, actor, request);
            case BattleActionTypes.WEAPON_DAMAGE -> campaignWeaponDamage(context, actor, request);
            case BattleActionTypes.ITEM_USE -> campaignItemUse(context, actor, request, viewerId);
            case BattleActionTypes.SKILL_CAST -> campaignSkillCast(context, actor, request, viewerId);
            case BattleActionTypes.SAY -> campaignSay(context, actor, request);
            case BattleActionTypes.END_TURN -> campaignEndTurn(context, actor);
            default -> throw new BizException(ErrorCode.PARAM_INVALID,
                    "actionType 只接受 " + BattleActionTypes.ALL + "，收到 " + actionType);
        };
        maybeAdvanceCampaignRound(campaignId);
        return view;
    }

    /**
     * **AI 决策执行入口**（契约 §58）：按 `battleId` 反查战役，再走**同一条**战役层动作通道。
     *
     * 为什么保留这个入口：AI 决策行里只有 `battleId`（§46），没有 `campaignId`；
     * 但它执行的必须是同一个引擎，否则 AI 代打与人类行动又会分成两套口径。
     * `ignorePendingDecisionId` 语义沿用（契约 §46）F-21（放行正在执行的这一条待审决策）。
     */
    @Transactional
    public BattleDtos.BattleActionView executeBattleDecision(
            String battleId, String viewerId, BattleDtos.BattleActionRequest request,
            String ignorePendingDecisionId) {
        BattleEntity battle = requireBattle(battleId);                          // 40412
        String battleIdForRequest = request.battleId() == null ? battleId : request.battleId();
        BattleDtos.BattleActionRequest withBattle = new BattleDtos.BattleActionRequest(
                request.actionType(), request.actorCampaignCharacterId(), request.toRowNo(), request.toColNo(),
                request.targetCampaignCharacterId(), request.skillId(), request.characterItemId(),
                request.sayText(), request.hosting(), battleIdForRequest, request.pathCells(),
                request.releaseRowNo(), request.releaseColNo(), request.costItems());
        return executeCampaignAction(battle.getCampaignId(), viewerId, withBattle, ignorePendingDecisionId);
    }

    /**
     * 战役层行动流水（`GET /api/campaigns/{campaignId}/actions`，契约 §57.4 第二行）：
     * 按 `created_at, action_id` 升序，`roundNo` 可选过滤；可见性同战役桌面。
     */
    @Transactional(readOnly = true)
    public List<BattleDtos.BattleActionView> listCampaignActions(
            String campaignId, String viewerId, Integer roundNo) {
        return listCampaignActions(campaignId, viewerId, roundNo, null);
    }

    /**
     * 同上，外加<b>关键词模糊匹配</b>（批次 146 / D150 的端点增量）。
     *
     * <p>匹配三处：{@code say_text}（说了什么）、{@code action_type}（哪种行动）、
     * 行动者 / 目标<b>角色名</b>（他说了什么）。与 {@code roundNo} <b>叠加</b>（AND），
     * 不是二选一。关键词规则由 {@link SearchKeywords} 统一给：{@code null} / 空 = 不过滤，
     * trim 后超 200 字 → {@code 40000}。
     *
     * <p>「模糊匹配角色名」用两条 {@code exists} 子查询而不是 join：一条行动记录只有一行动作者
     * 与一行目标，join 会把结果行数放大成笛卡尔积（行动者能对上、目标也能对上时变成两行），
     * 再 {@code distinct} 又会把排序打乱。
     */
    @Transactional(readOnly = true)
    public List<BattleDtos.BattleActionView> listCampaignActions(
            String campaignId, String viewerId, Integer roundNo, String keyword) {
        CampaignRef campaign = requireCampaign(campaignId);                     // 40411
        requireCampaignReadable(campaign, viewerId);                            // 40302 / 40411
        String like = SearchKeywords.likeOrNull(keyword);                       // 40000（超长）
        StringBuilder sql = new StringBuilder(
                "select a.* from public.t_campaign_action a where a.campaign_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(campaignId);
        if (roundNo != null) {
            sql.append(" and a.round_no = ?");
            args.add(roundNo);
        }
        if (like != null) {
            sql.append(" and (lower(a.say_text) like ?"
                    + " or lower(a.action_type) like ?"
                    + " or exists (select 1 from public.t_campaign_character acc"
                    + "   join public.t_character ac on ac.character_id = acc.character_id"
                    + "   where acc.campaign_character_id = a.actor_campaign_character_id"
                    + "     and lower(ac.character_name) like ?)"
                    + " or exists (select 1 from public.t_campaign_character tcc"
                    + "   join public.t_character tc on tc.character_id = tcc.character_id"
                    + "   where tcc.campaign_character_id = a.target_campaign_character_id"
                    + "     and lower(tc.character_name) like ?))");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        sql.append(" order by a.created_at, a.action_id");
        List<CampaignActionEntity> actions = jdbc.query(sql.toString(),
                (rs, rowNum) -> mapActionRow(rs), args.toArray());
        if (actions.isEmpty()) {
            return List.of();
        }
        // （契约 §113 / 批次 120）历史读口批量补「技能名 / 物品名」：客户端不必再为每条记录
        // 反查定义（玩家可能读不到别人创建的技能定义）；两条 `in (...)` 查询，不做 N+1。
        Map<String, String> skillNames = definitionNames("t_skill", "skill_id", "skill_name",
                actions.stream().map(CampaignActionEntity::getSkillId).filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<String, String> itemNames = definitionNames("t_item", "item_id", "item_name",
                actions.stream().map(CampaignActionEntity::getItemId).filter(Objects::nonNull).collect(Collectors.toSet()));
        List<BattleDtos.BattleActionView> views = new ArrayList<>(actions.size());
        for (CampaignActionEntity action : actions) {
            views.add(BattleDtos.BattleActionView.of(action, null,
                    nameOrNull(skillNames, action.getSkillId()), nameOrNull(itemNames, action.getItemId())));
        }
        return views;
    }

    /** 从「id → 名字」表里取名字：**id 为空时直接返回 null**（`Map.of()` 不接受 null 键查询）。 */
    private static String nameOrNull(Map<String, String> names, String id) {
        return id == null ? null : names.get(id);
    }

    /** 按 id 集合批量取「定义名」（表 / 列都是内部常量，不接受外部输入；空集合直接返回空表）。 */
    private Map<String, String> definitionNames(String table, String idColumn, String nameColumn,
                                                java.util.Set<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        Map<String, String> names = new HashMap<>();
        jdbc.query("select " + idColumn + ", " + nameColumn + " from public." + table
                        + " where " + idColumn + " in (" + placeholders + ")",
                rs -> {
                    names.put(rs.getString(1), rs.getString(2));
                }, ids.toArray());
        return names;
    }

    // ==================== 跨章节换位（契约 §64.3） ====================

    /**
     * **跨章节换位**（`POST /api/campaigns/{campaignId}/actions/transfer-chapter` 契约 §64.3）。
     *
     * 用户第 3 条：一个角色在一个战役里全局站位唯一；要从第 N 章地图换到第 M 章地图时，
     * **当前行动者存在时必须是该角色、且本回合还没执行过任何行动**（先手未结算 / 本回合
     * 无人可动时放行，与 `requireCampaignCurrentActor` 同口径），由主持人手动指定目标格，
     * 指定完成后该角色回合结束。所以它不是"移动"，而是**主持人搬运 + 消耗回合**：
     * 不扣体力、不做路径判定，但会写一条 {@code TRANSFER_CHAPTER} 与一条 {@code END_TURN}。
     *
     * 判定顺序（Lead 2026-11-01 明确，改顺序相关用例会红）：
     * 归属（`40411` / `40302`）→ 闸门（`40902` 战役终态；`40942` 待审窗口）
     * → 角色卡在用（`40400`）→ 是不是它的回合（`40948`；契约 §64 起与
     * `requireCampaignCurrentActor` 逐字一致：先手未结算 / 本回合无人可动 → 放行）
     * → 本回合是否已行动（`40950`）→ 章节范围（`40952`）→ 章节无图（`40000`）
     * → 目标格（`40000` / `40003` / `40909`）→ 同格占位（`40913`）。
     *
     * ⚠️ 「战役必须 ONGOING」用 **40902**（`STATUS_TRANSITION_NOT_ALLOWED`），不是 40905——
     * 后者是 `PLACEMENT_OVERLAPS`「落位与已有建筑重叠」，契约 ②.3 / ③.2 在 2026-11-01 当晚已改正。
     *
     * 写库顺序（同一事务，契约 ③.2 第 2~5 步）：
     * 删其它图的 `ON_MAP` 行 → 在目标图写/改 `ON_MAP` 行 → 写 `TRANSFER_CHAPTER` → 写 `END_TURN`
     * → `maybeAdvanceCampaignRound`（全员结束就自动 +1 回合）。
     */
    @Transactional
    public BattleDtos.TransferChapterView transferChapter(String campaignId, String viewerId,
                                                          BattleDtos.TransferChapterRequest request) {
        // ---- 1. 归属（契约 ③.2 #1）：战役不存在 40411；别的店家 40302（玩家在 Controller 上就被挡成 40300）
        CampaignRef campaign = requireCampaign(campaignId);                      // 40411
        requireCampaignWritable(campaign, viewerId);                             // 40302 / 40411
        // ---- 2. 闸门（契约 ③.2 #2）：战役必须 ONGOING → 40902
        if (!CampaignStatuses.ONGOING.equals(campaign.status())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役当前状态是 " + campaign.status() + "，不能换章节站位");
        }
        // （契约 §47.2）：换章会改变在团角色的现场状态，待审窗口内不放行。
        aiPendingGuard.requireClear(campaignId);                                 // 40942

        // ---- 3. 角色卡在本战役里「在用」（契约 §64 起不再要求已结算行动顺序：
        //         turn_order 全空 = 先手未结算，按 §18.1 #4 谁都能动）
        CampaignCharacterRef actor = findCampaignCharacter(request.actorCampaignCharacterId());
        if (actor == null || !campaignId.equals(actor.campaignId())
                || !CAMPAIGN_CHARACTER_ACTIVE.equals(actor.status())) {
            throw new BizException(ErrorCode.NOT_FOUND, "这个角色卡不在本战役里，或已停用");   // 40400
        }

        // ---- 4. 必须是它的回合（与 /board 的当前行动者同源；与 requireCampaignCurrentActor
        //         逐字一致：当前行动者为 null（先手未结算 / 本回合无人可动）→ 放行）
        requireCampaignCurrentActor(campaignId, actor.campaignCharacterId());    // 40948

        // ---- 5. 本回合还没执行过任何行动（END_TURN 不算"行动"，它就是结束回合本身）
        int actionRoundNo = campaignRoundNo(campaignId);
        Integer takenActions = jdbc.queryForObject(
                "select count(*) from public.t_campaign_action"
                        + " where campaign_id = ? and round_no = ? and actor_campaign_character_id = ?"
                        + " and action_type <> ?",
                Integer.class, campaignId, actionRoundNo, actor.campaignCharacterId(),
                BattleActionTypes.END_TURN);
        if (takenActions != null && takenActions > 0) {
            throw new BizException(ErrorCode.TURN_ACTION_ALREADY_TAKEN);        // 40950
        }

        // ---- 6. 目标章节范围：1 ≤ chapterNo ≤ current_chapter_no → 40952
        Integer chapterNo = request.chapterNo();
        if (chapterNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "chapterNo 必填");   // 40000
        }
        int currentChapterNo = campaign.currentChapterNo() == null ? 1 : campaign.currentChapterNo();
        if (chapterNo < 1 || chapterNo > currentChapterNo) {
            throw new BizException(ErrorCode.CHAPTER_NOT_SWITCHABLE,
                    "第 " + chapterNo + " 章尚未推进到（本战役当前进度是第 " + currentChapterNo + " 章）");   // 40952
        }

        // ---- 7. 目标章节必须有地图 → 40000
        MapRef targetMap = mapOfChapterNo(campaign.scenarioId(), chapterNo);
        if (targetMap == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "目标章节还没有地图（第 " + chapterNo + " 章）");             // 40000
        }

        // ---- 8. 目标格：存在、passable = 1、建筑格按契约 §16 同一套判定
        Integer rowNo = request.rowNo();
        Integer colNo = request.colNo();
        if (rowNo == null || colNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "rowNo / colNo 必填");   // 40000
        }
        if (rowNo < 0 || rowNo >= targetMap.rowCount() || colNo < 0 || colNo >= targetMap.colCount()) {
            throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                    "坐标 (" + rowNo + "," + colNo + ") 超出地图范围 "
                            + targetMap.rowCount() + "×" + targetMap.colCount());        // 40003
        }
        // 旧位置：流水记录与「在不在目标建筑内」都要它（同一角色的 ON_MAP 行正常只有一条，
        // 历史数据可能多行——取最近更新的那条作旧位置，其余在下面一并删掉）。
        // （D95 双轨 / 业务规则 §29 R4）：NPC（有副本）的站位**按战役隔离**——
        // 换章只动「本战役所用章节的图」上的行，别的战役的图上它的 ON_MAP 行原样保留
        // （跨战役站位解耦，用户拍板口径）；玩家卡保持全局唯一（删所有其它图的行）。
        boolean npcDualTrack = campaignSnapshotManager.hasSnapshot(actor.campaignCharacterId());
        List<TransferOriginRow> origins = npcDualTrack
                ? onMapRowsOfScenarioMaps(actor.characterId(), campaign.scenarioId())
                : onMapRowsOf(actor.characterId());
        TransferOriginRow originOnTargetMap = origins.stream()
                .filter(row -> targetMap.mapId().equals(row.mapId()))
                .findFirst()
                .orElse(null);
        TransferOriginRow origin = origins.isEmpty() ? null : origins.get(0);
        TransferCell targetCell = transferCellAt(targetMap.mapId(), rowNo, colNo);
        // （D162，契约 §132）：已死亡的固定物建筑所在格视为可通行（不受该格 passable 限制）。
        boolean deadBuildingCell = fixedBuildingSupport.isCellOfDeadFixedBuilding(
                targetMap.mapId(), rowNo, colNo, campaign.campaignId());
        if (targetCell == null || (targetCell.passable() != 1 && !deadBuildingCell)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "目标格 (" + rowNo + "," + colNo + ") 不存在或不可通行");          // 40000
        }
        boolean insideTargetBuilding = originOnTargetMap != null
                && targetCell.buildingId() != null
                && targetCell.buildingId().equals(originOnTargetMap.mapBuildingId());
        if (targetCell.buildingId() != null && !targetCell.entrance() && !insideTargetBuilding) {
            // 契约 §16 规则 1 的同一套判定：还没进门就不能踩在完好的建筑格上（废墟格不算建筑格）
            throw new BizException(ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING,
                    "目标格属于一栋完好的建筑，而角色不在建筑内（要从出入口格进入）");   // 40909
        }

        // ---- 9. 同图同格唯一 → 40913（已死亡的固定物建筑不再占格，D162 / 契约 §132）
        if (occupiedByOther(targetMap.mapId(), rowNo, colNo, actor.characterId(), campaign.campaignId())) {
            throw new BizException(ErrorCode.CELL_OCCUPIED_BY_CHARACTER,
                    "(" + rowNo + "," + colNo + ") 已经有别的角色了");               // 40913
        }

        // ---------- 执行（契约 ③.2 第 2~6 步） ----------
        LocalDateTime now = LocalDateTime.now();
        // 2. 删除该角色在**其它地图**上的 ON_MAP 行（用户选①：删旧行，不写 LEFT、不留历史）。
        // （D95 双轨 / 业务规则 §29 R4）：NPC 只删「本战役所用剧本的章节图」上的行——
        // 同一张 NPC 卡可以同时站在两个战役各自的图上（跨战役站位解耦）；
        // 玩家卡保持全局唯一，删所有其它图的行。
        if (npcDualTrack) {
            jdbc.update("delete from public.t_character_position"
                            + " where character_id = ? and status = ? and map_id <> ?"
                            + "   and map_id in (select m.map_id from public.t_map m"
                            + "     join public.t_chapter ch on ch.chapter_id = m.chapter_id"
                            + "     where ch.scenario_id = ?)",
                    actor.characterId(), POSITION_ON_MAP, targetMap.mapId(), campaign.scenarioId());
        } else {
            jdbc.update("delete from public.t_character_position"
                            + " where character_id = ? and status = ? and map_id <> ?",
                    actor.characterId(), POSITION_ON_MAP, targetMap.mapId());
        }
        // 3. 在目标图 (rowNo, colNo) 写 ON_MAP 行（**不扣体力**：换章是主持人搬运，不是移动）
        upsertOnMapPosition(actor.characterId(), targetMap.mapId(), rowNo, colNo,
                targetCell.buildingId(), insideTargetBuilding, now);

        // 4. 写 TRANSFER_CHAPTER 流水（回合号取动作发生时的战役回合）
        CampaignActionContext context = campaignActionContext(campaignId, actor.campaignCharacterId());
        CampaignActionEntity transfer = newCampaignAction(
                context, BattleActionTypes.TRANSFER_CHAPTER, actor.campaignCharacterId(), now);
        transfer.setFromRowNo(origin == null ? null : origin.rowNo());
        transfer.setFromColNo(origin == null ? null : origin.colNo());
        transfer.setToRowNo(rowNo);
        transfer.setToColNo(colNo);
        actionRepository.save(transfer);
        // （D150 口径④）换章落位也是行动：记一条 ACTOR（换章不扣体力，文本不带体力）。
        campaignCharacterEventService.recordActor(transfer,
                "换章落位到 (" + rowNo + ", " + colNo + ")");

        // 5. 写 END_TURN：该角色回合结束（复用既有无战斗结束回合的落行逻辑）；全员结束则自动推进回合
        campaignEndTurn(context, actor);
        maybeAdvanceCampaignRound(campaignId);

        // 6. 返回换位完成后的状态（回合可能已自动 +1，当前行动者也可能已换人）
        return new BattleDtos.TransferChapterView(
                actor.campaignCharacterId(), chapterNo, rowNo, colNo,
                campaignRoundNo(campaignId), currentActorCampaignCharacterId(campaignId));
    }

    /** 剧本 + 章节序号 → 章节地图（`uq_t_map_chapter` 保证最多一张）；没有章节或没有地图 → `null`。 */
    private MapRef mapOfChapterNo(String scenarioId, int chapterNo) {
        if (scenarioId == null) {
            return null;
        }
        return jdbc.query(
                "select m.map_id, m.chapter_id, m.row_count, m.col_count"
                        + " from public.t_chapter c join public.t_map m on m.chapter_id = c.chapter_id"
                        + " where c.scenario_id = ? and c.chapter_no = ?",
                rs -> rs.next() ? new MapRef(
                        rs.getString("map_id"), rs.getString("chapter_id"),
                        nz(rs, "row_count"), nz(rs, "col_count")) : null,
                scenarioId, chapterNo);
    }

    /** 一个角色当前全部 `ON_MAP` 行的位置快照（历史数据可能多行，按更新时间倒序）。 */
    private List<TransferOriginRow> onMapRowsOf(String characterId) {
        return jdbc.query(
                "select map_id, row_no, col_no, map_building_id from public.t_character_position"
                        + " where character_id = ? and status = ?"
                        + " order by updated_at desc, position_id",
                (rs, rowNum) -> new TransferOriginRow(
                        rs.getString("map_id"),
                        rs.getObject("row_no", Integer.class), rs.getObject("col_no", Integer.class),
                        rs.getString("map_building_id")),
                characterId, POSITION_ON_MAP);
    }

    /**
     * （D95 双轨）NPC 的换章旧位置快照：只取「该剧本章节图」上的 `ON_MAP` 行——
     * 与 {@link #onMapRowsOf} 同序，范围被战役上下文收窄（跨战役的图不进来）。
     */
    private List<TransferOriginRow> onMapRowsOfScenarioMaps(String characterId, String scenarioId) {
        if (scenarioId == null) {
            return List.of();
        }
        return jdbc.query(
                "select p.map_id, p.row_no, p.col_no, p.map_building_id"
                        + " from public.t_character_position p"
                        + " join public.t_map m on m.map_id = p.map_id"
                        + " join public.t_chapter ch on ch.chapter_id = m.chapter_id"
                        + " where p.character_id = ? and p.status = ? and ch.scenario_id = ?"
                        + " order by p.updated_at desc, p.position_id",
                (rs, rowNum) -> new TransferOriginRow(
                        rs.getString("map_id"),
                        rs.getObject("row_no", Integer.class), rs.getObject("col_no", Integer.class),
                        rs.getString("map_building_id")),
                characterId, POSITION_ON_MAP, scenarioId);
    }

    /**
     * 目标格的地形（契约 §16 同一套口径）：
     * **生效落位**（`INTACT` ∪ `DESTROYED`）的物化格优先，其 `passable` 就是这一格的真值；
     * 没有物化格时回落到 `T_MAP_CELL`；两者都没有 → `null`（目标格不存在）。
     *
     * `buildingId` 只在「**完好**落位 + 非废墟格」时非空——与 `PositionService` 的
     * 「建筑格 = 完好落位的非 RUINS 物化格」逐字一致（所以废墟格不会触发 40909）。
     */
    private TransferCell transferCellAt(String mapId, int rowNo, int colNo) {
        TransferCell materialized = jdbc.query(
                "select b.map_building_id, b.status, c.cell_type, c.is_entrance, c.passable"
                        + " from public.t_map_building b"
                        + " join public.t_map_building_cell c on c.map_building_id = b.map_building_id"
                        + " where b.map_id = ? and b.status in (?, ?) and c.row_no = ? and c.col_no = ?"
                        + " order by b.created_at, b.map_building_id",
                rs -> {
                    if (!rs.next()) {
                        return null;
                    }
                    String status = rs.getString("status");
                    boolean ruins = MapCellTypes.RUINS.equals(rs.getString("cell_type"));
                    String buildingId = MapBuildingStatuses.INTACT.equals(status) && !ruins
                            ? rs.getString("map_building_id") : null;
                    Integer passable = rs.getObject("passable", Integer.class);
                    return new TransferCell(passable == null ? 1 : passable, buildingId,
                            rs.getObject("is_entrance", Integer.class) != null
                                    && rs.getObject("is_entrance", Integer.class) == 1);
                },
                mapId, ACTIVE_PLACEMENT_STATUSES.get(0), ACTIVE_PLACEMENT_STATUSES.get(1), rowNo, colNo);
        if (materialized != null) {
            return materialized;
        }
        CellRef cell = mapCell(mapId, rowNo, colNo);
        return cell == null ? null : new TransferCell(cell.passable(), null, false);
    }

    /**
     * 在目标图写/改 `ON_MAP` 行。
     *
     * ⚠️ **必须按 `(character_id, map_id)` 先查行**（哪怕它是 `OFF_MAP`）：表上有唯一约束
     * `uq_t_character_position_char_map`，直接 insert 会撞约束掉进 500。目标图那一行可能是
     * 「同图内移动」（原本就 `ON_MAP`）或「以前离场留下的行」（`OFF_MAP`，约定 2 不删行）。
     *
     * 建筑字段按判定结果落：出入口格 / 同图同栋内移动 → 记成"在这栋楼里"；
     * 同图同栋内移动**保留原来的 `entered_at`**（换个位置不等于重新进门），其余情况清空（在建筑外）。
     */
    private void upsertOnMapPosition(String characterId, String mapId, int rowNo, int colNo,
                                     String buildingId, boolean insideTargetBuilding, LocalDateTime now) {
        List<String> existingRowIds = jdbc.queryForList(
                "select position_id from public.t_character_position where character_id = ? and map_id = ?",
                String.class, characterId, mapId);
        if (existingRowIds.isEmpty()) {
            jdbc.update("insert into public.t_character_position"
                            + " (position_id, character_id, map_id, row_no, col_no, map_building_id,"
                            + " status, entered_at, created_at, updated_at)"
                            + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), characterId, mapId, rowNo, colNo, buildingId,
                    POSITION_ON_MAP, buildingId == null ? null : now, now, now);
            return;
        }
        if (insideTargetBuilding) {
            // 同一栋楼内换格：只动坐标，不动 entered_at（与契约 §16「同栋内换格不重置进门时间」同一口径）
            jdbc.update("update public.t_character_position"
                            + " set row_no = ?, col_no = ?, map_building_id = ?, status = ?, updated_at = ?"
                            + " where character_id = ? and map_id = ?",
                    rowNo, colNo, buildingId, POSITION_ON_MAP, now, characterId, mapId);
            return;
        }
        jdbc.update("update public.t_character_position"
                        + " set row_no = ?, col_no = ?, map_building_id = ?, status = ?,"
                        + " entered_at = ?, updated_at = ?"
                        + " where character_id = ? and map_id = ?",
                rowNo, colNo, buildingId, POSITION_ON_MAP,
                buildingId == null ? null : now, now, characterId, mapId);
    }

    /**
     * 战役层行动权限（契约 §57.4 沿用 §55.4 / §55.5）：**卡主本人**；**代打**（`hosting = true`，
     * 本战役店家 / 管理员，写审计）；其余 `40302`。店家操作自己名下的 NPC 卡同属「卡主本人」。
     */
    private void requireCampaignActionPermission(CampaignRef campaign, String viewerId,
                                                CampaignCharacterRef actor, boolean hosting) {
        boolean isCampaignShop = campaign.shopId().equals(viewerId);
        boolean cardOwner = actor.characterId() != null && isCardOwner(actor.characterId(), viewerId);
        if (hosting && !cardOwner) {
            if (isCampaignShop || Roles.ADMIN.equals(userTypeOf(viewerId))) {
                recordCampaignHosting(campaign.campaignId(), viewerId, actor);
                return;
            }
            throw new BizException(ErrorCode.NOT_OWNER, "代打只能由本战役的店家 / 管理员发起");   // 40302
        }
        if (cardOwner) {
            return;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER,
                    "主持人只能操作自己名下的 NPC 卡；玩家的卡由玩家自己操作（或显式代打）");   // 40302
        }
        throw new BizException(ErrorCode.NOT_OWNER, "只能操作自己名下的角色卡");              // 40302
    }

    /** 战役层代打审计（契约 §55.5 同口径；目标 = 战役）。 */
    private void recordCampaignHosting(String campaignId, String operatorId, CampaignCharacterRef actor) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("campaignId", campaignId);
        detail.put("actorCampaignCharacterId", actor.campaignCharacterId());
        detail.put("actorOwnerUserId", cardOwnerOf(actor.characterId()));
        operationLogService.record(operatorId, OperationLogActions.BATTLE_HOST_ACTION,
                OperationLogActions.TARGET_CAMPAIGN, campaignId, detail);
    }

    /** 行动权（契约 §57.3）：只有**当前行动者**能发起行动；未结算 / 已全员结束时放行（不强制顺序）。 */
    private void requireCampaignCurrentActor(String campaignId, String actorCampaignCharacterId) {
        String current = currentActorCampaignCharacterId(campaignId);
        if (current == null) {
            return;     // 先手未结算（或本回合已无人可动）：不强制顺序
        }
        if (!current.equals(actorCampaignCharacterId)) {
            throw new BizException(ErrorCode.NOT_YOUR_TURN,
                    "还没轮到这个角色行动，当前是 " + current);                     // 40948
        }
    }

    /**
     * 动作的战斗上下文（契约 §58）：
     * - 请求体给了 `battleId` 且它是**本战役**的战斗 → 进行中的用它；**已结束的降级为纯战役层动作**（不报错）；
     *   不是本战役的 → `40000`；
     * - 没给 → 在**本战役全部进行中战斗**里选：优先**行动者是参战者**的那一场（多场都命中取最新一场），
     *   都不命中再退化为最新创建的一场；没有进行中战斗 → `null`（纯战役层动作）。
     *
     * 为什么允许显式指定：一个战役里**可以同时有多场进行中的战斗**（旧数据 / 测试夹具都这样），
     * 只认「最新那场」会把动作写进错的战斗上下文（命中 / 伤害 / 种子都会跟着错）。
     * 为什么已结束的不报错：回合在战役层（§57），战斗只是动作的上下文——打完仗照样能移动 / 用物品 / 施放技能。
     */
    private String resolveActionBattleId(String campaignId, String requestedBattleId,
                                         String actorCampaignCharacterId) {
        if (requestedBattleId != null && !requestedBattleId.isBlank()) {
            BattleEntity battle = battleRepository.findById(requestedBattleId).orElse(null);
            if (battle == null || !campaignId.equals(battle.getCampaignId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "battleId 不是本战役的战斗");   // 40000
            }
            return BattleStatuses.ONGOING.equals(battle.getStatus()) ? requestedBattleId : null;
        }
        List<String> ongoing = jdbc.queryForList(
                "select battle_id from public.t_battle where campaign_id = ? and status = ?"
                        + " order by created_at desc, battle_id",
                String.class, campaignId, BattleStatuses.ONGOING);
        if (ongoing.isEmpty()) {
            return null;
        }
        for (String candidate : ongoing) {
            if (findParticipant(candidate, actorCampaignCharacterId) != null) {
                return candidate;     // 优先：行动者是这一场的参战者
            }
        }
        return ongoing.get(0);        // 都不命中：最新创建的一场
    }

    /**
     * 无战斗动作的上下文（契约 §57.4）：回合号取战役层、地图取**当前回合行动者所在地图**、
     * 掷骰种子取 `T_CAMPAIGN.random_seed`（战役层种子，§57.2）。
     *
     * ## 地图口径（批次 85 / D107，契约 §82）
     *
     * 与 `CampaignBoardService#board`（不传 `chapterNo` 的默认地图）**同一口径、同一实现**：
     * {@link CampaignDefaultMap#resolve}——行动者的 `ON_MAP` 图（本剧本、≤ 当前进度章；
     * 历史多行按「优先当前进度章 → 章节号最大 → map_id」定序）→ 解析不到回退当前进度章节图。
     * 用户拍板口径是「战役层动作的地图与桌面一致」（kickoff §1 第 5 条），所以这里**不另写一份 SQL**：
     * 两份实现一旦漂移，就会出现「桌面画 A 图、动作用 B 图判距离」的错位。
     *
     * ## 历史（保留，说明为什么必须先有「当前进度章节」这一层）
     *
     * 批次 77 / D97 之前取「最新**已结束场次**的 `progress_chapter_id` 对应地图」；批次 64 把真源改成
     * `T_CAMPAIGN.current_chapter_no` 后两处不一致，于是**新建战役（还没有已结束场次）无战斗 MOVE
     * 直接 `40000`「战役还没有可用的地图」**——批次 77 冒烟第 116 条抓到的就是这个。批次 77 改成
     * 「当前进度章节地图」；批次 85 再把默认地图升级成「行动者所在地图（回退当前进度章节）」，
     * 回退分支与批次 77 的逻辑等价。
     *
     * 行动者为空 / 没有可用站位图 → 回退当前进度章节；该章无图 → `mapId = null`，
     * 调用方保留原文案 `40000`（「这一章还没画图」是正常空态）。
     *
     * ## 另一个调用方（改图不影响它）
     *
     * `transferChapter` 也调本方法，但只消费 {@code roundNo} 写 `T_CAMPAIGN_ACTION` 行；
     * 它自己的目标图来自「显式章节参数」，不读 {@code mapId}。
     * （批次 85 起它也要求传行动者：签名与 board 同形，解析结果不被消费，行为不变。）
     *
     * @param actorCampaignCharacterId 当前回合行动者的战役角色卡 ID；`null` = 没有当前行动者（回退进度章节图）
     */
    private CampaignActionContext campaignActionContext(String campaignId, String actorCampaignCharacterId) {
        int roundNo = campaignRoundNo(campaignId);
        Integer seed = jdbc.queryForObject(
                "select random_seed from public.t_campaign where campaign_id = ?", Integer.class, campaignId);
        // 默认地图：行动者所在地图 → 回退当前进度章节地图。唯一实现见 {@link CampaignDefaultMap}
        // （与 CampaignBoardService#board 的默认分支同一份，不在这里再写 SQL）。
        String mapId = CampaignDefaultMap.resolve(jdbc, campaignId, actorCampaignCharacterId).mapId();
        return new CampaignActionContext(campaignId, roundNo, mapId, seed);
    }

    /** 无战斗动作的行（`battle_id` 落 `null`；`round_no` 是战役层回合）。 */
    private CampaignActionEntity newCampaignAction(CampaignActionContext context, String actionType,
                                                   String actorCampaignCharacterId, LocalDateTime now) {
        CampaignActionEntity action = new CampaignActionEntity();
        action.setActionId(UserService.newId());
        action.setCampaignId(context.campaignId());
        action.setRoundNo(context.roundNo());
        action.setBattleId(null);
        action.setActionType(actionType);
        action.setActorCampaignCharacterId(actorCampaignCharacterId);
        action.setCreatedAt(now);
        action.setUpdatedAt(now);
        return action;
    }

    /** 战役层行动的目标：必须是本战役**在用**角色卡，否则 `40414`。 */
    private CampaignCharacterRef requireCampaignActorTarget(String campaignId, String targetCampaignCharacterId) {
        CampaignCharacterRef target = findCampaignCharacter(targetCampaignCharacterId);
        if (target == null || !campaignId.equals(target.campaignId())
                || !CAMPAIGN_CHARACTER_ACTIVE.equals(target.status())) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);     // 40414
        }
        return target;
    }

    /**
     * 无战斗移动：地图 = **当前行动者所在地图**（批次 85 / D107；解析不到回退当前进度章节图）；
     * 越界 `40003` → 不可通行 `40009` → 同格 `40913` →（路径校验，见下）→ 体力 `40915`。
     *
     * （契约 §59 / §60.1）体力与战斗内同一套**路径累计**口径，路径解析复用
     * {@link MovementManager#resolveMove}（8 邻、允许斜走；未传 `pathCells` 时算最短路径）。
     * （批次 77 / D97 契约 §1~§3）本批前端**统一走战役层 MOVE**，所以这里是主路径；战斗只是上下文。
     */
    private BattleDtos.BattleActionView campaignMove(CampaignActionContext context,
                                                    CampaignCharacterRef actor,
                                                    BattleDtos.BattleActionRequest request) {
        Integer toRowNo = request.toRowNo();
        Integer toColNo = request.toColNo();
        if (toRowNo == null || toColNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "MOVE 必须给 toRowNo / toColNo");
        }
        if (context.mapId() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "战役还没有可用的地图（最新进度章节未定），不能移动");                 // 40000
        }
        MapRef map = requireMap(context.mapId());                              // 40407
        if (toRowNo < 0 || toRowNo >= map.rowCount() || toColNo < 0 || toColNo >= map.colCount()) {
            throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                    "坐标 (" + toRowNo + "," + toColNo + ") 超出地图范围 "
                            + map.rowCount() + "×" + map.colCount());          // 40003
        }
        CellRef targetCell = mapCell(context.mapId(), toRowNo, toColNo);
        if (targetCell == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标格不在这张图的网格里");
        }
        // （D162，契约 §132）：已死亡的固定物建筑所在格视为可通行——不受该格 passable 限制。
        boolean deadBuildingCell = fixedBuildingSupport.isCellOfDeadFixedBuilding(
                context.mapId(), toRowNo, toColNo, context.campaignId());
        if (targetCell.passable() != 1 && !deadBuildingCell) {
            throw new BizException(ErrorCode.TARGET_CELL_NOT_PASSABLE,
                    "目标格 (" + toRowNo + "," + toColNo + ") 不可通行");       // 40009
        }
        PositionRef from = positionOf(actor.characterId(), context.mapId());
        if (from == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "行动者在这张地图上没有「在图中」的位置记录，无法结算移动");
        }
        if (occupiedByOther(context.mapId(), toRowNo, toColNo, actor.characterId(), context.campaignId())) {
            throw new BizException(ErrorCode.CELL_OCCUPIED_BY_CHARACTER,
                    "(" + toRowNo + "," + toColNo + ") 已经有别的角色了");      // 40913
        }
        requireStats(actor.characterId());
        // （批次 77）路径解析 / 校验与战斗内共用同一份实现：以 D97 契约 §3 判序为准。
        MovementDtos.MoveResolution resolution = movementManager.resolveMove(
                context.mapId(), actor.characterId(), from.rowNo(), from.colNo(),
                toRowNo, toColNo, request.pathCells());
        int staminaCost = resolution.staminaCost();
        // （批次 77 D97 P1 修复）先触发格增减益、再扣体力：理由与战斗内 `move()` 同一处注释
        // （即时结算必须读移动前的生效卡面；同一事务、失败整体回滚，最终状态与顺序无关）。
        List<MovementDtos.TriggeredBuffView> triggered = movementManager.triggerCellBuffs(
                context.campaignId(), actor.campaignCharacterId(), context.mapId(), resolution.path());
        if (!staminaStore.deductByCampaignCharacter(actor.campaignCharacterId(), staminaCost)) {
            throw new BizException(ErrorCode.STAMINA_NOT_ENOUGH,
                    "体力点不足：本次移动共需 " + staminaCost + " 点");        // 40915
        }
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_character_position set row_no = ?, col_no = ?, updated_at = ?"
                        + " where character_id = ? and map_id = ?",
                toRowNo, toColNo, now, actor.characterId(), context.mapId());
        CampaignActionEntity action = newCampaignAction(
                context, BattleActionTypes.MOVE, actor.campaignCharacterId(), now);
        action.setFromRowNo(from.rowNo());
        action.setFromColNo(from.colNo());
        action.setToRowNo(toRowNo);
        action.setToColNo(toColNo);
        action.setStaminaCost(staminaCost);
        actionRepository.save(action);
        // （D150 口径④）战役层移动：文本多带一项体力消耗（用户口径里点名的差别）。
        campaignCharacterEventService.recordActor(action,
                "移动到 (" + action.getToRowNo() + ", " + action.getToColNo() + ")，消耗体力 "
                        + staminaCost);
        return BattleDtos.BattleActionView.of(action, triggered);
    }

    /** 无战斗技能伤害（契约 §57.4：无进行中战斗时也允许；掷骰用战役种子，`battle_id` 落 `null`）。 */
    private BattleDtos.BattleActionView campaignSkillDamage(CampaignActionContext context,
                                                           CampaignCharacterRef actor,
                                                           BattleDtos.BattleActionRequest request) {
        String skillId = request.skillId();
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "SKILL_DAMAGE 必须给 skillId");
        }
        requireEquippedSkill(actor.characterId(), skillId);                                    // 40000
        // 契约 §128.4：SKILL_DAMAGE 也是「使用技能」，与 SKILL_CAST 共用同一份冷却闸。
        campaignSkillCooldownService.requireReady(context.campaignId(),
                actor.campaignCharacterId(), skillId, context.roundNo());
        // （契约 §109）：单体只能选角色；范围可选地图格或角色作为施放点。
        String rangeType = skillRangeType(skillId);
        boolean area = "AREA".equals(rangeType);
        String targetId = request.targetCampaignCharacterId();
        boolean explicitRelease = request.releaseRowNo() != null && request.releaseColNo() != null;
        if (!area && explicitRelease) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "单体技能不能指定地图格作为施放点：只能选择角色作为施放目标");
        }
        CampaignCharacterRef primaryTarget = null;
        if (targetId != null && !targetId.isBlank()) {
            primaryTarget = requireCampaignActorTarget(context.campaignId(), targetId);          // 40414
        } else if (!area || !explicitRelease) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "SKILL_DAMAGE 必须给 targetCampaignCharacterId；范围技能也可以改给 releaseRowNo / releaseColNo");
        }
        // （契约 §76.3）：战役层与战斗内同一套释放点 / 距离 / 作用范围规则。
        int useRange = skillUseRange(skillId);
        int effectRange = area ? skillEffectRange(skillId) : 0;
        ReleasePoint release = resolveReleasePoint(context.mapId(), "技能伤害", useRange,
                actor.characterId(), primaryTarget == null ? null : primaryTarget.characterId(),
                primaryTarget == null ? null : positionOf(primaryTarget.characterId(), context.mapId()),
                request.releaseRowNo(), request.releaseColNo());                            // 40003 / 40000 / 40949
        List<EffectTarget> targets = resolveEffectTargets(context.mapId(), true, null,
                context.campaignId(), actor.characterId(), release, effectRange,
                primaryTarget == null ? null : effectTargetOfCard(primaryTarget));          // 40000（显式点空集合）

        BattleModifiers modifiers = BattleModifiers.ZERO;
        CharacterStats attackerStats = requireStats(actor.characterId());
        EffectiveAttrs attacker = campaignEffectiveAttrs(
                context.campaignId(), actor.campaignCharacterId(), actor.characterId());
        CellBonus attackerCell = campaignCellBonus(context, actor.characterId());

        // 契约 §109.3：范围技能按作用目标数分摊攻击侧伤害池（向上取整）；单体 = 全额。
        // （批次 118）与战斗内、与 SKILL_CAST 共用同一组 skillDamage* helper（公式只有一份）。
        int pool = skillDamagePool(skillId, modifiers, attacker, attackerCell);
        int share = skillDamageShare(pool, area, targets.size());

        LocalDateTime now = LocalDateTime.now();
        BattleDtos.BattleActionView firstView = null;
        for (int index = 0; index < targets.size(); index++) {
            EffectTarget target = targets.get(index);
            // 目标角色卡缺失 → 40400（与战斗内同判据）；行本身留给下面算「未命中」时的生命值
            CharacterStats targetStats = requireStats(target.characterId());
            EffectiveAttrs defender = campaignEffectiveAttrs(
                    context.campaignId(), target.campaignCharacterId(), target.characterId());
            CellBonus defenderCell = campaignCellBonus(context, target.characterId());
            // 每个作用对象各掷一次（骰序号 = 本战役已落库 hit_roll 条数 + 1；逐条 save 保证递增）。
            HitResult hit = resolveCampaignHit(context, attacker, defender, attackerCell, defenderCell);

            CampaignActionEntity action = newCampaignAction(
                    context, BattleActionTypes.SKILL_DAMAGE, actor.campaignCharacterId(),
                    now.plusNanos(1_000_000L * index));
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
            action.setSkillId(skillId);
            action.setHitValue(hit.hitValue());
            action.setHitRoll(hit.hitRoll());
            action.setIsHit(hit.hit() ? 1 : 0);
            if (hit.hit()) {
                int damageValue = skillDamageOnTarget(share, modifiers, defender, defenderCell);
                applyCampaignDamage(action, target.campaignCharacterId(), damageValue,
                        com.flyfish.prd.damage.DamageSource.SKILL, now);
            }
            actionRepository.save(action);
            // （D150 口径④）与战斗内同一条记录口径（ACTOR + AFFECTED）。
            recordDamageEvents(action, "发起技能伤害", hit.hit(), action.getDamageValue(),
                    action.getHealthBefore(), action.getHealthAfter(), targetStats.healthPoint());
            if (firstView == null) {
                firstView = BattleDtos.BattleActionView.of(action);     // 契约 §76.2：回执 = 排序第一条
            }
        }
        campaignSkillCooldownService.startCooldown(context.campaignId(),
                actor.campaignCharacterId(), skillId, context.roundNo());
        return firstView;
    }

    /** 无战斗武器伤害（契约 §57.4；公式与战斗内一字不差，种子改战役层）。 */
    private BattleDtos.BattleActionView campaignWeaponDamage(CampaignActionContext context,
                                                            CampaignCharacterRef actor,
                                                            BattleDtos.BattleActionRequest request) {
        String targetId = request.targetCampaignCharacterId();
        if (targetId == null || targetId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "WEAPON_DAMAGE 必须给 targetCampaignCharacterId");
        }
        CampaignCharacterRef target = requireCampaignActorTarget(context.campaignId(), targetId);  // 40414
        String characterItemId = request.characterItemId();
        WeaponRef weapon = characterItemId == null
                ? WeaponRef.EMPTY_HAND
                : requireHeldWeapon(actor.campaignCharacterId(), actor.characterId(), characterItemId);   // 40416 / 40000
        // （契约 §59）：武器攻击距离（空手 = 1），与战斗内同一口径
        requireTargetInRange(context.mapId(), "武器伤害",
                weapon.attackRange(), actor.characterId(), target.characterId());              // 40949

        BattleModifiers modifiers = BattleModifiers.ZERO;
        CharacterStats attackerStats = requireStats(actor.characterId());
        // 目标角色卡缺失 → 40400（与战斗内同判据）；行留给下面算「未命中」时的生命值
        CharacterStats targetStats = requireStats(target.characterId());
        EffectiveAttrs attacker = campaignEffectiveAttrs(
                context.campaignId(), actor.campaignCharacterId(), actor.characterId());
        EffectiveAttrs defender = campaignEffectiveAttrs(
                context.campaignId(), target.campaignCharacterId(), target.characterId());
        CellBonus attackerCell = campaignCellBonus(context, actor.characterId());
        CellBonus defenderCell = campaignCellBonus(context, target.characterId());
        HitResult hit = resolveCampaignHit(context, attacker, defender, attackerCell, defenderCell);

        // （批次 121）每角色每战役回合最多一次武器攻击（与战斗内 weaponDamage 同一口径）。
        requireWeaponAttackAvailable(context.campaignId(), actor.campaignCharacterId());

        LocalDateTime now = LocalDateTime.now();
        CampaignActionEntity action = newCampaignAction(
                context, BattleActionTypes.WEAPON_DAMAGE, actor.campaignCharacterId(), now);
        action.setTargetCampaignCharacterId(target.campaignCharacterId());
        action.setItemId(weapon.itemId());
        action.setHitValue(hit.hitValue());
        action.setHitRoll(hit.hitRoll());
        action.setIsHit(hit.hit() ? 1 : 0);
        if (hit.hit()) {
            int damageValue = modifiers.talentModifier()
                    + weapon.damage()
                    + attacker.strength() + attacker.spirit()
                    - defender.constitution() - defender.strength()
                    - modifiers.targetDamageReduction()
                    + attackerCell.damage() - defenderCell.targetReduction();
            applyCampaignDamage(action, target.campaignCharacterId(), damageValue,
                    com.flyfish.prd.damage.DamageSource.WEAPON, now);
        }
        actionRepository.save(action);
        // （D150 口径④）战役层武器伤害：与战斗内同一条记录口径。
        recordDamageEvents(action, "发起武器攻击", hit.hit(), action.getDamageValue(),
                action.getHealthBefore(), action.getHealthAfter(), targetStats.healthPoint());
        return BattleDtos.BattleActionView.of(action);
    }

    /** 命中后的扣血与「不可战斗」（与战斗内两条公式共用同一段写库口径）。 */
    private void applyCampaignDamage(CampaignActionEntity action, String targetCampaignCharacterId,
                                     int damageValue, com.flyfish.prd.damage.DamageSource source,
                                     LocalDateTime now) {
        // 扣血 / 归零 / 不可战斗 / 清增减益统一走伤害结算管理器（契约 §110）；
        // 战役 id 从这一行的行动记录取（newCampaignAction 已写好），管理器按它做隔离校验。
        com.flyfish.prd.damage.DamageManager.DamageApplied applied = damageManager.apply(
                action.getCampaignId(), targetCampaignCharacterId, damageValue, source, now);
        action.setDamageValue(damageValue);
        action.setHealthBefore(applied.healthBefore());
        action.setHealthAfter(applied.healthAfter());
    }

    /** 无战斗命中判定：公式与战斗内**同一份**，只有种子与骰序改读战役层（§57.2 / §57.4）。 */
    private HitResult resolveCampaignHit(CampaignActionContext context, EffectiveAttrs attacker,
                                         EffectiveAttrs defender, CellBonus attackerCell, CellBonus defenderCell) {
        int hitValue = BASE_HIT_VALUE
                + attacker.agility() + attacker.strength() + attacker.charm()
                - defender.agility()
                + attackerCell.hit() - defenderCell.dodge();
        int seed = context.seed() == null ? 0 : context.seed();
        int rollIndex = (int) actionRepository
                .countByCampaignIdAndBattleIdIsNullAndHitRollIsNotNull(context.campaignId()) + 1;
        int hitRoll = BattleDice.roll(seed, rollIndex);
        return new HitResult(hitValue, hitRoll, hitRoll <= hitValue);
    }

    /**
     * 战役层有效属性 = 角色卡的常驻三路（天赋 / 被动技能 / 物品；无本场增益）
     * **+ 本战役该角色身上的 ATTR 增减益**（契约 §70.9）。
     *
     * ⚠️ **基础五项仍然缺**：本方法只返回 `residentSums`，没有加 `T_CHARACTER` 的 `strength` 等基础列——
     * 这是**待办 D87 的既有问题**（已登记、未确认），本批**刻意不修**（那是另一个口径，
     * 顺手修会把这一批的 diff 变成两件事）。所以这里只在原值上**同比叠加**增减益：
     * 缺基础值时两边都缺，相对量是对的。真要修 D87 时只需在本方法里把基础值补上，增减益这一项不用动。
     * {@code settleCampaignInitiative} 因此也**刻意不用**本方法（它自己取了基础行，
     * 见 {@link #campaignInitiativeRows}）。
     *
     * @param campaignId           本战役（增减益实例按战役隔离，业务规则 §28 R7）
     * @param campaignCharacterId  战役角色卡：增减益实例的 `target_id` 是**它**，不是 `T_CHARACTER` 那张卡
     * @param characterId          角色卡（常驻三路要按它取）
     */
    private EffectiveAttrs campaignEffectiveAttrs(String campaignId, String campaignCharacterId,
                                                  String characterId) {
        // （D106 / D87）：基础五项取**生效卡面**（NPC 副本 / 玩家卡实际卡）——此前只加常驻三路，
        // 无战斗的命中 / 伤害因此漏算基础属性；与战斗内 `effectiveAttrs` 同口径：
        // 基础 + 常驻三路 + 本战役 ATTR 增减益（本场战斗增益这里没有战斗上下文，恒 0）。
        CharacterStats base = effectiveStats(campaignCharacterId, characterId);
        int strength = base == null ? 0 : base.strength();
        int constitution = base == null ? 0 : base.constitution();
        int spirit = base == null ? 0 : base.spirit();
        int agility = base == null ? 0 : base.agility();
        int charm = base == null ? 0 : base.charm();
        // （D161）：战役内常驻四路读能力副本；玩家卡 / 未镜像角色回实际卡。
        EffectiveAttrsDtos.AttrValues resident = effectiveAttributeService
                .residentSumsForCampaign(campaignCharacterId, characterId);
        CampaignBuffAttrBonus bonus = campaignBuffAttrBonus(campaignId, campaignCharacterId);
        return new EffectiveAttrs(
                strength + resident.strength() + bonus.strength(),
                constitution + resident.constitution() + bonus.constitution(),
                spirit + resident.spirit() + bonus.spirit(),
                agility + resident.agility() + bonus.agility(),
                charm + resident.charm() + bonus.charm());
    }

    /**
     * **本战役该角色身上的 ATTR 增减益之和**（契约 §70.9）。
     *
     * 口径逐条（改任何一条都要回契约对一遍）：
     *
     * 1. 只算 `target_type = CHARACTER` 且 `remaining_rounds <> 0` 的实例行——
     *    `MAP_CELL` 的增减益**本批不挂到角色身上**（契约 §70.12 第 1 条，用户明确划出范围）；
     *    **负值（`-1` 无限回合）算存活**（契约 §78.1 / 业务规则 §35 R8：存活判据从
     *    `remaining_rounds > 0` 改为 `remaining_rounds <> 0`，否则被动技能挂上的无限行
     *    在有效属性里等于不存在）；
     * 2. 只算 `effect_target = ATTR` 的效果行：即时结算那五类在施加时已经写进角色卡，
     *    再在这里加一次就是重复结算（业务规则 §28 R2）；
     * 3. **不 join `T_BUFF.status`**：定义停用后，已在战役里的实例行**继续生效**
     *    （契约 §70.4 第 6 条）——加了状态过滤会让「停用定义」变成一次隐式清除；
     * 4. 只在本战役内生效：`EffectiveAttributeService` 那四路一个字不改，
     *    跨战役读口 `GET /characters/{id}/effective-attrs` 不含它（契约 §70.9 / §70.13 第 5 条）。
     *
     * 一次查询取齐五项（`group by attr_code`），不按属性各查一次：本方法在每次命中 / 伤害结算里
     * 对攻守双方各调一次，逐项查会把一次行动放大成 10 次往返。
     */
    private CampaignBuffAttrBonus campaignBuffAttrBonus(String campaignId, String campaignCharacterId) {
        if (campaignId == null || campaignCharacterId == null) {
            return CampaignBuffAttrBonus.NONE;
        }
        List<AttrSum> rows = jdbc.query(
                "select e.attr_code as attr_code, coalesce(sum(e.effect_value), 0) as total"
                        + " from public.t_campaign_buff b"
                        + " join public.t_buff_effect e on e.buff_id = b.buff_id"
                        + " where b.campaign_id = ? and b.target_type = ? and b.target_id = ?"
                        + "   and b.remaining_rounds <> 0 and e.effect_target = ?"
                        + " group by e.attr_code",
                (rs, rowNum) -> new AttrSum(rs.getString("attr_code"), rs.getInt("total")),
                campaignId, CAMPAIGN_BUFF_TARGET_CHARACTER, campaignCharacterId, ATTR_EFFECT_TARGET);
        Map<String, Integer> sums = new HashMap<>();
        for (AttrSum row : rows) {
            // `attr_code` 为空（脏数据）：不并进任何一项，也不抛错——它不影响其余四项的求和
            if (row.attrCode() != null) {
                sums.merge(row.attrCode(), row.value(), Integer::sum);
            }
        }
        return new CampaignBuffAttrBonus(
                sums.getOrDefault(ATTR_STRENGTH, 0),
                sums.getOrDefault(ATTR_CONSTITUTION, 0),
                sums.getOrDefault(ATTR_SPIRIT, 0),
                sums.getOrDefault(ATTR_AGILITY, 0),
                sums.getOrDefault(ATTR_CHARM, 0));
    }

    /** 战役层格子加成：没有地图就没有加成（与战斗内「没位置按无加成」同一条口径）。 */
    private CellBonus campaignCellBonus(CampaignActionContext context, String characterId) {
        return context.mapId() == null ? CellBonus.NONE : cellBonus(characterId, context.mapId());
    }

    /**
     * 无战斗使用物品（契约 §41 / §76.4 第 2 条）：**物品只校验一次、只消耗 1 件**，
     * 对作用集合内每个目标逐一治疗、各写一条行动记录；回执 = 排序第一条。
     */
    private BattleDtos.BattleActionView campaignItemUse(CampaignActionContext context,
                                                       CampaignCharacterRef actor,
                                                       BattleDtos.BattleActionRequest request,
                                                       String viewerId) {
        if (request.characterItemId() == null || request.characterItemId().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "ITEM_USE 必须给 characterItemId");
        }
        String targetId = request.targetCampaignCharacterId();
        if (targetId == null || targetId.isBlank()) {
            targetId = actor.campaignCharacterId();     // 目标缺省 = 行动者本人（既有口径）
        }
        // 目标解析先做：释放点回退需要目标**角色卡** id（行动句柄是战役角色卡 id），
        // 顺带与战斗内同序（目标不存在 40414 先于距离 40949）。
        CampaignCharacterRef primaryTarget = requireCampaignActorTarget(context.campaignId(), targetId);  // 40414
        // 权限锚点 = 主目标（= 作用集合排序第一条）；目标卡的卡主不设限（业务规则 §17 第 3 条）。
        ItemUseService.CampaignUsePlan plan = itemUseService.prepareCampaignUse(
                context.campaignId(), actor.campaignCharacterId(), request.characterItemId(),
                primaryTarget.campaignCharacterId(), viewerId);            // 40302 / 40411 / 40414 / 40416 / 40018
        // （契约 §76.3 第 3~4 条）：释放点解析 + 释放距离。物品已扣，抛出会回滚整笔事务。
        // （契约 §77 / 业务规则 §34）`use_range = 0` → 目标只能是使用者本人（距离 0）。
        int useRange = itemUseRange(plan.prepared().itemId());
        int effectRange = itemEffectRange(plan.prepared().itemId());
        ReleasePoint release = resolveReleasePoint(context.mapId(), "使用物品", useRange,
                actor.characterId(), primaryTarget.characterId(), positionOf(primaryTarget.characterId(), context.mapId()),
                request.releaseRowNo(), request.releaseColNo());                        // 40003 / 40000 / 40949
        List<EffectTarget> targets = resolveEffectTargets(context.mapId(), true, null,
                context.campaignId(), actor.characterId(), release, effectRange,
                effectTargetOfCard(primaryTarget));                                     // 40000（显式点空集合）

        List<ItemUseService.UseTarget> useTargets = new ArrayList<>(targets.size());
        for (EffectTarget target : targets) {
            useTargets.add(new ItemUseService.UseTarget(target.characterId(), target.campaignCharacterId()));
        }
        // 逐目标治疗 + 恢复可战斗 + 逐目标审计（§41.3 / §76.4 第 2 条）。
        List<ItemUseService.AppliedUse> outcomes =
                itemUseService.useInCampaignToMany(plan, useTargets, viewerId);

        // （契约 §78.4 第 7 条 / 业务规则 §35 R5 / R6）：多目标治疗之后、写行动记录之前——
        // 物品 SELF + USE 行挂使用者并立即结算一次；目标行挂主目标，或按显式释放点扩散。
        campaignBuffManager.applyFromItemUse(context.campaignId(), actor.campaignCharacterId(),
                plan.prepared().itemId(), primaryTarget.campaignCharacterId(),
                request.releaseRowNo() != null && request.releaseColNo() != null,
                request.releaseRowNo(), request.releaseColNo(), context.mapId(), effectRange);

        LocalDateTime now = LocalDateTime.now();
        BattleDtos.BattleActionView firstView = null;
        for (int index = 0; index < targets.size(); index++) {
            EffectTarget target = targets.get(index);
            ItemUseService.AppliedUse applied = outcomes.get(index);
            CampaignActionEntity action = newCampaignAction(
                    context, BattleActionTypes.ITEM_USE, actor.campaignCharacterId(),
                    now.plusNanos(1_000_000L * index));
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
            action.setItemId(applied.itemId());
            action.setHealthBefore(applied.healthBefore());
            action.setHealthAfter(applied.healthAfter());
            actionRepository.save(action);
            // （D150 口径④）与战斗内 itemUse 同一条记录口径（ACTOR 一次 + 逐目标 AFFECTED）。
            recordItemUseEvents(action, action.getHealthBefore(), action.getHealthAfter(), index == 0);
            if (firstView == null) {
                firstView = BattleDtos.BattleActionView.of(action);     // 契约 §76.2：回执 = 排序第一条
            }
        }
        return firstView;
    }

    /**
     * 无战斗施放技能（契约 §41 / §76.4 第 3 条）：**点数只扣一次**（`prepareCast` 一次），
     * 对作用集合内每个目标生成一套 `T_CHARACTER_STATE` 并各写一条行动记录；回执 = 排序第一条。
     *
     * （批次 118）技能 `damage_value > 0` 时**同一次施放**再逐目标掷命中并结算技能伤害，
     * 该目标的这一行写 `hitValue` / `hitRoll` / `isHit` / `damageValue` / `healthBefore` / `healthAfter`
     * （与 `SKILL_DAMAGE` 同一份公式、同一套骰序）。
     */
    private BattleDtos.BattleActionView campaignSkillCast(CampaignActionContext context,
                                                         CampaignCharacterRef actor,
                                                         BattleDtos.BattleActionRequest request,
                                                         String viewerId) {
        String skillId = request.skillId();
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "SKILL_CAST 必须给 skillId");
        }
        // （契约 §109）：单体技能只能选角色作为施放目标，不接受地图格释放点。
        requireAreaForExplicitRelease(skillId, request);
        String targetId = request.targetCampaignCharacterId();
        if (targetId == null || targetId.isBlank()) {
            targetId = actor.campaignCharacterId();     // 目标缺省 = 行动者本人（既有口径）
        }
        CampaignCharacterRef primaryTarget = requireCampaignActorTarget(context.campaignId(), targetId);  // 40414
        List<String> rows = jdbc.queryForList(
                "select character_skill_id from public.t_character_skill"
                        + " where character_id = ? and skill_id = ? and status = ?",
                String.class, actor.characterId(), skillId, SKILL_EQUIPPED);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "技能未装配，不能施放");     // 40000
        }
        // 权限锚点 = 主目标；前置 + 扣点只做一次（契约 §76.4 第 3 条）。
        SkillCastService.CampaignCastPlan plan = skillCastService.prepareCampaignCast(
                context.campaignId(), actor.campaignCharacterId(), rows.get(0),
                primaryTarget.campaignCharacterId(), request.costItems(), viewerId);   // 40423 / 40938 / 40000 / 40937 / 40302 / 40961
        // （契约 §76.3 第 3~4 条）：释放点解析 + 释放距离。施放已扣点，抛出会回滚整笔事务。
        int useRange = skillUseRange(skillId);
        int effectRange = skillEffectRange(skillId);
        ReleasePoint release = resolveReleasePoint(context.mapId(), "施放技能", useRange,
                actor.characterId(), primaryTarget.characterId(), positionOf(primaryTarget.characterId(), context.mapId()),
                request.releaseRowNo(), request.releaseColNo());                        // 40003 / 40000 / 40949
        List<EffectTarget> targets = resolveEffectTargets(context.mapId(), true, null,
                context.campaignId(), actor.characterId(), release, effectRange,
                effectTargetOfCard(primaryTarget));                                     // 40000（显式点空集合）

        // （批次 118）：`damage_value > 0` 时同一次施放逐目标结算技能伤害（公式与 `SKILL_DAMAGE` 共用）。
        boolean dealsDamage = skillCastService.hasDamageValue(skillId);
        BattleModifiers modifiers = BattleModifiers.ZERO;
        EffectiveAttrs damageAttacker = null;
        CellBonus damageAttackerCell = null;
        int damageShare = 0;
        if (dealsDamage) {
            requireStats(actor.characterId());
            damageAttacker = campaignEffectiveAttrs(context.campaignId(),
                    actor.campaignCharacterId(), actor.characterId());
            damageAttackerCell = campaignCellBonus(context, actor.characterId());
            // 契约 §109.3：范围技能按作用目标数分摊（向上取整）；单体技能目标数 = 1，池值全额。
            damageShare = skillDamageShare(
                    skillDamagePool(skillId, modifiers, damageAttacker, damageAttackerCell),
                    "AREA".equals(skillRangeType(skillId)), targets.size());
        }

        List<SkillCastService.CastTarget> castTargets = new ArrayList<>(targets.size());
        for (EffectTarget target : targets) {
            castTargets.add(new SkillCastService.CastTarget(
                    target.characterId(), target.campaignCharacterId()));
        }
        // 逐目标生成角色状态 + 逐目标审计（契约 §41.4 / §76.4 第 3 条）。
        skillCastService.castInCampaignToMany(plan, castTargets, viewerId);

        // （契约 §78.4 第 6 条 / 业务规则 §35 R5 / R6）：多目标结算之后、写行动记录之前——
        // 自身行挂施放者并立即结算一次；目标行挂主目标，或按显式释放点扩散到格 + 范围内角色。
        campaignBuffManager.applyFromSkillCast(context.campaignId(), actor.campaignCharacterId(),
                skillId, primaryTarget.campaignCharacterId(),
                request.releaseRowNo() != null && request.releaseColNo() != null,
                request.releaseRowNo(), request.releaseColNo(), context.mapId(), effectRange);

        LocalDateTime now = LocalDateTime.now();
        BattleDtos.BattleActionView firstView = null;
        for (int index = 0; index < targets.size(); index++) {
            EffectTarget target = targets.get(index);
            CampaignActionEntity action = newCampaignAction(
                    context, BattleActionTypes.SKILL_CAST, actor.campaignCharacterId(),
                    now.plusNanos(1_000_000L * index));
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
            action.setSkillId(skillId);
            if (dealsDamage) {
                // 契约 §76.4 第 1 条：每个作用对象**独立**掷一次命中；未命中时伤害 / 生命字段留空。
                requireStats(target.characterId());     // 目标角色卡缺失 → 40400（与战斗内同判据）
                EffectiveAttrs defender = campaignEffectiveAttrs(
                        context.campaignId(), target.campaignCharacterId(), target.characterId());
                CellBonus defenderCell = campaignCellBonus(context, target.characterId());
                HitResult hit = resolveCampaignHit(context, damageAttacker, defender,
                        damageAttackerCell, defenderCell);
                action.setHitValue(hit.hitValue());
                action.setHitRoll(hit.hitRoll());
                action.setIsHit(hit.hit() ? 1 : 0);
                if (hit.hit()) {
                    int damageValue = skillDamageOnTarget(damageShare, modifiers, defender, defenderCell);
                    applyCampaignDamage(action, target.campaignCharacterId(), damageValue,
                            com.flyfish.prd.damage.DamageSource.SKILL, now);
                }
            }
            actionRepository.save(action);
            // （D150 口径④）与战斗内 skillCast 同一条记录口径。
            recordSkillCastEvents(action, index == 0);
            if (firstView == null) {
                firstView = BattleDtos.BattleActionView.of(action);     // 契约 §76.2：回执 = 排序第一条
            }
        }
        return firstView;
    }

    /**
     * （D162，契约 §132）：固定物建筑**不可被对话**——SAY 给了它作目标就拒（40967）。
     * 判在邻格 / 建筑交互之前：类别不适用比距离不合法更根本。
     */
    private void requireSayTargetInteractable(String targetCampaignCharacterId) {
        if (fixedBuildingSupport.isFixedBuildingCampaignCharacter(targetCampaignCharacterId)) {
            throw new BizException(ErrorCode.FIXED_BUILDING_NOT_INTERACTABLE);   // 40967
        }
    }

    /**
     * 无战斗对话（§54.6 同口径；批次 147 口径④）：`sayText` trim 后 1~100；给了目标就必须同战役且邻格；
     * 本回合已经说过话 → `40969`（口径③，与战斗内 `say()` 同一条判定）。
     */
    private BattleDtos.BattleActionView campaignSay(CampaignActionContext context,
                                                   CampaignCharacterRef actor,
                                                   BattleDtos.BattleActionRequest request) {
        String sayText = requireText(request.sayText(), "sayText");                            // 40000
        if (sayText.length() > MAX_SAY_TEXT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "sayText trim 后必须在 1 ~ " + MAX_SAY_TEXT + " 之间，收到 " + sayText.length() + " 字");
        }
        LocalDateTime now = LocalDateTime.now();
        CampaignActionEntity action = newCampaignAction(
                context, BattleActionTypes.SAY, actor.campaignCharacterId(), now);
        action.setSayText(sayText);
        String targetId = request.targetCampaignCharacterId();
        if (targetId != null && !targetId.isBlank()) {
            CampaignCharacterRef target = requireCampaignActorTarget(context.campaignId(), targetId);  // 40414
            requireSayTargetInteractable(target.campaignCharacterId());                              // 40967
            requireCampaignAdjacent(context, actor, target);                                        // 40949
            action.setTargetCampaignCharacterId(target.campaignCharacterId());
        }
        // （批次 147 口径③）与战斗内 say() 同一套判定、同一个错误码：排在目标校验之后、写库之前。
        requireSayAvailable(context.campaignId(), actor.campaignCharacterId());              // 40969
        actionRepository.save(action);
        // （D150）与战斗内 say() 同一套记录口径：战役层 SAY 也进对话记录与角色事件。
        // mapId 取本次动作的上下文地图（= 行动者所在地图，回退进度章节图）。
        campaignDialogueService.recordSay(context.campaignId(), action.getRoundNo(),
                action.getActionId(), actor.campaignCharacterId(), action.getTargetCampaignCharacterId(),
                sayText, context.mapId());
        campaignCharacterEventService.recordActor(action,
                action.getTargetCampaignCharacterId() == null ? "自言自语" : "对目标说了一句话");
        return BattleDtos.BattleActionView.of(action);
    }

    /**
     * 战役层邻格校验（只给 `SAY` 用）：任一方没有这张图的位置 → 放行（与战斗内 §54.6 同一口径）。
     * （契约 §59）只改了错误码的枚举名与 message（40949 保留）；
     * （契约 §60.1 / 业务规则 §21.1 第 4 条）起邻格 = 8 邻，判据 = **切比雪夫距离 ≤ 1**
     * （对角相邻合法，同格也合法）。
     */
    private void requireCampaignAdjacent(CampaignActionContext context, CampaignCharacterRef actor,
                                         CampaignCharacterRef target) {
        if (context.mapId() == null) {
            return;
        }
        requireActorOnMap(context.mapId(), actor.characterId(), "对话");
        PositionRef from = positionOf(actor.characterId(), context.mapId());
        PositionRef to = positionOf(target.characterId(), context.mapId());
        if (from == null) {
            return;   // 行动者没有这张图的位置：判不了就不判
        }
        if (to == null) {
            if (hasPositionOnOtherMap(target.characterId(), context.mapId())) {
                throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                        "对话目标不在所处地图上（不能与其它地图的对象交互）");   // 40949
            }
            return;   // 没有位置行：判不了就不判
        }
        int distance = chebyshev(from.rowNo(), from.colNo(), to.rowNo(), to.colNo());
        if (distance > 1) {
            throw new BizException(ErrorCode.TARGET_OUT_OF_RANGE,
                    "目标超出距离（对话目标必须在邻格=8 邻，切比雪夫距离 ≤ 1），实际距离 " + distance);   // 40949
        }
        requireBuildingInteraction(context.mapId(), actor.characterId(), "对话", to.rowNo(), to.colNo());
    }

    /**
     * 无战斗结束回合：只写一条 `END_TURN`，不消耗任何资源。
     *
     * （契约 §78.4 第 4 条 / 业务规则 §35 R4）写 `END_TURN` 之后 → **新的当前行动者**的回合开始，
     * 结算它身上的全部 CHARACTER 级增减益。换章（`transferChapter`）复用本方法写 END_TURN，
     * 所以那里不必再插一次（同一事务、只结算一次）。
     */
    private BattleDtos.BattleActionView campaignEndTurn(CampaignActionContext context,
                                                       CampaignCharacterRef actor) {
        LocalDateTime now = LocalDateTime.now();
        CampaignActionEntity action = newCampaignAction(
                context, BattleActionTypes.END_TURN, actor.campaignCharacterId(), now);
        actionRepository.save(action);
        // （D150 口径④）与战斗内 endTurn 同一条记录口径。
        campaignCharacterEventService.recordActor(action, "结束回合");
        // 先 flush：当前行动者判据读 `T_CAMPAIGN_ACTION` 的 END_TURN 行（JDBC 直读），
        // 不落库会读到刚结束回合的自己。
        actionRepository.flush();
        campaignBuffManager.settleTurnStartBuffs(context.campaignId(),
                currentActorCampaignCharacterId(context.campaignId()));
        return BattleDtos.BattleActionView.of(action);
    }

    /** 战役层自动推进：`turn_order` 已有结算且全员结束回合 → 同事务 `round_no + 1`（§57.3）。 */
    private void maybeAdvanceCampaignRound(String campaignId) {
        if (!campaignTurnResolved(campaignId)) {
            return;     // 未结算先手 → 不强制顺序、也不自动推进（§54.13 边界沿用）
        }
        actionRepository.flush();
        if (currentActorCampaignCharacterId(campaignId) != null) {
            return;
        }
        boolean anyActable = campaignActors(campaignId).stream()
                .anyMatch(row -> !CombatStatuses.UNFIGHTABLE.equals(row.combatStatus()));
        if (!anyActable) {
            return;     // 没有人在战：不该推进
        }
        advanceCampaignRound(campaignId);
    }

    /**
     * 本战役**当前参与行动排序**的战役角色卡 ID 集合（契约 §118 / 批次 125）。
     *
     * 只给读侧用（桌面把「不参与者」的 `turnOrder` 显示成空）：口径与 {@link #campaignActors} 完全同一份 SQL
     * 的前半段——`status = 在用` + `turn_order` 非空 + （玩家角色 或 NPC 在已解锁章节图上）。
     * 不复用 {@code campaignActors} 是因为这里只要 ID，不需要属性 / 战斗状态。
     */
    public Set<String> campaignTurnParticipantIds(String campaignId) {
        CampaignTurnScope scope = campaignTurnScope(campaignId);
        return new LinkedHashSet<>(jdbc.queryForList(
                "select cc.campaign_character_id from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_id = ? and cc.status = ? and cc.turn_order is not null"
                        // （D162，契约 §132）：固定物建筑不参与行动顺序
                        + " and coalesce(c.character_kind, '') <> ?"
                        + " and (coalesce(c.character_kind, '') = ?"
                        + "   or not exists (select 1 from public.t_character_position p0"
                        + "                   where p0.character_id = cc.character_id)"
                        + "   or exists (select 1 from public.t_character_position p"
                        + "                join public.t_map m on m.map_id = p.map_id"
                        + "                join public.t_chapter ch on ch.chapter_id = m.chapter_id"
                        + "               where p.character_id = cc.character_id"
                        + "                 and p.status = ?"
                        + "                 and ch.scenario_id = ?"
                        + "                 and ch.chapter_no <= ?))",
                String.class,
                campaignId, CAMPAIGN_CHARACTER_ACTIVE, CharacterKinds.FIXED_BUILDING,
                CharacterKinds.PLAYER,
                POSITION_ON_MAP, scope.scenarioId(), scope.currentChapterNo()));
    }

    /** 本战役有没有任何角色卡结算过战役层行动顺序。 */
    private boolean campaignTurnResolved(String campaignId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character"
                        + " where campaign_id = ? and turn_order is not null",
                Integer.class, campaignId);
        return count != null && count > 0;
    }

    /**
     * 战役层回合推进（契约 §57.3）：`T_CAMPAIGN.round_no + 1`（同事务把进行中战斗的展示回合同步）、
     * 回满体力与职业点、递减增益与角色状态。
     *
     * **（契约 §70.8 / 业务规则 §28 R6）追加一步**：战役增减益实例行的剩余回合递减，
     * 归零即**物理删除**。调用位置是**判据本身**——用户口径「当前回合结束、下一回合开始前」，
     * 所以必须**先** {@code tickCampaignRound}、**再** `round_no + 1`：
     * 反过来的话，刚施加 1 回合的增减益会在施加当回合就被扣掉，等于一施加就过期。
     * 递减口径与 `T_BATTLE_BUFF` / `T_CHARACTER_STATE` 那两条**故意不一致**（它们留墓碑行、本表删行），
     * 理由写在业务规则 §28 R6，不是漏了。
     */
    private void advanceCampaignRound(String campaignId) {
        LocalDateTime now = LocalDateTime.now();
        // （契约 §70.8）：**先**递减增减益实例（归零即删），**再**把回合号 +1。
        mapCellBuffManager.tickCampaignRound(campaignId);
        int next = campaignRoundNo(campaignId) + 1;
        jdbc.update("update public.t_campaign set round_no = ?, updated_at = ? where campaign_id = ?",
                next, now, campaignId);
        jdbc.update("update public.t_battle set round_no = ?, updated_at = ?"
                        + " where campaign_id = ? and status = ?",
                next, now, campaignId, BattleStatuses.ONGOING);
        List<CampaignActorRow> actors = jdbc.query(
                "select campaign_character_id, character_id, combat_status, turn_order"
                        + " from public.t_campaign_character where campaign_id = ? and status = ?",
                (rs, rowNum) -> new CampaignActorRow(
                        rs.getString("campaign_character_id"), rs.getString("character_id"),
                        rs.getString("combat_status"), rs.getObject("turn_order", Integer.class)),
                campaignId, CAMPAIGN_CHARACTER_ACTIVE);
        for (CampaignActorRow actor : actors) {
            if (actor.characterId() == null) {
                continue;
            }
            // （D95 双轨）：回满与职业点都走唯一分流点——NPC 落副本表、玩家落实际卡。
            staminaStore.refillByCampaignCharacter(actor.campaignCharacterId());
            // （D106）：职业点上限按**生效卡面**的等级 / 职业等级算（NPC 读副本、玩家卡读实际卡）。
            CharacterStats stats = effectiveStats(actor.campaignCharacterId(), actor.characterId());
            if (stats != null) {
                campaignSnapshotManager.writeProfessionPoint(
                        actor.campaignCharacterId(), professionCap(stats), now);
            }
            // （批次 86，契约 §83.2）：行动点与体力 / 职业点**同一时点**回满——上限取**生效卡面**
            // （NPC 副本行 / 玩家卡实际卡）的等级 / 职业等级，与 `/board` 同一个公式实现。
            // 生效卡面读不出（数据被外力改坏）时跳过，不让一次回合推进因一行脏数据 500。
            if (campaignSnapshotReader.statsOf(actor.campaignCharacterId()) != null) {
                campaignSnapshotManager.refillActionPoint(actor.campaignCharacterId(), now);
            }
        }

        // （契约 §78.4 第 2~3 条 / 业务规则 §35 R3 + R4）：**新回合开始**——
        // 先对全部在用角色挂载「被动技能自身行（无限 -1）」+「持有物品自身 HOLD 行」，
        // **只挂不结算**；再结算本回合**第一位行动者**身上的全部 CHARACTER 级增减益。
        // 位置是判据：必须在 `tickCampaignRound` 与 `round_no + 1` 之后（此时新回合的行动记录为 0，
        // 当前行动者自然回到 `turn_order` 第一位；`turn_order` 未结算时为 null → 不结算任何人）。
        campaignBuffManager.hangRoundStartBuffs(campaignId);
        campaignBuffManager.settleTurnStartBuffs(campaignId,
                currentActorCampaignCharacterId(campaignId));

        jdbc.update("update public.t_battle_buff set remaining_rounds ="
                        + " case when remaining_rounds > 0 then remaining_rounds - 1 else 0 end,"
                        + " updated_at = ? where battle_id in"
                        + " (select battle_id from public.t_battle where campaign_id = ?)",
                now, campaignId);
        // （D161）：NPC 的角色状态在战役内以**副本**为准——副本行递减 / 到期；
        // 实际卡只对**玩家卡**递减（玩家卡不镜像，战役内变化仍写实际卡）。
        jdbc.update("update public.t_campaign_character_state_snapshot set"
                        + " remaining_rounds = case when coalesce(remaining_rounds, 0) > 0"
                        + "   then remaining_rounds - 1 else 0 end,"
                        + " status = case when coalesce(remaining_rounds, 0) <= 1 then ? else ? end,"
                        + " updated_at = ?"
                        + " where status = ? and campaign_character_id in ("
                        + "   select campaign_character_id from public.t_campaign_character where campaign_id = ?)",
                CharacterStates.EXPIRED, CharacterStates.ACTIVE, now,
                CharacterStates.ACTIVE, campaignId);
        jdbc.update("update public.t_character_state set"
                        + " remaining_rounds = case when coalesce(remaining_rounds, 0) > 0"
                        + "   then remaining_rounds - 1 else 0 end,"
                        + " status = case when coalesce(remaining_rounds, 0) <= 1 then ? else ? end,"
                        + " updated_at = ?"
                        + " where status = ? and character_id in ("
                        + "   select cc.character_id from public.t_campaign_character cc"
                        + "   join public.t_character c on c.character_id = cc.character_id"
                        + "   where cc.campaign_id = ? and (c.character_kind = ? or not exists ("
                        + "     select 1 from public.t_campaign_character_snapshot s"
                        + "     where s.campaign_character_id = cc.campaign_character_id)))",
                CharacterStates.EXPIRED, CharacterStates.ACTIVE, now,
                CharacterStates.ACTIVE, campaignId, "PLAYER");
    }

    /**
     * 结束战斗（契约 §38 起带结果）：`status → FINISHED`、写 `ended_at` / `result`，
     * 并按 §38.7 结算经验。
     *
     * `result` 缺省 / 为空 → `ABORTED`（**不结算经验**）；非法值 → `40000`；
     * 已结束 → `40917`（契约 §38.3 / §38.7）。
     */
    @Transactional
    public BattleDtos.BattleFinishView finish(String battleId, String viewerId, String result) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917
        // （D28，契约 §46.3）：待审窗口内不结束战斗。
        aiPendingGuard.requireClear(battle.getCampaignId());
        String finalResult = normalizeResult(result);                      // 40000
        List<BattleDtos.ExpAwardView> awards = finishAndSettle(battle, finalResult, viewerId);
        return BattleDtos.BattleFinishView.of(battle, awards);
    }

    // ==================== 增益（§38.3–§38.4） ====================

    /** 增益列表：**战斗可见者**可读（不可见 → `40412`），按 `createdAt` 升序。 */
    @Transactional(readOnly = true)
    public List<BattleDtos.BattleBuffView> listBuffs(String battleId, String viewerId) {
        requireBattleReadable(battleId, viewerId);   // 40412 / 40302
        return buffViews(battleId);
    }

    /**
     * 施加一条增益（店家 / 管理员；契约 §38.3 第 2 行的校验逐条）：
     *
     * 1. 战斗必须进行中 → `40917`；
     * 2. 目标必须是**本战斗在战参战者**：不在 → `40413`、已退出 → `40935`；
     * 3. `attrCode` 必须是字典 `CHAR_ATTR` 的**启用项** → 否则 `40000`；
     * 4. `modifierValue` 必须是非 0 整数且 |v| ≤ 999 → 否则 `40000`；
     * 5. `sourceType` ∈ 字典 `BATTLE_BUFF_SOURCE`；`sourceId` 对应技能 / 物品定义
     *    **真实存在且启用** → 否则 `40423` / `40415`（技能用 40423：§38.3 冻结稿笔误已订正）；
     * 6. `remainingRounds` 1 ~ 99 → 否则 `40000`；
     * 7. （契约 §52.5 / 校验第 68 条）：`firstStrike` **可选、缺省 0**，只收 0 / 1，
     *    非 0 / 1 → `40000`（增益行上的「必然先手」，先手重算时生效，§52.3 增益路）。
     *
     * **当回合立即生效（本回合不递减）**；返回新建的 `BattleBuffView`。
     */
    @Transactional
    public BattleDtos.BattleBuffView applyBuff(String battleId, String viewerId,
                                               BattleDtos.ApplyBuffRequest request) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917

        ParticipantRef target = requireParticipant(battleId, request.targetCampaignCharacterId());  // 40413
        requireNotLeft(target);                                                                     // 40935

        String attrCode = requireText(request.attrCode(), "attrCode");                              // 40000
        dictService.requireCode(CharAttrs.DICT_TYPE, attrCode, "attrCode");                         // 40000
        int modifierValue = requireInt(request.modifierValue(), "modifierValue");                   // 40000
        if (modifierValue == 0 || Math.abs((long) modifierValue) > MAX_BUFF_MODIFIER) {
            throw new BizException(ErrorCode.PARAM_INVALID, "modifierValue 必须非 0 且绝对值不超过 999");
        }
        String sourceType = requireText(request.sourceType(), "sourceType");                        // 40000
        dictService.requireCode(BattleBuffSources.DICT_TYPE, sourceType, "sourceType");             // 40000
        String sourceId = requireText(request.sourceId(), "sourceId");                              // 40000
        requireBuffSourceEnabled(sourceType, sourceId);                                             // 40423 / 40415
        int remainingRounds = requireInt(request.remainingRounds(), "remainingRounds");             // 40000
        if (remainingRounds < MIN_BUFF_ROUNDS || remainingRounds > MAX_BUFF_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "remainingRounds 必须在 1 ~ 99 之间");
        }
        // （契约 §52.5 / 校验第 68 条）：firstStrike 可选、缺省 0、只收 0 / 1。
        // 它落在**增益行**上，不在施加时校验来源定义——来源定义的启用已由第 5 条判过。
        int firstStrike = request.firstStrike() == null
                ? 0 : requireInt(request.firstStrike(), "firstStrike");                             // 40000
        if (firstStrike != 0 && firstStrike != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "firstStrike 只接受 0 或 1");
        }

        LocalDateTime now = LocalDateTime.now();
        BattleBuffEntity buff = new BattleBuffEntity();
        buff.setBuffId(UserService.newId());
        buff.setBattleId(battleId);
        buff.setParticipantId(target.participantId());
        buff.setAttrCode(attrCode);
        buff.setModifierValue(modifierValue);
        buff.setSourceType(sourceType);
        buff.setSourceId(sourceId);
        buff.setRemainingRounds(remainingRounds);
        buff.setFirstStrike(firstStrike);
        buff.setCreatedAt(now);
        buff.setUpdatedAt(now);
        buffRepository.saveAndFlush(buff);
        return buffViews(battleId).stream()
                .filter(view -> buff.getBuffId().equals(view.buffId()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL, "增益刚写入却查不到"));
    }

    /**
     * 中途退出（店家 / 管理员；契约 §38.3 第 3 行）：
     * 战斗必须进行中 → `40917`；参战者必须属于本战斗 → `40413`；已退出 → `40935`（校验第 54 条）。
     *
     * 置 `participant_status = LEFT`、`left_round = 当前 round_no`；**行动记录保留、行保留**
     * （约定 2 / §38.9 效力边界 ⑤）。返回 `BattleParticipantView`。
     */
    @Transactional
    public BattleDtos.BattleParticipantView leave(String battleId, String participantId, String viewerId) {
        BattleEntity battle = requireBattleWritable(battleId, viewerId);   // 40412 / 40302
        requireOngoing(battle);                                            // 40917
        BattleParticipantEntity participant = participantRepository.findById(participantId)
                .filter(row -> battleId.equals(row.getBattleId()))
                .orElseThrow(() -> new BizException(ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND));   // 40413
        if (!BattleParticipantStatuses.isActive(participant.getParticipantStatus())) {
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_LEFT);     // 40935
        }
        LocalDateTime now = LocalDateTime.now();
        participant.setParticipantStatus(BattleParticipantStatuses.LEFT);
        participant.setLeftRound(battle.getRoundNo() == null ? 1 : battle.getRoundNo());
        participant.setUpdatedAt(now);
        participantRepository.flush();
        return participantViews(battleId).stream()
                .filter(view -> participantId.equals(view.participantId()))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.INTERNAL, "参战者刚更新却查不到"));
    }

    /** 增益视图装配（派生 `campaignCharacterId` / `characterName`；`remainingRounds = 0` 的历史行照常返回）。 */
    private List<BattleDtos.BattleBuffView> buffViews(String battleId) {
        return jdbc.query(
                "select b.buff_id, b.battle_id, b.participant_id, p.campaign_character_id,"
                        + " c.character_name, b.attr_code, b.modifier_value, b.source_type, b.source_id,"
                        + " b.remaining_rounds, b.first_strike, b.created_at"
                        + " from public.t_battle_buff b"
                        + " left join public.t_battle_participant p on p.participant_id = b.participant_id"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where b.battle_id = ?"
                        + " order by b.created_at, b.buff_id",
                (rs, rowNum) -> {
                    Integer firstStrike = rs.getObject("first_strike", Integer.class);
                    return new BattleDtos.BattleBuffView(
                            rs.getString("buff_id"), rs.getString("battle_id"),
                            rs.getString("participant_id"), rs.getString("campaign_character_id"),
                            rs.getString("character_name"), rs.getString("attr_code"),
                            rs.getObject("modifier_value", Integer.class), rs.getString("source_type"),
                            rs.getString("source_id"), rs.getObject("remaining_rounds", Integer.class),
                            // 视图口径：NULL（历史行 / 施放路径产生的行）→ 0（契约 §52.5）
                            firstStrike == null ? 0 : firstStrike,
                            rs.getObject("created_at", LocalDateTime.class));
                },
                battleId);
    }

    // ==================== 胜负自动判定 + 经验结算（§38.6–§38.7） ====================

    /**
     * 一次 `SKILL_DAMAGE` 或 `WEAPON_DAMAGE` 行动结算完成后尝试自动判定
     * （契约 §38.6；§44.3 第 6 步把触发条件从「只 `SKILL_DAMAGE`」扩为「两种伤害行动」）：
     *
     * - 一方 = 参战者角色卡的 `CHARACTER_KIND`（`NPC` / `PLAYER`）；
     * - **只有在战（非 LEFT）参战者参与判定**；**双方在战者都 ≥ 1** 才判；
     * - 某方在战者全部 `UNFIGHTABLE` → 另一方胜；双方同时全灭 → `DRAW`；
     * - 一方无在战者（全退出）**不自动判**（效力边界 ⑥，保留店家手动 `finish`）。
     *
     * 判定逻辑本身一字不改；判定成立时**同事务**结束战斗并结算经验。
     */
    private void tryAutoFinish(BattleEntity battle, String operatorId) {
        List<RosterRow> roster = rosterOf(battle.getBattleId());
        int npcActive = 0;
        int playerActive = 0;
        int npcFightable = 0;
        int playerFightable = 0;
        for (RosterRow row : roster) {
            if (!BattleParticipantStatuses.isActive(row.participantStatus())) {
                continue;
            }
            if (CharacterKinds.NPC.equals(row.characterKind())) {
                npcActive++;
                if (isFightable(row.combatStatus())) {
                    npcFightable++;
                }
            } else if (CharacterKinds.PLAYER.equals(row.characterKind())) {
                playerActive++;
                if (isFightable(row.combatStatus())) {
                    playerFightable++;
                }
            }
            // （D162，契约 §132）：固定物建筑不算任何一方的战力——它不参战、也不该影响胜负判定。
        }
        if (npcActive == 0 || playerActive == 0) {
            return;   // 双方在战者都 ≥ 1 才判
        }
        String result;
        if (npcFightable == 0 && playerFightable == 0) {
            result = BattleResults.DRAW;
        } else if (npcFightable == 0) {
            result = BattleResults.PLAYER_WIN;
        } else if (playerFightable == 0) {
            result = BattleResults.NPC_WIN;
        } else {
            return;
        }
        finishAndSettle(battle, result, operatorId);
    }

    /** 结束战斗并结算经验（手动 `finish` 与自动判定共用）；返回发放明细。 */
    private List<BattleDtos.ExpAwardView> finishAndSettle(BattleEntity battle, String result, String operatorId) {
        LocalDateTime now = LocalDateTime.now();
        battle.setStatus(BattleStatuses.FINISHED);
        battle.setEndedAt(now);
        battle.setResult(result);
        battle.setUpdatedAt(now);
        battleRepository.saveAndFlush(battle);
        return settleExperience(battle, result, operatorId, now);
    }

    /**
     * 经验结算（契约 §38.7；**批次 84 起经验到账不再自动升级**，升级走手动端点）：
     *
     * - 基数 = 10 × 胜负系数：胜 15 / 平 10 / 负 5；
     * - 等级差修正 = clamp(对手方在战参战者平均等级（向下取整） − 本人等级,−5,+5)；
     *   对手方无在战者 → 修正 0；
     * - 最终 = max(0,基数 + 修正)，交给 {@link CharacterProgressService#applyExperience}
     *   **只累加进 `T_CHARACTER.exp`**（等级不变、`levelsGained` 恒 0；不再重算上限）；
     *   本类不再自己写 `exp`，也不自己判升级——规则只有一份实现；
     * - 结算对象 = 结算时**在战**的全部参战者（含已不可战斗者）；**已退出者不结算**；
     * - `ABORTED` 不结算；每人一行 `T_OPERATION_LOG`（`BATTLE_EXP_GRANT` / `target_type = CHARACTER`），
     *   `detail` 保留两轨等级前后值（批次 84 起恒相同）。
     */
    private List<BattleDtos.ExpAwardView> settleExperience(BattleEntity battle, String result,
                                                           String operatorId, LocalDateTime now) {
        if (BattleResults.ABORTED.equals(result)) {
            return List.of();   // 中止不结算
        }
        List<RosterRow> roster = rosterOf(battle.getBattleId());
        List<RosterRow> active = roster.stream()
                .filter(row -> BattleParticipantStatuses.isActive(row.participantStatus()))
                .toList();
        Integer npcAverage = averageLevel(active, CharacterKinds.NPC);
        Integer playerAverage = averageLevel(active, CharacterKinds.PLAYER);

        List<BattleDtos.ExpAwardView> awards = new ArrayList<>();
        for (RosterRow row : active) {
            if (row.characterId() == null) {
                continue;   // 数据被外力改坏：没有可写的角色卡
            }
            // （D162，契约 §132）：固定物建筑不参与经验结算（它不参战，正常走不到这里；
            // 历史数据里若误挂了参战行，这里跳过而不是给它发经验）。
            if (CharacterKinds.FIXED_BUILDING.equals(row.characterKind())) {
                continue;
            }
            int base = expBase(result, row.characterKind());
            Integer opponentAverage = CharacterKinds.NPC.equals(row.characterKind()) ? playerAverage
                    : CharacterKinds.PLAYER.equals(row.characterKind()) ? npcAverage : null;
            int ownLevel = row.level() == null ? DEFAULT_LEVEL : row.level();
            int levelDiff = opponentAverage == null ? 0
                    : Math.max(-MAX_LEVEL_DIFF, Math.min(MAX_LEVEL_DIFF, opponentAverage - ownLevel));
            int expAwarded = Math.max(0, base + levelDiff);

            // （D95 双轨）经验到账分流：NPC → 副本表（CampaignSnapshotManager#applyExperience）；
            // 玩家卡 → 原路径（CharacterProgressService#applyExperience，唯一实现点）。
            // 批次 84 起两条路都只累加经验（不再自动升级），所以回执的 levelAfter 恒等于 levelBefore。
            int expAfter;
            int levelAfter;
            int levelsGained;
            Integer professionLevelAfter = null;
            Integer professionLevelsGained = null;
            Integer levelBeforeForLog;
            Integer professionLevelBeforeForLog;
            com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager.SnapshotProgress snapshotProgress =
                    campaignSnapshotManager.applyExperience(row.campaignCharacterId(), expAwarded, now);
            if (snapshotProgress.expAfter() != null) {
                // NPC：副本侧到账（expAfter 非 null 是「走了副本」的标记）
                expAfter = snapshotProgress.expAfter();
                levelAfter = snapshotProgress.levelAfter();
                levelsGained = snapshotProgress.levelsGained();
                professionLevelAfter = snapshotProgress.professionLevelAfter();
                professionLevelsGained = snapshotProgress.professionLevelsGained();
                levelBeforeForLog = snapshotProgress.levelBefore();
                professionLevelBeforeForLog = snapshotProgress.professionLevelBefore();
            } else {
                // 玩家卡（含**没有镜像行的历史 NPC 行**，走实际卡兜底）：原路径（唯一实现点 §45.2），
                // 回执与日志的「前后值」全部取自 ProgressResult——兜底路径形状必须与镜像前一致。
                CharacterProgressService.ProgressResult progress =
                        characterProgressService.applyExperience(row.characterId(), expAwarded);
                expAfter = progress.expAfter();
                levelAfter = progress.levelAfter();
                levelsGained = progress.levelsGained();
                professionLevelAfter = progress.professionLevelAfter();
                professionLevelsGained = progress.professionLevelsGained();
                levelBeforeForLog = progress.levelBefore();
                professionLevelBeforeForLog = progress.professionLevelBefore();
            }

            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("battleId", battle.getBattleId());
            detail.put("campaignId", battle.getCampaignId());
            detail.put("result", result);
            detail.put("expAwarded", expAwarded);
            detail.put("opponentAverageLevel", opponentAverage == null ? 0 : opponentAverage);
            detail.put("levelDiff", levelDiff);
            detail.put("expAfter", expAfter);
            // （契约 §45.2）：日志追加两轨升级前后等级（无职业时职业两项为 null；
            // D95 起 NPC 副本侧职业轨同样落副本列，所以两类卡的回执形状一致）
            detail.put("levelBefore", levelBeforeForLog);
            detail.put("levelAfter", levelAfter);
            detail.put("professionLevelBefore", professionLevelBeforeForLog);
            detail.put("professionLevelAfter", professionLevelAfter);
            operationLogService.record(operatorId, OperationLogActions.BATTLE_EXP_GRANT,
                    OperationLogActions.TARGET_CHARACTER, row.characterId(), detail);

            awards.add(new BattleDtos.ExpAwardView(
                    row.campaignCharacterId(), row.characterId(), row.characterName(),
                    expAwarded, expAfter,
                    levelAfter, levelsGained,
                    professionLevelAfter, professionLevelsGained));
        }
        return awards;
    }

    /** 胜负基数：10 × 系数（胜 1.5 = 15 / 平 1.0 = 10 / 负 0.5 = 5）；未知阵营按平。 */
    private int expBase(String result, String characterKind) {
        if (BattleResults.DRAW.equals(result)) {
            return EXP_BASE_DRAW;
        }
        boolean npcSide = CharacterKinds.NPC.equals(characterKind);
        boolean playerSide = CharacterKinds.PLAYER.equals(characterKind);
        if (!npcSide && !playerSide) {
            return EXP_BASE_DRAW;
        }
        boolean won = (BattleResults.NPC_WIN.equals(result) && npcSide)
                || (BattleResults.PLAYER_WIN.equals(result) && playerSide);
        if (won) {
            return EXP_BASE_WIN;
        }
        boolean lost = (BattleResults.NPC_WIN.equals(result) && playerSide)
                || (BattleResults.PLAYER_WIN.equals(result) && npcSide);
        return lost ? EXP_BASE_LOSE : EXP_BASE_DRAW;
    }

    /** 某一方「在战参战者平均等级（向下取整）」；该方无在战者 → {@code null}（修正按 0 读）。 */
    private Integer averageLevel(List<RosterRow> active, String characterKind) {
        int sum = 0;
        int count = 0;
        for (RosterRow row : active) {
            if (characterKind.equals(row.characterKind())) {
                sum += row.level() == null ? DEFAULT_LEVEL : row.level();
                count++;
            }
        }
        return count == 0 ? null : sum / count;
    }

    /** 是否可战斗：`UNFIGHTABLE` 以外（含历史 `NULL`）都算。 */
    private boolean isFightable(String combatStatus) {
        return !CombatStatuses.UNFIGHTABLE.equals(combatStatus);
    }

    // ==================== 有效属性（§38.6；§40.4 扩四路；§41.4 加角色状态） ====================
    //
    // 有效属性 = 角色卡有效属性 + Σ 本场生效增益（remaining_rounds > 0）
    //   角色卡有效属性 = T_CHARACTER 基础五项
    //                  + Σ 天赋 EFFECTIVE 行的 CHAR_ATTR 效果（定义启用）
    //                  + Σ 已装配 PASSIVE 技能行的 CHAR_ATTR 效果（定义启用）
    //                  + Σ 已装备物品的 CHAR_ATTR 修正（持有中 + equip_slot 非空 + 定义启用）
    //                  + Σ 角色状态（ACTIVE 且 remaining_rounds > 0；D56）
    // 常驻四路（天赋 / 被动技能 / 物品 / 角色状态）只有一份实现：EffectiveAttributeService
    // （D54 + D56，契约 §40.4 / §41.4）；本类**只加**本场增益。§3.5 公式结构一个字不改。
    // 不受属性上限约束；增益到期（remaining_rounds = 0）后立即不再参与。
    //
    // （契约 §70.9）在**本类**再叠一路：本战役 `target_type = CHARACTER` 且
    // `remaining_rounds > 0` 的 `effect_target = ATTR` 效果之和。它**不并进**
    // EffectiveAttributeService：那个服务的读口是跨战役的（GET /characters/{id}/effective-attrs），
    // 把战役增减益并进去会让「A 战役的诅咒」出现在「B 战役的命中计算」里（§70.13 第 5 条）。

    /**
     * 用基础属性构造有效属性（先手 / 命中 / 伤害共用这一处）。
     *
     * （契约 §70.9）加 `campaignBuff`：战斗内也要叠加**本战役**的 ATTR 增减益——
     * 战斗发生在战役里，「只在战役内生效」不等于「只在战役层无战斗动作里生效」。
     */
    private EffectiveAttrs effectiveAttrs(String battleId, String participantId,
                                          String characterId, CharacterStats base,
                                          CampaignBuffScope campaignBuff) {
        return effectiveAttrs(battleId, participantId, characterId,
                base.strength(), base.constitution(), base.spirit(), base.agility(), base.charm(),
                campaignBuff);
    }

    private EffectiveAttrs effectiveAttrs(String battleId, String participantId, String characterId,
                                          int strength, int constitution, int spirit, int agility, int charm,
                                          CampaignBuffScope campaignBuff) {
        // 角色卡有效属性（常驻四路）→ 唯一实现；本类不再自己写天赋 / 技能 / 物品 / 状态的 SQL。
        // （D161）：战役内读能力副本——NPC 的天赋 / 技能 / 物品 / 状态以拉卡时镜像为准。
        EffectiveAttrsDtos.AttrValues resident = effectiveAttributeService
                .residentSumsForCampaign(campaignBuff.campaignCharacterId(), characterId);
        // 本场战斗增益（T_BATTLE_BUFF）与本战役增减益（T_CAMPAIGN_BUFF）**并存但不合并**
        // （契约 §70.12 第 6 条 / §70.13 末条）：两路各自求和后同向相加，谁也不改写谁。
        CampaignBuffAttrBonus campaignBonus = campaignBuffAttrBonus(
                campaignBuff.campaignId(), campaignBuff.campaignCharacterId());
        return new EffectiveAttrs(
                strength + resident.strength() + buffAttrBonus(battleId, participantId, ATTR_STRENGTH)
                        + campaignBonus.strength(),
                constitution + resident.constitution() + buffAttrBonus(battleId, participantId, ATTR_CONSTITUTION)
                        + campaignBonus.constitution(),
                spirit + resident.spirit() + buffAttrBonus(battleId, participantId, ATTR_SPIRIT)
                        + campaignBonus.spirit(),
                agility + resident.agility() + buffAttrBonus(battleId, participantId, ATTR_AGILITY)
                        + campaignBonus.agility(),
                charm + resident.charm() + buffAttrBonus(battleId, participantId, ATTR_CHARM)
                        + campaignBonus.charm());
    }

    /** 本场本参战者生效增益的修正之和（`remaining_rounds > 0`；0 的行不生效、行保留）。 */
    private int buffAttrBonus(String battleId, String participantId, String attrCode) {
        BigDecimal sum = jdbc.query(
                "select coalesce(sum(modifier_value), 0) as total from public.t_battle_buff"
                        + " where battle_id = ? and participant_id = ? and attr_code = ?"
                        + "   and remaining_rounds > 0",
                rs -> rs.next() ? rs.getBigDecimal("total") : BigDecimal.ZERO,
                battleId, participantId, attrCode);
        return sum == null ? 0 : sum.intValue();
    }

    // ==================== 先手：第 1 步的查询口（契约 §52.3） ====================

    /**
     * 先手第 1 步：**天赋 / 技能 / 物品 / 增益**四路里有没有「必然先手」——**任一命中即成立**
     * （契约 §52.3，用户 2026-10-27 拍板）。
     *
     * - 天赋：角色持有该天赋行且**生效**（`EFFECTIVE`，非禁用）；
     * - 技能：角色**已装配**（`T_CHARACTER_SKILL.status = EQUIPPED`），**主动 / 被动都算**；
     * - 物品：角色**已装备**（`HELD` + `equip_slot` 非空）；
     * - 增益：**本场战斗**该参战者存在 `remaining_rounds > 0` 且 `first_strike = 1` 的增益行
     *   （先手重算时生效，§52.10）。
     *
     * 三条定义型来源都要求**定义行启用**（§52.10 效力边界：定义停用即不计）；
     * 增益行只看本行 `first_strike` —— 它由施加请求落在行上（§52.5），来源定义的启用是
     * 施加时校验的（{@link #requireBuffSourceEnabled}），所以这里不再 join 定义表。
     *
     * **每个参战者只算一次**：调用点 {@link #resolveInitiative} 在排序前先算成 map，
     * 排序器只读结果（否则比较器会被反复调用，四路查询会放大成 O(n log n) 次）。
     * 「特殊情况」仍无来源（§52.3 末行 / §52.9 明确不做），**不新增第 5 路**。
     */
    private boolean hasGuaranteedInitiative(String battleId, String campaignCharacterId, String characterId) {
        return hasFirstStrikeTalent(characterId)
                || hasFirstStrikeSkill(characterId)
                || hasFirstStrikeItem(characterId)
                || hasFirstStrikeBuff(battleId, campaignCharacterId);
    }

    /** 天赋路：持有行 `EFFECTIVE` + 定义启用 + `first_strike = 1`（§52.3）。 */
    private boolean hasFirstStrikeTalent(String characterId) {
        return exists(
                "select count(*) from public.t_character_talent ct"
                        + " join public.t_talent t on t.talent_id = ct.talent_id"
                        + " where ct.character_id = ? and ct.status = ? and t.status = ?"
                        + "   and coalesce(t.first_strike, 0) = 1",
                characterId, TalentHoldStatuses.EFFECTIVE, TalentStatuses.ENABLED);
    }

    /**
     * 技能路：装配行 `EQUIPPED` + 定义启用 + `first_strike = 1`（§52.3）。
     * **不判 `skill_type`**：主动 / 被动都算（与有效属性的「只算被动」是两条不同口径）。
     */
    private boolean hasFirstStrikeSkill(String characterId) {
        return exists(
                "select count(*) from public.t_character_skill cs"
                        + " join public.t_skill s on s.skill_id = cs.skill_id"
                        + " where cs.character_id = ? and cs.status = ? and s.status = ?"
                        + "   and coalesce(s.first_strike, 0) = 1",
                characterId, SkillHoldStatuses.EQUIPPED, SkillStatuses.ENABLED);
    }

    /** 物品路：持有行 `HELD` + 槽位非空（已装备）+ 定义启用 + `first_strike = 1`（§52.3）。 */
    private boolean hasFirstStrikeItem(String characterId) {
        return exists(
                "select count(*) from public.t_character_item ci"
                        + " join public.t_item i on i.item_id = ci.item_id"
                        + " where ci.character_id = ? and ci.status = ? and ci.equip_slot is not null"
                        + "   and i.status = ? and coalesce(i.first_strike, 0) = 1",
                characterId, HoldStatuses.HELD, ItemStatuses.ENABLED);
    }

    /**
     * 增益路：**本场战斗**该参战者存在 `remaining_rounds > 0` 且 `first_strike = 1` 的增益行（§52.3）。
     *
     * 用 `battle_id + campaign_character_id` 定位参战者（不把 `participant_id` 塞进签名，保持与
     * 契约 §52.3 给定的三参签名一致）；已退出者若仍有未到期增益也照本篇判——先手只管顺序。
     */
    private boolean hasFirstStrikeBuff(String battleId, String campaignCharacterId) {
        return exists(
                "select count(*) from public.t_battle_buff b"
                        + " join public.t_battle_participant p on p.participant_id = b.participant_id"
                        + " where b.battle_id = ? and p.campaign_character_id = ?"
                        + "   and b.remaining_rounds > 0 and coalesce(b.first_strike, 0) = 1",
                battleId, campaignCharacterId);
    }

    /** 一条「存在即真」的查询（`count(*) > 0`）；四个先手来源共用，避免各写一遍结果判空。 */
    private boolean exists(String countSql, Object... args) {
        Integer count = jdbc.queryForObject(countSql, Integer.class, args);
        return count != null && count > 0;
    }

    // ==================== 权限与校验 ====================

    private void requireOngoing(BattleEntity battle) {
        if (BattleStatuses.FINISHED.equals(battle.getStatus())) {
            throw new BizException(ErrorCode.BATTLE_ENDED);   // 40917
        }
    }

    /** 战斗写权限：本战役的店家 / 管理员；别的店家 → `40302`；不可见 → `40412`。 */
    private BattleEntity requireBattleWritable(String battleId, String viewerId) {
        BattleEntity battle = requireBattle(battleId);                       // 40412
        CampaignRef campaign = requireCampaign(battle.getCampaignId());      // 40412
        if (campaign.shopId().equals(viewerId)) {
            return battle;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能操作自己开的战役下的战斗");   // 40302
        }
        throw new BizException(ErrorCode.BATTLE_NOT_FOUND);                  // 40412
    }

    /** 战斗读权限：本战役的店家 ∪ 在团成员；别的店家 → `40302`；不可见 → `40412`。 */
    private BattleEntity requireBattleReadable(String battleId, String viewerId) {
        BattleEntity battle = requireBattle(battleId);                       // 40412
        CampaignRef campaign = requireCampaign(battle.getCampaignId());      // 40412
        if (campaign.shopId().equals(viewerId) || isActiveMember(campaign.campaignId(), viewerId)) {
            return battle;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能看自己开的战役下的战斗");     // 40302
        }
        throw new BizException(ErrorCode.BATTLE_NOT_FOUND);                  // 40412
    }

    /** 战役写权限（建战斗走这条）：别的店家 → `40302`。 */
    private void requireCampaignWritable(CampaignRef campaign, String viewerId) {
        if (campaign.shopId().equals(viewerId)) {
            return;
        }
        if (isShopOrAdmin(viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能在自己开的战役下开战斗");      // 40302
        }
        throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                // 40411
    }

    /**
     * 战役读权限（战斗列表走这条）：店家 ∪ 在团成员；别的店家 → `40302`；其余 → `40411`。
     *
     * <p>（D150 / 批次 146）判定搬到 {@link CampaignVisibilityGuard}：对话与角色事件两个读端点
     * 要的是**同一份**可见性，而它原本是本类的私有方法，别的包够不着。这里只剩一次转调——
     * 错误码、判定顺序与 message **一个字没变**（同一条 {@code "只能看自己开的战役下的战斗"}
     * 文案继续由调用方传入，见 {@code requireCampaignReadable} 的各个调用点）。
     */
    private void requireCampaignReadable(CampaignRef campaign, String viewerId) {
        campaignVisibilityGuard.requireReadable(
                campaign.campaignId(), campaign.shopId(), viewerId, "只能看自己开的战役下的战斗");
    }

    /** 参战者必须在这场战斗的名单里（带 `battle_id` 条件查 → 别场战斗的参战者查不出来）。 */
    private ParticipantRef requireParticipant(String battleId, String campaignCharacterId) {
        ParticipantRef participant = findParticipant(battleId, campaignCharacterId);
        if (participant == null) {
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_NOT_FOUND);   // 40413
        }
        return participant;
    }

    /**
     * **鬼魂闸**（契约 §75.4 第 2 条 / 业务规则 §32 R3）：行动者处于**鬼魂态**时只放行 `END_TURN`。
     *
     * 判定用**生效生命值**（{@link com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader} 唯一读口），
     * 不用 `combat_status`：
     * - 店家人工「恢复可战斗」（`CampaignCharacterService#restoreCombat`）会把状态置 `FIGHTABLE`，
     *   但生命值仍是 0——按状态判就会漏掉这条；
     * - 反过来 `UNFIGHTABLE` 也可能来自其他数据修正，按生命值判才是本规则要的那件事。
     *
     * **生效生命值 ≤ 0（空按 0）即鬼魂态**（批次 95 / 契约 §88.2 第 4 条：原「NULL 不算鬼魂态」
     * 的旧口径已废止）——所以 `null` 与 `0` 在这里是同一件事：都拦。
     * 读口 {@code CampaignSnapshotReader} 已把空值按 0 返回，这里的 `== null` 只是防
     * 「生效卡面整份读不到」的脏数据（也按 0 / 鬼魂处理）。
     *
     * 两个分支（战斗内 / 战役层）共用这一份实现：调用它在 {@link #executeCampaignAction}
     * 的战斗内分支（`requireFightable` 之前）与战役层分支（`requireCampaignCurrentActor` 之前）。
     */
    private void requireGhostCanOnlyEndTurn(String campaignId, String campaignCharacterId, String actionType) {
        if (BattleActionTypes.END_TURN.equals(actionType)) {
            return;     // 结束回合不受鬼魂态影响：它不消耗资源、不需要目标（§32 R3 末条）
        }
        if (campaignId == null || campaignCharacterId == null) {
            return;     // 数据不完整不判：走到这里说明前面的「本战役在用卡」校验已经拦过
        }
        com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats stats =
                campaignSnapshotReader.statsOf(campaignCharacterId);
        Integer health = stats == null ? null : stats.healthPoint();
        if (health == null || health <= 0) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FIGHTABLE,
                    "角色生命值已归零，本回合只能结束回合");                          // 40916
        }
    }

    /**
     * 可战斗校验（`40916`）：契约 §75.4 第 2 条起**对 `END_TURN` 放行**——
     * 生命值归 0 / 不可战斗的角色仍必须能结束自己的回合，否则回合永远不推进
     * （它现在还在回合顺序里，见 {@link #currentActorCampaignCharacterId}）。
     *
     * 其余 6 种行动类型语义不变：`UNFIGHTABLE` 一律 `40916`；鬼魂态（生命值 ≤ 0 但状态还是
     * `FIGHTABLE`）由 {@link #requireGhostCanOnlyEndTurn} 在调用本方法之前先拦。
     */
    private void requireFightable(ParticipantRef participant, String actionType) {
        if (BattleActionTypes.END_TURN.equals(actionType)) {
            return;
        }
        if (CombatStatuses.UNFIGHTABLE.equals(participant.combatStatus())) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FIGHTABLE);        // 40916
        }
    }

    /** **在战**校验（校验第 54 条）：已退出者不得行动 / 作目标 / 挂增益 / 重复退出 → `40935`。 */
    private void requireNotLeft(ParticipantRef participant) {
        if (!BattleParticipantStatuses.isActive(participant.participantStatus())) {
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_LEFT);        // 40935
        }
    }

    /**
     * **可行动**校验（校验第 54 条，契约 §38.3「中途加入」）：
     * 行动者必须在战（`40935`），且 `round_no > join_round`——
     * 中途加入者**本回合发起行动 → `40936`**（下一回合起才可行动）。
     *
     * 历史行 `join_round` 为 `NULL` → 按 0 读（契约 §38 之前的参战者都是初始名单）。
     */
    private void requireActable(ParticipantRef participant, BattleEntity battle) {
        requireNotLeft(participant);                                         // 40935
        int roundNo = battle.getRoundNo() == null ? 1 : battle.getRoundNo();
        int joinRound = participant.joinRound() == null ? 0 : participant.joinRound();
        if (roundNo <= joinRound) {
            throw new BizException(ErrorCode.BATTLE_PARTICIPANT_NOT_YET_ACTABLE);   // 40936
        }
    }

    /**
     * 增益来源定义必须**真实存在且启用**（契约 §38.3）：技能 → `SKILL_NOT_FOUND`（`40423`）；
     * 物品 → `ITEM_NOT_FOUND`（`40415`）。
     *
     * 技能这里用 `40423` 而不是 `40422`：契约 §38.3 / §38.5 冻结稿把技能写成了 `40422`，
     * 但 `40422` 在契约 §36 已被 `TALENT_NOT_FOUND` 占用；Lead 已把契约订正为 `40423`
     * （§38.5 末尾的「笔误已订正」说明），本实现按订正后的码值。
     */
    private void requireBuffSourceEnabled(String sourceType, String sourceId) {
        if (BattleBuffSources.SKILL.equals(sourceType)) {
            Integer exists = jdbc.queryForObject(
                    "select count(*) from public.t_skill where skill_id = ? and status = ?",
                    Integer.class, sourceId, STATUS_ENABLED);
            if (exists == null || exists == 0) {
                throw new BizException(ErrorCode.SKILL_NOT_FOUND, "技能定义不存在或已停用");   // 40423
            }
            return;
        }
        Integer exists = jdbc.queryForObject(
                "select count(*) from public.t_item where item_id = ? and status = ?",
                Integer.class, sourceId, STATUS_ENABLED);
        if (exists == null || exists == 0) {
            throw new BizException(ErrorCode.ITEM_NOT_FOUND, "物品定义不存在或已停用");          // 40415
        }
    }

    /** 必填文本（缺参 / 空白 → `40000`）。 */
    private String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + " 必填");
        }
        return value.trim();
    }

    /**
     * 必填整数（参数声明成 `Object`，见 `BattleDtos.ApplyBuffRequest` 的注释）：
     * 缺失 / 非整数 / 超出整型范围 → `40000`，而不是反序列化阶段的 `50000`。
     */
    private int requireInt(Object raw, String label) {
        if (raw == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, label + " 必填");
        }
        if (raw instanceof Integer value) {
            return value;
        }
        if (raw instanceof Long value) {
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw new BizException(ErrorCode.PARAM_INVALID, label + " 超出整型范围");
            }
            return value.intValue();
        }
        if (raw instanceof Short value) {
            return value.intValue();
        }
        if (raw instanceof Byte value) {
            return value.intValue();
        }
        throw new BizException(ErrorCode.PARAM_INVALID, label + " 必须是整数");
    }

    /**
     * `finish` 的 `result`：缺省 / 空 → `ABORTED`（契约 §38.3）；四值以外 → `40000`。
     */
    private String normalizeResult(String result) {
        if (result == null || result.isBlank()) {
            return BattleResults.ABORTED;
        }
        String trimmed = result.trim();
        if (!BattleResults.ALL.contains(trimmed)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "result 只接受 " + BattleResults.ALL + "，收到 " + result);
        }
        return trimmed;
    }

    /** 技能必须真实存在、且是该角色**已装配**的技能（校验 `SKILL_HOLD_STATUS = EQUIPPED`）→ 否则 `40400`。 */
    private void requireEquippedSkill(String characterId, String skillId) {
        Integer exists = jdbc.queryForObject(
                "select count(*) from public.t_skill where skill_id = ?", Integer.class, skillId);
        if (exists == null || exists == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "技能不存在");
        }
        Integer equipped = jdbc.queryForObject(
                "select count(*) from public.t_character_skill"
                        + " where character_id = ? and skill_id = ? and status = ?",
                Integer.class, characterId, skillId, SKILL_EQUIPPED);
        if (equipped == null || equipped == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "这个技能不是该角色已装配的技能");
        }
    }

    /** 战斗的图必须存在，且是**该战役所用剧本**下章节的地图 → 否则 `40407`。 */
    private MapRef requireMapOfScenario(String mapId, String scenarioId) {
        MapRef map = findMap(mapId);
        if (map == null) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND);
        }
        Integer chapters = jdbc.queryForObject(
                "select count(*) from public.t_chapter where chapter_id = ? and scenario_id = ?",
                Integer.class, map.chapterId(), scenarioId);
        if (chapters == null || chapters == 0) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND, "这张地图不属于该战役所用的剧本");
        }
        return map;
    }

    /** 战斗自己的图（结算移动 / 加成时用）；不存在即数据被外力改坏。 */
    private MapRef requireMap(String mapId) {
        MapRef map = findMap(mapId);
        if (map == null) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND, "战斗所用的地图不存在");
        }
        return map;
    }

    private CampaignRef requireCampaign(String campaignId) {
        CampaignRef campaign = jdbc.query(
                "select campaign_id, shop_id, scenario_id, status, current_chapter_no"
                        + " from public.t_campaign where campaign_id = ?",
                rs -> rs.next() ? new CampaignRef(
                        rs.getString("campaign_id"), rs.getString("shop_id"), rs.getString("scenario_id"),
                        rs.getString("status"), rs.getObject("current_chapter_no", Integer.class)) : null,
                campaignId);
        if (campaign == null) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);   // 40411
        }
        return campaign;
    }

    private BattleEntity requireBattle(String battleId) {
        return battleRepository.findById(battleId)
                .orElseThrow(() -> new BizException(ErrorCode.BATTLE_NOT_FOUND));   // 40412
    }

    // ==================== 取值（跨模块只读） ====================

    /**
     * 参战者 + 它的战役角色卡 + 角色卡（`combat_status` 从战役角色卡取，见决策 34）。
     * 缺失的战役角色卡行不会让查询失败：`combat_status` 为 `null` 时按"可战斗"处理。
     *
     * 契约 §38 起同时取 `participant_status` / `join_round`（`40935` / `40936` 的判据）。
     */
    private ParticipantRef findParticipant(String battleId, String campaignCharacterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select p.participant_id, p.campaign_character_id, cc.character_id, cc.combat_status,"
                        + " p.participant_status, p.join_round, p.initiative_order"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " where p.battle_id = ? and p.campaign_character_id = ?",
                rs -> rs.next() ? new ParticipantRef(
                        rs.getString("participant_id"), rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getString("combat_status"),
                        rs.getString("participant_status"),
                        rs.getObject("join_round", Integer.class),
                        rs.getObject("initiative_order", Integer.class)) : null,
                battleId, campaignCharacterId);
    }

    private CampaignCharacterRef findCampaignCharacter(String campaignCharacterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select campaign_character_id, campaign_id, character_id, status, combat_status, turn_order"
                        + " from public.t_campaign_character where campaign_character_id = ?",
                rs -> rs.next() ? new CampaignCharacterRef(
                        rs.getString("campaign_character_id"), rs.getString("campaign_id"),
                        rs.getString("character_id"), rs.getString("status"),
                        rs.getString("combat_status"), rs.getObject("turn_order", Integer.class)) : null,
                campaignCharacterId);
    }

    /**
     * 角色卡的**公式输入列**。
     *
     * **体力不在这里**：它的读写在 {@code position/CharacterStaminaStore}（唯一实现，Lead 裁定 Q2），
     * 所以这个 record 既不读 `stamina_point` 也不读 `max_stamina_point`——同一个人体力从哪来只有一处。
     *
     * **数值空值一律按 0**（批次 95 / 契约 §88.2）：等级与五项属性在读出时就归一成 0，
     * 消费方不必再判 `null`（「未初始化」与「显式 0」不再区分）。
     */
    private CharacterStats statsOf(String characterId) {
        if (characterId == null) {
            return null;
        }
        return jdbc.query(
                "select level, strength, constitution, spirit, agility, charm, health_point,"
                        + " profession_level from public.t_character where character_id = ?",
                rs -> rs.next() ? new CharacterStats(
                        nz(rs, "level"), rs.getObject("profession_level", Integer.class),
                        nz(rs, "strength"), nz(rs, "constitution"),
                        nz(rs, "spirit"), nz(rs, "agility"), nz(rs, "charm"),
                        rs.getObject("health_point", Integer.class)) : null,
                characterId);
    }

    /** 角色卡缺失属于数据被改坏：`40400`（通用"资源不存在"）。 */
    private CharacterStats requireStats(String characterId) {
        CharacterStats stats = statsOf(characterId);
        if (stats == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "参战者的角色卡不存在");
        }
        return stats;
    }

    /**
     * **生效卡面的公式输入列**（D106 / 契约 §72.4）：NPC 读战役副本
     * `T_CAMPAIGN_CHARACTER_SNAPSHOT`、玩家卡读实际卡 `T_CHARACTER`；
     * 副本读不出（无副本行 / 脏数据）→ 回实际卡兜底，两边都读不出 → `null`。
     *
     * <p>命中 / 伤害 / 先手 / 经验等级差**只准走这里**——这是「战役内 NPC 成长只在桌面生效、
     * 战斗公式不认」缺口的唯一收口点（D106）；常驻三路（天赋 / 被动技能 / 物品 / 角色状态）
     * 仍按 D95 留白读实际表，不在本方法里镜像。
     */
    private CharacterStats effectiveStats(String campaignCharacterId, String characterId) {
        if (campaignCharacterId != null) {
            com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats effective =
                    campaignSnapshotReader.statsOf(campaignCharacterId);
            if (effective != null) {
                return new CharacterStats(effective.level(), effective.professionLevel(),
                        effective.strength(), effective.constitution(), effective.spirit(),
                        effective.agility(), effective.charm(), effective.healthPoint());
            }
        }
        return statsOf(characterId);
    }

    /** {@link #effectiveStats} 的必存在版本：两张卡都读不出 → `40400`。 */
    private CharacterStats requireEffectiveStats(String campaignCharacterId, String characterId) {
        CharacterStats stats = effectiveStats(campaignCharacterId, characterId);
        if (stats == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "参战者的角色卡不存在");
        }
        return stats;
    }

    private MapRef findMap(String mapId) {
        if (mapId == null || mapId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select map_id, chapter_id, row_count, col_count from public.t_map where map_id = ?",
                rs -> rs.next() ? new MapRef(
                        rs.getString("map_id"), rs.getString("chapter_id"),
                        nz(rs, "row_count"), nz(rs, "col_count")) : null,
                mapId);
    }

    private CellRef mapCell(String mapId, int rowNo, int colNo) {
        return jdbc.query(
                "select map_cell_id, passable, move_cost, row_no, col_no from public.t_map_cell"
                        + " where map_id = ? and row_no = ? and col_no = ?",
                rs -> rs.next() ? new CellRef(
                        rs.getString("map_cell_id"), nz(rs, "passable"), nz(rs, "move_cost"),
                        nz(rs, "row_no"), nz(rs, "col_no")) : null,
                mapId, rowNo, colNo);
    }

    private PositionRef positionOf(String characterId, String mapId) {
        return jdbc.query(
                "select row_no, col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ? and status = ?",
                rs -> rs.next() ? new PositionRef(nz(rs, "row_no"), nz(rs, "col_no")) : null,
                characterId, mapId, POSITION_ON_MAP);
    }

    /** 同一张图上、同一个坐标、在图中、且**不是自己**的位置行 → 同格占位（40913）。 */
    private boolean occupiedByOther(String mapId, int rowNo, int colNo, String characterId) {
        return occupiedByOther(mapId, rowNo, colNo, characterId, null);
    }

    /**
     * 同上，但**排除已死亡的固定物建筑**（D162，契约 §132）：
     * 这种卡死亡后不再是障碍——它所在的格既能走进去，也不再算「被占」。
     *
     * @param campaignId 判定「哪一场战役里不可战斗」用的战役 id；不传 = 任一战役不可战斗即算
     */
    private boolean occupiedByOther(String mapId, int rowNo, int colNo, String characterId,
                                    String campaignId) {
        List<Object> args = new java.util.ArrayList<>();
        if (campaignId != null && !campaignId.isBlank()) {
            args.add(campaignId);
        }
        args.add(mapId);
        args.add(rowNo);
        args.add(colNo);
        args.add(POSITION_ON_MAP);
        args.add(characterId);
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_character_position p"
                        + " left join public.t_character c on c.character_id = p.character_id"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.character_id = p.character_id"
                        + (campaignId == null || campaignId.isBlank() ? "" : " and cc.campaign_id = ?")
                        + " where p.map_id = ? and p.row_no = ? and p.col_no = ? and p.status = ?"
                        + "   and p.character_id <> ?"
                        + "   and not (coalesce(c.character_kind, '') = 'FIXED_BUILDING'"
                        + "            and cc.combat_status = 'UNFIGHTABLE')",
                Integer.class, args.toArray());
        return count != null && count > 0;
    }

    private List<ParticipantRef> participantsOf(String battleId) {
        return jdbc.query(
                "select p.participant_id, p.campaign_character_id, cc.character_id, cc.combat_status,"
                        + " p.participant_status, p.join_round, p.initiative_order"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " where p.battle_id = ?",
                (rs, rowNum) -> new ParticipantRef(
                        rs.getString("participant_id"), rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getString("combat_status"),
                        rs.getString("participant_status"),
                        rs.getObject("join_round", Integer.class),
                        rs.getObject("initiative_order", Integer.class)),
                battleId);
    }

    /**
     * 胜负判定 / 经验结算用的花名册（契约 §38.6 / §38.7）：
     * 参战者 + 战役角色卡 + 角色卡（类别 / 等级 / 名字）。
     *
     * 排序确定（加入时间 → `participant_id`），所以经验发放明细与日志顺序可重放。
     * `exp` 不在这里读：契约 §45 起经验写入与升级都归 {@link CharacterProgressService} 管，
     * 本类只读花名册算「发多少」，不自己持有经验值。
     */
    private List<RosterRow> rosterOf(String battleId) {
        List<RosterRow> rows = jdbc.query(
                "select p.participant_id, p.campaign_character_id, cc.character_id, c.character_name,"
                        + " c.character_kind, cc.combat_status, p.participant_status, c.level"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where p.battle_id = ?"
                        + " order by p.created_at, p.participant_id",
                (rs, rowNum) -> new RosterRow(
                        rs.getString("participant_id"), rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getString("character_name"),
                        rs.getString("character_kind"), rs.getString("combat_status"),
                        rs.getString("participant_status"),
                        rs.getObject("level", Integer.class)),
                battleId);
        // （D106）：经验等级差取**生效卡面**的等级（NPC 副本 / 玩家卡实际卡），与先手 / 命中 / 伤害同源。
        List<RosterRow> out = new ArrayList<>(rows.size());
        for (RosterRow row : rows) {
            CharacterStats effective = effectiveStats(row.campaignCharacterId(), row.characterId());
            out.add(effective == null ? row : new RosterRow(row.participantId(), row.campaignCharacterId(),
                    row.characterId(), row.characterName(), row.characterKind(), row.combatStatus(),
                    row.participantStatus(), effective.level()));
        }
        return out;
    }

    /** 转调 {@link CampaignVisibilityGuard}：同一份「在团」判定，见该类的注释。 */
    private boolean isActiveMember(String campaignId, String userId) {
        return campaignVisibilityGuard.isActiveMember(campaignId, userId);
    }

    /** 转调 {@link CampaignVisibilityGuard}：同一份「店家 / 管理员」判定。 */
    private boolean isShopOrAdmin(String userId) {
        return campaignVisibilityGuard.isShopOrAdmin(userId);
    }

    // ==================== 格子加成（校验第 36 条） ====================

    /**
     * 读角色**所在格**的加成：出手方格用 `HIT` / `DAMAGE`、目标格用 `DODGE` / `DAMAGE_REDUCTION` /
     * `DEFENSE`（契约 §52.4：`DEFENSE` 与 `DAMAGE_REDUCTION` 同向叠加成「目标减免」）。
     *
     * **分层取法**（跨表决策 29 / 规则 §3.4 的注）：这一格有**生效落位**的物化格就用它
     * （`owner_type = MAP_BUILDING_CELL`），否则用地图底色格（`MAP_CELL`）——
     * 于是"建筑被摧毁 / 撤下后露出原地形"这条不会因为结算读错源而失效。
     *
     * 角色在这张图上**没有位置**时不报错、按无加成处理：攻击本身不要求双方都已落位。
     */
    private CellBonus cellBonus(String characterId, String mapId) {
        PositionRef position = positionOf(characterId, mapId);
        if (position == null) {
            return CellBonus.NONE;
        }
        String ownerType = OWNER_MAP_CELL;
        String ownerId;
        String buildingCellId = activePlacementCellIdAt(mapId, position.rowNo(), position.colNo());
        if (buildingCellId != null) {
            ownerType = OWNER_MAP_BUILDING_CELL;
            ownerId = buildingCellId;
        } else {
            CellRef cell = mapCell(mapId, position.rowNo(), position.colNo());
            if (cell == null) {
                return CellBonus.NONE;
            }
            ownerId = cell.mapCellId();
        }
        return new CellBonus(
                attrValue(ownerType, ownerId, ATTR_HIT),
                attrValue(ownerType, ownerId, ATTR_DAMAGE),
                attrValue(ownerType, ownerId, ATTR_DODGE),
                attrValue(ownerType, ownerId, ATTR_DAMAGE_REDUCTION),
                attrValue(ownerType, ownerId, ATTR_DEFENSE));
    }

    /** 这一格上**生效落位**（完好 ∪ 已摧毁）的物化格 id；没有则 `null`（用地图底色格）。 */
    private String activePlacementCellIdAt(String mapId, int rowNo, int colNo) {
        List<String> cells = jdbc.query(
                "select c.map_building_cell_id from public.t_map_building_cell c"
                        + " join public.t_map_building b on b.map_building_id = c.map_building_id"
                        + " where b.map_id = ? and c.row_no = ? and c.col_no = ?"
                        + "   and b.status in (?, ?)"
                        + " order by c.map_building_cell_id",
                (rs, rowNum) -> rs.getString("map_building_cell_id"),
                mapId, rowNo, colNo, ACTIVE_PLACEMENT_STATUSES.get(0), ACTIVE_PLACEMENT_STATUSES.get(1));
        return cells.isEmpty() ? null : cells.get(0);
    }

    /** 一条启用中的属性值；没有就是 0（`num_value` 的小数部分直接截断——本批没有小数的口径）。 */
    private int attrValue(String ownerType, String ownerId, String attrCode) {
        BigDecimal value = jdbc.query(
                "select num_value from public.t_attr_value"
                        + " where owner_type = ? and owner_id = ? and attr_code = ? and status = ?",
                rs -> rs.next() ? rs.getBigDecimal("num_value") : null,
                ownerType, ownerId, attrCode, "ENABLED");
        return value == null ? 0 : value.intValue();
    }

    // ==================== 回合边界回满 ====================
    //
    // 体力那半**不在这里**：唯一实现在 position/CharacterStaminaStore（of / deduct / refill，
    // Lead 裁定 Q2）。本类只保留**职业点**这一项——它不是体力，不归那个仓管。

    /**
     * 职业点上限 = `floor(max(0, 职业等级) / 10) + 1`（批次 121 用户口径修订；业务规则 §4.2 / Q-09）。
     *
     * <p>**入参取职业等级**（`T_CHARACTER.profession_level`，NULL / 负按 0 → 上限 1），不再用角色等级；
     * 唯一公式实现在 {@code CharacterCapService#professionCapOf}，本类只调用、不另写一份。
     * 天赋 / 物品修正本批仍恒 0，不参与公式。
     */
    private int professionCap(CharacterStats stats) {
        return Math.max(0, capService.professionCapOf(stats.professionLevel()));
    }

    // ==================== 装配 ====================

    /**
     * 参战者视图：`characterName` 从 `T_CHARACTER` 取、`combatStatus` 从
     * `T_CAMPAIGN_CHARACTER.combat_status` 取（都是**派生**，前端不许多请求一次自己 join）。
     */
    private List<BattleDtos.BattleParticipantView> participantViews(String battleId) {
        return jdbc.query(
                "select p.participant_id, p.battle_id, p.campaign_character_id, p.initiative_order,"
                        + " p.join_round, p.participant_status, p.left_round, p.created_at,"
                        + " c.character_name, cc.combat_status"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where p.battle_id = ?"
                        + " order by case when p.initiative_order is null then 1 else 0 end,"
                        + "   p.initiative_order, p.created_at, p.participant_id",
                (rs, rowNum) -> new BattleDtos.BattleParticipantView(
                        rs.getString("participant_id"), rs.getString("battle_id"),
                        rs.getString("campaign_character_id"), rs.getString("character_name"),
                        rs.getString("combat_status"),
                        rs.getObject("initiative_order", Integer.class),
                        rs.getObject("join_round", Integer.class),
                        // 历史行（契约 §38 之前）该列为 NULL：对调用方一律显示「在战」。
                        rs.getString("participant_status") == null
                                ? BattleParticipantStatuses.ACTIVE : rs.getString("participant_status"),
                        rs.getObject("left_round", Integer.class),
                        rs.getObject("created_at", LocalDateTime.class)),
                battleId);
    }

    /**
     * 先手用的参战者行：**有效属性**（契约 §38 起，契约 §38.6）。
     *
     * 先查基础属性行，再逐行叠加「已装备物品 `CHAR_ATTR` 修正 + 本场生效增益」——
     * 不在 JDBC 行回调里嵌套查询（同一连接上边读 ResultSet 边发新查询不可移植）。
     */
    private List<InitiativeRow> initiativeRows(String battleId) {
        List<InitiativeBaseRow> bases = jdbc.query(
                "select p.participant_id, p.campaign_character_id, p.created_at, cc.character_id,"
                        + " coalesce(c.agility, 0) as agility, coalesce(c.strength, 0) as strength,"
                        + " coalesce(c.constitution, 0) as constitution, coalesce(c.charm, 0) as charm,"
                        + " coalesce(c.spirit, 0) as spirit"
                        + " from public.t_battle_participant p"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where p.battle_id = ?",
                (rs, rowNum) -> new InitiativeBaseRow(
                        rs.getString("participant_id"), rs.getString("campaign_character_id"),
                        rs.getString("character_id"), rs.getObject("created_at", LocalDateTime.class),
                        rs.getInt("agility"), rs.getInt("strength"), rs.getInt("constitution"),
                        rs.getInt("charm"), rs.getInt("spirit")),
                battleId);
        List<InitiativeRow> rows = new ArrayList<>(bases.size());
        // （契约 §70.9）：先手也读有效属性，所以战役增减益同样计入——
        // 「只在战役内生效」对战斗内先手结算一样成立。battle_id → campaign_id 只查一次。
        String campaignId = campaignIdOfBattle(battleId);
        for (InitiativeBaseRow base : bases) {
            // （D106）：先手的基础五项取**生效卡面**（NPC 副本 / 玩家卡实际卡），与命中 / 伤害同源。
            CharacterStats effectiveBase = effectiveStats(base.campaignCharacterId(), base.characterId());
            int strength = effectiveBase == null ? base.strength() : effectiveBase.strength();
            int constitution = effectiveBase == null ? base.constitution() : effectiveBase.constitution();
            int spirit = effectiveBase == null ? base.spirit() : effectiveBase.spirit();
            int agility = effectiveBase == null ? base.agility() : effectiveBase.agility();
            int charm = effectiveBase == null ? base.charm() : effectiveBase.charm();
            EffectiveAttrs effective = effectiveAttrs(battleId, base.participantId(), base.characterId(),
                    strength, constitution, spirit, agility, charm,
                    new CampaignBuffScope(campaignId, base.campaignCharacterId()));
            rows.add(new InitiativeRow(base.participantId(), base.campaignCharacterId(), base.characterId(),
                    base.createdAt(), effective.agility(), effective.strength(), effective.constitution(),
                    effective.charm(), effective.spirit()));
        }
        return rows;
    }

    /** 一场战斗所属的战役（先手 / 有效属性并入要按它取战役增减益，契约 §70.9）。查不到返回 null。 */
    private String campaignIdOfBattle(String battleId) {
        List<String> ids = jdbc.query(
                "select campaign_id from public.t_battle where battle_id = ?",
                (rs, rowNum) -> rs.getString("campaign_id"), battleId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    // ==================== 角色事件的影响说明（D150 口径④） ====================

    /**
     * 伤害类行动的 **AFFECTED** 影响说明（中文、不含角色名、只带数字）。
     *
     * <p>命中：`受到 N 点伤害（生命 a → b）`；未命中：`未命中（生命 a → a）`。
     * 未命中时两列数字取<b>目标当前生命值</b>（"没打中"也是一条要留痕的事实，
     * 而不是"什么都没发生"——它解释了为什么这一回合没有掉血）。
     */
    private static String damageEffectText(boolean hit, Integer damageValue, Integer healthBefore,
                                           Integer healthAfter, Integer currentHealth) {
        if (hit) {
            int before = healthBefore == null ? 0 : healthBefore;
            int after = healthAfter == null ? 0 : healthAfter;
            int damage = damageValue == null ? 0 : damageValue;
            return "受到 " + damage + " 点伤害（生命 " + before + " → " + after + "）";
        }
        int hp = currentHealth == null ? 0 : currentHealth;
        return "未命中（生命 " + hp + " → " + hp + "）";
    }

    /** 治疗类行动的 **AFFECTED** 影响说明：有实际恢复就报「恢复 N 点生命」，否则只报前后值。 */
    private static String healEffectText(Integer healthBefore, Integer healthAfter) {
        int before = healthBefore == null ? 0 : healthBefore;
        int after = healthAfter == null ? 0 : healthAfter;
        int healed = after - before;
        return healed > 0
                ? "恢复 " + healed + " 点生命（生命 " + before + " → " + after + "）"
                : "生命值 " + before + " → " + after;
    }

    /**
     * 一次「使用物品」行动的记录点：`ACTOR` 只记一次（服务层的幂等保证：同一 action_id 只写一条），
     * 每个目标 ≠ 行动者再记 `AFFECTED`（治疗类影响说明见 {@link #healEffectText}）。
     *
     * <p>调用方在多目标循环里逐条行动记录行调它：ACTOR 那半由幂等吞掉，AFFECTED 那半逐目标成立
     * ——这就是"发起一次、波及多人"的形状。
     */
    private void recordItemUseEvents(CampaignActionEntity action, Integer healthBefore,
                                     Integer healthAfter, boolean firstRowOfBatch) {
        // 「ACTOR 一次」（用户口径④逐字）：多目标物品使用会写 N 条行动记录行，
        // 但"我用了这个物品"只是**一件事**——所以只有第一批那行记发起事件。
        if (firstRowOfBatch) {
            campaignCharacterEventService.recordActor(action, "使用物品");
        }
        String target = action.getTargetCampaignCharacterId();
        if (target == null || target.equals(action.getActorCampaignCharacterId())) {
            return;     // 自己给自己用：不是"被波及"，ACTOR 行的 counterpart 已经说清了对象
        }
        campaignCharacterEventService.recordAffected(action, target, healthBefore, healthAfter,
                healEffectText(healthBefore, healthAfter));
    }

    /**
     * 一次「施放技能」行动的记录点：`ACTOR` 一次；每个目标 ≠ 行动者记 `AFFECTED`。
     *
     * <p>影响说明分两支（用户口径④逐字点名的两种写法）：
     * <ul>
     *   <li>这次施放带了伤害（行动行有 `damageValue`）→ `受到 N 点伤害（生命 a → b）`；</li>
     *   <li>纯增益 / 纯状态 → `被施放技能（生命 a → b）`（前后值可能相同）。</li>
     * </ul>
     * 未命中（`isHit = 0`）按「未命中（生命 a → a）」写，与伤害路径同一份判定。
     */
    private void recordSkillCastEvents(CampaignActionEntity action, boolean firstRowOfBatch) {
        // 同 itemUse：「我放了这个技能」是一件事，多目标也只记一条发起事件。
        if (firstRowOfBatch) {
            campaignCharacterEventService.recordActor(action, "施放技能");
        }
        String target = action.getTargetCampaignCharacterId();
        if (target == null || target.equals(action.getActorCampaignCharacterId())) {
            return;
        }
        Integer before = action.getHealthBefore();
        Integer after = action.getHealthAfter();
        String text;
        if (action.getIsHit() != null && action.getIsHit() == 0) {
            text = damageEffectText(false, null, before, after, before);
        } else if (action.getDamageValue() != null) {
            text = damageEffectText(true, action.getDamageValue(), before, after, after);
        } else {
            text = "被施放技能（生命 " + (before == null ? 0 : before)
                    + " → " + (after == null ? 0 : after) + "）";
        }
        campaignCharacterEventService.recordAffected(action, target, before, after, text);
    }

    /**
     * 一次伤害行动的记录点：记 `ACTOR`（发起），目标 ≠ 行动者时再记 `AFFECTED`（被波及）。
     *
     * <p>「目标 ≠ 行动者」来自用户口径④的逐条说明：自己打自己 / 自身增益不写第二条——
     * 那不是"被谁波及"，而第一行的 `counterpart` 已经说清了对象是自己。
     */
    private void recordDamageEvents(CampaignActionEntity action, String actorText, boolean hit,
                                    Integer damageValue, Integer healthBefore, Integer healthAfter,
                                    Integer currentHealth) {
        campaignCharacterEventService.recordActor(action, actorText);
        String target = action.getTargetCampaignCharacterId();
        if (target == null || target.equals(action.getActorCampaignCharacterId())) {
            return;
        }
        campaignCharacterEventService.recordAffected(action, target, healthBefore, healthAfter,
                damageEffectText(hit, damageValue, healthBefore, healthAfter, currentHealth));
    }

    private CampaignActionEntity newAction(BattleEntity battle, String actionType,
                                           ParticipantRef actor, LocalDateTime now) {
        CampaignActionEntity action = new CampaignActionEntity();
        action.setActionId(UserService.newId());
        action.setCampaignId(battle.getCampaignId());
        action.setRoundNo(battle.getRoundNo() == null ? 1 : battle.getRoundNo());
        action.setBattleId(battle.getBattleId());
        action.setActionType(actionType);
        action.setActorCampaignCharacterId(actor.campaignCharacterId());
        action.setCreatedAt(now);
        action.setUpdatedAt(now);
        return action;
    }

    /** 列可能为空（建卡时数值列恒为空）→ 按 0 参与计算。 */
    private static int nz(java.sql.ResultSet rs, String column) {
        try {
            return rs.getInt(column);
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("读取列 " + column + " 失败", ex);
        }
    }

    // ==================== 内部取值对象 ====================

    /**
     * 战役引用（读账号 / 剧本 / 状态 / 进度章节）。
     *
     * 契约 §64 追加 `status` / `currentChapterNo`：跨章换位要先判「战役是不是进行中」（`40902`）
     * 与「目标章有没有推进到」（`40952`），这两个值本来就在同一行上，不再多查一次。
     */
    private record CampaignRef(String campaignId, String shopId, String scenarioId,
                               String status, Integer currentChapterNo) {
    }

    /** 战役层回合候选（契约 §57.3）：战役角色卡 + 可战斗状态 + 行动顺序。 */
    private record CampaignActorRow(String campaignCharacterId, String characterId,
                                    String combatStatus, Integer turnOrder) {
    }

    /**
     * 行动排序范围的解析输入（契约 §118 / 批次 125）：本战役剧本 + 当前进度章节号。
     *
     * 「已解锁章节」= `chapter_no <= currentChapterNo` 且图属于本剧本；两个值同一条查询取出，
     * 不为此多查一次战役行（调用方 `campaignActors` 每回合都会走这条）。
     */
    private record CampaignTurnScope(String scenarioId, int currentChapterNo) {
    }

    /**
     * 无战斗动作的上下文（契约 §57.4 / 批次 85 §82）：战役 + 回合 + **当前行动者所在地图**（回退进度章节）+ 战役种子。
     */
    private record CampaignActionContext(String campaignId, int roundNo, String mapId, Integer seed) {
    }

    private record CampaignCharacterRef(String campaignCharacterId, String campaignId, String characterId,
                                        String status, String combatStatus, Integer turnOrder) {
    }

    /**
     * 参战者引用：身份 + 战役内战斗状态 + 参战状态 + 加入回合（契约 §38 起后两项用于
     * `40935` / `40936` 判定；历史行 `participantStatus` / `joinRound` 为 `NULL`）。
     *
     * （契约 §54.3）加 `initiativeOrder`：回合引擎按它升序找「当前行动者」；
     * `null` = 先手尚未结算（该参战者不参与"当前"判定）。
     */
    private record ParticipantRef(String participantId, String campaignCharacterId, String characterId,
                                  String combatStatus, String participantStatus, Integer joinRound,
                                  Integer initiativeOrder) {
    }

    /**
     * 胜负判定 / 经验结算用的花名册行（`characterKind` 分方；`level` 参与经验公式；
     * `participantStatus` 过滤已退出者）。经验值不在这里——写入与升级归 {@link CharacterProgressService}。
     */
    private record RosterRow(String participantId, String campaignCharacterId, String characterId,
                             String characterName, String characterKind, String combatStatus,
                             String participantStatus, Integer level) {
    }

    private record MapRef(String mapId, String chapterId, int rowCount, int colCount) {
    }

    private record CellRef(String mapCellId, int passable, int moveCost, int rowNo, int colNo) {
    }

    private record PositionRef(int rowNo, int colNo) {
    }

    /** 跨章换位的「旧位置」（契约 §64.3 第 4 步：`from_row_no` / `from_col_no`）。 */
    private record TransferOriginRow(String mapId, Integer rowNo, Integer colNo, String mapBuildingId) {
    }

    /**
     * 跨章换位的目标格地形（契约 §64.3 #8）。
     *
     * `buildingId` 非空 = 这一格是**完好落位的非废墟物化格**（契约 §16 的"建筑格"口径），
     * 那种格只有在出入口或"人已经在这栋楼里"时才允许站上去（否则 `40909`）。
     */
    private record TransferCell(int passable, String buildingId, boolean entrance) {
    }

    /**
     * 角色的公式输入。数值空值**读出时已归一成 0**（批次 95 / 契约 §88.2：空值一律按 0，
     * 「未初始化」与「显式 0」不再区分），所以 `level` 不会因为没初始化而变出别的等级。
     */
    private record CharacterStats(Integer level, Integer professionLevel, int strength, int constitution,
                                  int spirit, int agility, int charm, Integer healthPoint) {
    }

    /** 一次命中判定的结果：命中值 / 1d20 骰值 / 是否命中（技能伤害与武器伤害共用，见 {@link #resolveHit}）。 */
    private record HitResult(int hitValue, int hitRoll, boolean hit) {
    }

    /**
     * 武器伤害选中的武器：定义 ID（写 `T_BATTLE_ACTION.item_id`）+ 归一化后的武器修正
     * + 攻击距离（契约 §59）。
     * 空手用一个 `itemId = null`、修正 0、**攻击距离 1** 的常量表示（不是"没选"，而是"选了空手"）。
     */
    private record WeaponRef(String itemId, int damage, int attackRange) {

        static final WeaponRef EMPTY_HAND = new WeaponRef(null, 0, 1);
    }

    /** 一条持有行 + 它引用的物品定义（武器伤害校验用；定义缺失时后四列为 NULL）。 */
    private record WeaponRow(String characterId, String itemId, String equipSlot, String status,
                             String itemType, String itemStatus, Integer weaponDamage,
                             Integer attackRange) {
    }

    /**
     * 有效属性：角色卡有效属性（基础 + 天赋 + 被动技能 + 物品，§40.4 第 2–4 条）
     * + 本场生效增益（§40.4 第 6 条）+ 本战役 ATTR 增减益（契约 §70.9）。
     * 常驻三路来自 {@link EffectiveAttributeService}。
     */
    private record EffectiveAttrs(int strength, int constitution, int spirit, int agility, int charm) {
    }

    /**
     * 「哪一份战役增减益要计入有效属性」（契约 §70.9）：`campaign_id` + 战役角色卡 id。
     *
     * 两个值都**可空**（战斗可能还没落到战役上 / 参战者行缺角色卡）：为空时
     * {@link #campaignBuffAttrBonus} 直接返回 0，不让脏数据把一次命中结算打成 500。
     */
    private record CampaignBuffScope(String campaignId, String campaignCharacterId) {
    }

    /**
     * 本战役该角色身上的 ATTR 增减益之和（五项一次算完）。
     *
     * 单独一个 record 而不是在 {@link #campaignBuffAttrBonus} 里逐项查：一次行动要对攻守双方各算一次，
     * 逐项查会把一次结算放大成 10 次往返。{@link #NONE} 给「没有战役上下文」的路径用。
     */
    private record CampaignBuffAttrBonus(int strength, int constitution, int spirit, int agility, int charm) {

        static final CampaignBuffAttrBonus NONE = new CampaignBuffAttrBonus(0, 0, 0, 0, 0);
    }

    /** 一次 `group by attr_code` 的求和行（`attr_code` 可空：脏数据行按不并入处理）。 */
    private record AttrSum(String attrCode, int value) {
    }

    /** 先手基础行（未经有效属性叠加），见 {@link #initiativeRows}。 */
    private record InitiativeBaseRow(String participantId, String campaignCharacterId, String characterId,
                                     LocalDateTime createdAt, int agility, int strength, int constitution,
                                     int charm, int spirit) {
    }

    /** 先手比较用：参与者的身份 + **有效**五项属性（角色卡缺失时属性按 0）。 */
    private record InitiativeRow(String participantId, String campaignCharacterId, String characterId,
                                 LocalDateTime createdAt, int agility, int strength, int constitution,
                                 int charm, int spirit) {
    }

    /**
     * 战役级先手基础行（契约 §1.2）：战役角色卡 + 角色卡名字 + `T_CHARACTER` 五列基础值
     * （未叠常驻修正），见 {@link #campaignInitiativeRows}。
     */
    private record CampaignInitiativeBaseRow(String campaignCharacterId, String characterId,
                                             String characterName, LocalDateTime createdAt,
                                             int agility, int strength, int constitution,
                                             int charm, int spirit) {
    }

    /** 战役级先手比较用：战役角色卡 + **有效**五项属性（基础 + 常驻修正；无战斗增益）。 */
    private record CampaignInitiativeRow(String campaignCharacterId, String characterId,
                                         String characterName, LocalDateTime createdAt,
                                         int agility, int strength, int constitution,
                                         int charm, int spirit) {
    }

    /**
     * 技能基础伤害（契约 §107）：读 `T_SKILL.damage_value`，`NULL` / 缺列按 **0** 读。
     *
     * 在 `SKILL_DAMAGE` 的伤害公式里替换原先恒为 0 的「技能自身基础伤害」；
     * （批次 118 起）`SKILL_CAST` 在 `damage_value > 0` 时也用同一公式结算伤害，读的就是这一列。
     */
    private int skillBaseDamage(String skillId) {
        List<Integer> values = jdbc.query(
                "select damage_value from public.t_skill where skill_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class), skillId);
        if (values.isEmpty() || values.get(0) == null) {
            return 0;
        }
        return values.get(0);
    }

    /**
     * 一格的五项加成；没有就是全 0。
     *
     * 目标端的「减免」是**两项同向相加**（契约 §52.4）：
     * `DAMAGE_REDUCTION + DEFENSE`，统一从 {@link #targetReduction()} 读——
     * 两种伤害行动（`SKILL_DAMAGE` / `WEAPON_DAMAGE`）都只走这一个入口，不各写一遍加法。
     */
    private record CellBonus(int hit, int damage, int dodge, int damageReduction, int defense) {

        static final CellBonus NONE = new CellBonus(0, 0, 0, 0, 0);

        /** 目标减免合计 = `DAMAGE_REDUCTION + DEFENSE`（§52.4；不做百分比 / 不做上下限）。 */
        int targetReduction() {
            return damageReduction + defense;
        }
    }

    // ==================== 随机种子 ====================

    /**
     * `randomSeed` 可选：不传由服务端生成；**不是整数 → `40000`**（§16.5）。
     *
     * 声明成 `Object` 才能亲手判类型（见 {@code BattleDtos.CreateBattleRequest} 的注释）。
     */
    private Integer resolveSeed(Object raw) {
        if (raw == null) {
            return ThreadLocalRandom.current().nextInt();
        }
        if (raw instanceof Integer value) {
            return value;
        }
        if (raw instanceof Long value) {
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw new BizException(ErrorCode.PARAM_INVALID, "randomSeed 超出整型范围");
            }
            return value.intValue();
        }
        if (raw instanceof Short value) {
            return value.intValue();
        }
        if (raw instanceof Byte value) {
            return value.intValue();
        }
        throw new BizException(ErrorCode.PARAM_INVALID, "randomSeed 必须是整数");
    }
}

