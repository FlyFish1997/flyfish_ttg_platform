package com.flyfish.prd.ability;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.skill.SkillDtos;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.talent.TalentDtos;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 种族 / 职业自带能力清单（`T_RACE_ABILITY` / `T_PROFESSION_ABILITY`，契约 §36.3）。
 *
 * 两张表是**平行的一对**：读都是「该 owner 当前生效的来源 + 定义视图」，写都是「整体替换、不删行」。
 * 与 {@code RaceService} / {@code ProfessionService} 同一条纪律——各写一份绑定各自 owner 的入口
 * （错误码 40417 / 40418、仓库不同），但把逐字相同的**替换循环**收在
 * {@link #replaceRows} 里对着 {@link AbilityRow} 写一遍。
 *
 * ## 口径（§36.3 / §36.4）
 *
 * 1. GET：owner 不存在 → `40417` / `40418`；只出清单行 `status = ENABLED` 的；
 *    定义可能已停用，**按定义原状态返回**（不拿定义状态过滤清单）。
 * 2. PUT：owner 不存在 → `40417` / `40418`；`talentIds` / `skillIds` 可空（null 与 `[]` 都 = 清空）；
 *    同列表内重复 id → `40000`；id 不存在 → `40422` / `40423`；定义非启用 → `40000`。
 * 3. 替换语义：**新列表里有** → 已有行置 `ENABLED`、没有则插入（新行恒启用）；
 *    **不在新列表里**的已有行置 `DISABLED`——**不物理删除**，重新加入复用同一行
 *    （唯一键 `(owner_id, ability_type, ability_id)` 是最终防线）。
 *
 * 为什么"不删行"是硬口径：停用行是"曾经是自带来源"的历史，批次 30 的角色卡自带同步
 * 要据此判断哪些授予需要失效；物理删除会让"撤下来"与"从来没配过"分不开。
 */
@Service
public class AbilityService {

    private final RaceService raceService;
    private final ProfessionService professionService;
    private final TalentService talentService;
    private final SkillService skillService;
    private final RaceAbilityRepository raceAbilityRepository;
    private final ProfessionAbilityRepository professionAbilityRepository;

    public AbilityService(RaceService raceService,
                          ProfessionService professionService,
                          TalentService talentService,
                          SkillService skillService,
                          RaceAbilityRepository raceAbilityRepository,
                          ProfessionAbilityRepository professionAbilityRepository) {
        this.raceService = raceService;
        this.professionService = professionService;
        this.talentService = talentService;
        this.skillService = skillService;
        this.raceAbilityRepository = raceAbilityRepository;
        this.professionAbilityRepository = professionAbilityRepository;
    }

    // ---------- 读 ----------

    /** 种族自带能力清单（登录可读）。种族不存在 → `40417`。 */
    @Transactional(readOnly = true)
    public AbilityDtos.RaceAbilityView raceAbilities(String raceId) {
        raceService.requireRace(raceId);
        List<RaceAbilityEntity> rows = raceAbilityRepository
                .findByRaceIdAndStatusOrderByAbilityIdAsc(raceId, AbilityStatuses.ENABLED);
        return new AbilityDtos.RaceAbilityView(raceId, talentsOf(rows), skillsOf(rows));
    }

    /** 职业自带能力清单（登录可读）。职业不存在 → `40418`。 */
    @Transactional(readOnly = true)
    public AbilityDtos.ProfessionAbilityView professionAbilities(String professionId) {
        professionService.requireProfession(professionId);
        List<ProfessionAbilityEntity> rows = professionAbilityRepository
                .findByProfessionIdAndStatusOrderByAbilityIdAsc(professionId, AbilityStatuses.ENABLED);
        return new AbilityDtos.ProfessionAbilityView(
                professionId, talentsOf(rows), skillsOf(rows));
    }

    // ---------- 写 ----------

    /**
     * 整体替换某个种族的自带能力（管理员）。种族不存在 → `40417`。
     *
     * 先校验完两个列表再动库：任何一条不合法整单回滚（事务），不会留下"天赋进去了、技能没进去"。
     */
    @Transactional
    public AbilityDtos.RaceAbilityView replaceRaceAbilities(
            String raceId, AbilityDtos.SaveAbilitiesRequest request) {
        raceService.requireRace(raceId);
        List<String> talentIds = validateTalentIds(request.talentIds());
        List<String> skillIds = validateSkillIds(request.skillIds());
        LocalDateTime now = LocalDateTime.now();

        replaceRows(
                raceAbilityRepository.findByRaceIdAndAbilityTypeOrderByAbilityIdAsc(
                        raceId, AbilityTypes.TALENT),
                talentIds, now,
                abilityId -> raceAbilityRepository.save(RaceAbilityEntity.create(
                        UserService.newId(), now, raceId, AbilityTypes.TALENT, abilityId,
                        AbilityStatuses.ENABLED)));
        replaceRows(
                raceAbilityRepository.findByRaceIdAndAbilityTypeOrderByAbilityIdAsc(
                        raceId, AbilityTypes.SKILL),
                skillIds, now,
                abilityId -> raceAbilityRepository.save(RaceAbilityEntity.create(
                        UserService.newId(), now, raceId, AbilityTypes.SKILL, abilityId,
                        AbilityStatuses.ENABLED)));

        return raceAbilities(raceId);
    }

    /** 整体替换某个职业的自带能力（管理员）。职业不存在 → `40418`。 */
    @Transactional
    public AbilityDtos.ProfessionAbilityView replaceProfessionAbilities(
            String professionId, AbilityDtos.SaveAbilitiesRequest request) {
        professionService.requireProfession(professionId);
        List<String> talentIds = validateTalentIds(request.talentIds());
        List<String> skillIds = validateSkillIds(request.skillIds());
        LocalDateTime now = LocalDateTime.now();

        replaceRows(
                professionAbilityRepository.findByProfessionIdAndAbilityTypeOrderByAbilityIdAsc(
                        professionId, AbilityTypes.TALENT),
                talentIds, now,
                abilityId -> professionAbilityRepository.save(ProfessionAbilityEntity.create(
                        UserService.newId(), now, professionId, AbilityTypes.TALENT, abilityId,
                        AbilityStatuses.ENABLED)));
        replaceRows(
                professionAbilityRepository.findByProfessionIdAndAbilityTypeOrderByAbilityIdAsc(
                        professionId, AbilityTypes.SKILL),
                skillIds, now,
                abilityId -> professionAbilityRepository.save(ProfessionAbilityEntity.create(
                        UserService.newId(), now, professionId, AbilityTypes.SKILL, abilityId,
                        AbilityStatuses.ENABLED)));

        return professionAbilities(professionId);
    }

    // ---------- 替换循环（两张表共用一份）----------

    /**
     * 把「某 owner 某能力类型的现有行」对齐到 `wantedIds`（§36.3 的整体替换语义）。
     *
     * `existingRows` 必须是**含停用行**的全集（调用方用不带 status 的查询取），
     * 否则已停用的行会被当成"不存在"而重复插入，撞唯一键变成 500。
     * 修改现有行靠 JPA 脏检查落库（它们在事务里是托管态）；新增行走 `insertNew` 显式 save。
     */
    private static void replaceRows(List<? extends AbilityRow> existingRows, List<String> wantedIds,
                                    LocalDateTime now, Consumer<String> insertNew) {
        Set<String> wanted = new HashSet<>(wantedIds);
        Map<String, AbilityRow> byId = new LinkedHashMap<>();
        for (AbilityRow row : existingRows) {
            byId.put(row.getAbilityId(), row);
        }

        for (String abilityId : wantedIds) {
            AbilityRow row = byId.get(abilityId);
            if (row == null) {
                insertNew.accept(abilityId);   // 没有行 → 插入（新行恒启用）
            } else {
                row.setStatus(AbilityStatuses.ENABLED);
                row.setUpdatedAt(now);
            }
        }
        for (AbilityRow row : existingRows) {
            if (!wanted.contains(row.getAbilityId())) {
                row.setStatus(AbilityStatuses.DISABLED);
                row.setUpdatedAt(now);
            }
        }
    }

    // ---------- 视图拼装 ----------

    /** 从清单行里挑出天赋 id，按行顺序回填定义视图（定义停用也照原状态返回）。 */
    private List<TalentDtos.TalentView> talentsOf(List<? extends AbilityRow> rows) {
        List<String> ids = rows.stream()
                .filter(row -> AbilityTypes.TALENT.equals(row.getAbilityType()))
                .map(AbilityRow::getAbilityId)
                .toList();
        Map<String, TalentDtos.TalentView> views = talentService.viewsByIds(ids);
        return ids.stream().map(views::get).filter(Objects::nonNull).toList();
    }

    /** 从清单行里挑出技能 id，按行顺序回填定义视图（定义停用也照原状态返回）。 */
    private List<SkillDtos.SkillView> skillsOf(List<? extends AbilityRow> rows) {
        List<String> ids = rows.stream()
                .filter(row -> AbilityTypes.SKILL.equals(row.getAbilityType()))
                .map(AbilityRow::getAbilityId)
                .toList();
        Map<String, SkillDtos.SkillView> views = skillService.viewsByIds(ids);
        return ids.stream().map(views::get).filter(Objects::nonNull).toList();
    }

    // ---------- 校验 ----------

    /** `talentIds`：非空 id → 同列表不重复 → 定义存在（40422）且启用（40000）。 */
    private List<String> validateTalentIds(List<String> talentIds) {
        List<String> ids = requireIdList(talentIds, "talentIds");
        requireNoDuplicate(ids, "talentIds");
        talentService.requireEnabled(ids);
        return ids;
    }

    /** `skillIds`：规则同 {@link #validateTalentIds}，错误码为 `40423`。 */
    private List<String> validateSkillIds(List<String> skillIds) {
        List<String> ids = requireIdList(skillIds, "skillIds");
        requireNoDuplicate(ids, "skillIds");
        skillService.requireEnabled(ids);
        return ids;
    }

    /** `null` 与空列表都按"清空"处理（§36.3）；但列表里出现空 id 是参数错误，不能让 findById 抛 500。 */
    private static List<String> requireIdList(List<String> ids, String fieldName) {
        if (ids == null) {
            return List.of();
        }
        for (String id : ids) {
            if (id == null || id.isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        fieldName + " 里不能有空 id");
            }
        }
        return ids;
    }

    /** 同列表内重复 id → `40000`（提前拦，否则插入时会撞唯一键变成 500）。 */
    private static void requireNoDuplicate(List<String> ids, String fieldName) {
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    fieldName + " 里不能有重复 id");
        }
    }
}
