package com.flyfish.prd.characterability;

import com.flyfish.prd.ability.AbilityGroupGate;
import com.flyfish.prd.ability.AbilityStatuses;
import com.flyfish.prd.ability.AbilityTypes;
import com.flyfish.prd.ability.ProfessionAbilityEntity;
import com.flyfish.prd.ability.ProfessionAbilityRepository;
import com.flyfish.prd.ability.RaceAbilityEntity;
import com.flyfish.prd.ability.RaceAbilityRepository;
import com.flyfish.prd.character.CharacterCapService;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.profession.ProfessionDtos;
import com.flyfish.prd.profession.ProfessionEntity;
import com.flyfish.prd.profession.ProfessionRepository;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.talent.TalentStatuses;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 角色卡天赋 / 技能（`T_CHARACTER_TALENT` / `T_CHARACTER_SKILL`，契约 §37）。
 *
 * 8 个端点全部**卡主**：权限轴只有一条——归属。所以入口统一走
 * {@link CharacterService#requireOwnedByAnyKind}（NPC 卡主是店家、玩家卡主是玩家，同一套规则）：
 * 卡不存在 / 类别未知 → `40406`；卡存在但不是调用者的 → `40302`（§37.3 权限）。
 * 不在这里自己读卡判类别（那会变成第二份「角色卡谁能操作」的真源）。
 *
 * ## 三种来源（契约 §37 的新维度）
 *
 * 行上的 `source_type` / `source_id`（字典 {@code ABILITY_SOURCE}）把「谁给的」记下来：
 * 种族自带、职业自带、手动授予。**只有前两种会被刷新同步自动处理**，`MANUAL` 行永不被自动改动
 * （§37.4 第 4 条）——否则商家手动授予的天赋会在一次刷新后凭空消失。
 *
 * ## 授予即装配（契约 §94，2026-11-17 用户拍板）
 *
 * 用户原话：「不区分授予与装配的区别，授予即装配，拆下即解除授予。」因此本类只有两个写动作：
 *
 * 1. **授予**（{@code grantTalent} / {@code grantSkill}）：天赋落 `EFFECTIVE`、技能落 `EQUIPPED`；
 *    技能**在授予这一刻**就判职业槽位上限（超了 `40933`），不再有「先授予、再装配」两步。
 * 2. **解除授予**（{@code revokeTalent} / {@code revokeSkill}）：行置 `INVALID` / `UNEQUIPPED`，
 *    即「这张卡不再拥有它」；行本身保留（唯一索引 `(character_id, 能力 id)` 不带状态），
 *    **再次授予同一能力时复用这一行**（把状态翻回已授予），不再报 `40934`。
 *
 * `40934` 现在只在「**当前已授予**」时触发，语义从「曾授予过」收窄成「正拥有着」。
 *
 * ## 刷新同步（§37.4 + 契约 §94.3，`refresh`）
 *
 * 1. 目标集合 = 卡种族 `ENABLED` 自带 ∪ 卡职业 `ENABLED` 自带，**且定义 `ENABLED`**；
 * 2. 目标能力卡上**没有行** → 新建并**直接授予**（天赋 `EFFECTIVE`；技能 `EQUIPPED`，
 *    但**槽位不足时跳过**并记进 `skippedSkills` 点名返回——不自作主张挤掉已有技能）；
 * 3. 卡上 `RACE` / `PROFESSION` 行不在目标集合 → 解除授予（天赋 `INVALID`、技能 `UNEQUIPPED`），
 *    **行与来源字段保留**（不删行）；
 * 4. `MANUAL` 行不动；连续刷新幂等（唯一索引兜底）。
 *
 * 「已有行不动」这条按字面实现：来源恢复后不会自动复活已解除的行——复活要卡主显式**授予**。
 *
 * ## 装配上限（应用层校验第 52 条）
 *
 * 每次授予 / 刷新现读卡**当前职业**的 `skill_slot_limit`（库内空 / 无职业 → 3；0 = 一个都不能授）。
 * 这个数不缓存在卡上：职业配置改了下一次授予立刻按新上限判，不用回写任何历史行。
 */
@Service
public class CharacterAbilityService {

    private final CharacterService characterService;
    private final CharacterTalentRepository characterTalentRepository;
    private final CharacterSkillRepository characterSkillRepository;
    private final TalentService talentService;
    private final SkillService skillService;
    private final RaceAbilityRepository raceAbilityRepository;
    private final ProfessionAbilityRepository professionAbilityRepository;
    private final ProfessionRepository professionRepository;
    private final AbilityGroupGate groupGate;
    /**
     * 生命 / 精神上限公式的唯一实现（批次 96，契约 §89.2 第 4 行）：
     * 授予 / 禁用天赋、装配 / 拆下被动技能都会改变「常驻三路修正」→ 必须重算两列。
     */
    private final CharacterCapService capService;
    /**
     * 战役内展示读镜像（D161 续）用：四张副本表没有 JPA 实体，只能直接读表。
     * 本类仍然只读（读副本行拼视图），写路径只走两个持有仓。
     */
    private final JdbcTemplate jdbc;

    /**
     * **战役内 NPC 能力行只读**（D161 / 契约 §130.5）：该实际卡在某战役里有启用中的镜像副本时，
     * 禁止从这个上下文里授予 / 解除能力——面板读的是副本，改实际卡既不会体现在副本里，
     * 也违背「镜像卡不可调整」。战役外（不带 `campaignId`）的调整照旧放行。
     */
    private void requireNotCampaignMirror(String characterId, String campaignId) {
        if (campaignId == null || campaignId.isBlank()) {
            return;
        }
        Integer mirrors = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character_snapshot s"
                        + " join public.t_campaign_character cc on cc.campaign_character_id = s.campaign_character_id"
                        + " where cc.campaign_id = ? and cc.character_id = ? and s.status = ?",
                Integer.class, campaignId, characterId, "ENABLED");
        if (mirrors != null && mirrors > 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "战役内 NPC 的天赋 / 技能读镜像副本，不可在战役内授予或解除；请到角色卡详情页（战役外）调整");
        }
    }

    public CharacterAbilityService(CharacterService characterService,
                                   CharacterTalentRepository characterTalentRepository,
                                   CharacterSkillRepository characterSkillRepository,
                                   TalentService talentService,
                                   SkillService skillService,
                                   RaceAbilityRepository raceAbilityRepository,
                                   ProfessionAbilityRepository professionAbilityRepository,
                                   ProfessionRepository professionRepository,
                                   AbilityGroupGate groupGate,
                                   CharacterCapService capService,
                                   JdbcTemplate jdbc) {
        this.characterService = characterService;
        this.characterTalentRepository = characterTalentRepository;
        this.characterSkillRepository = characterSkillRepository;
        this.talentService = talentService;
        this.skillService = skillService;
        this.raceAbilityRepository = raceAbilityRepository;
        this.professionAbilityRepository = professionAbilityRepository;
        this.professionRepository = professionRepository;
        this.groupGate = groupGate;
        this.capService = capService;
        this.jdbc = jdbc;
    }

    // ---------- 读 ----------

    /**
     * 能力面板：**卡主，或该角色未结束战役的店家 / 管理员**（2026-11-25 用户反馈：
     * 战役桌面「技能 / 天赋」页签在店家模式下也要能查看玩家卡）。
     * 行按 `created_at` 升序；`skillSlotLimit` 取卡当前职业（空 / 无职业 → 3）。
     */
    @Transactional(readOnly = true)
    public CharacterAbilityDtos.CharacterAbilitiesView abilities(String characterId, String userId) {
        return buildView(characterService.requireAbilityReadableByAnyKind(characterId, userId));
    }

    /**
     * 能力面板（**战役内展示读镜像**，D161 续）：`campaignCharacterId`（战役角色卡 id）非空、
     * 且它是**启用中的 NPC 镜像副本、副本归属这张卡**时，天赋 / 技能行改读
     * `T_CAMPAIGN_CHARACTER_TALENT_SNAPSHOT` / `T_CAMPAIGN_CHARACTER_SKILL_SNAPSHOT`；
     * 否则原样回 {@link #abilities(String, String)}——参数为空 / 玩家卡 / 未镜像 NPC /
     * 副本不属于这张卡时，行为与以前完全一致（404 / 403 口径也完全不变）。
     *
     * <p>视图形状与 {@link #abilities(String, String)} 相同：`characterTalentId` /
     * `characterSkillId` 取副本的 `source_character_talent_id` / `source_character_skill_id`，
     * `status` 原样返回，行按 `created_at` 升序；定义按 `talent_id` / `skill_id` 查
     * `T_TALENT` / `T_SKILL`（定义缺失时视图字段为 `null`，与实卡读口同一容错）；
     * `skillSlotLimit` / `equippedSkillCount` 沿用实卡读口口径，`skippedSkills` 恒空列表。
     *
     * <p>判权沿用 {@link CharacterService#requireAbilityReadableByAnyKind}（与单参读口同一入口）。
     */
    @Transactional(readOnly = true)
    public CharacterAbilityDtos.CharacterAbilitiesView abilities(String characterId, String userId,
                                                                 String campaignCharacterId) {
        // 判权沿用单参读口（卡主 / 该角色未结束战役的店家），副本参数不放宽也不收紧权限
        CharacterEntity character = characterService.requireAbilityReadableByAnyKind(characterId, userId);

        String campaignId = campaignCharacterId == null || campaignCharacterId.isBlank()
                ? null : campaignCharacterId;
        if (campaignId == null || !hasEnabledSnapshotOf(campaignId, characterId)) {
            return abilities(characterId, userId);
        }
        return buildViewFromSnapshot(character, campaignId);
    }

    /**
     * 一张卡的**天赋 / 技能行视图**（契约 §61）：供 `/board` 聚合复用，
     * **不做权限判定**——调用方必须先自己判可见性（桌面的可见性在 `CampaignBoardService` 那一关）。
     *
     * 为什么开这个口：契约要求 board 的 `talents` / `skills` 与
     * `GET /api/characters/{id}/abilities` 的数组**同源、同形状**。所以这里与 `abilities()` 共用
     * {@link #buildRows}（行查询 + 定义批量读 + DTO 组装都只有一份），而不是在 board 里再写一份
     * 「查行 + 摊定义」的 SQL。
     *
     * 返回**全部行**（含 `INVALID` 天赋 / `UNEQUIPPED` 技能，`status` 是行的真实状态）；
     * 定义物理缺失时视图字段出 `null`（与 abilities 端点同一容错）。
     */
    @Transactional(readOnly = true)
    public AbilityRows abilityRowsOf(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            // 历史坏行（left join 没连上角色卡）：返回空数组而不是拿 null 去查库
            return new AbilityRows(List.of(), List.of());
        }
        return buildRows(characterId);
    }

    /**
     * 一张卡的天赋 / 技能行（不含装配槽上限那两项派生值）。
     *
     * 形状就是 abilities 端点返回的两个数组本身；`/board` 的 `CharacterView` 直接放这两个列表，
     * 所以两处的 JSON 元素形状**必然一致**（同一个 record 类）。
     */
    public record AbilityRows(
            List<CharacterAbilityDtos.CharacterTalentView> talents,
            List<CharacterAbilityDtos.CharacterSkillView> skills) {
    }

    // ---------- 天赋 ----------

    /**
     * **对外端点入口**：授予天赋（卡主，§37.3 + 接口契约 §68.5 末段 / 业务规则 §26 R8）。
     *
     * 与 {@link #grantTalent} 的差别只有一条：**先判获得渠道**——
     * 玩家卡的能力只能通过「商城购买 → 我的待授予 → 授予」拿到（业务规则 §26 R8），
     * 直接调本端点 → `40309`；店家给自己的 **NPC 卡**配能力（以及管理员）不受此限。
     *
     * 为什么把这条判定放在「端点入口」而不是 {@link #grantTalent} 里：待授予授予到卡走的是同一个
     * 落行实现，它**必须**能绕过这道判定（那条路径已经付过钱了）。把两者合成一个方法会让
     * 「谁是可信调用方」藏进一个布尔参数里，比两个命名明确的方法更难审计。
     */
    @Transactional
    public CharacterAbilityDtos.CharacterTalentView grantTalentByCardOwner(
            String characterId, String userId, boolean admin,
            CharacterAbilityDtos.GrantTalentRequest request, String campaignId) {
        requireNotCampaignMirror(characterId, campaignId);
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        assertObtainable(character, admin);
        return grantTalent(characterId, userId, request);
    }

    /**
     * 授予天赋（**受信内部入口**，§37.3）。
     *
     * 调用方只有两个：{@link #grantTalentByCardOwner}（已判过获得渠道）与
     * {@code AbilityGrantService}（待授予凭据，已付费）。**不要**直接把它挂到控制器上。
     *
     * 校验顺序：`talentId` 缺失 → `40000`；定义不存在 → `40422`；定义非启用 → `40000`；
     * **组闸 → `40308`**（接口契约 §68.5 / 业务规则 §26 R3：店家建的能力只能授予同组玩家的卡）；
     * 这张卡**当前已授予**同一天赋（状态 `EFFECTIVE`）→ `40934`（契约 §94.2 第 2 条）。
     *
     * <p>已解除（`INVALID`）的历史行**复用**：把它翻回 `EFFECTIVE`，不插第二行（唯一索引挡住，
     * 也保留原来的来源字段与创建时间）。新行 `source_type = MANUAL`、`EFFECTIVE`。
     */
    @Transactional
    public CharacterAbilityDtos.CharacterTalentView grantTalent(
            String characterId, String userId,
            CharacterAbilityDtos.GrantTalentRequest request) {
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);

        String talentId = request == null ? null : request.talentId();
        if (talentId == null || talentId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "talentId 必填");
        }
        TalentDtos.TalentView definition = requireEnabledTalentDefinition(talentId);
        // 接口契约 §68.5 / 业务规则 §26 R3：判定基准是**卡主的组**（这里卡主 = 调用者本人）
        groupGate.assertGrantable(definition.creatorId(), character.getUserId());

        LocalDateTime now = LocalDateTime.now();
        CharacterTalentEntity existing = characterTalentRepository
                .findByCharacterIdAndTalentId(characterId, talentId).orElse(null);
        if (existing != null) {
            if (TalentHoldStatuses.EFFECTIVE.equals(existing.getStatus())) {
                throw new BizException(ErrorCode.ABILITY_ALREADY_GRANTED);
            }
            // 已解除的旧行：重新授予 = 翻回已授予（不插第二行，保留来源与创建时间）
            existing.setStatus(TalentHoldStatuses.EFFECTIVE);
            existing.setUpdatedAt(now);
            characterTalentRepository.save(existing);
            recomputeCaps(character);
            return CharacterAbilityDtos.CharacterTalentView.of(existing, definition);
        }
        CharacterTalentEntity row = CharacterTalentEntity.create(
                UserService.newId(), now, characterId, talentId,
                AbilitySources.MANUAL, null, TalentHoldStatuses.EFFECTIVE);
        characterTalentRepository.save(row);
        // 批次 96（契约 §89.2 第 4 行）：EFFECTIVE 天赋会改变常驻三路修正 → 重算上限
        recomputeCaps(character);
        return CharacterAbilityDtos.CharacterTalentView.of(row, definition);
    }

    /**
     * **解除授予天赋**（卡主，契约 §94.2 第 2 条）：行 → `INVALID`，幂等；行不存在 / 不属于该卡 → `40424`。
     *
     * <p>用户口径「拆下即解除授予」：解除之后这张卡不再拥有该天赋，可以重新授予（不会 `40934`）。
     */
    @Transactional
    public CharacterAbilityDtos.CharacterTalentView revokeTalent(
            String characterId, String userId, String characterTalentId, String campaignId) {
        requireNotCampaignMirror(characterId, campaignId);
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        CharacterTalentEntity row = requireTalentRow(characterId, characterTalentId);
        // 幂等：已解除就原样返回（也不刷新 updatedAt，重复调用没有副作用）
        if (!TalentHoldStatuses.INVALID.equals(row.getStatus())) {
            row.setStatus(TalentHoldStatuses.INVALID);
            row.setUpdatedAt(LocalDateTime.now());
            characterTalentRepository.save(row);
            // 批次 96（契约 §89.2 第 4 行）：解除授予改变常驻三路修正 → 重算上限
            recomputeCaps(character);
        }
        return CharacterAbilityDtos.CharacterTalentView.of(row, definitionOfTalent(row.getTalentId()));
    }

    // ---------- 技能 ----------

    /**
     * **对外端点入口**：授予技能（卡主）。获得渠道判定同
     * {@link #grantTalentByCardOwner}（玩家卡 → `40309`；NPC 卡 / 管理员放行）。
     */
    @Transactional
    public CharacterAbilityDtos.CharacterSkillView grantSkillByCardOwner(
            String characterId, String userId, boolean admin,
            CharacterAbilityDtos.GrantSkillRequest request, String campaignId) {
        requireNotCampaignMirror(characterId, campaignId);
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        assertObtainable(character, admin);
        return grantSkill(characterId, userId, request);
    }

    /**
     * 授予技能（**受信内部入口**，契约 §94.2 第 1 条）：规则同授予天赋（含 **组闸 → `40308`**），
     * 但**授予即装配**——新行直接 `EQUIPPED`，并**在授予这一刻**判职业槽位上限（超了 `40933`）。
     *
     * <p>判序：`skillId` 缺失 `40000` → 定义不存在 / 未启用（`40423` / `40000`）→
     * **组闸 `40308`** → 当前已授予 `40934` → **槽位上限 `40933`** → 落库。
     *
     * <p>已解除（`UNEQUIPPED`）的历史行**复用**：翻回 `EQUIPPED`，也判上限（契约 §94.2 第 3 条）。
     * 调用方只有 `grantSkillByCardOwner` 与 `AbilityGrantService`（待授予凭据），**不要**直接挂到控制器上。
     */
    @Transactional
    public CharacterAbilityDtos.CharacterSkillView grantSkill(
            String characterId, String userId,
            CharacterAbilityDtos.GrantSkillRequest request) {
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);

        String skillId = request == null ? null : request.skillId();
        if (skillId == null || skillId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "skillId 必填");
        }
        SkillDtos.SkillView definition = requireEnabledSkillDefinition(skillId, "授予");
        // 接口契约 §68.5 / 业务规则 §26 R3：判定基准是**卡主的组**
        groupGate.assertGrantable(definition.creatorId(), character.getUserId());

        LocalDateTime now = LocalDateTime.now();
        CharacterSkillEntity existing = characterSkillRepository
                .findByCharacterIdAndSkillId(characterId, skillId).orElse(null);
        if (existing != null && SkillHoldStatuses.EQUIPPED.equals(existing.getStatus())) {
            throw new BizException(ErrorCode.ABILITY_ALREADY_GRANTED);
        }
        // 授予即装配：新行与「重新授予的旧行」都要先过槽位上限，再落库
        assertSkillSlotAvailable(character);
        if (existing != null) {
            existing.setStatus(SkillHoldStatuses.EQUIPPED);
            existing.setUpdatedAt(now);
            characterSkillRepository.save(existing);
            recomputeCaps(character);
            return CharacterAbilityDtos.CharacterSkillView.of(existing, definition);
        }
        CharacterSkillEntity row = CharacterSkillEntity.create(
                UserService.newId(), now, characterId, skillId,
                AbilitySources.MANUAL, null, SkillHoldStatuses.EQUIPPED);
        characterSkillRepository.save(row);
        // 批次 96（契约 §89.2 第 4 行）：已授予的被动技能会改变常驻三路修正 → 重算上限
        recomputeCaps(character);
        return CharacterAbilityDtos.CharacterSkillView.of(row, definition);
    }

    /**
     * **解除授予技能**（卡主，契约 §94.2 第 1 条）：行 → `UNEQUIPPED`（腾出槽位），幂等；
     * 行不存在 / 不属于该卡 → `40424`。
     *
     * <p>用户口径「拆下即解除授予」：解除之后这张卡不再拥有该技能，可以重新授予（不会 `40934`）。
     */
    @Transactional
    public CharacterAbilityDtos.CharacterSkillView revokeSkill(
            String characterId, String userId, String characterSkillId, String campaignId) {
        requireNotCampaignMirror(characterId, campaignId);
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        CharacterSkillEntity row = requireSkillRow(characterId, characterSkillId);
        // 幂等：已解除就原样返回（也不刷新 updatedAt）
        if (!SkillHoldStatuses.UNEQUIPPED.equals(row.getStatus())) {
            row.setStatus(SkillHoldStatuses.UNEQUIPPED);
            row.setUpdatedAt(LocalDateTime.now());
            characterSkillRepository.save(row);
            // 批次 96（契约 §89.2 第 4 行）：解除授予被动技能会减少常驻三路修正 → 重算上限
            recomputeCaps(character);
        }
        return CharacterAbilityDtos.CharacterSkillView.of(row, definitionOfSkill(row.getSkillId()));
    }

    // ---------- 刷新同步 ----------

    /**
     * 按种族 / 职业自带清单同步（卡主，§37.4 + 契约 §94.3）。规则见类注释；返回与 GET 同一形状。
     *
     * <p>与旧口径的两处差别（用户 2026-11-17 拍板）：
     * 1. **自带技能直接授予并占槽**（`EQUIPPED`），不再落成「已拆下」等人手动装配；
     * 2. 剩余槽位不够时**不授予**，把这些技能记进 `skippedSkills` 由界面点名——不自作主张挤掉已有技能。
     *
     * <p>为什么「先查后插」而不是直接 upsert：目标集合里有、卡上没有的行才插；已有行（任何来源）一律不动。
     * 唯一索引是并发下的最后一道保险（本方法在单事务里执行）。
     */
    @Transactional
    public CharacterAbilityDtos.CharacterAbilitiesView refresh(String characterId, String userId,
                                                             String campaignCharacterId) {
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        // （批次 139 / D161 续）战役内禁止刷新同步：它写实际卡，而战役内读镜像副本——
        // 「镜像卡不可调整」，且回包会让战役面板显示实际卡。刷新只能在角色卡详情页（战役外）做。
        if (campaignCharacterId != null && !campaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "战役内不可执行刷新同步（镜像卡不可调整）：请到角色卡详情页刷新");   // 40000
        }
        Map<String, SourceRef> talentTargets = talentTargets(character);
        Map<String, SourceRef> skillTargets = skillTargets(character);
        LocalDateTime now = LocalDateTime.now();

        // ---------- 天赋 ----------
        List<CharacterTalentEntity> talentRows = characterTalentRepository
                .findByCharacterIdOrderByCreatedAtAscCharacterTalentIdAsc(characterId);
        Set<String> grantedTalentIds = talentRows.stream()
                .map(CharacterTalentEntity::getTalentId)
                .collect(Collectors.toSet());
        for (Map.Entry<String, SourceRef> target : talentTargets.entrySet()) {
            if (!grantedTalentIds.contains(target.getKey())) {
                saveTalentRow(characterId, target.getKey(), target.getValue(), now);
            }
        }
        for (CharacterTalentEntity row : talentRows) {
            if (isAutoSource(row.getSourceType())
                    && !talentTargets.containsKey(row.getTalentId())
                    && !TalentHoldStatuses.INVALID.equals(row.getStatus())) {
                row.setStatus(TalentHoldStatuses.INVALID);
                row.setUpdatedAt(now);
            }
        }

        // ---------- 技能（授予即装配；剩余槽位不足的跳过并点名）----------
        List<CharacterSkillEntity> skillRows = characterSkillRepository
                .findByCharacterIdOrderByCreatedAtAscCharacterSkillIdAsc(characterId);
        Set<String> grantedSkillIds = skillRows.stream()
                .map(CharacterSkillEntity::getSkillId)
                .collect(Collectors.toSet());
        // 已解除的行不占槽；名额从「当前已授予数」起算，上限取卡当前职业
        int limit = skillSlotLimit(character);
        long[] remaining = {Math.max(0, limit - skillRows.stream()
                .filter(row -> SkillHoldStatuses.EQUIPPED.equals(row.getStatus()))
                .count())};
        Map<String, SkillDtos.SkillView> skillDefinitions = skillService.viewsByIds(
                skillTargets.keySet().stream().toList());
        List<CharacterAbilityDtos.SkippedSkillView> skipped = new ArrayList<>();
        for (Map.Entry<String, SourceRef> target : skillTargets.entrySet()) {
            if (grantedSkillIds.contains(target.getKey())) {
                continue;   // 已有行（任何来源、任何状态）不动
            }
            if (remaining[0] <= 0) {
                SkillDtos.SkillView definition = skillDefinitions.get(target.getKey());
                skipped.add(new CharacterAbilityDtos.SkippedSkillView(
                        target.getKey(), definition == null ? null : definition.skillName()));
                continue;
            }
            saveSkillRow(characterId, target.getKey(), target.getValue(), now);
            remaining[0]--;
        }
        for (CharacterSkillEntity row : skillRows) {
            if (isAutoSource(row.getSourceType())
                    && !skillTargets.containsKey(row.getSkillId())
                    && !SkillHoldStatuses.UNEQUIPPED.equals(row.getStatus())) {
                row.setStatus(SkillHoldStatuses.UNEQUIPPED);
                row.setUpdatedAt(now);
            }
        }

        // 批次 96（契约 §89.2 第 4 行）：刷新同步会新建 / 解除行（常驻三路修正随之变化）→ 重算上限
        recomputeCaps(character);

        // 重新读一遍（新建行已落库；解除行是托管态、脏检查会随查询 flush），返回与 GET 同一形状
        CharacterAbilityDtos.CharacterAbilitiesView view = buildView(character);
        return new CharacterAbilityDtos.CharacterAbilitiesView(
                view.characterId(), view.skillSlotLimit(), view.equippedSkillCount(),
                view.talents(), view.skills(), List.copyOf(skipped));
    }

    /**
     * 重算生命 / 精神两列上限（批次 96，契约 §89.2 第 4 行）。
     *
     * <p>为什么先 {@code flush()}：常驻三路修正的求和（{@code EffectiveAttributeService}）
     * 用 {@link org.springframework.jdbc.core.JdbcTemplate} 直接读表，**看不到** JPA 持久化上下文里
     * 尚未 flush 的新增 / 改状态行；不先落库就会按旧修正值算上限。
     */
    private void recomputeCaps(CharacterEntity character) {
        characterTalentRepository.flush();
        characterSkillRepository.flush();
        capService.recomputeFor(character);
    }

    private void saveTalentRow(String characterId, String talentId, SourceRef source,
                               LocalDateTime now) {
        characterTalentRepository.save(CharacterTalentEntity.create(
                UserService.newId(), now, characterId, talentId,
                source.sourceType(), source.sourceId(), TalentHoldStatuses.EFFECTIVE));
    }

    private void saveSkillRow(String characterId, String skillId, SourceRef source,
                              LocalDateTime now) {
        characterSkillRepository.save(CharacterSkillEntity.create(
                UserService.newId(), now, characterId, skillId,
                source.sourceType(), source.sourceId(), SkillHoldStatuses.EQUIPPED));
    }

    // ---------- 视图拼装 ----------

    /** 面板视图：行 + 定义字段（一次批量读定义，不做 N+1）；`created_at` 升序由查询保证。 */
    private CharacterAbilityDtos.CharacterAbilitiesView buildView(CharacterEntity character) {
        String characterId = character.getCharacterId();
        AbilityRows rows = buildRows(characterId);

        // 装配计数从**同一份行视图**里数（status 就是行状态），不再回头扫第二遍实体
        long equippedSkillCount = rows.skills().stream()
                .filter(row -> SkillHoldStatuses.EQUIPPED.equals(row.status()))
                .count();

        return new CharacterAbilityDtos.CharacterAbilitiesView(
                characterId, skillSlotLimit(character), (int) equippedSkillCount,
                rows.talents(), rows.skills(), List.of());
    }

    /**
     * 授予技能前的槽位闸（应用层校验第 52 条 / 契约 §94.2 第 1 条）：
     * 已授予行数（`EQUIPPED`）达到职业上限 → `40933`，且**不落库**。
     *
     * <p>为什么把「解锁」留在 `SKILL_SLOT_LIMIT_REACHED` 而不是新造错误码：语义完全一致
     * （「技能装配数量已达职业上限」），只是判定的时机从「装配」提前到「授予」。
     */
    private void assertSkillSlotAvailable(CharacterEntity character) {
        int limit = skillSlotLimit(character);
        long granted = characterSkillRepository
                .countByCharacterIdAndStatus(character.getCharacterId(), SkillHoldStatuses.EQUIPPED);
        if (granted >= limit) {
            throw new BizException(ErrorCode.SKILL_SLOT_LIMIT_REACHED,
                    "已授予 " + granted + " 个技能，职业上限 " + limit);
        }
    }

    /**
     * 一张卡的天赋 / 技能行 + 定义摊平的**唯一组装实现**（`abilities()` 与 `/board` 都走这里）：
     * 两个持仓仓各一次查询、定义按 id 批量读（不是逐行查），`created_at` 升序由仓储方法保证。
     */
    private AbilityRows buildRows(String characterId) {
        List<CharacterTalentEntity> talentRows = characterTalentRepository
                .findByCharacterIdOrderByCreatedAtAscCharacterTalentIdAsc(characterId);
        List<CharacterSkillEntity> skillRows = characterSkillRepository
                .findByCharacterIdOrderByCreatedAtAscCharacterSkillIdAsc(characterId);

        Map<String, TalentDtos.TalentView> talentDefinitions =
                talentService.viewsByIds(distinctTalentIds(talentRows));
        Map<String, SkillDtos.SkillView> skillDefinitions =
                skillService.viewsByIds(distinctSkillIds(skillRows));

        List<CharacterAbilityDtos.CharacterTalentView> talents = talentRows.stream()
                .map(row -> CharacterAbilityDtos.CharacterTalentView.of(
                        row, talentDefinitions.get(row.getTalentId())))
                .toList();
        List<CharacterAbilityDtos.CharacterSkillView> skills = skillRows.stream()
                .map(row -> CharacterAbilityDtos.CharacterSkillView.of(
                        row, skillDefinitions.get(row.getSkillId())))
                .toList();
        return new AbilityRows(talents, skills);
    }

    private static List<String> distinctTalentIds(List<CharacterTalentEntity> rows) {
        // 过滤 null：数据里 talent_id 为空属于悬空行，视图字段出 null 即可，别让 findAllById 抛 NPE/500
        return rows.stream().map(CharacterTalentEntity::getTalentId)
                .filter(id -> id != null && !id.isBlank()).distinct().toList();
    }

    private static List<String> distinctSkillIds(List<CharacterSkillEntity> rows) {
        return rows.stream().map(CharacterSkillEntity::getSkillId)
                .filter(id -> id != null && !id.isBlank()).distinct().toList();
    }

    // ---------- 战役内读镜像（D161 续） ----------

    /**
     * 战役内能力面板：一次查两类副本行 + 一次批量读定义（与 {@link #buildRows} 同一做法，
     * 不做 N+1），槽位上限 / 已授予数沿用 {@link #buildView} 的口径。
     */
    private CharacterAbilityDtos.CharacterAbilitiesView buildViewFromSnapshot(
            CharacterEntity character, String campaignCharacterId) {
        String characterId = character.getCharacterId();
        // 副本行 join T_CAMPAIGN_CHARACTER 再校一次归属（归属真源是 cc.character_id）
        List<SnapshotAbilityRow> talentRows = jdbc.query(
                "select ct.source_character_talent_id as source_row_id,"
                        + " ct.talent_id as definition_id, ct.source_type, ct.source_id, ct.status,"
                        + " ct.created_at, ct.updated_at"
                        + " from public.t_campaign_character_talent_snapshot ct"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = ct.campaign_character_id"
                        + " where ct.campaign_character_id = ? and cc.character_id = ?"
                        + " order by ct.created_at asc, ct.source_character_talent_id asc",
                snapshotRowMapper(), campaignCharacterId, characterId);
        List<SnapshotAbilityRow> skillRows = jdbc.query(
                "select cs.source_character_skill_id as source_row_id,"
                        + " cs.skill_id as definition_id, cs.source_type, cs.source_id, cs.status,"
                        + " cs.created_at, cs.updated_at"
                        + " from public.t_campaign_character_skill_snapshot cs"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = cs.campaign_character_id"
                        + " where cs.campaign_character_id = ? and cc.character_id = ?"
                        + " order by cs.created_at asc, cs.source_character_skill_id asc",
                snapshotRowMapper(), campaignCharacterId, characterId);

        Map<String, TalentDtos.TalentView> talentDefinitions =
                talentService.viewsByIds(distinctSnapshotIds(talentRows));
        Map<String, SkillDtos.SkillView> skillDefinitions =
                skillService.viewsByIds(distinctSnapshotIds(skillRows));

        List<CharacterAbilityDtos.CharacterTalentView> talents = talentRows.stream()
                .map(row -> CharacterAbilityDtos.CharacterTalentView.of(
                        transientTalentRow(row, characterId),
                        talentDefinitions.get(row.definitionId())))
                .toList();
        List<CharacterAbilityDtos.CharacterSkillView> skills = skillRows.stream()
                .map(row -> CharacterAbilityDtos.CharacterSkillView.of(
                        transientSkillRow(row, characterId),
                        skillDefinitions.get(row.definitionId())))
                .toList();

        // 装配计数与实卡读口同一口径：从行视图的 status 里数 EQUIPPED
        long equippedSkillCount = skillRows.stream()
                .filter(row -> SkillHoldStatuses.EQUIPPED.equals(row.status()))
                .count();
        return new CharacterAbilityDtos.CharacterAbilitiesView(
                characterId, skillSlotLimit(character), (int) equippedSkillCount,
                talents, skills, List.of());
    }

    /** 两类副本行共用同一个映射（select 里已把来源行 / 定义 id 别名成同名列）。 */
    private static RowMapper<SnapshotAbilityRow> snapshotRowMapper() {
        return (rs, rowNum) -> new SnapshotAbilityRow(
                rs.getString("source_row_id"), rs.getString("definition_id"),
                rs.getString("source_type"), rs.getString("source_id"), rs.getString("status"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    private static List<String> distinctSnapshotIds(List<SnapshotAbilityRow> rows) {
        return rows.stream().map(SnapshotAbilityRow::definitionId)
                .filter(id -> id != null && !id.isBlank()).distinct().toList();
    }

    /**
     * 把副本行拼成**内存里的** {@link CharacterTalentEntity}：只为复用
     * {@link CharacterAbilityDtos.CharacterTalentView#of} 的展示口径（定义缺失容错 / 默认图标），
     * **不落库、不回写**——它从未被 JPA 托管，只是视图构造的原料。
     */
    private static CharacterTalentEntity transientTalentRow(SnapshotAbilityRow row, String characterId) {
        CharacterTalentEntity transientRow = CharacterTalentEntity.create(
                row.sourceRowId(), row.createdAt(), characterId, row.definitionId(),
                row.sourceType(), row.sourceId(), row.status());
        transientRow.setUpdatedAt(row.updatedAt());
        return transientRow;
    }

    /** 技能副本行同理（复用 {@link CharacterAbilityDtos.CharacterSkillView#of}，不落库）。 */
    private static CharacterSkillEntity transientSkillRow(SnapshotAbilityRow row, String characterId) {
        CharacterSkillEntity transientRow = CharacterSkillEntity.create(
                row.sourceRowId(), row.createdAt(), characterId, row.definitionId(),
                row.sourceType(), row.sourceId(), row.status());
        transientRow.setUpdatedAt(row.updatedAt());
        return transientRow;
    }

    /**
     * 一份**启用中的镜像副本**（`T_CAMPAIGN_CHARACTER_SNAPSHOT`）是否**归属这张实际卡**（D161 续）：
     * 归属真源是 `T_CAMPAIGN_CHARACTER.character_id`，副本表只按 `campaign_character_id` 关联。
     * 玩家卡没有副本行（镜像只给 NPC 卡），所以这条同时就是「是不是 NPC 镜像」的开关。
     */
    private boolean hasEnabledSnapshotOf(String campaignCharacterId, String characterId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character_snapshot s"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = s.campaign_character_id"
                        + " where s.campaign_character_id = ? and s.status = ? and cc.character_id = ?",
                Integer.class, campaignCharacterId, "ENABLED", characterId);
        return count != null && count > 0;
    }

    /** 一行天赋 / 技能副本（D161 续；status 原样返回，定义 id 可能为空的历史坏行也不在这里过滤）。 */
    private record SnapshotAbilityRow(String sourceRowId, String definitionId, String sourceType,
                                      String sourceId, String status,
                                      LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    /** 单行回显用的定义视图（定义物理缺失时返回 null，由 DTO 出 null 字段而不是 500）。 */
    private TalentDtos.TalentView definitionOfTalent(String talentId) {
        if (talentId == null || talentId.isBlank()) {
            return null;
        }
        return talentService.viewsByIds(List.of(talentId)).get(talentId);
    }

    private SkillDtos.SkillView definitionOfSkill(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return null;
        }
        return skillService.viewsByIds(List.of(skillId)).get(skillId);
    }

    // ---------- 装配上限 ----------

    /**
     * 卡当前职业的技能装配上限：**库内为空 / 无职业 → 3**（契约 §37.3 / §36.2）。
     *
     * 职业行物理缺失时同样回退 3：建卡 / 改卡时已校验过职业存在（校验第 8 条），
     * 走到这里还缺失属于数据问题，不该让面板 500。
     */
    private int skillSlotLimit(CharacterEntity character) {
        String professionId = character.getProfessionId();
        if (professionId == null || professionId.isBlank()) {
            return ProfessionDtos.DEFAULT_SKILL_SLOT_LIMIT;
        }
        Integer limit = professionRepository.findById(professionId)
                .map(ProfessionEntity::getSkillSlotLimit)
                .orElse(null);
        return limit == null ? ProfessionDtos.DEFAULT_SKILL_SLOT_LIMIT : limit;
    }

    // ---------- 目标集合（刷新同步） ----------

    private Map<String, SourceRef> talentTargets(CharacterEntity character) {
        List<SourceRef> candidates = new ArrayList<>();
        addRaceCandidates(candidates, character.getRaceId(), AbilityTypes.TALENT, AbilitySources.RACE);
        addProfessionCandidates(candidates, character.getProfessionId(), AbilityTypes.TALENT,
                AbilitySources.PROFESSION);

        Map<String, TalentDtos.TalentView> definitions =
                talentService.viewsByIds(candidates.stream()
                        .map(SourceRef::abilityId)
                        .filter(id -> id != null && !id.isBlank())
                        .distinct().toList());
        Map<String, SourceRef> targets = new LinkedHashMap<>();
        for (SourceRef candidate : candidates) {
            TalentDtos.TalentView definition = definitions.get(candidate.abilityId());
            // 目标集合的门槛：**定义必须启用**（§37.4 第 1 条）；停用定义不新建行
            if (definition != null && TalentStatuses.ENABLED.equals(definition.status())) {
                targets.putIfAbsent(candidate.abilityId(), candidate);
            }
        }
        return targets;
    }

    private Map<String, SourceRef> skillTargets(CharacterEntity character) {
        List<SourceRef> candidates = new ArrayList<>();
        addRaceCandidates(candidates, character.getRaceId(), AbilityTypes.SKILL, AbilitySources.RACE);
        addProfessionCandidates(candidates, character.getProfessionId(), AbilityTypes.SKILL,
                AbilitySources.PROFESSION);

        Map<String, SkillDtos.SkillView> definitions =
                skillService.viewsByIds(candidates.stream()
                        .map(SourceRef::abilityId)
                        .filter(id -> id != null && !id.isBlank())
                        .distinct().toList());
        Map<String, SourceRef> targets = new LinkedHashMap<>();
        for (SourceRef candidate : candidates) {
            SkillDtos.SkillView definition = definitions.get(candidate.abilityId());
            if (definition != null && SkillStatuses.ENABLED.equals(definition.status())) {
                targets.putIfAbsent(candidate.abilityId(), candidate);
            }
        }
        return targets;
    }

    /**
     * 把种族自带清单里某能力类型的启用行收进候选。
     *
     * 「种族优先」：同一天赋同时在种族与职业自带里时，`putIfAbsent` 保留先收集的 RACE 来源——
     * 契约没规定优先级，这里固定成种族优先（确定性，避免同一张卡两次刷新来源列来回跳）。
     */
    private void addRaceCandidates(List<SourceRef> out, String raceId, String abilityType,
                                   String sourceType) {
        if (raceId == null || raceId.isBlank()) {
            return;
        }
        for (RaceAbilityEntity row : raceAbilityRepository
                .findByRaceIdAndStatusOrderByAbilityIdAsc(raceId, AbilityStatuses.ENABLED)) {
            if (abilityType.equals(row.getAbilityType())) {
                out.add(new SourceRef(sourceType, raceId, row.getAbilityId()));
            }
        }
    }

    private void addProfessionCandidates(List<SourceRef> out, String professionId,
                                         String abilityType, String sourceType) {
        if (professionId == null || professionId.isBlank()) {
            return;
        }
        for (ProfessionAbilityEntity row : professionAbilityRepository
                .findByProfessionIdAndStatusOrderByAbilityIdAsc(professionId,
                        AbilityStatuses.ENABLED)) {
            if (abilityType.equals(row.getAbilityType())) {
                out.add(new SourceRef(sourceType, professionId, row.getAbilityId()));
            }
        }
    }

    // ---------- 行定位 / 小工具 ----------

    private CharacterTalentEntity requireTalentRow(String characterId, String characterTalentId) {
        return characterTalentRepository
                .findByCharacterTalentIdAndCharacterId(characterTalentId, characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_ABILITY_NOT_FOUND));
    }

    private CharacterSkillEntity requireSkillRow(String characterId, String characterSkillId) {
        return characterSkillRepository
                .findByCharacterSkillIdAndCharacterId(characterSkillId, characterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_ABILITY_NOT_FOUND));
    }

    /** 取**启用**的天赋定义：不存在 → `40422`；非启用 → `40000`。 */
    private TalentDtos.TalentView requireEnabledTalentDefinition(String talentId) {
        TalentDtos.TalentView definition = talentService.detail(talentId);
        if (!TalentStatuses.ENABLED.equals(definition.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "天赋未启用，不能授予");
        }
        return definition;
    }

    /** 取**启用**的技能定义：不存在 → `40423`；非启用 → `40000`（`actionLabel` 只影响提示语）。 */
    private SkillDtos.SkillView requireEnabledSkillDefinition(String skillId, String actionLabel) {
        SkillDtos.SkillView definition = skillService.detail(skillId);
        if (!SkillStatuses.ENABLED.equals(definition.status())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "技能未启用，不能" + actionLabel);
        }
        return definition;
    }

    /** 只有 RACE / PROFESSION 来源的行会被刷新同步自动失效；MANUAL（以及历史空来源）不动。 */
    private static boolean isAutoSource(String sourceType) {
        return AbilitySources.RACE.equals(sourceType)
                || AbilitySources.PROFESSION.equals(sourceType);
    }

    /** 目标集合里的一项：来源类型 + 来源 id + 能力定义 id。 */
    private record SourceRef(String sourceType, String sourceId, String abilityId) {
    }

    /**
     * **获得渠道判定**（业务规则 §26 R8 / 接口契约 §68.5 末段）：玩家卡的能力只能买来。
     *
     * 放行条件（任一）：
     * 1. 调用者是管理员；
     * 2. 目标卡是 **NPC 卡**——NPC 是店家的运营工具，店家给自家 NPC 配能力不涉及玩家资产，
     *    沿（契约 §37）的既有工作流（角色卡面板「授予」）继续可用。
     *
     * 其余（玩家卡）→ {@link ErrorCode#ABILITY_NOT_OBTAINED}。玩家要拿能力走
     * 「技能天赋商城购买 → 我的待授予 → 授予到卡」，那条路径已付费，走的是
     * {@link #grantTalent} / {@link #grantSkill} 这两个受信入口，不经过本判定。
     */
    private static void assertObtainable(CharacterEntity character, boolean admin) {
        if (admin) {
            return;
        }
        if (CharacterKinds.NPC.equals(character.getCharacterKind())) {
            return;
        }
        throw new BizException(ErrorCode.ABILITY_NOT_OBTAINED);
    }
}
