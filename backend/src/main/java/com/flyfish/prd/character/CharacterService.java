package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.common.ReferenceValidator;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.race.RaceAttrService;
import com.flyfish.prd.race.RaceAttrs;
import com.flyfish.prd.race.RaceEntity;
import com.flyfish.prd.race.RaceRepository;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色卡（`T_CHARACTER`）。**NPC 与玩家卡共用一张表，也共用这一套规则。**
 *
 * 两个入口前缀的分工（契约 §5 / §14.2）：
 *
 * | 前缀 | 类别 | 谁 |
 * |---|---|---|
 * | `/api/npc-characters` | 恒 {@link CharacterKinds#NPC} | 店家（含管理员） |
 * | `/api/characters` | 恒 {@link CharacterKinds#PLAYER} | **玩家与店家都能建自己的卡** |
 *
 * 两类卡真正的差别只有 **`character_kind` 这一个字面量**，外加"转让接收方要什么类型的账号"；
 * 其余规则**只有一份**：本类把每种操作都收敛到一个按 `kind` 参数化的方法上，于是公开入口只有三种形态：
 *
 * | 形态 | 谁用 | 类别怎么判 |
 * |---|---|---|
 * | 不带 `kind`（`create` / `requireVisibleTo(id,viewer)` …）| NPC 控制器（签名冻结）| 恒 `NPC` |
 * | 带 `kind`（`requireVisibleTo(id,viewer,kind)` …）| 两个控制器各传自己那一种 | 必须等于 `kind` |
 * | `*AnyKind`（`requireVisibleToAnyKind` …）| 位置模块（§15.1）| **白名单**：`NPC` / `PLAYER`，其它一律 40406 |
 *
 * 这样"玩家卡另起一套"在结构上就写不出来——也正因如此，位置模块**不需要**自己去读卡判类别。
 *
 * 落地的应用层校验：
 * - **第 8 条**：`user_id` / `race_id` / `profession_id` 必须真实存在——`user_id` 由服务端按
 *   当前登录者填（不从请求体收），种族与职业走 {@link ReferenceValidator}；
 * - **第 13 条**：角色卡**只能被卡主修改**——写接口不是卡主 → {@code 40302}；
 *   读接口不是卡主 → {@code 40406}（不可见即 404，不承认"这东西存在"）；
 * - **第 20 条**：**复制一律没有落点**——NPC 复制要授权表 + Q-46 未定，玩家卡**明确不可复制**；
 *   所以本类与两个控制器里**没有任何复制方法**（不是忘了，是校验第 20 条的另一半）。
 *
 * ⚠️ **数值列的写入面只有三处**（契约 §25；契约 §28D35 扩到玩家卡；批次 95 新增 NPC 编辑；
 * 批次 97 / §90.1 建卡增 `professionLevel`）：
 * `create` 与 `createPlayer` **都**经 {@link #applyNumbers} 写等级 / 职业等级 + 五项属性
 * + 由服务端推导的三种上限与当前值；
 * （批次 95，契约 §88.1）**NPC 改卡**经 {@link #applyNumericEdit} 写等级 / 职业等级 / 五项属性与派生上限；
 * （契约 §45）起**经验到账**走 {@link CharacterProgressService#applyExperience}（写 `exp` /
 * `profession_exp` / 两轨等级 / 升级后的上限）。不给数值的旧请求一个字符也不写（§25.2 第 6 条）；
 * **玩家卡改卡接口**（`updateOfKind` 不带 patch 的重载）**签名里没有数值字段**，不是"忘了判"
 * （§88.1 效力边界：玩家卡不收数值）。
 */
@Service
public class CharacterService {

    // ⚠️ 批次 97（契约 §90.1 第 7 条 / 业务规则 §42 R1）起，「属性自由分配固定 10 点」这个常量**已删除**：
    // 额度的唯一实现是 {@link #quotaOf(int)}（`10 + 5 × max(0, 等级 − 1)`），建卡与编辑共用。
    // 留一个「10」在这里只会让人以为建卡仍然要求恰好 10 点。

    /**
     * **建卡派生公式**里等级未填时按 **0** 读（批次 95 / 契约 §88.2 第 3 条；Lead 2026-11-11 裁定）。
     *
     * <p>与读侧**同一条读法**：建卡写 `max_stamina_point` 时也用 0，否则会出现「落点列当前值 >
     * 读侧推导上限」的自相矛盾（例如等级空、敏捷 4 时按 1 写 6，而读侧上限只有 4）。
     * 于是建卡给属性但没给等级：`max_stamina_point = stamina_point = 0×2 + 敏捷`。
     * 「没给就不写」（数值列仍可为 NULL）不变（§88.2 第 7 条）。
     */
    private static final int DEFAULT_LEVEL = 0;

    private final CharacterRepository repository;
    private final UserService userService;
    private final ReferenceValidator referenceValidator;
    private final RaceAttrService raceAttrService;
    /**
     * 收尾（D62-③，契约 §43.4 第 7 条同一做法）：**NPC 转让成功后**把该卡的复制授权行
     * 全部置 `REVOKED`（数据卫生）。真正的拦截仍是读取时判定（`from_user_id = 当前卡主`），
     * 所以就算这段没跑，旧授权也不会被当成有效——它只保证授权列表里不留下"显示有效却没用"的行。
     */
    private final CharacterShareRepository shareRepository;
    /**
     * 成长（契约 §45）：视图里的 `professionExpToNextLevel` 要读职业曲线表，
     * 而 DTO 不碰数据库，所以装配视图这一处由本类借它算。**升级本身不在这里**
     * （唯一实现在 {@link CharacterProgressService#applyExperience}）。
     */
    private final CharacterProgressService progressService;
    /**
     * （契约 §60.1 第 2 条）：**体力上限是推导值**（等级 × 2 + 有效敏捷），
     * `max_stamina_point` 只作落点列。角色卡视图要把它读成推导值，所以借体力的唯一实现
     * `CharacterStaminaStore`，不在这里再写一份公式（也不新增第二份体力 SQL）。
     */
    private final CharacterStaminaStore staminaStore;
    /**
     * 种族定义（契约 §4.2）：视图里的**默认立绘**要按「种族名 × 性别」挑图，
     * 而卡上只存 `raceId`。这里只做**一个按主键的读**（{@link #raceNameOf}），
     * 不复用 `ReferenceValidator`：那个类只回答"存不存在"，取不到名字。
     *
     * 依赖方向 character → race 与既有的 {@link RaceAttrService} 同向，没有环。
     */
    private final RaceRepository raceRepository;
    /**
     * **生命 / 精神上限公式的唯一实现**（批次 96，契约 §89 / 业务规则 §41）。
     *
     * <p>本类是三个写入面的所有者：建卡写数值（{@link #applyNumbers}）、NPC 编辑数值
     * （{@link #applyNumericEdit}）、以及视图里的心灵点上限（{@link #viewOf}）。
     * 公式不在这里重写——重算一律调 {@link CharacterCapService#recomputeFor(CharacterEntity)}
     * 或 {@link CharacterCapService#mindCapOf(Integer)}，否则就是第二份公式。
     */
    private final CharacterCapService capService;

    /**
     * **战役中的角色卡锁定**（D122 第二部分 / 契约 §91.9）：本类两处用它——
     * 视图字段 `campaignLocked` 的读（{@link #viewOf}）与改卡接口里**立绘变化**的闸门
     * （{@link #updateOfKind}）。判定口径只有它一份，别在这里重写 SQL。
     */
    private final CharacterCampaignLockService campaignLockService;

    /**
     * **只读查看**的第二条放行轴（该角色未结束战役的店家 / 管理员，2026-11-25 用户反馈）。
     * 只在 {@link #requireItemReadableByAnyKind} / {@link #requireAbilityReadableByAnyKind} 用；
     * 写入口仍只认卡主。
     */
    private final CharacterUseAccess characterUseAccess;

    public CharacterService(CharacterRepository repository,
                            UserService userService,
                            ReferenceValidator referenceValidator,
                            RaceAttrService raceAttrService,
                            CharacterShareRepository shareRepository,
                            CharacterProgressService progressService,
                            CharacterStaminaStore staminaStore,
                            RaceRepository raceRepository,
                            CharacterCapService capService,
                            CharacterCampaignLockService campaignLockService,
                            CharacterUseAccess characterUseAccess) {
        this.repository = repository;
        this.userService = userService;
        this.referenceValidator = referenceValidator;
        this.raceAttrService = raceAttrService;
        this.shareRepository = shareRepository;
        this.progressService = progressService;
        this.staminaStore = staminaStore;
        this.raceRepository = raceRepository;
        this.capService = capService;
        this.campaignLockService = campaignLockService;
        this.characterUseAccess = characterUseAccess;
    }

    /**
     * 角色卡视图装配（契约 §45.3）：**所有返回 {@code NpcCharacterView} 的端点都经这里**。
     *
     * 两个由等级直接算的派生字段在 DTO 里算；`professionExpToNextLevel` 要读职业曲线表，
     * 所以借成长服务的同一个读口——这样"视图字段怎么算"也只有一个真源。
     *
     * **数值空值按 0**（批次 95，契约 §88.2 第 1 条）：数值列读出 NULL 一律按 0
     * （DTO 里做），唯一例外是 `actionPoint`（NULL 按上限读）。这里负责两项：
     * <ul>
     *   <li>`professionExpToNextLevel`：无职业 / 曲线缺失 → **0**（不再返回 null）；</li>
     *   <li>体力当前值：**列 NULL → 0**，否则取库存值；上限仍由 {@link CharacterStaminaStore}
     *       按公式推导（`等级 × 2 + 有效敏捷`，grade NULL 按 0 由该类的 read 口径保证，属后端 B）。</li>
     * </ul>
     *
     * 建卡写入路径不变（§88.2 第 7 条：「没给就不写」，列仍可为 NULL）——本批只改读与 NPC 编辑入口。
     */
    public CharacterDtos.NpcCharacterView viewOf(CharacterEntity character) {
        CharacterStaminaStore.Stamina stamina = staminaOf(character);
        // （批次 86，契约 §83.3）：行动点上限是推导值（唯一公式在 progressService），
        // 只算不查库；当前值若是 NULL，「视图按上限读」的兜底在 DTO 的 of 里做。
        int actionPointCap = progressService.actionPointCapOf(
                character.getLevel(), character.getProfessionId(), character.getProfessionLevel());
        return CharacterDtos.NpcCharacterView.of(
                character, raceNameOf(character),
                nonNull(progressService.professionExpToNextLevel(character)),
                // §88.2：当前体力的列 NULL 按 0；有值取库存值（不再「NULL = 满值」）
                character.getStaminaPoint() == null ? 0 : stamina.current(),
                stamina.cap(),
                actionPointCap,
                // 批次 96 / 批次 105（契约 §89.3 / §97.2）：心灵点上限 = floor(max(0, 等级) / 10)，恒非空 ≥ 0
                capService.mindCapOf(character.getLevel()),
                // 批次 121（业务规则 §4.2 / Q-09 修订）：职业点上限 = floor(职业等级 / 10) + 1
                // ——入参是**职业等级**（不是角色等级）；唯一公式在 CharacterCapService
                capService.professionCapOf(character.getProfessionLevel()),
                // 批次 99 第二部分（D122 / 契约 §91.9）：玩家卡在未结束战役里 ACTIVE → 战役外不得调整。
                // 只有玩家卡会有这个值；NPC 卡恒 false（店家不受限，视图也就不用 false 之外的东西）。
                CharacterKinds.PLAYER.equals(character.getCharacterKind())
                        && campaignLockService.isLocked(character.getCharacterId()),
                // 批次 106（契约 §98.1-a）：角色轨现在能否升级。唯一实现在 progressService
                // （与 /board 的派生布尔同一个方法，不写第二份门槛公式）。
                progressService.roleLevelUpAvailable(character.getExp(), character.getLevel()));
    }

    /** 数值空值按 0（契约 §88.2 第 1 条/第 3 条）。 */
    private static int nonNull(Integer value) {
        return value == null ? 0 : value;
    }

    /**
     * 视图用的**种族名**（契约 §4.2）：默认立绘按「种族名 × 性别」挑图，
     * 而文件名里那三个 key（`human` / `elf` / `dwarf`）只能由名字映射出来——
     * `raceId` 是随机 32 位，拿它拼路径永远命中不了任何一张图。
     *
     * 三个刻意的选择：
     * <ul>
     *   <li><b>用 {@code findById} 而不是"按状态过滤"</b>：种族可能已经停用，但卡还挂在上头。
     *       停用不改变"这张卡是什么种族"，所以这里不过滤状态（Lead 已确认该方法是自带的
     *       `JpaRepository#findById`）。</li>
     *   <li><b>查不到就返回 {@code null}</b>，不抛：种族行缺失是数据卫生问题，
     *       视图因此落兜底立绘就够了；为此让"看自己的卡"直接报错是拿不到任何好处的一侧。</li>
     *   <li><b>只在装配视图这一处查</b>：DTO 保持纯形状（它不碰数据库），且这一个入口本来
     *       就是所有返回 {@code NpcCharacterView} 的端点的唯一必经之路。</li>
     * </ul>
     *
     * ⚠️ 已知的成本：列表接口是「每张卡一次按主键查询」。这与本类既有的
     * {@link #staminaOf} / {@code professionExpToNextLevel}（同样逐卡读库）
     * 是同一种既有做法，不为本批单独引入批量读口；要批量化应统一在角色模块里做，属后续批次。
     */
    private String raceNameOf(CharacterEntity character) {
        String raceId = character.getRaceId();
        if (raceId == null || raceId.isBlank()) {
            return null;
        }
        return raceRepository.findById(raceId)
                .map(RaceEntity::getRaceName)
                .orElse(null);
    }

    /**
     * 视图用的体力推导值（契约 §60.1 第 2 条 + 批次 95 / §88.2）。
     *
     * 上限是推导值：`max_stamina_point` 只是落点列，读侧仍按 `等级 × 2 + 有效敏捷` 算。
     * 「建卡没给数值」不再让视图给 `null`（§88.2 第 1 条：空值按 0）——
     * 当前值的 NULL 按 0 由 {@link #viewOf} 处理，上限直接取这里推导出来的 cap。
     */
    private CharacterStaminaStore.Stamina staminaOf(CharacterEntity character) {
        return staminaStore.of(character.getCharacterId());
    }

    // ---------- 建卡 ----------

    /**
     * 建 NPC 卡（§5 + 契约 §25§25.2 的数值输入；批次 97 / §90.1 增加职业等级）。
     *
     * `numbers` 七项全可空：全空时行为与（契约 §25）之前**一字不变**（§25.2 第 6 条）。
     */
    @Transactional
    public CharacterEntity create(String ownerId,
                                  String characterName,
                                  String gender,
                                  String raceId,
                                  String professionId,
                                  String portraitUrl,
                                  String background,
                                  CharacterDtos.CharacterNumbers numbers) {
        return create(ownerId, CharacterKinds.NPC,
                characterName, gender, raceId, professionId, portraitUrl, null, null, background, numbers);
    }

    /**
     * 建 NPC 线的卡（D164 / 契约 §134）：种类可选 {@link CharacterKinds#NPC}（缺省）
     * 或 {@link CharacterKinds#FIXED_BUILDING}。
     *
     * <p>差别只有两条，都落在 {@link #createOfKind} 一处：
     * 固定物建筑**不要求性别 / 种族**（缺省性别 `U`、种族空，走兜底立绘），且建卡即「启用」
     * （它要被店家在战役里引入，草稿态选不进卡池）。
     */
    @Transactional
    public CharacterEntity create(String ownerId,
                                  String kind,
                                  String characterName,
                                  String gender,
                                  String raceId,
                                  String professionId,
                                  String portraitUrl,
                                  String background,
                                  CharacterDtos.CharacterNumbers numbers) {
        return create(ownerId, kind, characterName, gender, raceId, professionId,
                portraitUrl, null, null, background, numbers);
    }

    /**
     * 建 NPC 线的卡（D164 / 契约 §134；D165 / 契约 §135 加三态立绘）。
     *
     * <p>`portraitLowUrl` / `portraitDeadUrl` 是**用户填的值**（空 = 用该状态的默认图），
     * 生效值在读侧解析（{@link CharacterPortraits} / {@link CharacterDtos.NpcCharacterView#of}）。
     */
    @Transactional
    public CharacterEntity create(String ownerId,
                                  String kind,
                                  String characterName,
                                  String gender,
                                  String raceId,
                                  String professionId,
                                  String portraitUrl,
                                  String portraitLowUrl,
                                  String portraitDeadUrl,
                                  String background,
                                  CharacterDtos.CharacterNumbers numbers) {
        String resolvedKind = requireBuildableKind(kind);
        CharacterEntity card = createOfKind(resolvedKind, ownerId,
                characterName, gender, raceId, professionId,
                portraitUrl, portraitLowUrl, portraitDeadUrl, background, numbers);
        if (CharacterKinds.FIXED_BUILDING.equals(resolvedKind)) {
            // 固定物建筑建完整即用：卡池只列「已启用」，草稿态选不进战役。
            card.setStatus(CharacterStatuses.CHARACTER_ACTIVE);
            card.setUpdatedAt(LocalDateTime.now());
            card = repository.save(card);
        }
        return card;
    }

    /**
     * 从一张固定物建筑**模板**复制出一个**实例**（D164 追加 / 契约 §137）。
     *
     * <p>用户口径：「同一个固定物建筑在同场战役中可以被多次引入，地图编辑时也是同样道理，可以多次放置」。
     * 每次引入 / 每次在地图上放置都新建一个实例（独立的 `character_id`），
     * 于是位置行、生命值、战斗状态都天然各自独立；模板留在卡池里，可再次复制。
     *
     * <p>实例只复制**卡面**（身份 / 数值 / 三态立绘 / 介绍），不复制天赋 / 技能 / 物品——
     * 场景物件不需要随身携带的内容。生命 / 精神 / 体力 / 行动点按上限回满（新放下的物件是完好的）。
     */
    @Transactional
    public CharacterEntity createFixedBuildingInstance(CharacterEntity template, String ownerId) {
        if (!CharacterKinds.FIXED_BUILDING.equals(template.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只有固定物建筑可以创建实例");
        }
        CharacterEntity copy = new CharacterEntity();
        copy.setCharacterId(UserService.newId());
        copy.setUserId(ownerId);
        copy.setCharacterKind(CharacterKinds.FIXED_BUILDING);
        copy.setSourceCharacterId(template.getCharacterId());
        copy.setCharacterName(template.getCharacterName());
        copy.setGender(template.getGender());
        copy.setRaceId(template.getRaceId());
        copy.setProfessionId(template.getProfessionId());
        copy.setPortraitUrl(template.getPortraitUrl());
        copy.setPortraitLowUrl(template.getPortraitLowUrl());
        copy.setPortraitDeadUrl(template.getPortraitDeadUrl());
        copy.setBackground(template.getBackground());
        copy.setLevel(template.getLevel());
        copy.setProfessionLevel(template.getProfessionLevel());
        copy.setStrength(template.getStrength());
        copy.setConstitution(template.getConstitution());
        copy.setSpirit(template.getSpirit());
        copy.setAgility(template.getAgility());
        copy.setCharm(template.getCharm());
        copy.setStatus(CharacterStatuses.CHARACTER_ACTIVE);
        LocalDateTime now = LocalDateTime.now();
        copy.setCreatedAt(now);
        copy.setUpdatedAt(now);
        // 上限按公式重算，当前值回满（新实例是完好的场景物件）。
        CharacterCapService.Caps caps = capService.recomputeFor(copy);
        copy.setHealthPoint(caps.maxHealthPoint());
        copy.setSpiritPoint(caps.maxSpiritPoint());
        int level = copy.getLevel() == null ? 0 : Math.max(0, copy.getLevel());
        int agility = copy.getAgility() == null ? 0 : Math.max(0, copy.getAgility());
        int maxStamina = level * 2 + agility;
        copy.setMaxStaminaPoint(maxStamina);
        copy.setStaminaPoint(maxStamina);
        copy.setActionPoint(progressService.actionPointCapOf(
                copy.getLevel(), copy.getProfessionId(), copy.getProfessionLevel()));
        // 必须 flush：紧接着的镜像 / 位置逻辑用 JdbcTemplate 读这张卡，
        // 延迟插入会让它们读不到实例（镜像被跳过、通行判定把建筑当普通角色）。
        return repository.saveAndFlush(copy);
    }

    /**
     * 建卡时允许的**种类**（D164 / 契约 §134）：只收 `NPC` / `FIXED_BUILDING`，
     * 缺省 `NPC`。其它值（含 `PLAYER`，玩家卡走自己的端点）→ `40000`。
     */
    private static String requireBuildableKind(String kind) {
        if (kind == null || kind.isBlank()) {
            return CharacterKinds.NPC;
        }
        if (CharacterKinds.NPC.equals(kind) || CharacterKinds.FIXED_BUILDING.equals(kind)) {
            return kind;
        }
        throw new BizException(ErrorCode.PARAM_INVALID,
                "characterKind 只能是 NPC 或 FIXED_BUILDING（玩家卡走 /api/characters）");
    }

    /**
     * 建玩家卡（§14.2；契约 §28D35 起支持可选数值，§28.2）：类别强制 {@code PLAYER}，
     * **数值规则与 NPC 卡完全一致**——同一个 {@link #applyNumbers}，不给数值照样不写（§25.2 第 6 条）。
     */
    @Transactional
    public CharacterEntity createPlayer(String ownerId,
                                        String characterName,
                                        String gender,
                                        String raceId,
                                        String professionId,
                                        String portraitUrl,
                                        String background,
                                        CharacterDtos.CharacterNumbers numbers) {
        return createPlayer(ownerId, characterName, gender, raceId, professionId,
                portraitUrl, null, null, background, numbers);
    }

    /** 建玩家卡（D165 / 契约 §135 加三态立绘；其余规则与 {@link #create} 完全一致）。 */
    @Transactional
    public CharacterEntity createPlayer(String ownerId,
                                        String characterName,
                                        String gender,
                                        String raceId,
                                        String professionId,
                                        String portraitUrl,
                                        String portraitLowUrl,
                                        String portraitDeadUrl,
                                        String background,
                                        CharacterDtos.CharacterNumbers numbers) {
        return createOfKind(CharacterKinds.PLAYER, ownerId,
                characterName, gender, raceId, professionId,
                portraitUrl, portraitLowUrl, portraitDeadUrl, background, numbers);
    }

    /**
     * 建卡的**唯一实现**。两类卡只差一个 `kind` 字面量：
     * 卡主由服务端按当前登录者填、引用的种族/职业照第 8 条校验、状态从草稿起步。
     *
     * 数值对两类卡都由 {@link #applyNumbers} 写入（契约 §28§28.2：玩家卡与 NPC 同一条规则）——
     * 写入判断收敛在这里的唯一入口上，而不是散在控制器里"记得传/记得别传"。
     */
    private CharacterEntity createOfKind(String kind,
                                         String ownerId,
                                         String characterName,
                                         String gender,
                                         String raceId,
                                         String professionId,
                                         String portraitUrl,
                                         String portraitLowUrl,
                                         String portraitDeadUrl,
                                         String background,
                                         CharacterDtos.CharacterNumbers numbers) {
        // 校验第 8 条：卡主必须真实存在（由服务端按当前登录者填，请求体里没有这一项）
        userService.requireById(ownerId);
        // （D164 / 契约 §134）：性别 / 种族对固定物建筑**不要求**——它是场景物件，
        // 没有人物身份；缺省性别 `U`、种族空（走兜底立绘）。NPC 与玩家卡仍必填（40000）。
        boolean fixedBuilding = CharacterKinds.FIXED_BUILDING.equals(kind);
        if (fixedBuilding) {
            if (gender == null || gender.isBlank()) {
                gender = "U";
            }
        } else {
            if (gender == null || gender.isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "性别必填");
            }
            if (raceId == null || raceId.isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, "种族必填");
            }
        }
        // 校验第 8 条：引用的种族 / 职业必须真实存在（传空 = 不引用，直接放行）
        referenceValidator.requireRace(raceId);
        referenceValidator.requireProfession(professionId);

        CharacterEntity character = new CharacterEntity();
        character.setCharacterId(UserService.newId());
        character.setUserId(ownerId);
        // 类别由**调用方的方法**决定（create / createPlayer），请求体里没有这一项
        character.setCharacterKind(kind);
        character.setCharacterName(characterName);
        character.setGender(gender);
        character.setRaceId(raceId);
        character.setProfessionId(professionId);
        character.setPortraitUrl(portraitUrl);
        // （D165 / 契约 §135）：三态立绘只存用户填的值；空 = 读侧用该状态的默认图。
        character.setPortraitLowUrl(portraitLowUrl);
        character.setPortraitDeadUrl(portraitDeadUrl);
        character.setBackground(background);
        // 数值对两类卡同一条规则（§25.2 / §28.2）：全空时 applyNumbers 是空操作，旧请求行为不变。
        // 批次 97 / §90.1 第 3 条：把本次请求的 professionId 一并传进去——「无职业不能给职业等级」
        // 要靠它判（玩家卡那条路传的是 null，所以该判据在玩家卡上恒不触发）。
        applyNumbers(character, numbers, raceId, professionId);
        // 新卡从「草稿」起步，由卡主调 /enable 启用。沿用（契约 §5）已批准的口径
        // （「草稿态什么时候用」是 Q-14，契约 §5/§14.2 都没规定初始状态）——两类卡一致。
        character.setStatus(CharacterStatuses.CHARACTER_DRAFT);
        LocalDateTime now = LocalDateTime.now();
        character.setCreatedAt(now);
        character.setUpdatedAt(now);
        return repository.save(character);
    }

    /**
     * 校验并按 §25.3 写入数值列（**NPC 与玩家卡建卡共用的唯一入口**，契约 §28§28.2）。
     *
     * 校验顺序照契约 **§90.1**（批次 97 起；§25.2 是它的前身）逐条落地，**顺序本身是判据**
     * （同一条错误码可能对应多处问题时，先报哪一条由契约固定）：
     *
     * <ol>
     *   <li>`level < 0` → `40000`（「等级不得为负」，既有）；</li>
     *   <li>`professionLevel < 0` → `40000`（「职业等级不得为负」，**新**）；</li>
     *   <li>`professionLevel` 非空但本次 `professionId` 为空 / 空白 → `40000`
     *       （「无职业的角色卡不能提交职业等级」，**新**）；</li>
     *   <li>五项属性**只给一部分** → `40000`（既有）；</li>
     *   <li>任一项属性 `< 0` → `40000`（既有）；</li>
     *   <li>任一项属性 `< 该种族族值`（缺行 / NULL 按 0）→ `40010`（既有）；</li>
     *   <li>`Σ(属性 − 种族值) > 额度` → `40010`（**改**：原为「≠ 10」；额度 =
     *       `10 + 5 × max(0, 等级 − 1)`，等级空按 0——少于额度**不拒**，业务规则 §42 R2）；</li>
     *   <li>五项属性都不给 → 数值列**全部保持 NULL**（提前返回，旧请求一字不变）；</li>
     *   <li>只给 `level` / `professionLevel` → 只写对应列，上限与当前值不写（缺属性不猜）。</li>
     * </ol>
     *
     * 派生值（§25.3；等级空按 0 见批次 95 / §88.2；批次 96 / §89 起生命与精神上限改用**新公式**）：
     * `max_health_point` / `max_spirit_point` 按 {@link CharacterCapService} 的公式重算
     * （体质 × 10 + 等级 + 职业等级项 + 种族族值 + 常驻三路修正）、
     * `max_stamina_point = (level ?? 0) × 2 + 敏捷`；三个当前值**一律初始化为对应上限**
     * （新卡还没有天赋 / 技能 / 物品，所以常驻三路修正为 0）。
     * 等级未填按 **0** 读（与读侧同一条读法）。
     *
     * <p>（批次 107，契约 §99 / 业务规则 §51）**五项属性同时给**时另写
     * `attr_point = 额度 − Σ(属性 − 种族值)`：建卡没分配掉的额度**结转**成未分配属性点
     * （1 级玩家卡 = 10 点），与 NPC 编辑入口（§40 R2）同一不变式；五项都不给时仍不写
     * （列可 NULL、按 0 读）。
     *
     * <p>（批次 86，契约 §83.2）写数值这一支还追加一项：`action_point = 行动点上限`
     * （`floor(等级/10) + floor(职业等级/10) + 1`；等级取本次写入值 / NULL 按 0，
     * 职业等级取本次写入值 / NULL 按 0，**无职业时职业项按 0**）。
     * 「只给等级、不给属性」那一支（第 9 条）**不写**行动点——列留空按上限读，与其余推导列同一口径。
     *
     * <p>（批次 97 / 契约 §90.1 第 9 条）**只给 `professionLevel`、不给属性**时：写 `profession_level`
     * 列，**生命 / 精神上限不重算**（它们仍只在「五项属性同时给」这一支算），当前值 / `attr_point` /
     * `action_point` 都不写。
     */
    private void applyNumbers(CharacterEntity character,
                              CharacterDtos.CharacterNumbers numbers,
                              String raceId,
                              String professionId) {
        Integer level = numbers.level();
        Integer professionLevel = numbers.professionLevel();

        // 第 1 条：等级不得为负
        if (level != null && level < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "等级不得为负");
        }

        // §90.1 第 2 条：职业等级不得为负
        if (professionLevel != null && professionLevel < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "职业等级不得为负");
        }
        // §90.1 第 3 条：无职业（本次请求的 professionId 为空 / 空白）不得提交职业等级。
        // 与 NPC 编辑入口（applyNumericEdit 第 3 条）同一判据、同一文案。
        if (professionLevel != null && isBlank(professionId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "无职业的角色卡不能提交职业等级");
        }

        int attributeCount = numbers.attributeCount();
        // 第 2 条：五项属性必须同时提供（0 项 = 都不给，走第 6 条，不算"只给一部分"）
        if (attributeCount > 0 && attributeCount < 5) {
            throw new BizException(ErrorCode.PARAM_INVALID, "五项属性必须同时提供");
        }

        // 第 6 / 7 条：等级 / 职业等级给了就写（放在提前返回**之前**，保证「只给职业等级」也落库）；
        // 属性一项都没给就到此为止（上限与当前值留空，不猜）
        if (level != null) {
            character.setLevel(level);
        }
        if (professionLevel != null) {
            character.setProfessionLevel(professionLevel);
        }
        if (attributeCount == 0) {
            return;
        }

        int strength = numbers.strength();
        int constitution = numbers.constitution();
        int spirit = numbers.spirit();
        int agility = numbers.agility();
        int charm = numbers.charm();

        // 第 3 条：任一项为负
        if (strength < 0 || constitution < 0 || spirit < 0 || agility < 0 || charm < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "属性不得为负");
        }

        // 第 4 条：不得低于种族值（没有种族行 / 列为 NULL → 按 0，见 RaceAttrs）
        RaceAttrs race = raceAttrService.raceValues(raceId);
        if (strength < race.strength()
                || constitution < race.constitution()
                || spirit < race.spirit()
                || agility < race.agility()
                || charm < race.charm()) {
            throw new BizException(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID,
                    "属性不得低于种族值（" + race.strength() + " / " + race.constitution()
                            + " / " + race.spirit() + " / " + race.agility() + " / " + race.charm() + "）");
        }

        // 第 5 条（批次 97 / 契约 §90.1 第 7 条）：自由分配点**不得超过额度**
        // 额度 = 10 + 5 × max(0, 等级 − 1)（等级空按 0），与编辑入口（§40 R2）**同一唯一实现** `quotaOf`。
        // 只拦「超过」：少于额度不拒（业务规则 §42 R2「前端严格 / 后端宽松」；
        // 演示种子 NPC 等级 3 合计 10、三张验收卡等级 5 合计 10 都在额度内，因此不必重做种子）。
        long allocated = (long) (strength - race.strength())
                + (constitution - race.constitution())
                + (spirit - race.spirit())
                + (agility - race.agility())
                + (charm - race.charm());
        int levelForFormula = level == null ? DEFAULT_LEVEL : level;
        long quota = quotaOf(levelForFormula);
        if (allocated > quota) {
            throw new BizException(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID,
                    "属性自由分配点超出额度：已分配 " + allocated + " 点，等级 " + levelForFormula
                            + " 的额度只有 " + quota + " 点（10 + 5 × max(0, 等级 − 1)）");
        }

        character.setStrength(strength);
        character.setConstitution(constitution);
        character.setSpirit(spirit);
        character.setAgility(agility);
        character.setCharm(charm);
        // 批次 107（契约 §99 / 业务规则 §51）：**建卡也把剩余额度结转进未分配属性点**——
        // attr_point = 额度 − Σ(属性 − 种族值)，与 NPC 编辑入口（§40 R2 / applyNumericEdit）
        // 同一条不变式。玩家卡建卡等级恒 1 → 额度 10，五项等于种族值（Σ = 0）时即 10 点。
        // 只有「五项属性全给」这一支才写；没给数值的卡仍留 NULL（§25.2 第 6 条「不猜」不变）。
        character.setAttrPoint(clampToInt(quotaOf(levelForFormula) - allocated));

        // 批次 96（契约 §89.1 / 业务规则 §41 R1）：生命 / 精神两列上限走唯一公式重算。
        // 新卡还没有天赋 / 技能 / 物品，所以「常驻三路修正」为 0（修正来源是角色卡自己的子表）；
        // 种族族值由 RaceAttrService 按 raceId 读。当前值仍初始化为对应上限（§25.3）。
        CharacterCapService.Caps caps = capService.recomputeFor(character);
        character.setHealthPoint(caps.maxHealthPoint());
        character.setSpiritPoint(caps.maxSpiritPoint());

        int maxStaminaPoint = levelForFormula * 2 + agility;
        character.setMaxStaminaPoint(maxStaminaPoint);
        character.setStaminaPoint(maxStaminaPoint);

        // （批次 86，契约 §83.2）：行动点在建卡写数值这一支初始化为上限。
        // 等级取本次写入值（NULL 按 0 读，批次 95 / §88.2）；
        // 职业等级（批次 97 / §90.1）取本次写入值，NULL 按 0（原注释「建卡恒空」已过期）。
        character.setActionPoint(progressService.actionPointCapOf(
                levelForFormula, professionId, professionLevel));
    }

    // ---------- 取卡：读与写两个入口，错误码不同 ----------

    /**
     * NPC 读入口（§5）。**（D164 / 契约 §134）起同时服务固定物建筑**——
     * 这类卡也建在 NPC 这条线上，详情 / 编辑 / 启停要走同一个入口，否则店家建完就看不见它。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleTo(String characterId, String viewerId) {
        CharacterEntity character = requireOfNpcLine(characterId);
        if (!character.getUserId().equals(viewerId)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * **读接口的入口**（按类别）：卡不存在、**类别不符**、或不是我的——**一律 40406**。
     *
     * 三条合成一个错误码是有意的（契约 §5.3 / §14.2）：对调用方来说这三件事是同一件事——
     * 「这个 ID 下没有一张属于我的这类角色卡」。分开就等于提供了"某张卡是否存在"的探测接口。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleTo(String characterId, String viewerId, String kind) {
        CharacterEntity character = requireOfKind(characterId, kind);
        if (!character.getUserId().equals(viewerId)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /** NPC 写入口（§5）；同读入口，**（D164）起也服务固定物建筑**。 */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedBy(String characterId, String userId) {
        CharacterEntity character = requireOfNpcLine(characterId);
        if (!character.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return character;
    }

    /**
     * **写接口的入口**（按类别）：不是卡主 → {@code 40302}「只能修改自己创建的内容」。
     *
     * 与读入口的 404 不同，这是契约明确区分开的一对判法：
     * **不可见 → 404，可见但无写权 → 40302**（§14.1 末条）。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedBy(String characterId, String userId, String kind) {
        CharacterEntity character = requireOfKind(characterId, kind);
        if (!character.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return character;
    }

    // ---------- "任意已知类别"入口（契约 §15.1，位置模块使用）----------

    /**
     * **读入口**：卡存在、**类别是已知的那两种之一**、且卡主是调用者 → 返回；否则一律 `40406`。
     *
     * ⚠️ 这**不是**"不看类别"：白名单是 {@link CharacterKinds#NPC} 与 {@link CharacterKinds#PLAYER}，
     * 其它任何值（含 `null`）都按"不存在"处理。**将来新增类别时，必须在这里显式决定它能不能用位置**
     * （§15.1 的原话：位置不把类别当门槛，但不等于可以不看类别）。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleToAnyKind(String characterId, String viewerId) {
        CharacterEntity character = requireKnownKind(characterId);
        if (!character.getUserId().equals(viewerId)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /** **写入口**：卡不存在 / 类别不是已知的两种 → `40406`；卡存在但不是调用者的 → `40302`。 */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedByAnyKind(String characterId, String userId) {
        CharacterEntity character = requireKnownKind(characterId);
        if (!character.getUserId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return character;
    }

    /**
     * **物品 / 装备列表的只读入口**（2026-11-25 用户反馈）：卡主，或该角色**未结束战役**
     * （`PREPARING / ONGOING`）的店家 / 管理员；其它人仍按读入口口径 → `40406`（不泄露存在性）。
     *
     * <p>为什么读要放宽：战役桌面「查看角色」切到本战役的**玩家卡**时，背包 / 装备要能显示；
     * 此前读入口只认卡主，店家一选玩家卡就 `40406`。**写不放开**——装备 / 卸下 / 移除仍走
     * {@link #requireOwnedByAnyKind}（`40302`）。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireItemReadableByAnyKind(String characterId, String viewerId) {
        CharacterEntity character = requireKnownKind(characterId);
        if (!isOwnerOrCampaignShop(character, viewerId)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * **天赋 / 技能列表的只读入口**：放行轴与 {@link #requireItemReadableByAnyKind} 相同
     * （卡主，或该角色未结束战役的店家 / 管理员）；无权沿用能力端点的既有口径 → `40302`。
     */
    @Transactional(readOnly = true)
    public CharacterEntity requireAbilityReadableByAnyKind(String characterId, String viewerId) {
        CharacterEntity character = requireKnownKind(characterId);
        if (!isOwnerOrCampaignShop(character, viewerId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return character;
    }

    /** 卡主，或「这张卡所在未结束战役」的店家 / 管理员（判定只有 {@link CharacterUseAccess} 一份）。 */
    private boolean isOwnerOrCampaignShop(CharacterEntity character, String viewerId) {
        return character.getUserId().equals(viewerId)
                || characterUseAccess.isCampaignShopOf(character.getCharacterId(), viewerId);
    }

    /**
     * 取出来并断言它的类别是**已知的两种之一**（见 {@link #requireVisibleToAnyKind}）。
     *
     * 用 `equals` 逐个比而**不是** `List.contains`：`contains(null)` 在不可变列表上会抛 NPE，
     * 那就把"数据里类别为空"报成了 `50000`——它是数据问题，不该表现为"服务器坏了"。
     */
    private CharacterEntity requireKnownKind(String characterId) {
        CharacterEntity character = repository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        String kind = character.getCharacterKind();
        if (!CharacterKinds.NPC.equals(kind) && !CharacterKinds.PLAYER.equals(kind)
                && !CharacterKinds.FIXED_BUILDING.equals(kind)) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * 取出来并断言它在 **NPC 这条线**上（{@code NPC} 或 {@code FIXED_BUILDING}），
     * 否则与"不存在"同样处理（{@code 40406}）——理由同 {@link #requireOfKind}。
     */
    private CharacterEntity requireOfNpcLine(String characterId) {
        CharacterEntity character = repository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!CharacterKinds.isNpcLine(character.getCharacterKind())) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * 取出来并断言它的**类别**。
     *
     * 两个前缀各自只服务一种类别，所以"类别不符"与"不存在"同样处理（都是 40406）：
     * 玩家卡走 `/api/npc-characters` 看不到，NPC 卡走 `/api/characters` 也看不到。
     * 列表查询里同样的过滤条件写在 {@link CharacterRepository} 的方法名里。
     */
    private CharacterEntity requireOfKind(String characterId, String kind) {
        CharacterEntity character = repository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!kind.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * 「我的 NPC」（§5.1）。（D164 / 契约 §134）起**含固定物建筑**——它建在同一条线上，
     * NPC 角色卡页就是它唯一的建卡与管理入口。
     */
    @Transactional(readOnly = true)
    public List<CharacterEntity> listMine(String userId) {
        // （D164 追加 / 契约 §137）：排除固定物建筑**实例**——列表只列可被再次引入的模板。
        return repository.findByUserIdAndCharacterKindInAndSourceCharacterIdIsNullOrderByCreatedAtDesc(
                userId, CharacterKinds.NPC_LINE);
    }

    /** 「我名下的某类卡」：**卡主=我 且 类别匹配**，两条一起过滤（过滤在查询里，不靠调用方记得）。 */
    @Transactional(readOnly = true)
    public List<CharacterEntity> listMine(String userId, String kind) {
        // 同 {@link #listMine(String)}：实例不进列表 / 卡池，模板才可反复挑选。
        return repository.findByUserIdAndCharacterKindAndSourceCharacterIdIsNullOrderByCreatedAtDesc(
                userId, kind);
    }

    /** 「我名下**这类**卡」：类别是**一组**码值（NPC 线 = NPC + 固定物建筑）。 */
    @Transactional(readOnly = true)
    public List<CharacterEntity> listMineOfKinds(String userId, List<String> kinds) {
        return repository.findByUserIdAndCharacterKindInOrderByCreatedAtDesc(userId, kinds);
    }

    // ---------- 改卡 ----------

    /** 改 NPC 卡的身份类字段（§5.1）。签名冻结，理由同 {@link #create}；数值走另一个重载。 */
    @Transactional
    public CharacterEntity update(String characterId,
                                 String userId,
                                 String characterName,
                                 String gender,
                                 String raceId,
                                 String professionId,
                                 String portraitUrl,
                                 String background) {
        return update(characterId, userId, characterName, gender, raceId, professionId,
                portraitUrl, background, null);
    }

    /**
     * 改 NPC 卡（批次 95，契约 §88.1）：身份类 6 项 + **可选数值 7 项**。
     *
     * <p>`numeric` 为 `null` / 全空时与旧行为**一字不变**（只改身份类非空项）；
     * 带了数值时先按 §88.1 的顺序校验 1→8（任一不过 → **整笔不写**），再落库。
     */
    @Transactional
    public CharacterEntity update(String characterId,
                                 String userId,
                                 String characterName,
                                 String gender,
                                 String raceId,
                                 String professionId,
                                 String portraitUrl,
                                 String background,
                                 CharacterDtos.CharacterNumericPatch numeric) {
        // （D164 / 契约 §134）：NPC 线的两类卡（NPC / 固定物建筑）都走这一个改卡入口。
        return update(characterId, userId, characterName, gender, raceId, professionId,
                portraitUrl, null, null, background, numeric);
    }

    /** 改卡（D165 / 契约 §135）：三态立绘一起收；`null` = 不改，空串 = 清空回默认。 */
    @Transactional
    public CharacterEntity update(String characterId,
                                  String userId,
                                  String characterName,
                                  String gender,
                                  String raceId,
                                  String professionId,
                                  String portraitUrl,
                                  String portraitLowUrl,
                                  String portraitDeadUrl,
                                  String background,
                                  CharacterDtos.CharacterNumericPatch numeric) {
        CharacterEntity character = requireOwnedBy(characterId, userId);
        return updateOfKind(character.getCharacterKind(), characterId, userId,
                characterName, gender, raceId, professionId,
                portraitUrl, portraitLowUrl, portraitDeadUrl, background, numeric);
    }

    /** 改身份类字段的**唯一实现**：**只改非空项**（契约 §5.1），两类卡共用；数值走带 patch 的重载。 */
    @Transactional
    public CharacterEntity updateOfKind(String kind,
                                        String characterId,
                                        String userId,
                                        String characterName,
                                        String gender,
                                        String raceId,
                                        String professionId,
                                        String portraitUrl,
                                        String background) {
        return updateOfKind(kind, characterId, userId, characterName, gender, raceId,
                professionId, portraitUrl, null, null, background, null);
    }

    /**
     * 改卡的**唯一实现**（批次 95 起多了数值 patch）：契约 §5.1 的「只改非空项」、§88.1 的数值编辑。
     *
     * <p>顺序（顺序本身是判据）：卡主与类别（`40302` / `40406`）→ 引用校验（`40400`）→
     * 玩家卡职业锁（`40000`，§80.2）→ **玩家卡身份锁（角色名 / 性别 / 种族 → `40000`，批次 105 / §97.1）**
     * → **数值校验 1..8（§88.1）** → 战役锁（立绘 / 角色介绍 → `40960`，§91.9 / §97.1）→ 写身份类字段 → 写数值。
     * 数值校验放在所有写入之前，因此任一失败都是「整笔不写」（事务内一个字段都没改）。
     */
    @Transactional
    public CharacterEntity updateOfKind(String kind,
                                        String characterId,
                                        String userId,
                                        String characterName,
                                        String gender,
                                        String raceId,
                                        String professionId,
                                        String portraitUrl,
                                        String portraitLowUrl,
                                        String portraitDeadUrl,
                                        String background,
                                        CharacterDtos.CharacterNumericPatch numeric) {
        CharacterEntity character = requireOwnedBy(characterId, userId, kind);

        // 「改」也是写引用：新的 raceId / professionId 同样要真实存在（校验第 8 条）
        referenceValidator.requireRace(raceId);
        referenceValidator.requireProfession(professionId);

        // 批次 83 / D104（契约 §80.1 / 业务规则 §36 R3）：**玩家角色卡的职业不可修改**。
        // 判据 = 「请求给了 professionId（**含空串 = 清空**）且与当前值不同」；相同值 / 未传放行。
        // 放在引用校验之后：换一个不存在的职业仍先报 40400（引用校验的既有判序不变）。
        if (CharacterKinds.PLAYER.equals(kind) && professionId != null
                && !professionId.equals(character.getProfessionId())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "玩家角色卡的职业不可修改");
        }

        // 批次 105（用户 2026-11-18）：**玩家角色卡的角色名 / 性别 / 种族不可修改**。
        // 判据与职业锁同一写法：请求给了且与当前值不同才拒（相同值 / 未传放行，幂等补丁不受影响）。
        // 放在引用校验之后：换一个不存在的种族仍先报 40400（既有判序不变）。
        if (CharacterKinds.PLAYER.equals(kind)) {
            if (characterName != null && !characterName.isBlank()
                    && !characterName.equals(character.getCharacterName())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "玩家角色卡的角色名不可修改");
            }
            if (gender != null && !gender.equals(character.getGender())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "玩家角色卡的性别不可修改");
            }
            if (raceId != null && !raceId.equals(character.getRaceId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "玩家角色卡的种族不可修改");
            }
        }

        // 批次 99 第二部分（D122 / 契约 §91.9）：**立绘**在战役外不得改。
        // 拦截器拦不到请求体，所以判定在这里；判据 = 「请求给了 portraitUrl 且与库里存的自定义值不同」
        // （空串 = 清空自定义、回到默认立绘，同样是一次"改动"）。
        // 批次 105：**角色介绍**也进同一条锁（用户 2026-11-18：战役中角色介绍不可编辑），判据同「真变化才拦」。
        if (CharacterKinds.PLAYER.equals(kind) && portraitUrl != null
                && !normalizePortrait(portraitUrl).equals(normalizePortrait(character.getPortraitUrl()))) {
            campaignLockService.assertAdjustable(characterId, null);
        }
        if (CharacterKinds.PLAYER.equals(kind) && portraitLowUrl != null
                && !normalizePortrait(portraitLowUrl).equals(normalizePortrait(character.getPortraitLowUrl()))) {
            campaignLockService.assertAdjustable(characterId, null);
        }
        if (CharacterKinds.PLAYER.equals(kind) && portraitDeadUrl != null
                && !normalizePortrait(portraitDeadUrl).equals(normalizePortrait(character.getPortraitDeadUrl()))) {
            campaignLockService.assertAdjustable(characterId, null);
        }
        if (CharacterKinds.PLAYER.equals(kind) && background != null
                && !background.equals(normalizeBackground(character.getBackground()))) {
            campaignLockService.assertAdjustable(characterId, null);
        }

        // 批次 95（契约 §88.1）：数值校验 1..8 全部通过前一个字段都不写
        if (numeric != null && numeric.hasAny()) {
            applyNumericEdit(character, numeric, raceId, professionId);
        }

        if (characterName != null && !characterName.isBlank()) {
            character.setCharacterName(characterName);
        }
        if (gender != null) {
            character.setGender(gender);
        }
        if (raceId != null) {
            character.setRaceId(raceId);
        }
        if (professionId != null) {
            // 批次 100（2026-11-15）：清空职业时**落 NULL**，不落空串——「无职业」的表示
            // 全项目只有一种（`profession_id` 为空 / NULL，§80.1 / §36 R1）；
            // 落空串会让 `is null` 类判据与 `is blank` 类判据分叉。
            character.setProfessionId(isBlank(professionId) ? null : professionId);
            // 契约 §88.1 写库：professionId 被改成空（无职业）时 profession_level 一并置 NULL
            if (isBlank(professionId)) {
                character.setProfessionLevel(null);
            }
        }
        if (portraitUrl != null) {
            character.setPortraitUrl(portraitUrl);
        }
        // （D165 / 契约 §135）：残血 / 死亡立绘同一条「只改非空项」；空串 = 清空回默认图。
        if (portraitLowUrl != null) {
            character.setPortraitLowUrl(portraitLowUrl);
        }
        if (portraitDeadUrl != null) {
            character.setPortraitDeadUrl(portraitDeadUrl);
        }
        if (background != null) {
            character.setBackground(background);
        }
        // 批次 96（契约 §89.2 第 2 行）：NPC 数值编辑也是上限公式的重算入口。
        // 放在身份类字段（raceId / professionId / professionLevel）**写完之后**：公式里的
        // 「种族族值」与「职业等级项」必须是本次请求后的最终值（同一请求改种族 / 职业也要算对）。
        //
        // 批次 100（2026-11-15）：**改种族 / 改职业同样是公式输入的变化**，所以它们也触发重算——
        // 否则「清空职业」这类请求会让上限继续带着旧职业等级项（界面上改了职业、上限却不动）。
        boolean capsRecompute = (numeric != null && numeric.hasAny())
                || raceId != null || professionId != null;
        if (capsRecompute) {
            CharacterCapService.Caps caps = capService.recomputeFor(character);
            // §88.1：五项属性同时保存时当前值回满（生命 / 精神当前值 = 新上限）；
            // 只改等级 / 职业等级 / 种族 / 职业时当前值一个字节都不动（§89.2：上限变化不补满、不夹取）。
            if (numeric != null && numeric.attributeCount() == 5) {
                character.setHealthPoint(caps.maxHealthPoint());
                character.setSpiritPoint(caps.maxSpiritPoint());
            }
        }
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    // ---------- 改卡：数值编辑（批次 95，契约 §88.1 / 业务规则 §40 R2 / R3）----------

    /** 建卡初始属性点额度（业务规则 §4.5 第 2 条；编辑入口的额度基数，§40 R2）。 */
    private static final int ATTRIBUTE_POINTS_BASE = 10;

    /** 角色轨每升 1 级另发的属性点（批次 84 / 业务规则 §37 R2；编辑入口按等级推算，§40 R2）。 */
    private static final int ATTRIBUTE_POINTS_PER_LEVEL = 5;

    /**
     * NPC 改卡的数值编辑（契约 §88.1）：先按**顺序 1..8** 校验，全过后再写库；任一不过 → 整笔不写。
     *
     * <p>判定里的「等级」= 本次请求传了就用本次值，否则用库里的当前值；两者都空按 **0**
     * （§88.1 末段 / §88.2 第 3 条；库里历史负值按 0 读，与空值同一兜底）。
     *
     * <p>校验顺序（错误码复用既有，不新增）：
     * <ol>
     *   <li>`level < 0` → `40000`；</li>
     *   <li>`professionLevel < 0` → `40000`；</li>
     *   <li>给了 `professionLevel` 但（本次请求后的）该卡无职业 → `40000`；</li>
     *   <li>五项属性只给一部分 → `40000`（同建卡 §25.2 第 2 条）；</li>
     *   <li>任一项属性 < 该种族种族值（缺行 / NULL 按 0）→ `40010`；</li>
     *   <li>任一项属性 > 等级 × 10（等级空按 0）→ `40000`（§19.3 的「写基础属性必过上限」）；</li>
     *   <li>`Σ(属性 − 种族值) > 10 + 5 × max(0, 等级 − 1)` → `40000`（额度不足）；</li>
     *   <li>不传属性、只改等级 / 职业等级时，卡已有属性任一项 > 新等级 × 10 → `40000`。</li>
     * </ol>
     *
     * <p>写库（§88.1；生命 / 精神上限的重算见批次 96 / §89.2）：
     * <ul>
     *   <li>传了 `level` / `professionLevel` → 写对应列；</li>
     *   <li>**属性五项同时传**时：写五项、`attr_point = 额度 − Σ(属性 − 种族值)`、
     *       生命 / 精神两列上限由 {@link CharacterCapService} 重算并**把当前值回满**、
     *       `max_stamina_point = stamina_point = 等级 × 2 + 敏捷`、
     *       `action_point = 行动点上限`（唯一公式 {@link CharacterProgressService#actionPointCapOf}）；</li>
     *   <li>**只改等级 / 职业等级**时：写等级列；生命 / 精神两列上限**照 §89.2 重算**
     *       （等级与职业等级都是公式输入），但资源当前值、`attr_point`、`action_point` 都**不动**
     *       （上限变化不补满 / 不夹取）。</li>
     * </ul>
     *
     * <p>⚠️ 生命 / 精神上限的重算**不在本方法里**：本方法只写公式输入；调用方
     * {@link #updateOfKind} 在身份类字段（种族 / 职业）也写完之后，用
     * {@link CharacterCapService#recomputeFor(CharacterEntity)} 统一重算——否则同一请求里
     * 「改种族 + 改属性」会用旧种族族值算上限。
     */
    private void applyNumericEdit(CharacterEntity character,
                                  CharacterDtos.CharacterNumericPatch numbers,
                                  String requestRaceId,
                                  String requestProfessionId) {
        Integer requestLevel = numbers.level();
        Integer requestProfessionLevel = numbers.professionLevel();

        // 第 1 / 2 条：负值一律 40000
        if (requestLevel != null && requestLevel < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "等级不得为负");
        }
        if (requestProfessionLevel != null && requestProfessionLevel < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "职业等级不得为负");
        }

        // 「该卡（本次请求后）有没有职业」：本次传了 professionId 就用本次，否则用库里的；空 / 空白 = 无职业
        String effectiveProfessionId = requestProfessionId != null
                ? requestProfessionId : character.getProfessionId();
        boolean hasProfession = !isBlank(effectiveProfessionId);
        // 第 3 条：无职业不能有职业等级
        if (requestProfessionLevel != null && !hasProfession) {
            throw new BizException(ErrorCode.PARAM_INVALID, "无职业的角色卡不能提交职业等级");
        }

        int attributeCount = numbers.attributeCount();
        // 第 4 条：五项属性同给同省（0 项 = 都不改，合法）
        if (attributeCount > 0 && attributeCount < 5) {
            throw new BizException(ErrorCode.PARAM_INVALID, "五项属性必须同时提供");
        }

        // 判定用的等级：本次传了就用本次，否则用库里的；两者都空 / 历史负值都按 0
        Integer resolvedLevel = requestLevel != null ? requestLevel : character.getLevel();
        int levelForCheck = resolvedLevel == null ? 0 : Math.max(0, resolvedLevel);
        int attrCap = clampToInt(10L * levelForCheck);

        int strength = 0;
        int constitution = 0;
        int spirit = 0;
        int agility = 0;
        int charm = 0;
        long allocated = 0;
        RaceAttrs race = RaceAttrs.ZERO;
        if (attributeCount == 5) {
            strength = numbers.strength();
            constitution = numbers.constitution();
            spirit = numbers.spirit();
            agility = numbers.agility();
            charm = numbers.charm();

            // 第 5 条：不得低于种族值（没有种族行 / 列为 NULL → 按 0，见 RaceAttrService#raceValues）
            race = raceAttrService.raceValues(
                    requestRaceId != null ? requestRaceId : character.getRaceId());
            if (strength < race.strength()
                    || constitution < race.constitution()
                    || spirit < race.spirit()
                    || agility < race.agility()
                    || charm < race.charm()) {
                throw new BizException(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID,
                        "属性不得低于种族值（" + race.strength() + " / " + race.constitution()
                                + " / " + race.spirit() + " / " + race.agility() + " / " + race.charm() + "）");
            }

            // 第 6 条：任一项 > 等级 × 10
            requireWithinAttributeCap("力量", strength, attrCap);
            requireWithinAttributeCap("体质", constitution, attrCap);
            requireWithinAttributeCap("精神", spirit, attrCap);
            requireWithinAttributeCap("敏捷", agility, attrCap);
            requireWithinAttributeCap("魅力", charm, attrCap);

            // 第 7 条：Σ(属性 − 种族值) 不得超过额度 = 10 + 5 × max(0, 等级 − 1)
            allocated = (long) (strength - race.strength())
                    + (constitution - race.constitution())
                    + (spirit - race.spirit())
                    + (agility - race.agility())
                    + (charm - race.charm());
            long quota = quotaOf(levelForCheck);
            if (allocated > quota) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "属性点额度不足：已分配 " + allocated + " 点，等级 " + levelForCheck
                                + " 的额度只有 " + quota + " 点（10 + 5 × max(0, 等级 − 1)）");
            }
        } else if (requestLevel != null || requestProfessionLevel != null) {
            // 第 8 条：只改等级 / 职业等级、不传属性时，已有属性不得超新等级上限（等级不能降到属性之上）
            requireExistingAttributesWithinCap(character, attrCap);
        }

        // ---------- 校验全过：落库 ----------
        if (requestLevel != null) {
            character.setLevel(requestLevel);
        }
        if (requestProfessionLevel != null) {
            character.setProfessionLevel(requestProfessionLevel);
        }
        if (attributeCount == 5) {
            character.setStrength(strength);
            character.setConstitution(constitution);
            character.setSpirit(spirit);
            character.setAgility(agility);
            character.setCharm(charm);
            // attr_point = 额度 − 已分配（≥ 0 由校验 7 保证）
            character.setAttrPoint(clampToInt(quotaOf(levelForCheck) - allocated));

            // 批次 96（契约 §89.2）：生命 / 精神两列上限**不在这里写**——唯一公式实现在
            // CharacterCapService，由调用方 {@link #updateOfKind} 在身份类字段写完后统一重算
            // （见那里；当前值的「回满」也在重算之后按新上限做）。
            int maxStaminaPoint = clampToInt(2L * levelForCheck + agility);
            character.setMaxStaminaPoint(maxStaminaPoint);
            character.setStaminaPoint(maxStaminaPoint);

            // action_point = 行动点上限（唯一公式；职业项按「本次请求后的职业」计入）
            character.setActionPoint(progressService.actionPointCapOf(
                    levelForCheck, effectiveProfessionId,
                    requestProfessionLevel != null ? requestProfessionLevel : character.getProfessionLevel()));
        }
    }

    /** 属性点额度 = `10 + 5 × max(0, 等级 − 1)`（业务规则 §40 R2，编辑入口唯一实现）。 */
    private static long quotaOf(int level) {
        return ATTRIBUTE_POINTS_BASE + (long) ATTRIBUTE_POINTS_PER_LEVEL * Math.max(0, level - 1);
    }

    /** 第 6 条的单一项判据（点名字段与上限，便于前端/测试分辨是哪一项超了）。 */
    private static void requireWithinAttributeCap(String label, int value, int attrCap) {
        if (value > attrCap) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "属性超过上限（等级 × 10 = " + attrCap + "）：" + label + " " + value + " > " + attrCap);
        }
    }

    /** 第 8 条：卡已有属性读出 NULL 按 0，任一项 > 新等级上限 → `40000`。 */
    private static void requireExistingAttributesWithinCap(CharacterEntity character, int attrCap) {
        requireWithinAttributeCap("力量", nonNull(character.getStrength()), attrCap);
        requireWithinAttributeCap("体质", nonNull(character.getConstitution()), attrCap);
        requireWithinAttributeCap("精神", nonNull(character.getSpirit()), attrCap);
        requireWithinAttributeCap("敏捷", nonNull(character.getAgility()), attrCap);
        requireWithinAttributeCap("魅力", nonNull(character.getCharm()), attrCap);
    }

    /** long → int 收敛（极端等级 / 属性组合下不静默溢出成负数）。 */
    private static int clampToInt(long value) {
        return (int) Math.min(Integer.MAX_VALUE, value);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 立绘的「同一值」判据（D122 / 契约 §91.9）：列里存的是**自定义**立绘，`null` 与空串都表示
     * 「没有自定义立绘」（契约 §4.3：默认立绘只在读侧解析）。比较前统一成空串，避免
     * `null → ""` 这种同义请求被当成改动、误触 40960。
     */
    private static String normalizePortrait(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 角色介绍的「同一值」判据（批次 105）：背景列允许空串与 null 两种「没有内容」的写法，
     * 比较前统一成空串——避免把 null → 空串 这种同义请求当成改动、误触战役锁的 40960。
     */
    private static String normalizeBackground(String value) {
        return value == null ? "" : value;
    }

    /** 启停 NPC 卡（§5.1）。签名冻结，理由同 {@link #create}。 */
    @Transactional
    public CharacterEntity setStatus(String characterId, String userId, String status) {
        // （D164 / 契约 §134）：NPC 线包含固定物建筑，启停走同一个入口。
        CharacterEntity character = requireOwnedBy(characterId, userId);
        character.setStatus(status);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    /**
     * 启用 / 停用（两类卡共用）。
     *
     * ❓ **「停用」到底挡住什么，还没有口径** → 与书架同源的那条未决（Q-58 一类的对外语义）。
     * 这里**刻意不发明规则**：它只是一个状态字段，不产生任何副作用，也没有状态机前置检查
     * （契约里没有给角色卡的 40902），所以重复启用 / 重复停用都是幂等的。
     */
    @Transactional
    public CharacterEntity setStatusOfKind(String kind, String characterId, String userId, String status) {
        CharacterEntity character = requireOwnedBy(characterId, userId, kind);
        character.setStatus(status);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    // ---------- 转让 ----------

    /**
     * 转让 **NPC** 卡（Q-45）：接收方必须是**店家**账号（复用 {@code UserService.requireShopAccount}）。
     *
     * 顺序是有意的：**先判卡主**（40302）再校验接收方——否则别人可以拿我的卡去试
     * "这个用户ID存不存在 / 是不是玩家"，等于开了一个探测接口。
     *
     * 契约 §43 收尾（D62-③）：成功路径在**同一事务**里把该 NPC 的复制授权行全部置 `REVOKED`。
     * ⚠️ 这是**数据卫生、不是拦截**——有效授权本来就靠读取时判定（`from_user_id = 当前卡主`），
     * 转让后旧授权自动失效；这段只是让授权列表别留着"显示有效却复制不了"的行
     * （与契约 §42 世界观转让同一条做法）。
     */
    @Transactional
    public CharacterEntity transfer(String characterId, String fromUserId, String toUserId) {
        CharacterEntity character = requireOwnedBy(characterId, fromUserId, CharacterKinds.NPC);
        // 接收方不存在 → 40400；存在但不是店家 → 40000（都是 requireShopAccount 抛的）
        userService.requireShopAccount(toUserId);
        character.setUserId(toUserId);
        character.setUpdatedAt(LocalDateTime.now());
        revokeAllSharesForCharacter(characterId);
        return character;
    }

    /** 该 NPC 的复制授权行全部置 `REVOKED`（已在 `REVOKED` 的不重复写时间戳）。 */
    private void revokeAllSharesForCharacter(String characterId) {
        LocalDateTime now = LocalDateTime.now();
        for (CharacterShareEntity share : shareRepository.findByCharacterIdOrderByCreatedAtAsc(characterId)) {
            if (!CharacterShareStatuses.REVOKED.equals(share.getStatus())) {
                share.setStatus(CharacterShareStatuses.REVOKED);
                share.setUpdatedAt(now);
            }
        }
    }

    /**
     * 转让**玩家卡**（§14.2）：接收方必须是**玩家**账号；**转给自己 → 40000**。
     *
     * 判卡主仍在最前（40302），理由同上——不能让非卡主拿别人的卡去探测账号类型。
     * 自转要挡是因为它没有任何意义（卡还是你的），而契约 §14.2 明确要求 40000。
     */
    @Transactional
    public CharacterEntity transferToPlayer(String characterId, String fromUserId, String toUserId) {
        CharacterEntity character = requireOwnedBy(characterId, fromUserId, CharacterKinds.PLAYER);
        if (toUserId.equals(fromUserId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不能把角色卡转让给自己");
        }
        requirePlayerAccount(toUserId);
        character.setUserId(toUserId);
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    /**
     * 目标账号必须是**玩家**（§14.2：玩家卡只能转给玩家）。
     *
     * 为什么就地判、而不是调 `UserService`：`user/` 不在本任务 write scope，而
     * `UserService` 目前只有 `requireShopAccount`（**没有 `requirePlayerAccount`**）。
     * 所以这里判一次，**替换点只此一处**——等 `UserService` 长出 `requirePlayerAccount`
     * （开团"拉人只能店家拉、目标必须是玩家"也要用同一个判定），把这两行换成一行调用即可，
     * 不会出现两处各写一份类型判定。
     *
     * 错误码与 `requireShopAccount` 对齐：账号不存在 → 40400；存在但类型不对 → 40000。
     */
    private UserEntity requirePlayerAccount(String userId) {
        UserEntity user = userService.requireById(userId);
        if (!Roles.PLAYER.equals(user.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是玩家");
        }
        return user;
    }
}
