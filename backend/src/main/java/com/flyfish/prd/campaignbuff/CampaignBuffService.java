package com.flyfish.prd.campaignbuff;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.buff.BuffDtos;
import com.flyfish.prd.buff.BuffEffectTargets;
import com.flyfish.prd.buff.BuffEntity;
import com.flyfish.prd.buff.BuffService;
import com.flyfish.prd.campaign.CampaignCharacterEntity;
import com.flyfish.prd.campaign.CampaignCharacterRepository;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignEntity;
import com.flyfish.prd.campaign.CampaignRepository;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 战役增减益实例的施加 / 列表 / 移除（契约 §70.7；业务规则 §28 R2 / R4）。
 *
 * ## 这个服务与「定义」和「管理器」的分工
 *
 * | 谁 | 管什么 |
 * |---|---|
 * | {@code buff.BuffService} | 定义层（`T_BUFF` / `T_BUFF_EFFECT`）：长什么样、谁能维护、怎么读效果行 |
 * | {@link MapCellBuffManager} | 地图格模板的物化与回合递减（契约 §70.8 的唯一实现） |
 * | 本类 | **挂在角色身上的实例行**：施加 / 列表 / 移除，以及施加那一下的**即时结算** |
 *
 * 三者都只引用定义，不复制定义：实例行只存 `buff_id` 与剩余回合，效果在**读取时**按定义展开
 * （契约 §70.7 第 3 条），所以改了定义的效果，未到期的实例立刻跟着变——这正是「只向前生效」。
 *
 * ## 两类效果语义（业务规则 §28 R2），混不得
 *
 * - **即时结算**（生命值 / 精神值 / 体力点 / 心灵点 / 职业点）：施加那一刻直接改角色卡当前值，
 *   **封顶且不低于 0**，**到期不回滚**（等于伤害 / 治疗）；
 * - **属性类**（`ATTR`）：**不落列**，只在有效属性里并入（{@code BattleService} 那一侧，契约 §70.9）。
 *
 * ## 生命值归 0 → 该角色的增减益全部删除（业务规则 §32 R2 / 契约 §75.4 第 1 条）
 *
 * {@link #clearCharacterBuffs} 是这条规则的**唯一实现**：只删 `target_type = CHARACTER`
 * 且 `target_id = campaignCharacterId` 的实例行，定义行与格子级实例行都不动；
 * **战斗内五属性增益不在此列**（`T_BATTLE_BUFF` 已随战斗功能删除，D168）。
 *
 * 归 0 的两个来源都在本类之外/之内各一处：{@code BattleService} 的三条伤害路径，
 * 以及本类的即时结算（结算 → 挂载 → 按结算后的生命判定 → 删除，所以「把生命打到 0 的那一条」也删）。
 *
 * ## 鬼魂态目标不能靠增减益加血（业务规则 §32 R4）
 *
 * 即时结算的**生命增量为正**时，若目标处于鬼魂态（生效生命值 ≤ 0）则生命增量不生效——
 * 增减益不是技能 / 物品，一律不能复活（其它数值增量照常）。见 {@link #settleInstantEffects}。
 *
 * ## 依赖方向
 *
 * 只依赖 `buff` / `campaign` 包的**仓储**与 `campaignsnapshot` 包的镜像读 / 写口
 * （{@code CampaignSnapshotReader} / {@code CampaignSnapshotManager}），**不依赖 `CampaignService`**：
 * 那个服务要调用 {@link MapCellBuffManager} 做物化，本类若反过来注入它会成环。归属判定按
 * `CampaignService#requireOwned` 的**同一判法**在这里就地写一次（`shop_id` 相等），
 * 理由与 `CampaignService#isActiveMember` 的包内可见同构：判法是两句比较，没有可漂移的细节。
 * 可见性（列表端点的"能看什么"）不在本类重复实现——由 `CampaignService#requireVisibleCampaign`
 * 在控制器侧先判，本类只接 `campaignId`。
 *
 * ## D95 双轨（数值读 / 写必须同一张表）
 *
 * 即时结算的**读**走 {@code CampaignSnapshotReader#statsOf}（NPC→副本、玩家→实际卡），
 * **写**走 {@code CampaignSnapshotManager#writeInstantPoints}（同一分流规则）。
 * 批次 77 修复前读侧直接读 {@code T_CHARACTER}，与 NPC 的写侧（副本表）不是同一张表，
 * 会把副本体力 / 其它点数打回实际卡值——见 `MovementManagerFlowTest` 第 10~11 条回归。
 */
@Service
public class CampaignBuffService {

    /** 持续回合取值范围（契约 §70.7 第 5 条，与 `T_BUFF.duration_rounds` 同一区间）。 */
    private static final int MIN_DURATION_ROUNDS = 1;
    private static final int MAX_DURATION_ROUNDS = 99;

    /**
     * **无限回合哨兵值**（契约 §78.1 / 业务规则 §35 R8）：`remaining_rounds = -1`
     * = 永不递减、永不删除（被动技能作用于自身的增减益）。
     *
     * 管理器侧对外暴露的同值常量是 {@code CampaignBuffManager.PERMANENT_ROUNDS}；
     * 值的**唯一真源在这里**（本类持有实例行的读写口径），管理器只是转引。
     */
    static final int PERMANENT_ROUNDS = -1;

    /** `T_CAMPAIGN_CHARACTER` 的「在用」（施加目标必须是它，契约 §70.7 判序第 3 条）。 */
    private static final String CAMPAIGN_CHARACTER_ACTIVE = CampaignCharacterStatuses.ACTIVE;

    private final CampaignBuffRepository campaignBuffRepository;
    private final CampaignRepository campaignRepository;
    private final CampaignCharacterRepository campaignCharacterRepository;
    private final BuffService buffService;
    /** 本类自己的读 SQL（派生名 / 格子标签 / UNFIGHTABLE 置位）；**数值列的读写不走这里**（见下两个字段）。 */
    private final JdbcTemplate jdbc;
    /**
     * （D95 双轨）数值双轨的**唯一写分流点**（应用层校验第 86 条）：即时结算按
     * 「NPC 副本 / 玩家实际卡」落列。只调用，不改镜像包；campaignbuff → campaignsnapshot 单向。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager;
    /**
     * （D95 双轨）**生效卡面的唯一读口**：即时结算的「当前值」必须从这里读——NPC 读副本、
     * 玩家卡读实际卡。
     *
     * ⚠️ 批次 77 修复（P1）：修复前这里直接读 {@code T_CHARACTER} 的实际卡，而写侧对 NPC 写副本，
     * 读 / 写不是同一张表。后果有两个：① 副本体力被实际卡值覆盖（移动扣掉的体力"退回"）；
     * ② 副本里**与本增减益无关的列**被一起打回实际卡值（可把战役内伤害洗掉、把 0 血"回血"）。
     * 同一条读法也只有一份实现，不在这里另写 join。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader;
    /**
     * **同一事务里多次即时结算的读一致性**（批次 81 实现期修复，见 {@link #refreshActualCard}）：
     * ACTUAL 分支的数值列写走 JDBC，而读走 JPA 实体；不刷新就会读到结算前的旧值，
     * 让「逐行结算」变成「只有最后一行生效」。只做 refresh 读，不在这里写任何数值列。
     */
    private final jakarta.persistence.EntityManager entityManager;
    /**
     * （D162，契约 §132）：固定物建筑的类别判定——增减益是否对它生效、能否复活它。
     * 依赖方向单向：它只依赖 JdbcTemplate，不依赖本类。
     */
    private final com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport;
    /**
     * （批次 159 / 契约 §149.3）战役镜像只读口：格增减益的「第 X 行第 Y 列」标签按镜像格取，
     * 不回查 {@code T_MAP_CELL}。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror;

    public CampaignBuffService(CampaignBuffRepository campaignBuffRepository,
                               CampaignRepository campaignRepository,
                               CampaignCharacterRepository campaignCharacterRepository,
                               BuffService buffService,
                               JdbcTemplate jdbc,
                               com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager,
                               com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader,
                               jakarta.persistence.EntityManager entityManager,
                               com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport,
                               com.flyfish.prd.campaignsnapshot.CampaignMirrorReader mirror) {
        this.campaignBuffRepository = campaignBuffRepository;
        this.campaignRepository = campaignRepository;
        this.campaignCharacterRepository = campaignCharacterRepository;
        this.buffService = buffService;
        this.jdbc = jdbc;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.campaignSnapshotReader = campaignSnapshotReader;
        this.entityManager = entityManager;
        this.fixedBuildingSupport = fixedBuildingSupport;
        this.mirror = mirror;
    }

    /**
     * （D162，契约 §132）：**增减益能否对固定物建筑生效**由 {@code T_BUFF.affect_building} 决定，
     * 缺省 0 = 不能（用户 2026-11-30 拍板「加布尔列，缺省 0，不可对建筑生效」）。
     *
     * <p>判在「定义已取到、目标已确认在用」之后：本条只补类别维度的适用性，不动既有判序。
     */
    private void requireApplicableToTarget(String campaignCharacterId, BuffEntity buff) {
        if (!fixedBuildingSupport.isFixedBuildingCampaignCharacter(campaignCharacterId)) {
            return;     // 非固定物建筑：本闸门不适用（既有行为一字不变）
        }
        if (!applicableToTarget(campaignCharacterId, buff)) {
            throw new BizException(ErrorCode.BUFF_NOT_APPLICABLE_TO_BUILDING);   // 40968
        }
    }

    /** 适用性判定本身（手动施加抛 40968，触发 / 技能 / 物品挂载静默跳过）。 */
    private boolean applicableToTarget(String campaignCharacterId, BuffEntity buff) {
        if (!fixedBuildingSupport.isFixedBuildingCampaignCharacter(campaignCharacterId)) {
            return true;     // 非固定物建筑：本闸门不适用（既有行为一字不变）
        }
        Integer affectBuilding = buff.getAffectBuilding();
        return affectBuilding != null && affectBuilding == 1;
    }

    // ---------- 读 ----------

    /**
     * 本战役全部实例行（契约 §70.7 第 1 行）。`targetType` 非空时只出该类（`MAP_CELL` / `CHARACTER`）。
     *
     * 排序口径契约没写死，这里按「目标类型 → 目标 id → 增减益 id」升序：
     * 结果**确定可重放**（与全库其它列表一致），前端按 `targetLabel` 分组时也不会因为
     * 数据库返回顺序不同而跳来跳去。
     *
     * 三列都显式写了 `Comparator.<String>naturalOrder()` 的类型参数：`nullsLast` 与 `comparing`
     * 叠在一起时 javac 推不出 `naturalOrder()` 的元素类型（`Object` 与 `String` 都能满足），
     * 不写类型参数会编译失败。`nullsLast` 本身是必要的——这三列在表里都可空（无外键）。
     */
    @Transactional(readOnly = true)
    public List<CampaignBuffDtos.CampaignBuffView> list(String campaignId, String targetType) {
        List<CampaignBuffEntity> rows = (targetType == null || targetType.isBlank())
                ? campaignBuffRepository.findByCampaignId(campaignId)
                : campaignBuffRepository.findByCampaignIdAndTargetType(campaignId, targetType);
        List<CampaignBuffEntity> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator
                .comparing(CampaignBuffEntity::getTargetType,
                        Comparator.<String>nullsLast(Comparator.<String>naturalOrder()))
                .thenComparing(CampaignBuffEntity::getTargetId,
                        Comparator.<String>nullsLast(Comparator.<String>naturalOrder()))
                .thenComparing(CampaignBuffEntity::getBuffId,
                        Comparator.<String>nullsLast(Comparator.<String>naturalOrder())));
        return viewsOf(sorted);
    }

    // ---------- 施加 ----------

    /**
     * 施加增减益到角色（契约 §70.7）。判序**就是优先级**，改顺序会让测试与前端提示一起偏：
     *
     * 1. 战役不存在 / 已结束（状态不在 `PREPARING` / `ONGOING`）→ `40411`；
     * 2. 不是该战役店家（含非归属管理员）→ `40411`（沿 `CampaignService#requireOwned` 判法）；
     * 3. `campaignCharacterId` 不属于该战役 / 不是 `ACTIVE` → `40414`；
     * 4. 增减益不存在 → `40432`；停用 → `40000`；
     * 5. `durationRounds` 1..99（缺省取定义值）→ 否则 `40000`。
     *
     * 判完之后是两件事，顺序也有讲究：
     *
     * - **即时结算**（改角色卡五列 + 生命 ≤ 0 置不可战斗）；
     * - **实例行 upsert**（已存在则只刷新 `remaining_rounds`，不新增行）。
     *
     * 即使实例行已存在，即时结算**也每次都算**（契约 §70.7 行为第 4 条 / §70.14 第 1 条：
     * 这是本批取的口径，不是遗漏——要改成「只刷新不结算」只需删掉下面的一次调用）。
     */
    @Transactional
    public CampaignBuffDtos.CampaignBuffView apply(String campaignId, String shopId,
                                                   CampaignBuffDtos.ApplyBuffRequest request) {
        if (request == null) {
            // 整个 body 缺失：框架层一般已由 HttpMessageNotReadableException → 40000 兜住，
            // 走到这里只可能是内部调用显式传 null。仍按参数错拒绝，别让它变成 500。
            throw new BizException(ErrorCode.PARAM_INVALID, "请求体必填");
        }
        CampaignEntity campaign = requireOngoingCampaign(campaignId, shopId);          // 40411 ×2
        CampaignCharacterEntity target = requireActiveCampaignCharacter(
                campaign.getCampaignId(), request.campaignCharacterId());              // 40414

        String buffId = request.buffId();
        BuffEntity buff = buffService.requireEnabled(buffId);                          // 40432 / 40000
        requireApplicableToTarget(target.getCampaignCharacterId(), buff);               // 40968（D162）
        int remainingRounds = resolveDurationRounds(request.durationRounds(), buff);   // 40000

        // ---- 即时结算 + 实例行 upsert：与「移动触发」共用同一份实现（settleAndUpsert）----
        return settleAndUpsert(campaignId, target.getCampaignCharacterId(), target.getCharacterId(),
                buffId, remainingRounds);
    }

    /**
     * **移动管理器触发的挂载入口**（批次 77 / D97 契约 §1 第 2 小条）。
     *
     * 与 {@link #apply} 的差别**只有"不做哪些检查"**：
     *
     * - 不判店家归属 / 战役状态 / 定义启停——移动触发不是店家手动施加，触发源是**已物化的格实例**
     *   （定义停用了，已存在的实例仍要照原回合数走完，§70.4 第 6 条）；
     * - 不校验 `durationRounds` 区间——持续回合取**格实例的 `remainingRounds`**（契约 §1 第 2 小条），
     *   不是调用方自由填的值。
     *
     * 共同的部分**复用同一份实现** {@link #settleAndUpsert}：即时结算（每次触发都结算，§70.14 第 1 条）
     * + §28 R4 的 upsert（同一角色同一增减益恒一行、刷新而不是新增）。
     *
     * 定义行缺失（脏数据）→ 返回 `null` 由调用方跳过（不 500）；战役角色卡在本战役里不存在 → 同样 `null`
     * （移动者是刚校验过的行动者，走到这里还缺属于数据被改坏，但格触发不该把整次移动打成 500）。
     *
     * `remainingRounds` 为 `null` / ≤ 0（历史脏行）时按 **1** 读：与模板物化的空值兜底同一口径，
     * 也避免挂上一条"一插就到期"的行。
     *
     * @return 刷新 / 新建后的实例视图；定义缺失或目标卡不存在时 `null`
     */
    @Transactional
    public CampaignBuffDtos.CampaignBuffView applyFromMove(String campaignId, String campaignCharacterId,
                                                           String buffId, Integer remainingRounds) {
        if (campaignId == null || campaignCharacterId == null || buffId == null || buffId.isBlank()) {
            return null;
        }
        BuffEntity moveBuff = buffService.findOrNull(buffId);
        if (moveBuff == null) {
            return null;   // 定义行缺失的脏数据：跳过该条，不 500（契约 §1 第 2 小条）
        }
        CampaignCharacterEntity target = campaignCharacterRepository
                .findInCampaign(campaignId, campaignCharacterId)
                .orElse(null);
        if (target == null) {
            return null;   // 不是本战役的角色卡：不挂（也是"不加检查"口径下的安全兜底）
        }
        // （D162，契约 §132）：定义没开「可对固定物建筑生效」→ 触发式挂载直接跳过（不 500）。
        if (!applicableToTarget(campaignCharacterId, moveBuff)) {
            return null;
        }
        int rounds = (remainingRounds == null || remainingRounds <= 0) ? 1 : remainingRounds;
        return settleAndUpsert(campaignId, target.getCampaignCharacterId(), target.getCharacterId(),
                buffId, rounds);
    }

    // ---------- 增减益管理器专用入口（契约 §78.3；本类不重复实现即时结算 / upsert） ----------

    /**
     * **按技能 / 物品的增减益定义行挂载到角色**（契约 §78.3，{@link CampaignBuffManager} 的唯一落库口）。
     *
     * 与 {@link #apply} 的差别**只有"不做哪些检查"**：不判店家归属 / 战役状态 / 定义启停 /
     * `durationRounds` 区间——调用方（管理器）已经按定义行算好了对象与回合数；
     * 剩下的判据只有两条：「目标卡属于本战役」与「定义行存在」（脏数据 → 静默跳过，不 500）。
     *
     * 落库语义与 {@link #settleAndUpsert} **同一份**（§28 R4 upsert：同目标同增减益恒一行，
     * 重复 = 刷新剩余回合，不新增、不叠层）：
     *
     * - `settleNow = true`（规则 4 / 10）：先做一次 §70.7 即时结算，再 upsert；
     * - `settleNow = false`（规则 3 / 5 / 9 / 11 / 12）：**只挂不结算**；
     * - **`-1` 不被有限值降级**（契约 §78.1 / 业务规则 §35 R8）：已有行是 `-1` 时，
     *   这次有限回合只刷新 `updated_at`，剩余回合保持 `-1`（无限）；
     * - 结算后生命 ≤ 0 → 同事务清空该角色的全部角色级实例行（§32 R2，与 `settleAndUpsert` 同序）。
     *
     * @param rounds 定义行给的作用回合数；`-1` = 无限（仅被动技能自身行），有限值归一到 1~99
     */
    @Transactional
    public void applyCharacterFromDefinition(String campaignId, String campaignCharacterId,
                                             String buffId, int rounds, boolean settleNow) {
        if (campaignId == null || campaignId.isBlank()
                || campaignCharacterId == null || campaignCharacterId.isBlank()
                || buffId == null || buffId.isBlank()) {
            return;   // 内部调用方都握着这三个 id；缺一律视为无事可做，不制造第二套错误码
        }
        CampaignCharacterEntity target = campaignCharacterRepository
                .findInCampaign(campaignId, campaignCharacterId)
                .orElse(null);
        BuffEntity definition = buffService.findOrNull(buffId);
        if (target == null || definition == null) {
            return;   // 目标卡不属于本战役 / 定义行缺失（脏数据）：跳过该条，不 500
        }
        // （D162，契约 §132）：定义没开「可对固定物建筑生效」→ 技能 / 物品的挂载直接跳过。
        if (!applicableToTarget(campaignCharacterId, definition)) {
            return;
        }
        int effectiveRounds = normalizeDefinitionRounds(rounds);
        boolean ghostAfterSettle = false;
        if (settleNow) {
            ghostAfterSettle = settleInstantEffects(target.getCharacterId(), campaignCharacterId, buffId);
        }
        upsertInstance(campaignId, CampaignBuffTypes.CHARACTER, campaignCharacterId,
                buffId, effectiveRounds);
        if (ghostAfterSettle) {
            clearCharacterBuffs(campaignId, campaignCharacterId);
        }
    }

    /**
     * **按技能 / 物品的增减益定义行挂载到地图格**（契约 §78.3，规则 6 / 12 的格半边）。
     *
     * 写 `target_type = MAP_CELL` 的实例行（upsert），**不结算**：格实例的即时效果仍只在
     * 角色移动进入时按 §31 R3 结算（批次 77 口径），管理器不在这里另开一条结算路径。
     *
     * @param rounds 定义行给的作用回合数；有限值归一到 1~99（格实例没有「无限」口径）
     */
    @Transactional
    public void applyCellFromDefinition(String campaignId, String mapCellId, String buffId, int rounds) {
        if (campaignId == null || campaignId.isBlank()
                || mapCellId == null || mapCellId.isBlank()
                || buffId == null || buffId.isBlank()) {
            return;
        }
        if (buffService.findOrNull(buffId) == null) {
            return;   // 定义行缺失（脏数据）：跳过该条，不 500
        }
        upsertInstance(campaignId, CampaignBuffTypes.MAP_CELL, mapCellId, buffId,
                normalizeDefinitionRounds(rounds));
    }

    /**
     * **结算某角色身上的全部角色级实例行**（契约 §78.3 / 业务规则 §35 R4：角色回合开始）。
     *
     * - 只取 `target_type = CHARACTER` 且 `target_id = campaignCharacterId` 的本战役行
     *   （地图格实例**不参与**：它们只在移动进入时结算，§31 R3）；
     * - 逐行调用既有 {@link #settleInstantEffects}（**唯一即时结算实现**），
     *   排序按 `buffId` 升序（确定性，可重放）；
     * - 任意一行结算后生命 ≤ 0 → 置 `UNFIGHTABLE`（`settleInstantEffects` 内做）并在同一事务
     *   {@link #clearCharacterBuffs} 清空（§32 R2），后面的行已不存在，直接返回。
     *
     * 幂等性：没有行 / 只有 ATTR 类行时什么都不写（ATTR 不「结算」，只在有效属性里并入）。
     */
    @Transactional
    public void settleAllCharacterBuffs(String campaignId, String campaignCharacterId) {
        if (campaignId == null || campaignId.isBlank()
                || campaignCharacterId == null || campaignCharacterId.isBlank()) {
            return;
        }
        CampaignCharacterEntity target = campaignCharacterRepository
                .findInCampaign(campaignId, campaignCharacterId)
                .orElse(null);
        if (target == null) {
            return;
        }
        List<CampaignBuffEntity> rows = new ArrayList<>(campaignBuffRepository
                .findByCampaignIdAndTargetTypeAndTargetIdIn(
                        campaignId, CampaignBuffTypes.CHARACTER, List.of(campaignCharacterId)));
        rows.sort(Comparator.comparing(CampaignBuffEntity::getBuffId,
                Comparator.<String>nullsLast(Comparator.<String>naturalOrder())));
        for (CampaignBuffEntity row : rows) {
            if (row.getBuffId() == null || row.getBuffId().isBlank()) {
                continue;
            }
            boolean ghost = settleInstantEffects(target.getCharacterId(), campaignCharacterId,
                    row.getBuffId());
            if (ghost) {
                clearCharacterBuffs(campaignId, campaignCharacterId);
                return;
            }
        }
    }

    /**
     * 施加的**共同落库段**（契约 §70.7 行为第 1–4 条）：即时结算 + §28 R4 upsert。
     *
     * 两个入口共用：{@link #apply}（店家手动施加，前面有一整套权限 / 判序）与
     * {@link #applyFromMove}（移动触发，前面只有"定义存在"这一关）。抽出来是为了让
     * 「即时结算每次都算」「同目标恒一行」这两条**只有一份实现**，不会因为多一个入口而漂移。
     */
    private CampaignBuffDtos.CampaignBuffView settleAndUpsert(String campaignId, String campaignCharacterId,
                                                              String characterId, String buffId,
                                                              int remainingRounds) {
        // ---- 1. 即时结算（每次都算；到期不回滚，业务规则 §28 R2）----
        boolean ghostAfterSettle = settleInstantEffects(characterId, campaignCharacterId, buffId);

        // ---- 2. 实例行 upsert（同一角色同一增减益恒一份，业务规则 §28 R4）----
        CampaignBuffEntity row = upsertInstance(campaignId, CampaignBuffTypes.CHARACTER,
                campaignCharacterId, buffId, remainingRounds);

        // ---- 3. 结算后已归 0 → 删掉该角色的**全部**角色级实例行（业务规则 §32 R2）----
        // 顺序是判据（契约 §75.4 第 1 条）：先结算、再挂载、**最后**按结算后的生命判定，
        // 所以「把生命打到 0 的那一条」也在删除范围内。清完之后返回的视图仍是这一行
        // （响应回执描述的是「这次施加发生了」，前端列表刷新时才看不到它）——
        // 不为这个状态单造一个「已失效」码值，R4 的行语义（挂上 / 删掉）保持不变。
        if (ghostAfterSettle) {
            clearCharacterBuffs(campaignId, campaignCharacterId);
        }
        return viewsOf(List.of(row)).get(0);
    }

    /**
     * **实例行的唯一 upsert 实现**（§28 R4：同目标同增减益恒一份，重复 = 刷新剩余回合）。
     *
     * 四个入口共用：{@link #settleAndUpsert}（店家手动施加 / 移动触发）、
     * {@link #applyCharacterFromDefinition}、{@link #applyCellFromDefinition}。
     *
     * **`-1` 不被有限值降级**（契约 §78.1 / 业务规则 §35 R8）：已有行是无限回合时，
     * 这次有限回合只刷新 `updated_at`；反方向（有限 → `-1`）照常升级为无限。
     */
    private CampaignBuffEntity upsertInstance(String campaignId, String targetType, String targetId,
                                              String buffId, int remainingRounds) {
        LocalDateTime now = LocalDateTime.now();
        Optional<CampaignBuffEntity> existing = campaignBuffRepository
                .findByCampaignIdAndTargetTypeAndTargetIdAndBuffId(
                        campaignId, targetType, targetId, buffId);
        CampaignBuffEntity row;
        if (existing.isPresent()) {
            row = existing.get();
            row.setRemainingRounds(preservePermanent(row.getRemainingRounds(), remainingRounds));
            row.setUpdatedAt(now);
        } else {
            row = CampaignBuffEntity.create(UserService.newId(), campaignId, targetType, targetId,
                    buffId, remainingRounds, now);
        }
        campaignBuffRepository.saveAndFlush(row);
        return row;
    }

    /** 已有行是 `-1`（无限）时，有限值**不降级**（契约 §78.1 / 业务规则 §35 R8）。 */
    static int preservePermanent(Integer existingRounds, int incomingRounds) {
        if (existingRounds != null && existingRounds == PERMANENT_ROUNDS) {
            return PERMANENT_ROUNDS;
        }
        return incomingRounds;
    }

    /**
     * 定义行给的回合数归一：`-1` = 无限原样保留；其余夹到 1~99
     * （定义层已校验，这里只对历史脏行 / 物品空值兜底）。
     */
    static int normalizeDefinitionRounds(int rounds) {
        if (rounds == PERMANENT_ROUNDS) {
            return PERMANENT_ROUNDS;
        }
        if (rounds < MIN_DURATION_ROUNDS) {
            return MIN_DURATION_ROUNDS;
        }
        return Math.min(rounds, MAX_DURATION_ROUNDS);
    }

    /**
     * **删掉某角色在本战役里的全部增减益实例行**（业务规则 §32 R2 / 契约 §75.4 第 1 条）。
     *
     * 这是「生命值归 0 时清增减益」的**唯一实现**，三处调用：{@link #settleAndUpsert}
     * （即时结算把生命打到 0，含「那一条自己」）与 {@code BattleService} 的三条伤害路径
     * （技能伤害 / 武器伤害 / 战役层伤害，和置 `UNFIGHTABLE` 同一事务）。
     *
     * 只删 **`target_type = CHARACTER` 且 `target_id = campaignCharacterId`** 的行：
     *
     * - 增减益**定义行**（`T_BUFF` / `T_BUFF_EFFECT`）不删——定义是公共内容；
     * - **格子级实例行**（`MAP_CELL`）不删——它们不是「角色身上的增减益」，归 0 不该连带地图；
     * - **战斗内五属性增益不清**（契约 §75.6 效力边界；`T_BATTLE_BUFF` 已随 D168 删除）：它挂在参战者上、
     *   战斗结束即失效，不属于本规则说的「增减益」，本方法也不碰它。
     *
     * 幂等：没有行时删 0 行并成功返回，不抛错（归 0 的写入可能重复发生）。
     */
    @Transactional
    public void clearCharacterBuffs(String campaignId, String campaignCharacterId) {
        if (campaignId == null || campaignCharacterId == null) {
            return;     // 内部调用方都握着这两个 id；缺一律视为无事可做，不制造第二套错误码
        }
        campaignBuffRepository.deleteByCampaignIdAndTargetTypeAndTargetId(
                campaignId, CampaignBuffTypes.CHARACTER, campaignCharacterId);
    }

    // ---------- 移除 ----------

    /**
     * 移除一条实例行（**物理删除**，与到期删除同一口径，契约 §70.7 末段）。
     *
     * **「不存在」与「不属于本战役」刻意分开**（Lead 2026-11-04 裁定，`40433` 的定义是
     * 「不存在（**或**不属于这个战役）」）：
     *
     * - `campaignBuffId` 查不到 → **幂等成功**：前端「取消」按钮重复点不该报错，
     *   而「这条已经没了」与「刚删掉了」对调用方是同一个结果；
     * - 查到了但 `campaign_id` 不是本战役 → **`40433`**：这是一个**可判的事实**，
     *   跨战役删除必须被拒绝，否则凭一个 id 就能删别人战役的增减益。
     *
     * 别把这两条合并成「一律 40433」——那会让重复点按钮报错；
     * 也别合并成「一律幂等」——那等于把越权删除放行。
     */
    @Transactional
    public void remove(String campaignId, String shopId, String campaignBuffId) {
        requireOwnedCampaign(campaignId, shopId);                                       // 40411
        Optional<CampaignBuffEntity> row = campaignBuffRepository.findById(campaignBuffId);
        if (row.isEmpty()) {
            return;                                                                     // 幂等：本来就不存在
        }
        if (!campaignId.equals(row.get().getCampaignId())) {
            throw new BizException(ErrorCode.CAMPAIGN_BUFF_NOT_FOUND);                  // 40433：不属于本战役
        }
        campaignBuffRepository.delete(row.get());
    }

    // ---------- 即时结算 ----------

    /**
     * **即时结算类效果写进角色卡**（契约 §70.7 行为第 1–2 条）。
     *
     * - **读侧（D95 双轨）**：当前值与上限都从 {@link com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader}
     *   的**生效卡面**读——NPC 读副本、玩家卡读实际卡（见 {@link #pointsOf}）。读与写必须是同一张表，
     *   否则 NPC 的副本体力 / 其它列会被实际卡值覆盖（批次 77 修复的 P1）。
     * - 生命 / 精神 / 体力：**封顶到对应上限列**、不低于 0。上限列是 `max_health_point` /
     *   `max_spirit_point` / `max_stamina_point`（生效卡面上真有这三列）；
     * - 心灵点 / 职业点：**没有上限列**，只保证不低于 0；
     * - **同一次施加的多条同类效果累加后一次落库**（业务规则 §28 R2 末条）：
     *   所以先按目标把效果求和，再逐目标写一次，不是逐条效果各写一次——
     *   逐条写会让「+5 生命，-8 生命」在中间态把角色打成 0 血而不是 -3 血；
     * - **生命值被降到 0 及以下** → 同事务把**该战役该角色**置 `UNFIGHTABLE`
     *   （沿「生命 ≤ 0 即不可战斗」口径，只动 `T_CAMPAIGN_CHARACTER`，不动 `T_CHARACTER.status`）。
     *
     * **属性类效果不在这里**：它们不落列，由 `BattleService` 并入有效属性（契约 §70.9）。
     *
     * ## 加血闸门（契约 §75.4 第 4 条 / 业务规则 §32 R4）
     *
     * 目标处于**鬼魂态**（生效生命值 ≤ 0）时，本结算的**生命增量若为正**则**不生效**
     * （生命保持原值，其它四项数值增量照常落库）：增减益**不是**技能 / 物品，
     * 一律不能复活鬼魂态角色。目标生命值 > 0 时完全不看这条，普通回复照旧。
     *
     * @return **结算后**是否处于鬼魂态（生命值 ≤ 0），供 {@link #settleAndUpsert} 判断
     *         「要不要清空增减益」：写了生命值就用刚写进去的值判，纯属性增量（一列都没写）
     *         用结算前的判定——所以「把生命打到 0 的那一条」也在删除范围内，不必第二次读库
     */
    private boolean settleInstantEffects(String characterId, String campaignCharacterId, String buffId) {
        // 当前值 + 上限从**生效卡面**读回（读 / 写同一张表；上限可能为空：历史行 / 没跑过属性分配）
        CharacterPoints points = pointsOf(campaignCharacterId);

        // 按目标累加（一次施加可以同时改多项，也可以同一目标出现多行——定义层已禁止，
        // 但这里用 merge 而非覆盖，免得将来定义层放宽时这里静默丢掉一条）
        Map<String, Integer> deltas = new HashMap<>();
        for (BuffDtos.BuffEffectView effect : buffService.effectsOf(buffId)) {
            if (effect == null || effect.effectTarget() == null || effect.effectValue() == null) {
                continue;   // 脏数据行：不结算，也不抛错
            }
            if (BuffEffectTargets.ATTR.equals(effect.effectTarget())) {
                continue;   // 属性类不落列（契约 §70.7 行为第 3 条）
            }
            deltas.merge(effect.effectTarget(), effect.effectValue(), Integer::sum);
        }
        if (deltas.isEmpty()) {
            // 纯属性类增减益：角色卡一列都不动，鬼魂态沿用结算前的判定（什么都没写）
            return points.ghost();
        }

        int healthDelta = deltas.getOrDefault(BuffEffectTargets.HEALTH_POINT, 0);
        int health = points.healthPoint() + healthDelta;
        int spirit = points.spiritPoint() + deltas.getOrDefault(BuffEffectTargets.SPIRIT_POINT, 0);
        int stamina = points.staminaPoint() + deltas.getOrDefault(BuffEffectTargets.STAMINA_POINT, 0);
        int mind = points.mindPoint() + deltas.getOrDefault(BuffEffectTargets.MIND_POINT, 0);
        int profession = points.professionPoint() + deltas.getOrDefault(BuffEffectTargets.PROFESSION_POINT, 0);

        // （契约 §75.4 第 4 条）加血闸门：鬼魂态目标的生命增量**不生效**，其它数值增量照常
        if (healthDelta > 0 && points.ghost()) {
            health = points.healthPoint();
        }

        // 封顶（有上限列的三个）与不低于 0（五个全是）
        health = clamp(health, points.maxHealthPoint());
        spirit = clamp(spirit, points.maxSpiritPoint());
        stamina = clamp(stamina, points.maxStaminaPoint());
        mind = Math.max(0, mind);
        profession = Math.max(0, profession);

        LocalDateTime now = LocalDateTime.now();
        // （D95 双轨）：增减益即时结算的数值写走唯一分流点（应用层校验第 86 条，
        // CampaignSnapshotManager 是唯一实现）——NPC 写副本五列、玩家卡写实际卡五列；
        // 封顶口径与既有实现一致（上限沿用读到的值）。
        campaignSnapshotManager.writeInstantPoints(campaignCharacterId, characterId,
                health, points.maxHealthPoint(), spirit, points.maxSpiritPoint(),
                stamina, points.maxStaminaPoint(), mind, profession, now);

        if (health <= 0) {
            // 「不可战斗」按**战役**记：只动 T_CAMPAIGN_CHARACTER.combat_status（决策 34）
            jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                            + " where campaign_character_id = ?",
                    CombatStatuses.UNFIGHTABLE, now, campaignCharacterId);
        }
        // 结算后生命值就是刚写进去的 `health`（本方法只在有非属性增量时才写五列）；
        // 归 0 → 调用方清空该角色的增减益（业务规则 §32 R2）。
        return health <= 0;
    }

    /**
     * 从**生效卡面**读五个当前值 + 三个上限列（D95 双轨的唯一读口：
     * {@link com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader#statsOf}）。
     *
     * - NPC（有启用副本行）→ 读副本的 `health / spirit / stamina / mind / profession_point`
     *   与 `max_health / max_spirit / max_stamina`；玩家卡（无副本）→ 读实际卡同名列。
     *   **读与写因此是同一张表**：批次 77 修复前这里读实际卡、写副本，会让副本体力被实际卡值覆盖。
     * - **`NULL` 按 0 读**（批次 95 / 契约 §88.2：数值空值一律按 0，「未初始化」与「显式 0」不再区分；
     *   原「`NULL` 参与加减会 NPE」的旧说明保留在实现里）：五个当前值与三个上限列读出空值都是 0。
     *   上限也按 0 参与封顶——没填数值的卡（生命 / 上限都空）在即时结算里就是 0 血，与
     *   「空生命 → 鬼魂态」同一口径，不再是「上限未知 → 不封顶」。
     * - 生效卡面整份读不到（既没有镜像、也没有实际卡）→ `40400`：施加方刚在同一事务里取过战役角色卡，
     *   走到这里还缺属于数据被改坏。
     */
    private CharacterPoints pointsOf(String campaignCharacterId) {
        com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats stats =
                campaignSnapshotReader.statsOf(campaignCharacterId);
        if (stats == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "角色卡不存在：" + campaignCharacterId);
        }
        // （批次 81 实现期修复）同一事务里连续结算多个实例行时，ACTUAL 分支必须重新读库，
        // 否则读到的是上一条结算**之前**的一级缓存值，落库时把刚写的生命 / 精神等列覆盖回去。
        refreshActualCard(stats);
        return new CharacterPoints(
                zeroIfNull(stats.healthPoint()), zeroIfNull(stats.spiritPoint()),
                zeroIfNull(stats.staminaPoint()), zeroIfNull(stats.mindPoint()),
                zeroIfNull(stats.professionPoint()),
                zeroIfNull(stats.maxHealthPoint()), zeroIfNull(stats.maxSpiritPoint()),
                zeroIfNull(stats.maxStaminaPoint()),
                // 鬼魂态（契约 §75.3 / 业务规则 §32 R1；批次 95 / 契约 §88.2 第 4 条改口径）：
                // **生效生命值 ≤ 0（空按 0）即鬼魂态**——生命值空与 0 不再区分（D100「NULL 不算鬼魂态」已废止）。
                zeroIfNull(stats.healthPoint()) <= 0);
    }

    /**
     * **ACTUAL 分支的读刷新**（批次 81 实现期修复；契约 §78.3「逐行结算」的读一致性）。
     *
     * 问题现场：角色回合开始要**逐行**结算该角色全部 `CHARACTER` 级实例行（例如两条每回合回血）。
     * ACTUAL 分支的数值列写走 `CampaignSnapshotManager#writeInstantPoints` 的 JDBC 五列 update，
     * 而读走 `CampaignSnapshotReader#statsOf` → `CharacterRepository#findById`（JPA 一级缓存）。
     * 同一事务里的第二次结算会读回**第一条结算写库之前**的缓存值，于是把上一行刚写进去的
     * 生命 / 精神等列覆盖回去——表现是「多条即时效果只有最后一条生效」。
     *
     * SNAPSHOT 分支（NPC 镜像）不需要：镜像走 JPA `save`，下一条结算的查询会触发自动 flush 读到新值。
     * 这里只做 `refresh` 读，不写任何数值列；实体不在持久化上下文里时跳过（没有可刷新的缓存）。
     *
     * ⚠️ **本类要求角色卡数值列只经 JDBC 写**（唯一写口见上）：若把这些列改成 JPA `merge`，
     * 脏检查的落库时机会与这里的 `refresh` 顺序冲突（refresh 可能先于 merge 把未 flush 的 JPA 改动
     * 覆盖掉）——要动写入方式，必须同时重新论证本方法。 */
    private void refreshActualCard(
            com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats stats) {
        if (stats.actual() != null && entityManager.contains(stats.actual())) {
            entityManager.refresh(stats.actual());
        }
    }

    /** 「空值按 0 读」（见 {@link #pointsOf} 的注释：当前值与上限列同一口径，批次 95 / §88.2）。 */
    private static int zeroIfNull(Integer value) {
        return value == null ? 0 : value;
    }

    /**
     * 封顶到上限列。上限由 {@link #pointsOf} 按「空值按 0」归一后传入（批次 95 / 契约 §88.2），
     * 所以正常路径上 `cap` 不会为 `null`；`null` 分支只作为「上限列缺失」的脏数据兜底（不封顶）。
     */
    private static int clamp(int value, Integer cap) {
        if (value < 0) {
            return 0;
        }
        return cap == null ? value : Math.min(value, Math.max(0, cap));
    }

    // ---------- 装配 ----------

    /**
     * 实例行 → 视图（契约 §70.7 的 12 项）。
     *
     * 三处派生都在这里一次算完，前端不再逐行请求：
     * - `targetLabel`：`MAP_CELL` → `"第 {row+1} 行第 {col+1} 列"`（**从 0 起存储、从 1 起显示**）；
     *   `CHARACTER` → 角色名，取不到回落 `campaignCharacterId`；
     * - `buffName` / `buffCategory`：从定义读（`findOrNull`，停用的也要显示得出来）；
     * - `effects`：按定义**读取时展开**（实例行不存效果数值）。
     *
     * 定义 / 地图格 / 角色卡缺失（脏数据）时对应字段为 `null` 或空列表，**不抛错**：
     * 一条历史脏行不该让整张列表 500。
     *
     * ⚠️ **每次读都重新查派生数据**（不做跨请求缓存）：`buffService.findOrNull` / `effectsOf` 的
     * 结果会随定义被改而变，而「改了定义的效果，未到期的实例立刻跟着变」正是契约 §70.7
     * 行为第 3 条要的。同一请求内的多条实例才共享这次查询（下面两张 map）。
     */
    private List<CampaignBuffDtos.CampaignBuffView> viewsOf(List<CampaignBuffEntity> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        // 三类派生数据一次批量取齐（绝不逐行查：一屏几十条就是几十次往返）
        Map<String, BuffEntity> buffs = new HashMap<>();
        Map<String, List<BuffDtos.BuffEffectView>> effects = new HashMap<>();
        for (CampaignBuffEntity row : rows) {
            if (row.getBuffId() != null && !buffs.containsKey(row.getBuffId())) {
                buffs.put(row.getBuffId(), buffService.findOrNull(row.getBuffId()));
                // 效果行按定义展开（契约 §70.7 第 3 条）：同一增减益的多条实例共用一份展开结果
                effects.put(row.getBuffId(), buffService.effectsOf(row.getBuffId()));
            }
        }
        Map<String, String> cellLabels = new HashMap<>();
        Map<String, String> characterNames = new HashMap<>();
        for (CampaignBuffEntity row : rows) {
            if (CampaignBuffTypes.MAP_CELL.equals(row.getTargetType()) && row.getTargetId() != null
                    && !cellLabels.containsKey(row.getTargetId())) {
                cellLabels.put(row.getTargetId(), cellLabelOf(row.getCampaignId(), row.getTargetId()));
            }
            if (CampaignBuffTypes.CHARACTER.equals(row.getTargetType()) && row.getTargetId() != null
                    && !characterNames.containsKey(row.getTargetId())) {
                characterNames.put(row.getTargetId(), characterNameOf(row.getTargetId()));
            }
        }

        List<CampaignBuffDtos.CampaignBuffView> views = new ArrayList<>(rows.size());
        for (CampaignBuffEntity row : rows) {
            BuffEntity buff = row.getBuffId() == null ? null : buffs.get(row.getBuffId());
            String targetLabel;
            if (CampaignBuffTypes.MAP_CELL.equals(row.getTargetType())) {
                targetLabel = cellLabels.get(row.getTargetId());
            } else {
                String name = characterNames.get(row.getTargetId());
                // 契约 §70.7：「取不到时回落 campaignCharacterId」——但两者都为空时给空串而不是 null，
                // 前端按 label 分组，null 会变成一个叫 "null" 的分组
                targetLabel = name == null ? (row.getTargetId() == null ? "" : row.getTargetId()) : name;
            }
            views.add(new CampaignBuffDtos.CampaignBuffView(
                    row.getCampaignBuffId(), row.getCampaignId(), row.getTargetType(), row.getTargetId(),
                    targetLabel, row.getBuffId(),
                    buff == null ? null : buff.getBuffName(),
                    buff == null ? null : buff.getBuffCategory(),
                    row.getRemainingRounds(),
                    row.getBuffId() == null ? List.of()
                            : effects.getOrDefault(row.getBuffId(), List.of()),
                    row.getCreatedAt(), row.getUpdatedAt()));
        }
        return views;
    }

    /** 地图格坐标 → `"第 X 行第 Y 列"`（存储从 0 起、显示从 1 起，契约 §70.7）。 */
    private String cellLabelOf(String campaignId, String mapCellId) {
        // （批次 159 / 契约 §149.3）：坐标取本战役镜像格（source_map_cell_id = 实例行的 target_id）。
        if (campaignId == null || mapCellId == null) {
            return "";
        }
        for (com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.MapRef map : mirror.maps(campaignId)) {
            for (com.flyfish.prd.campaignsnapshot.CampaignMirrorReader.Cell cell
                    : mirror.cells(map.mapSnapshotId())) {
                if (mapCellId.equals(cell.sourceMapCellId())) {
                    return "第 " + (cell.rowNo() + 1) + " 行第 " + (cell.colNo() + 1) + " 列";
                }
            }
        }
        return "";
    }

    /** 战役角色卡 → 角色名（`T_CHARACTER.character_name`）；取不到返回 `null`（由调用方回落）。 */
    private String characterNameOf(String campaignCharacterId) {
        List<String> names = jdbc.query(
                "select c.character_name from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_character_id = ?",
                (rs, rowNum) -> rs.getString("character_name"),
                campaignCharacterId);
        return names.isEmpty() ? null : names.get(0);
    }

    // ---------- 判定 ----------

    /**
     * 施加的前两关（契约 §70.7 判序 1–2）：战役存在且未结束 → 调用者是该战役店家。
     *
     * 「已结束」= 状态不在 `PREPARING` / `ONGOING` 内，与 `CampaignService#requireOwned` 的
     * `shop_id` 比较**同一判法**（不是这个战役的店家 → 与「战役不存在」同为 `40411`：
     * 战役对非归属方不可见）。
     */
    private CampaignEntity requireOngoingCampaign(String campaignId, String shopId) {
        CampaignEntity campaign = requireOwnedCampaign(campaignId, shopId);             // 40411
        if (!CampaignStatuses.OPEN.contains(campaign.getStatus())) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND,
                    "战役已结束（状态 " + campaign.getStatus() + "），不能施加增减益");
        }
        return campaign;
    }

    /** 战役存在且是本店家的（否则 `40411`，与 `CampaignService#requireOwned` 同一判法）。 */
    private CampaignEntity requireOwnedCampaign(String campaignId, String shopId) {
        CampaignEntity campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_NOT_FOUND));
        if (!campaign.getShopId().equals(shopId)) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);
        }
        return campaign;
    }

    /**
     * 施加目标：必须是**本战役且在用**的战役角色卡，否则 `40414`（契约 §70.7 判序第 3 条）。
     *
     * 用 `findInCampaign` 一次判完「存不存在 + 属不属于本战役」：不属于就当不存在，
     * 不另给一个「存在但不是你的」的码——那等于承认别的战役里有哪些卡。
     */
    private CampaignCharacterEntity requireActiveCampaignCharacter(String campaignId, String campaignCharacterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "campaignCharacterId 必填");
        }
        CampaignCharacterEntity target = campaignCharacterRepository
                .findInCampaign(campaignId, campaignCharacterId)
                .orElseThrow(() -> new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND));
        if (!CAMPAIGN_CHARACTER_ACTIVE.equals(target.getStatus())) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND,
                    "战役角色卡已停用，不能施加增减益：" + campaignCharacterId);
        }
        return target;
    }

    /**
     * 持续回合：缺省取 `T_BUFF.duration_rounds`（定义值，历史行为空时按 1 读），
     * 给值必须 1..99 —— 否则 `40000`（契约 §70.7 判序第 5 条）。
     *
     * 定义值也过一遍 1..99：定义层已校验，但历史行可能没有这一列（`NULL`），
     * 拿 `NULL` 当持续回合会让实例行一插入就"到期"。
     *
     * **`-1` 不被拒绝**（契约 §78.1 / 业务规则 §35 R8）：定义行上的 `-1`（无限）
     * 原样返回，落到实例行也保持 `-1`；调用方**请求**里仍只收 1~99
     * （无限回合只有「被动技能自身行」这一条来源，不让店家手动造无限）。已存在 `-1`
     * 实例行时的手动施加由 {@link #preservePermanent} 保底，不在本方法拒绝。
     */
    private int resolveDurationRounds(Integer requested, BuffEntity buff) {
        if (requested == null) {
            Integer defined = buff.getDurationRounds();
            return defined == null ? MIN_DURATION_ROUNDS : defined;
        }
        if (requested < MIN_DURATION_ROUNDS || requested > MAX_DURATION_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "durationRounds 必须在 " + MIN_DURATION_ROUNDS + " ~ " + MAX_DURATION_ROUNDS + " 之间");
        }
        return requested;
    }

    /**
     * 角色卡上参与即时结算的五个当前值 + 三个上限列 + **鬼魂态**。
     *
     * 全部按「空值按 0」归一（批次 95 / 契约 §88.2）：上限列也是 `Integer` 但读出空值时是 0，
     * 「未初始化」与「显式 0」不再区分。
     *
     * `ghost`（契约 §75.3 / 业务规则 §32 R1；批次 95 / §88.2 第 4 条改口径）= 生效生命值 **≤ 0（空按 0）**：
     * 生命值空与 0 不再区分（D100「NULL 不算鬼魂态」已废止）。
     */
    private record CharacterPoints(int healthPoint, int spiritPoint, int staminaPoint,
                                   int mindPoint, int professionPoint,
                                   Integer maxHealthPoint, Integer maxSpiritPoint, Integer maxStaminaPoint,
                                   boolean ghost) {
    }
}
