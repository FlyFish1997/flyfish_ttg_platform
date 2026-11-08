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
 * ⚠️ **数值列的写入面只有两处**（契约 §25；契约 §28D35 扩到玩家卡）：`create` 与
 * `createPlayer` **都**经 {@link #applyNumbers} 写等级 + 五项属性 + 由服务端推导的三种上限与当前值；
 * （契约 §45）起**经验到账**走 {@link CharacterProgressService#applyExperience}（写 `exp` /
 * `profession_exp` / 两轨等级 / 升级后的上限）。不给数值的旧请求一个字符也不写（§25.2 第 6 条）；
 * 改卡接口（`update` / `updateOfKind`）**签名里没有数值字段**，不是"忘了判"。
 */
@Service
public class CharacterService {

    /** 属性自由分配**固定 10 点**、不随种族变化（业务规则契约 §4.5 第 2 条）。 */
    private static final int FREE_ATTRIBUTE_POINTS = 10;

    /**
     * 等级未填时按 **1** 读——与 {@code BattleService.DEFAULT_LEVEL} / {@code CharacterStaminaStore}
     * 同一读法（契约 §25.3「全队一条读法」）。
     */
    private static final int DEFAULT_LEVEL = 1;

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

    public CharacterService(CharacterRepository repository,
                            UserService userService,
                            ReferenceValidator referenceValidator,
                            RaceAttrService raceAttrService,
                            CharacterShareRepository shareRepository,
                            CharacterProgressService progressService,
                            CharacterStaminaStore staminaStore,
                            RaceRepository raceRepository) {
        this.repository = repository;
        this.userService = userService;
        this.referenceValidator = referenceValidator;
        this.raceAttrService = raceAttrService;
        this.shareRepository = shareRepository;
        this.progressService = progressService;
        this.staminaStore = staminaStore;
        this.raceRepository = raceRepository;
    }

    /**
     * 角色卡视图装配（契约 §45.3）：**所有返回 {@code NpcCharacterView} 的端点都经这里**。
     *
     * 两个由等级直接算的派生字段在 DTO 里算；`professionExpToNextLevel` 要读职业曲线表，
     * 所以借成长服务的同一个读口——这样"视图字段怎么算"也只有一个真源。
     *
     * **体力两项**（契约 §60.1 第 2 条）：上限按公式推导（含天赋 / 被动技能 / 装备敏捷，
     * 不含临时状态），当前值仍取库存值。**但"没给就不写"的口径不变**（§25.2 第 7 条）：
     * 建卡时没写数值（两列都是 `NULL`）的卡，视图里这两项仍是 `NULL`，不会被推导成 2。
     */
    public CharacterDtos.NpcCharacterView viewOf(CharacterEntity character) {
        CharacterStaminaStore.Stamina stamina = derivedStaminaOrNull(character);
        // （批次 86，契约 §83.3）：行动点上限是推导值（唯一公式在 progressService），
        // 只算不查库；当前值若是 NULL，「视图按上限读」的兜底在 DTO 的 of 里做。
        int actionPointCap = progressService.actionPointCapOf(
                character.getLevel(), character.getProfessionId(), character.getProfessionLevel());
        return CharacterDtos.NpcCharacterView.of(
                character, raceNameOf(character),
                progressService.professionExpToNextLevel(character),
                stamina == null ? null : stamina.current(),
                stamina == null ? null : stamina.cap(),
                actionPointCap);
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
     * {@code derivedStaminaOrNull} / {@code professionExpToNextLevel}（同样逐卡读库）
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
     * 视图用的体力推导值；**两列都为 `NULL` → 返回 `null`**（未初始化的卡，视图照旧给 `null`）。
     *
     * 这样两个口径同时成立：`max_stamina_point` 列非真源（有值时按公式推导），
     * 而「建卡没给数值 → 视图 17 项全 `null`」（契约 §25.2 第 7 条 / §28.2 第 6 条）不被推翻。
     */
    private CharacterStaminaStore.Stamina derivedStaminaOrNull(CharacterEntity character) {
        if (character == null || character.getCharacterId() == null) {
            return null;
        }
        if (character.getStaminaPoint() == null && character.getMaxStaminaPoint() == null) {
            return null;
        }
        return staminaStore.of(character.getCharacterId());
    }

    // ---------- 建卡 ----------

    /**
     * 建 NPC 卡（§5 + 契约 §25§25.2 的数值输入）。
     *
     * `numbers` 六项全可空：全空时行为与（契约 §25）之前**一字不变**（§25.2 第 6 条）。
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
        return createOfKind(CharacterKinds.NPC, ownerId,
                characterName, gender, raceId, professionId, portraitUrl, background, numbers);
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
        return createOfKind(CharacterKinds.PLAYER, ownerId,
                characterName, gender, raceId, professionId, portraitUrl, background, numbers);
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
                                         String background,
                                         CharacterDtos.CharacterNumbers numbers) {
        // 校验第 8 条：卡主必须真实存在（由服务端按当前登录者填，请求体里没有这一项）
        userService.requireById(ownerId);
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
        character.setBackground(background);
        // 数值对两类卡同一条规则（§25.2 / §28.2）：六项全空时 applyNumbers 是空操作，旧请求行为不变
        applyNumbers(character, numbers, raceId);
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
     * 校验顺序照契约 §25.2 逐条落地，**顺序本身是判据**（同一条错误码可能对应多处问题时，
     * 先报哪一条由契约固定）：
     *
     * 1. `level < 0` → `40000`；
     * 2. 五项属性**只给一部分** → `40000`；
     * 3. 任一项属性 `< 0` → `40000`；
     * 4. 任一项属性 `< 该种族族值`（缺行 / NULL 按 0）→ `40010`；
     * 5. `Σ(属性 − 种族值) ≠ 10` → `40010`；
     * 6. 五项都不给 → 数值列**全部保持 NULL**（提前返回，旧请求一字不变）；
     * 7. 只给 `level` → 只写 `level`，上限与当前值不写（缺属性不猜）。
     *
     * 派生值（§25.3）：
     * `max_health_point = 体质`、`max_spirit_point = 精神`、
     * `max_stamina_point = (level ?? 1) × 2 + 敏捷`，三个当前值**一律初始化为对应上限**。
     * 等级未填按 **1** 读，与 {@code BattleService.DEFAULT_LEVEL} 同一读法。
     *
     * <p>（批次 86，契约 §83.2）写数值这一支还追加一项：`action_point = 行动点上限`
     * （`floor(等级/10) + floor(职业等级/10) + 1`；等级取本次写入值 / NULL 按 1，职业等级建卡恒空 → 0）。
     * 「只给等级、不给属性」那一支（第 7 条）**不写**行动点——列留空按上限读，与其余推导列同一口径。
     */
    private void applyNumbers(CharacterEntity character,
                              CharacterDtos.CharacterNumbers numbers,
                              String raceId) {
        Integer level = numbers.level();

        // 第 1 条：等级不得为负
        if (level != null && level < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "等级不得为负");
        }

        int attributeCount = numbers.attributeCount();
        // 第 2 条：五项属性必须同时提供（0 项 = 都不给，走第 6 条，不算"只给一部分"）
        if (attributeCount > 0 && attributeCount < 5) {
            throw new BizException(ErrorCode.PARAM_INVALID, "五项属性必须同时提供");
        }

        // 第 6 / 7 条：等级给了就写；属性一项都没给就到此为止（上限与当前值留空，不猜）
        if (level != null) {
            character.setLevel(level);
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

        // 第 5 条：自由分配点必须正好 10 点（固定 10，不随种族变化）
        int allocated = (strength - race.strength())
                + (constitution - race.constitution())
                + (spirit - race.spirit())
                + (agility - race.agility())
                + (charm - race.charm());
        if (allocated != FREE_ATTRIBUTE_POINTS) {
            throw new BizException(ErrorCode.ATTRIBUTE_ALLOCATION_INVALID);
        }

        character.setStrength(strength);
        character.setConstitution(constitution);
        character.setSpirit(spirit);
        character.setAgility(agility);
        character.setCharm(charm);

        // §25.3：上限由属性推导（种族 / 职业 / 天赋 / 物品修正本批取 0），当前值 = 上限
        int maxHealthPoint = constitution;
        character.setMaxHealthPoint(maxHealthPoint);
        character.setHealthPoint(maxHealthPoint);

        int maxSpiritPoint = spirit;
        character.setMaxSpiritPoint(maxSpiritPoint);
        character.setSpiritPoint(maxSpiritPoint);

        int levelForFormula = level == null ? DEFAULT_LEVEL : level;
        int maxStaminaPoint = levelForFormula * 2 + agility;
        character.setMaxStaminaPoint(maxStaminaPoint);
        character.setStaminaPoint(maxStaminaPoint);

        // （批次 86，契约 §83.2）：行动点在建卡写数值这一支初始化为上限。
        // 等级取本次写入值（NULL 按 1 读）；职业等级建卡恒空 → 职业项按 0。
        character.setActionPoint(progressService.actionPointCapOf(levelForFormula, null));
    }

    // ---------- 取卡：读与写两个入口，错误码不同 ----------

    /** NPC 读入口（§5）。 */
    @Transactional(readOnly = true)
    public CharacterEntity requireVisibleTo(String characterId, String viewerId) {
        return requireVisibleTo(characterId, viewerId, CharacterKinds.NPC);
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

    /** NPC 写入口（§5）。 */
    @Transactional(readOnly = true)
    public CharacterEntity requireOwnedBy(String characterId, String userId) {
        return requireOwnedBy(characterId, userId, CharacterKinds.NPC);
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
     * 取出来并断言它的类别是**已知的两种之一**（见 {@link #requireVisibleToAnyKind}）。
     *
     * 用 `equals` 逐个比而**不是** `List.contains`：`contains(null)` 在不可变列表上会抛 NPE，
     * 那就把"数据里类别为空"报成了 `50000`——它是数据问题，不该表现为"服务器坏了"。
     */
    private CharacterEntity requireKnownKind(String characterId) {
        CharacterEntity character = repository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        String kind = character.getCharacterKind();
        if (!CharacterKinds.NPC.equals(kind) && !CharacterKinds.PLAYER.equals(kind)) {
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

    /** 「我的 NPC」（§5.1）。 */
    @Transactional(readOnly = true)
    public List<CharacterEntity> listMine(String userId) {
        return listMine(userId, CharacterKinds.NPC);
    }

    /** 「我名下的某类卡」：**卡主=我 且 类别匹配**，两条一起过滤（过滤在查询里，不靠调用方记得）。 */
    @Transactional(readOnly = true)
    public List<CharacterEntity> listMine(String userId, String kind) {
        return repository.findByUserIdAndCharacterKindOrderByCreatedAtDesc(userId, kind);
    }

    // ---------- 改卡 ----------

    /** 改 NPC 卡（§5.1）。签名冻结，理由同 {@link #create}。 */
    @Transactional
    public CharacterEntity update(String characterId,
                                 String userId,
                                 String characterName,
                                 String gender,
                                 String raceId,
                                 String professionId,
                                 String portraitUrl,
                                 String background) {
        return updateOfKind(CharacterKinds.NPC, characterId, userId,
                characterName, gender, raceId, professionId, portraitUrl, background);
    }

    /** 改身份类字段的**唯一实现**：**只改非空项**（契约 §5.1），两类卡共用。 */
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
            character.setProfessionId(professionId);
        }
        if (portraitUrl != null) {
            character.setPortraitUrl(portraitUrl);
        }
        if (background != null) {
            character.setBackground(background);
        }
        character.setUpdatedAt(LocalDateTime.now());
        return character;
    }

    /** 启停 NPC 卡（§5.1）。签名冻结，理由同 {@link #create}。 */
    @Transactional
    public CharacterEntity setStatus(String characterId, String userId, String status) {
        return setStatusOfKind(CharacterKinds.NPC, characterId, userId, status);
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
