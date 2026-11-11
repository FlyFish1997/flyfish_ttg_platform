package com.flyfish.prd.character;

import com.flyfish.prd.characterability.CharacterSkillEntity;
import com.flyfish.prd.characterability.CharacterSkillRepository;
import com.flyfish.prd.characterability.CharacterTalentEntity;
import com.flyfish.prd.characterability.CharacterTalentRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.CharacterItemEntity;
import com.flyfish.prd.item.CharacterItemRepository;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * NPC 复制（D61，契约 §43）。
 *
 * 两组口径落在这里：
 *
 * **1. 复制资格（§43.4 第 2 / 3 条）**
 * <ul>
 *   <li>卡主**自复制**：不需要授权、不消耗任何授权行；</li>
 *   <li>被授权者：必须持有**有效授权** = `status = ACTIVE` **且** `from_user_id` = NPC **当前卡主**
 *       ——判定放在读取时，所以卡片转让之后旧授权自动失效（与剧本分享 / 建筑复制同一条做法）；</li>
 *   <li>否则 `40307`；玩家角色卡不可复制 → `40000`；NPC 不存在 / 类别不符 → `40406`。</li>
 * </ul>
 *
 * **2. 全卡复制（§43.4 第 4 条，同事务）**
 * 新卡（新 id、卡主=调用者、`kind = NPC`、`status = ACTIVE`、名字加「（副本）」、身份与 17 个数值列
 * 照抄，空值保持空）+ `T_CHARACTER_ITEM` 的 `HELD` 行 + `T_CHARACTER_TALENT` / `T_CHARACTER_SKILL`
 * 的**全部行**（status 与 source_type / source_id 原样）。**不复制**战役角色行 / 角色状态 / 操作日志，
 * **不记来源**。被授权者复制成功后该授权行置 `USED` + `used_at`（一次一复制，§43.4 第 5 条）。
 *
 * <p>（批次 96，契约 §89.2 第 8 行）：`max_health_point` / `max_spirit_point` 是**公式落点列**，
 * 复制品**不沿用源卡的上限列**——子行抄完后按副本自己的数值重算（见 {@link #copy}）。
 * 当前值 `health_point` / `spirit_point` 仍照抄、不夹取不补满。
 *
 * <h2>为什么子表用 {@link JdbcTemplate} 而不是各自的仓储</h2>
 *
 * 物品 / 天赋 / 技能三张表的实体构造器与工厂方法都是**包内可见**（它们的模块各自负责创建），
 * 而本包不能改那三个包。复制是"逐行照抄 + 新主键"，用 INSERT 语句最直接；{@link JdbcTemplate}
 * 与 JPA 共用同一个事务连接，所以整卡复制仍在**同一事务**里（§43.4 第 4 条）。
 */
@Service
public class CharacterCloneService {

    /** 复制品名字固定后缀（§43.4 第 4 条；同名允许——角色卡没有唯一约束）。 */
    static final String CLONE_NAME_SUFFIX = "（副本）";

    /** 与 {@code T_CHARACTER.character_name} 的列宽一致（契约 §43.2 / §5）。 */
    private static final int MAX_NAME_LENGTH = 200;

    private final CharacterRepository characterRepository;
    private final CharacterShareRepository shareRepository;
    private final UserRepository userRepository;
    private final CharacterItemRepository itemRepository;
    private final CharacterTalentRepository talentRepository;
    private final CharacterSkillRepository skillRepository;
    private final JdbcTemplate jdbc;
    /**
     * 生命 / 精神上限公式的唯一实现（批次 96，契约 §89.2 第 8 行）：复制品不能沿用源卡的上限列，
     * 抄完子行后按副本自己的数值重算。
     */
    private final CharacterCapService capService;

    public CharacterCloneService(CharacterRepository characterRepository,
                                 CharacterShareRepository shareRepository,
                                 UserRepository userRepository,
                                 CharacterItemRepository itemRepository,
                                 CharacterTalentRepository talentRepository,
                                 CharacterSkillRepository skillRepository,
                                 JdbcTemplate jdbc,
                                 CharacterCapService capService) {
        this.characterRepository = characterRepository;
        this.shareRepository = shareRepository;
        this.userRepository = userRepository;
        this.itemRepository = itemRepository;
        this.talentRepository = talentRepository;
        this.skillRepository = skillRepository;
        this.jdbc = jdbc;
        this.capService = capService;
    }

    // ---------- 读取：可复制列表 / 授权列表 ----------

    /**
     * **被有效授权给我**的 NPC 列表（§43.3 第一行）。只出 `ACTIVE` 且授权者仍是当前卡主的行；
     * 已使用 / 已撤回 / 卡片已转让 都不再出现（`copyable` 列表即"这次能复制几张"）。
     */
    @Transactional(readOnly = true)
    public List<CharacterCloneDtos.CopyableNpcView> listCopyable(String userId) {
        List<CharacterCloneDtos.CopyableNpcView> views = new ArrayList<>();
        for (CharacterShareEntity share : shareRepository.findByToUserIdOrderByCreatedAtDesc(userId)) {
            if (!CharacterShareStatuses.ACTIVE.equals(share.getStatus())) {
                continue;
            }
            CharacterEntity character = characterRepository.findById(share.getCharacterId()).orElse(null);
            if (character == null || !CharacterKinds.NPC.equals(character.getCharacterKind())) {
                continue;
            }
            // 读取时判定（§43.4 第 2 条）：授权者必须还是这张卡当前的卡主
            if (!share.getFromUserId().equals(character.getUserId())) {
                continue;
            }
            views.add(new CharacterCloneDtos.CopyableNpcView(
                    character.getCharacterId(), character.getCharacterName(),
                    character.getUserId(), share.getShareId()));
        }
        return views;
    }

    /** 某张 NPC 的授权列表（含已使用 / 已撤回），仅卡主可看。 */
    @Transactional(readOnly = true)
    public List<CharacterShareEntity> listShares(String characterId, String userId) {
        requireOwnedNpc(characterId, userId);
        return shareRepository.findByCharacterIdOrderByCreatedAtAsc(characterId);
    }

    // ---------- 授权 / 撤回 / 放弃 ----------

    /**
     * 授权给**同组店家**（§43.4 第 1 条）。重复授权**复用同一行**（唯一约束
     * `(character_id, to_user_id)`）并置回 `ACTIVE`、**清空 `used_at`**——所以用掉之后
     * 卡主再授权同一个店家，对方可以再复制一次（一次一授权，但授权可重复给）。
     */
    @Transactional
    public CharacterShareEntity share(String characterId, String fromUserId, String toUserId) {
        CharacterEntity character = requireOwnedNpc(characterId, fromUserId);
        assertSameGroupShopTarget(character, fromUserId, toUserId);

        LocalDateTime now = LocalDateTime.now();
        CharacterShareEntity share = shareRepository.findByCharacterIdAndToUserId(characterId, toUserId)
                .orElseGet(() -> {
                    CharacterShareEntity created = new CharacterShareEntity();
                    created.setShareId(UserService.newId());
                    created.setCharacterId(characterId);
                    created.setToUserId(toUserId);
                    created.setCreatedAt(now);
                    return created;
                });
        share.setFromUserId(character.getUserId());
        share.setStatus(CharacterShareStatuses.ACTIVE);
        share.setUsedAt(null);
        share.setUpdatedAt(now);
        return shareRepository.save(share);
    }

    /**
     * 撤回。卡主把 `ACTIVE` / `USED` 都置 `REVOKED`；幂等；**不影响已经复制出来的副本**。
     * `shareId` 不属于该 NPC → `40427`（§43.4 第 6 条）。
     */
    @Transactional
    public CharacterShareEntity revoke(String characterId, String shareId, String userId) {
        requireOwnedNpc(characterId, userId);
        CharacterShareEntity share = requireShareOfCharacter(characterId, shareId);
        if (!CharacterShareStatuses.REVOKED.equals(share.getStatus())) {
            share.setStatus(CharacterShareStatuses.REVOKED);
            share.setUpdatedAt(LocalDateTime.now());
        }
        return share;
    }

    /**
     * **被授权者放弃**这条授权（§43.3 第六行）：与「撤回」落到同一个 `REVOKED` 状态，
     * 差别只在谁发起。幂等；不影响已经复制出来的副本。
     *
     * 谁能调：被授权者本人 → 允许；卡主自己（他该用 revoke）→ `40302`；
     * 其他人都当"NPC 不可见" → `40406`（沿用 NPC 模块既有判法）。
     * `shareId` 不属于该 NPC → `40427`。
     */
    @Transactional
    public CharacterShareEntity abandon(String characterId, String shareId, String userId) {
        CharacterShareEntity share = requireShareOfCharacter(characterId, shareId);
        if (!share.getToUserId().equals(userId)) {
            CharacterEntity character = requireNpc(characterId);
            if (!character.getUserId().equals(userId)) {
                throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
            }
            throw new BizException(ErrorCode.NOT_OWNER, "只有被授权者本人能放弃这条授权");
        }
        if (!CharacterShareStatuses.REVOKED.equals(share.getStatus())) {
            share.setStatus(CharacterShareStatuses.REVOKED);
            share.setUpdatedAt(LocalDateTime.now());
        }
        return share;
    }

    // ---------- 复制 ----------

    /**
     * 复制成**自己的新 NPC 卡**（§43.4 第 4 / 5 条）。整卡复制在同一事务里完成。
     *
     * 判定顺序：NPC 存在 / 类别（`40406`；玩家卡 `40000`）→ 自复制或有效授权（否则 `40307`）。
     * 被授权者复制成功后把那条授权置 `USED` + `used_at`；卡主自复制**不消耗任何授权**。
     */
    @Transactional
    public CharacterEntity copy(String characterId, String userId) {
        CharacterEntity source = characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        assertCloneable(source);

        Optional<CharacterShareEntity> authorization = effectiveShare(source, userId);
        boolean selfCopy = source.getUserId().equals(userId);
        if (!selfCopy && authorization.isEmpty()) {
            throw new BizException(ErrorCode.CHARACTER_NOT_SHARED);
        }

        LocalDateTime now = LocalDateTime.now();
        CharacterEntity copy = copyCard(source, userId, now);
        // 先落父行再抄子行：没有外键，但测试与排障时读库的顺序更直观
        // （save 对「主键自己赋值」的实体走 merge，返回的才是托管实例——后续改动必须写在它上面）
        copy = characterRepository.saveAndFlush(copy);
        copyHeldItems(source.getCharacterId(), copy.getCharacterId(), now);
        copyAllTalents(source.getCharacterId(), copy.getCharacterId(), now);
        copyAllSkills(source.getCharacterId(), copy.getCharacterId(), now);

        // 批次 96（契约 §89.2 第 8 行）：**复制品不能沿用源卡的上限列**。
        // 子行（天赋 / 技能 / 物品）已按副本 id 抄完，此时按副本自己的等级 / 职业等级 / 属性 /
        // 种族与常驻三路修正重算两列（当前值 health/spirit 仍照抄、不夹取、不补满）。
        capService.recomputeFor(copy);
        copy = characterRepository.saveAndFlush(copy);

        // 一次一复制：只有「被授权者」这条路径消耗授权；卡主自复制不动任何授权行
        authorization.ifPresent(share -> {
            share.setStatus(CharacterShareStatuses.USED);
            share.setUsedAt(now);
            share.setUpdatedAt(now);
        });
        return copy;
    }

    // ---------- 复制实现 ----------

    /** 玩家角色卡不可复制（`40000`）；其它未知类别按不可见（`40406`）。 */
    private void assertCloneable(CharacterEntity source) {
        if (CharacterKinds.NPC.equals(source.getCharacterKind())) {
            return;
        }
        if (CharacterKinds.PLAYER.equals(source.getCharacterKind())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "玩家角色卡不可复制");
        }
        throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
    }

    /**
     * 新卡：身份 + 17 个数值列照抄；卡主 / 类别 / 状态按 §43.4 第 4 条改写。
     *
     * <p>（批次 96）这里也照抄了源卡的 `max_health_point` / `max_spirit_point`，但那两列随后会在
     * {@link #copy} 里被公式重算覆盖——照抄是为了「空值保持空」的其余列语义一致，不是最终值。
     */
    private CharacterEntity copyCard(CharacterEntity source, String userId, LocalDateTime now) {
        CharacterEntity copy = new CharacterEntity();
        copy.setCharacterId(UserService.newId());
        copy.setUserId(userId);
        copy.setCharacterKind(CharacterKinds.NPC);
        copy.setCharacterName(cloneName(source.getCharacterName()));
        copy.setGender(source.getGender());
        copy.setRaceId(source.getRaceId());
        copy.setProfessionId(source.getProfessionId());
        copy.setPortraitUrl(source.getPortraitUrl());
        copy.setBackground(source.getBackground());
        // 复制品直接是「启用」——复制这个动作的意义就是拿到一张能用的新卡
        copy.setStatus(CharacterStatuses.CHARACTER_ACTIVE);
        copy.setCreatedAt(now);
        copy.setUpdatedAt(now);

        // 17 个数值列照抄，空值保持空（§43.4 第 4 条）
        copy.setLevel(source.getLevel());
        copy.setProfessionLevel(source.getProfessionLevel());
        copy.setExp(source.getExp());
        copy.setProfessionExp(source.getProfessionExp());
        copy.setStrength(source.getStrength());
        copy.setConstitution(source.getConstitution());
        copy.setSpirit(source.getSpirit());
        copy.setAgility(source.getAgility());
        copy.setCharm(source.getCharm());
        copy.setHealthPoint(source.getHealthPoint());
        copy.setMaxHealthPoint(source.getMaxHealthPoint());
        copy.setSpiritPoint(source.getSpiritPoint());
        copy.setMaxSpiritPoint(source.getMaxSpiritPoint());
        copy.setStaminaPoint(source.getStaminaPoint());
        copy.setMaxStaminaPoint(source.getMaxStaminaPoint());
        copy.setMindPoint(source.getMindPoint());
        copy.setProfessionPoint(source.getProfessionPoint());
        return copy;
    }

    /**
     * 复制品名字 = 原名 +「（副本）」；原名接近列宽上限时先截原名，**保证后缀永远在、总长 ≤ 200**
     * （否则一张 200 字的卡一复制就撞列宽报 500——契约要求"名字加后缀"，没要求"复制失败"）。
     */
    private String cloneName(String sourceName) {
        String name = sourceName == null ? "" : sourceName;
        if (name.length() + CLONE_NAME_SUFFIX.length() <= MAX_NAME_LENGTH) {
            return name + CLONE_NAME_SUFFIX;
        }
        return name.substring(0, MAX_NAME_LENGTH - CLONE_NAME_SUFFIX.length()) + CLONE_NAME_SUFFIX;
    }

    /** 只复制 `HELD` 行；`REMOVED` 行不复制（§43.4 第 4 条）。 */
    private void copyHeldItems(String sourceCharacterId, String copyCharacterId, LocalDateTime now) {
        for (CharacterItemEntity item : itemRepository
                .findByCharacterIdAndStatusOrderByCreatedAtAscCharacterItemIdAsc(
                        sourceCharacterId, HoldStatuses.HELD)) {
            jdbc.update("insert into public.t_character_item "
                            + "(character_item_id, character_id, item_id, equip_slot, quantity, status,"
                            + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), copyCharacterId, item.getItemId(), item.getEquipSlot(),
                    item.getQuantity(), item.getStatus(), now, now);
        }
    }

    /** 天赋行**全部复制**（含失效行），status 与 source_type / source_id 原样（§43.4 第 4 条）。 */
    private void copyAllTalents(String sourceCharacterId, String copyCharacterId, LocalDateTime now) {
        for (CharacterTalentEntity talent : talentRepository
                .findByCharacterIdOrderByCreatedAtAscCharacterTalentIdAsc(sourceCharacterId)) {
            jdbc.update("insert into public.t_character_talent "
                            + "(character_talent_id, character_id, talent_id, source_type, source_id,"
                            + " status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), copyCharacterId, talent.getTalentId(),
                    talent.getSourceType(), talent.getSourceId(), talent.getStatus(), now, now);
        }
    }

    /** 技能行**全部复制**（含已拆下），status 与 source_type / source_id 原样（§43.4 第 4 条）。 */
    private void copyAllSkills(String sourceCharacterId, String copyCharacterId, LocalDateTime now) {
        for (CharacterSkillEntity skill : skillRepository
                .findByCharacterIdOrderByCreatedAtAscCharacterSkillIdAsc(sourceCharacterId)) {
            jdbc.update("insert into public.t_character_skill "
                            + "(character_skill_id, character_id, skill_id, source_type, source_id,"
                            + " status, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), copyCharacterId, skill.getSkillId(),
                    skill.getSourceType(), skill.getSourceId(), skill.getStatus(), now, now);
        }
    }

    // ---------- 权限与判定 ----------

    /** 有效授权 = `ACTIVE` **且** `from_user_id` = NPC **当前卡主**（读取时判定，§43.4 第 2 条）。 */
    private Optional<CharacterShareEntity> effectiveShare(CharacterEntity character, String userId) {
        return shareRepository.findByCharacterIdAndToUserId(character.getCharacterId(), userId)
                .filter(share -> CharacterShareStatuses.ACTIVE.equals(share.getStatus()))
                .filter(share -> share.getFromUserId().equals(character.getUserId()));
    }

    /** 卡不存在 / 类别不是 NPC → `40406`。 */
    private CharacterEntity requireNpc(String characterId) {
        CharacterEntity character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_NOT_FOUND));
        if (!CharacterKinds.NPC.equals(character.getCharacterKind())) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
        }
        return character;
    }

    /**
     * 授权 / 看授权列表 / 撤回的入口（§43.3 权限口径 + §43.4 第 7 条）：
     * - NPC 不存在 / 类别不符 → `40406`；
     * - 不是卡主、但**看得到**这张卡（持有效授权）→ `40302`；
     * - 看不到（陌生人）→ `40406`（不可见即 404，不承认它存在，沿 NPC 模块既有判法）。
     */
    private CharacterEntity requireOwnedNpc(String characterId, String userId) {
        CharacterEntity character = requireNpc(characterId);
        if (character.getUserId().equals(userId)) {
            return character;
        }
        if (effectiveShare(character, userId).isPresent()) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        throw new BizException(ErrorCode.CHARACTER_NOT_FOUND);
    }

    /** 授权记录必须存在**且属于这个 NPC**，否则 `40427`（路径参数矛盾）。 */
    private CharacterShareEntity requireShareOfCharacter(String characterId, String shareId) {
        return shareRepository.findById(shareId)
                .filter(share -> share.getCharacterId().equals(characterId))
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_SHARE_NOT_FOUND));
    }

    /**
     * 授权目标校验（§43.4 第 1 条）：`user_type = SHOP` 且与卡主 `group_id` **相同且非空**；
     * 自己 / 管理员 / 玩家 / 别组店家 / 不存在的账号 → `40000`（两侧 NULL **不是**同组，
     * 沿应用层校验第 43 条口径，所以管理员既不能发起、也不能作为目标）。
     */
    private void assertSameGroupShopTarget(CharacterEntity character, String fromUserId, String toUserId) {
        if (toUserId == null || toUserId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "toUserId 必填");
        }
        if (fromUserId.equals(toUserId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不能把 NPC 授权给自己复制");
        }
        UserEntity owner = userRepository.findById(character.getUserId())
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "卡主账号不存在"));
        UserEntity target = userRepository.findById(toUserId)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是同组店家"));
        if (!Roles.SHOP.equals(target.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是店家");
        }
        String ownerGroup = owner.getGroupId();
        String targetGroup = target.getGroupId();
        if (ownerGroup == null || targetGroup == null || !ownerGroup.equals(targetGroup)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标店家必须与卡主在同一个店家组");
        }
    }
}
