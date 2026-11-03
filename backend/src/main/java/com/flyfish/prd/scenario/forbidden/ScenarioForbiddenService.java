package com.flyfish.prd.scenario.forbidden;

import com.flyfish.prd.characterability.CharacterSkillEntity;
import com.flyfish.prd.characterability.CharacterSkillRepository;
import com.flyfish.prd.characterability.CharacterTalentEntity;
import com.flyfish.prd.characterability.CharacterTalentRepository;
import com.flyfish.prd.characterability.SkillHoldStatuses;
import com.flyfish.prd.characterability.TalentHoldStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.item.CharacterItemEntity;
import com.flyfish.prd.item.CharacterItemRepository;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemEntity;
import com.flyfish.prd.item.ItemRepository;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.item.ItemStatuses;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.skill.SkillEntity;
import com.flyfish.prd.skill.SkillRepository;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.skill.SkillStatuses;
import com.flyfish.prd.talent.TalentEntity;
import com.flyfish.prd.talent.TalentRepository;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.talent.TalentStatuses;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 剧本禁用清单（批次 70 / 契约 §69 / 业务规则 §27）。
 *
 * 本类同时是**两处规则的唯一实现**：
 *
 * 1. **应用层校验第 82 条 —— 候选范围**（{@link #assertCandidateable}）：什么定义能被加进清单；
 * 2. **应用层校验第 83 条 —— 拉卡拦截**（{@link #assertCardAllowedInScenario}）：卡上的生效行与清单求交。
 *
 * 两条都必须只有一处：前者同时被「候选下拉」与「PUT 落库」使用，各写一份必然分叉成
 * 「下拉里能选、保存时被拒」；后者是加卡路径上的一个判序点，散在
 * {@link com.flyfish.prd.campaign.CampaignCharacterService} 里会让那个类同时知道剧本禁用清单与
 * 四张角色关联表。
 *
 * ## 判序（契约 §69.3 的 PUT 那条，测试按这个顺序取码）
 *
 * ```
 * ① 剧本不存在 40400 / 不是创建者 40302
 * ② 列表内有 null / 空串 id → 40000
 * ③ 列表内有重复 id → 40000
 * ④ 逐 id 存在性：技能 40423 / 天赋 40422 / 物品 40415
 * ⑤ 逐 id 候选范围（第 82 条）→ 40310
 * ⑥ 整体替换：删本剧本全部旧行 → 按新列表重建（同事务）
 * ```
 *
 * ①②③④⑤ 全部走完才动库：任何一条不合法整单回滚，不会留下「天赋进去了、技能没进去」。
 *
 * ## 整体替换为什么允许停用定义留在清单里（契约 §69.3 末段）
 *
 * 只有 candidates 过滤状态（停用的定义不该被**新**加进清单），PUT **不做状态过滤**：
 * 否则用户每存一次清单，清单里那条已停用的定义就会被静默清掉——那是本批明确不想要的副作用。
 * 于是出现一个刻意保留的状态：清单里有 `DISABLED` 的定义，读侧照样返回它（带 `definitionStatus`），
 * 拦截时照样算命中（卡上可能有历史生效行，契约 §69.10）。
 *
 * ## 与 {@code AbilityGroupGate} 的分工（不要合并）
 *
 * 那边判的是「定义创建者 vs **卡主**的组」（授予），这边判的是「定义创建者 vs **剧本创建者**的组」
 * （清单）。判定材料不同，合并只会让一条规则在两个场景里各自变形；共用的是同一条组语义
 * （两侧都 NULL 视为同组、只一侧 NULL 是不同组），那条语义在本类里只落在
 * {@link #sameGroup} 一个私有方法上。
 */
@Service
public class ScenarioForbiddenService {

    /** 清单消息里的卡名容器（契约 §69.5 逐字：`角色卡「<卡名>」`）。 */
    private static final String CARD_QUOTE_OPEN = "「";
    private static final String CARD_QUOTE_CLOSE = "」";

    private final ScenarioForbiddenRepository repository;
    private final ScenarioService scenarioService;
    private final SkillService skillService;
    private final TalentService talentService;
    private final ItemService itemService;
    private final DictService dictService;
    private final UserService userService;
    private final UserRepository userRepository;
    /**
     * 定义表的仓储**直取**（不用 `SkillService#viewsByIds` 那一族）：清单只关心
     * 名字 / 归属 / 状态三列，而那些方法会顺带拼 `effects` 等一整套视图——为了三个字段拉全套
     * 是纯浪费，且会让「定义被物理删除」这件事被视图拼装层吞掉（这里要自己跳过它）。
     * **存在性校验仍走服务**（`requireSkill` / `requireTalent` / `requireItem`）：
     * 「不存在报哪个码」只能有一处实现。
     */
    private final SkillRepository skillRepository;
    private final TalentRepository talentRepository;
    private final ItemRepository itemRepository;
    /** 第 83 条的判定材料：卡上三类**生效**行。 */
    private final CharacterTalentRepository characterTalentRepository;
    private final CharacterSkillRepository characterSkillRepository;
    private final CharacterItemRepository characterItemRepository;

    public ScenarioForbiddenService(ScenarioForbiddenRepository repository,
                                    ScenarioService scenarioService,
                                    SkillService skillService,
                                    TalentService talentService,
                                    ItemService itemService,
                                    DictService dictService,
                                    UserService userService,
                                    UserRepository userRepository,
                                    SkillRepository skillRepository,
                                    TalentRepository talentRepository,
                                    ItemRepository itemRepository,
                                    CharacterTalentRepository characterTalentRepository,
                                    CharacterSkillRepository characterSkillRepository,
                                    CharacterItemRepository characterItemRepository) {
        this.repository = repository;
        this.scenarioService = scenarioService;
        this.skillService = skillService;
        this.talentService = talentService;
        this.itemService = itemService;
        this.dictService = dictService;
        this.userService = userService;
        this.userRepository = userRepository;
        this.skillRepository = skillRepository;
        this.talentRepository = talentRepository;
        this.itemRepository = itemRepository;
        this.characterTalentRepository = characterTalentRepository;
        this.characterSkillRepository = characterSkillRepository;
        this.characterItemRepository = characterItemRepository;
    }

    // ---------- 读三份清单 ----------

    /**
     * 读一个剧本的三份清单（契约 §69.3 第 1 个端点）。
     *
     * 归属：{@link ScenarioService#requireOwnedBy} —— 剧本不存在 → `40400`，不是创建者 → `40302`
     * （**管理员不特殊**，与 §68 的剧本写权同口径）。
     *
     * 两处刻意的行为：
     * 1. **定义已被物理删除的条目直接不返回**（不抛错）：脏数据不该让整张清单读不出来，
     *    而 `targetName` 因此永不为 `null`——前端不必写空值分支；
     * 2. **排序在服务层做**：`created_at` 可空，SQL 里 NULL 排前还是排后是方言说了算
     *    （与 `CampaignCharacterRepository` 的类注释同一条理由）。
     */
    @Transactional(readOnly = true)
    public ScenarioForbiddenDtos.ForbiddenView view(String scenarioId, String viewerId) {
        scenarioService.requireOwnedBy(scenarioId, viewerId);

        Map<String, List<ScenarioForbiddenEntity>> byType = groupByType(repository.findByScenarioId(scenarioId));
        return new ScenarioForbiddenDtos.ForbiddenView(
                scenarioId,
                entriesOf(ScenarioForbiddenTypes.TALENT, byType.get(ScenarioForbiddenTypes.TALENT)),
                entriesOf(ScenarioForbiddenTypes.SKILL, byType.get(ScenarioForbiddenTypes.SKILL)),
                entriesOf(ScenarioForbiddenTypes.ITEM, byType.get(ScenarioForbiddenTypes.ITEM)));
    }

    // ---------- 候选定义（第 82 条的读侧） ----------

    /**
     * 「能加进清单」的定义（契约 §69.3 第 2 个端点）。给前端下拉用。
     *
     * 判序：
     * 1. 剧本归属（`40400` / `40302`）；
     * 2. `forbiddenType` 缺失 / 空白 / 不在字典 `FORBIDDEN_TYPE` 里 → `40000`
     *    （复用 {@link DictService#requireCode}，与全站「字段值必须取字典」同一条实现）；
     * 3. **只出启用中的定义**（`status = ENABLED`）——停用的定义不该被**新**加进清单；
     * 4. 候选范围（第 82 条，{@link #assertCandidateable} 的同一份判定，只不过是"过滤"而非"抛错"）。
     *
     * 排序由各定义仓储的方法名钉住（`created_at` 降序、同值按主键升序），本方法不再排序：
     * 那就是「定义模块既定顺序」，与技能 / 天赋 / 物品列表页一致。
     */
    @Transactional(readOnly = true)
    public List<ScenarioForbiddenDtos.ForbiddenEntryView> candidates(
            String scenarioId, String forbiddenType, String viewerId) {
        ScenarioEntity scenario = scenarioService.requireOwnedBy(scenarioId, viewerId);
        String type = requireForbiddenType(forbiddenType);

        CandidateScope scope = candidateScope(scenario);
        if (ScenarioForbiddenTypes.SKILL.equals(type)) {
            List<SkillEntity> skills = skillRepository
                    .findByStatusOrderByCreatedAtDescSkillIdAsc(SkillStatuses.ENABLED);
            Map<String, UserEntity> creators = creatorsOf(skills.stream().map(SkillEntity::getCreatorId).toList());
            return skills.stream()
                    .filter(skill -> scope.covers(skill.getCreatorId(), creators))
                    .map(ScenarioForbiddenService::entryOfSkill)
                    .toList();
        }
        if (ScenarioForbiddenTypes.TALENT.equals(type)) {
            List<TalentEntity> talents = talentRepository
                    .findByStatusOrderByCreatedAtDescTalentIdAsc(TalentStatuses.ENABLED);
            Map<String, UserEntity> creators =
                    creatorsOf(talents.stream().map(TalentEntity::getCreatorId).toList());
            return talents.stream()
                    .filter(talent -> scope.covers(talent.getCreatorId(), creators))
                    .map(ScenarioForbiddenService::entryOfTalent)
                    .toList();
        }
        List<ItemEntity> items = itemRepository
                .findByStatusOrderByCreatedAtDescItemIdAsc(ItemStatuses.ENABLED);
        Map<String, UserEntity> creators = creatorsOf(items.stream().map(ItemEntity::getCreatorId).toList());
        return items.stream()
                .filter(item -> scope.covers(item.getCreatorId(), creators))
                .map(ScenarioForbiddenService::entryOfItem)
                .toList();
    }

    // ---------- 整体替换（第 82 条的写侧） ----------

    /**
     * 整体替换三份清单（契约 §69.3 第 3 个端点）。
     *
     * 判序见类注释。`null` 与空数组都按「清空」处理；**不做状态过滤**（理由见类注释）。
     *
     * 原子性：整段在一个事务里，先删本剧本全部旧行、再按新列表重建——中途任何一步抛错，
     * 旧清单原样还在（用户不会因为一次失败的保存丢掉整份清单）。
     * 幂等：同样 body 连发两次，行 id 会变，读回来的 `targetId` 集合相同。
     */
    @Transactional
    public ScenarioForbiddenDtos.ForbiddenView replace(
            String scenarioId, String viewerId, ScenarioForbiddenDtos.SaveForbiddenRequest request) {
        ScenarioEntity scenario = scenarioService.requireOwnedBy(scenarioId, viewerId);        // ① 40400 / 40302

        // ② 空 id 与 ③ 重复 id：先按「字段本身不合法」判，再谈引用与归属。
        // 顺序固定：三类各自按 talentIds → skillIds → itemIds 走，与请求体字段顺序一致。
        List<String> talentIds = requireIdList(request == null ? null : request.talentIds(), "talentIds");
        List<String> skillIds = requireIdList(request == null ? null : request.skillIds(), "skillIds");
        List<String> itemIds = requireIdList(request == null ? null : request.itemIds(), "itemIds");

        // ④ 逐 id 存在性：技能 40423 / 天赋 40422 / 物品 40415（复用定义模块的唯一实现）
        List<SkillEntity> skills = requireSkills(skillIds);
        List<TalentEntity> talents = requireTalents(talentIds);
        List<ItemEntity> items = requireItems(itemIds);

        // ⑤ 逐 id 候选范围（第 82 条）→ 40310
        CandidateScope scope = candidateScope(scenario);
        Map<String, UserEntity> creators = creatorsOf(concat(
                skills.stream().map(SkillEntity::getCreatorId).toList(),
                talents.stream().map(TalentEntity::getCreatorId).toList(),
                items.stream().map(ItemEntity::getCreatorId).toList()));
        assertCandidateable("技能", skills.stream().map(SkillEntity::getCreatorId).toList(), scope, creators);
        assertCandidateable("天赋", talents.stream().map(TalentEntity::getCreatorId).toList(), scope, creators);
        assertCandidateable("物品", items.stream().map(ItemEntity::getCreatorId).toList(), scope, creators);

        // ⑥ 全量替换：删本剧本全部旧行，再按新列表重建（同一事务）
        repository.deleteAllOfScenario(scenarioId);
        LocalDateTime now = LocalDateTime.now();
        List<ScenarioForbiddenEntity> rows = new ArrayList<>();
        addRows(rows, scenarioId, ScenarioForbiddenTypes.TALENT, talentIds, now);
        addRows(rows, scenarioId, ScenarioForbiddenTypes.SKILL, skillIds, now);
        addRows(rows, scenarioId, ScenarioForbiddenTypes.ITEM, itemIds, now);
        if (!rows.isEmpty()) {
            repository.saveAll(rows);
        }

        return view(scenarioId, viewerId);
    }

    // ---------- 拉卡拦截（第 83 条） ----------

    /**
     * **第 83 条**：把一张角色卡放进战役之前，检查它当前**生效**的技能 / 天赋 / 物品是否命中
     * 该战役所属剧本的禁用清单。命中 → `40955`，message 按契约 §69.5 的格式逐字拼。
     *
     * 三份「生效」集合的口径（契约 §69.5 表格）：
     *
     * | 类 | 来源表 | 算生效的条件 |
     * |---|---|---|
     * | 天赋 | `T_CHARACTER_TALENT` | `status = EFFECTIVE` |
     * | 技能 | `T_CHARACTER_SKILL` | `status = EQUIPPED` |
     * | 物品 | `T_CHARACTER_ITEM` | `status = HELD` |
     *
     * 已拆下的技能、失效的天赋、已移除的物品**不算命中**——用户的第 1 条拍板。
     * 判定只读**生效行**，不看卡上历史行，也不看定义自身的启用状态（停用的定义留在清单里仍会拦，
     * 因为卡上可能有历史生效行，契约 §69.10）。
     *
     * 调用点只有 {@code CampaignCharacterService#add}（判序 ⑦，在 40920 之后、落库之前）：
     * `activate` 不判、战斗与桌面动作不判、改清单不回溯——所以本方法**不**在别处被调用。
     *
     * @param scenarioId    该战役所属剧本（`T_CAMPAIGN.scenario_id`）
     * @param characterId   目标角色卡
     * @param characterName 目标角色卡的名字（消息里要展示；调用方手里就有，不必再查一次库）
     */
    @Transactional(readOnly = true)
    public void assertCardAllowedInScenario(String scenarioId, String characterId, String characterName) {
        Map<String, List<ScenarioForbiddenEntity>> byType = groupByType(repository.findByScenarioId(scenarioId));
        if (byType.isEmpty()) {
            // 没有清单就没什么可拦的——这是最常见的路径，先短路
            return;
        }

        List<String> talentHits = hitsOf(
                ScenarioForbiddenTypes.TALENT, byType.get(ScenarioForbiddenTypes.TALENT),
                effectiveTalentIds(characterId));
        List<String> skillHits = hitsOf(
                ScenarioForbiddenTypes.SKILL, byType.get(ScenarioForbiddenTypes.SKILL),
                effectiveSkillIds(characterId));
        List<String> itemHits = hitsOf(
                ScenarioForbiddenTypes.ITEM, byType.get(ScenarioForbiddenTypes.ITEM),
                effectiveItemIds(characterId));

        if (talentHits.isEmpty() && skillHits.isEmpty() && itemHits.isEmpty()) {
            return;
        }
        throw new BizException(ErrorCode.CARD_FORBIDDEN_IN_SCENARIO,
                forbiddenMessage(characterName, skillHits, talentHits, itemHits));
    }

    /**
     * 拼拦截消息（契约 §69.5 的格式**逐字**）：
     *
     * <pre>
     * 角色卡「&lt;卡名&gt;」不能进这个战役：剧本禁用了它当前生效的 技能「A」、天赋「B」、物品「C」
     * </pre>
     *
     * 三条规则都落在这一处：
     * 1. **三类命中项都要列**（不是只报第一条，也不是"有命中就说一句"）；
     * 2. 类别词固定为「技能」「天赋」「物品」（{@link ScenarioForbiddenTypes} 的 `LABEL_*`）；
     * 3. 各类内部与各类之间**一律用中文顿号**——只列命中的类，没命中的类整段不出现。
     */
    private static String forbiddenMessage(String characterName, List<String> skillNames,
                                           List<String> talentNames, List<String> itemNames) {
        List<String> parts = new ArrayList<>();
        appendHitParts(parts, ScenarioForbiddenTypes.LABEL_SKILL, skillNames);
        appendHitParts(parts, ScenarioForbiddenTypes.LABEL_TALENT, talentNames);
        appendHitParts(parts, ScenarioForbiddenTypes.LABEL_ITEM, itemNames);
        return "角色卡" + CARD_QUOTE_OPEN + characterName + CARD_QUOTE_CLOSE
                + "不能进这个战役：剧本禁用了它当前生效的 " + String.join("、", parts);
    }

    /** 一类命中项 → `技能「A」` / `技能「A」、「B」`；没有命中就什么都不加。 */
    private static void appendHitParts(List<String> parts, String label, List<String> names) {
        if (names.isEmpty()) {
            return;
        }
        StringBuilder group = new StringBuilder(label);
        for (int i = 0; i < names.size(); i++) {
            group.append(i == 0 ? "" : "、").append(CARD_QUOTE_OPEN).append(names.get(i))
                    .append(CARD_QUOTE_CLOSE);
        }
        parts.add(group.toString());
    }

    /**
     * 一类命中的**名字**：清单里的目标 id ∩ 卡上生效 id，按 id 升序输出（顺序确定，测试可断）。
     *
     * 名字取定义表的 `name` 列；**定义已被物理删除时按 id 兜底**（契约 §69.5 末条）——
     * 与 `view` 的「删了就跳过」不同：那里是展示，这里是拦截，静默丢一条会让卡莫名其妙被拦。
     */
    private List<String> hitsOf(String type, List<ScenarioForbiddenEntity> rows,
                                Collection<String> effectiveIds) {
        if (rows == null || rows.isEmpty() || effectiveIds.isEmpty()) {
            return List.of();
        }
        Set<String> effective = new HashSet<>(effectiveIds);
        List<String> hitIds = rows.stream()
                .map(ScenarioForbiddenEntity::getTargetId)
                .filter(Objects::nonNull)
                .filter(effective::contains)
                .distinct()
                .sorted()
                .toList();
        if (hitIds.isEmpty()) {
            return List.of();
        }
        Map<String, String> names = namesOf(type, hitIds);
        return hitIds.stream().map(id -> names.getOrDefault(id, id)).toList();
    }

    /** 按类型批量取定义名（一次 `findAllById`，不逐条查库）；取不到的 id 不进 map。 */
    private Map<String, String> namesOf(String type, Collection<String> ids) {
        Map<String, String> names = new HashMap<>();
        if (ScenarioForbiddenTypes.SKILL.equals(type)) {
            for (SkillEntity skill : skillRepository.findAllById(ids)) {
                names.put(skill.getSkillId(), skill.getSkillName());
            }
        } else if (ScenarioForbiddenTypes.TALENT.equals(type)) {
            for (TalentEntity talent : talentRepository.findAllById(ids)) {
                names.put(talent.getTalentId(), talent.getTalentName());
            }
        } else {
            for (ItemEntity item : itemRepository.findAllById(ids)) {
                names.put(item.getItemId(), item.getItemName());
            }
        }
        return names;
    }

    /** 卡上**生效**的天赋（`EFFECTIVE`）；失效行不算命中（用户第 1 条拍板）。 */
    private List<String> effectiveTalentIds(String characterId) {
        List<CharacterTalentEntity> rows =
                characterTalentRepository.findByCharacterIdOrderByCreatedAtAscCharacterTalentIdAsc(characterId);
        List<String> ids = new ArrayList<>();
        for (CharacterTalentEntity row : rows) {
            if (TalentHoldStatuses.EFFECTIVE.equals(row.getStatus()) && row.getTalentId() != null) {
                ids.add(row.getTalentId());
            }
        }
        return ids;
    }

    /** 卡上**生效**的技能（`EQUIPPED`）；已拆下的不算命中。 */
    private List<String> effectiveSkillIds(String characterId) {
        List<CharacterSkillEntity> rows =
                characterSkillRepository.findByCharacterIdOrderByCreatedAtAscCharacterSkillIdAsc(characterId);
        List<String> ids = new ArrayList<>();
        for (CharacterSkillEntity row : rows) {
            if (SkillHoldStatuses.EQUIPPED.equals(row.getStatus()) && row.getSkillId() != null) {
                ids.add(row.getSkillId());
            }
        }
        return ids;
    }

    /** 卡上**生效**的物品（`HELD`）；已移除的不算命中。 */
    private List<String> effectiveItemIds(String characterId) {
        List<CharacterItemEntity> rows = characterItemRepository
                .findByCharacterIdAndStatusOrderByCreatedAtAscCharacterItemIdAsc(characterId, HoldStatuses.HELD);
        List<String> ids = new ArrayList<>();
        for (CharacterItemEntity row : rows) {
            if (row.getItemId() != null) {
                ids.add(row.getItemId());
            }
        }
        return ids;
    }

    // ---------- 候选范围（第 82 条的判定本体） ----------

    /**
     * **应用层校验第 82 条**：定义能不能进这个剧本的禁用清单。
     *
     * 三种可以加入的说法（契约 §69.4 的表格，逐字）：
     *
     * | 定义 `creator_id` | 结论 |
     * |---|---|
     * | 为空 | **可加入**（该列引入之前的历史定义 / 平台官方内容） |
     * | 指向 `user_type = ADMIN` 的账号 | **可加入**（管理员建的是官方内容，对全平台开放） |
     * | 其余 | 创建者 `group_id` 与**剧本创建者** `group_id` 比较：相同 → 可加入；不同 → `40310` |
     *
     * ## 基准为什么是「剧本创建者」的组，而不是操作者的组
     *
     * 剧本可能已转让给同组另一店家；清单是**剧本的属性**，基准跟着剧本创建者走，
     * 才不会因操作者换人而改变含义（契约 §69.4 明写）。管理员账号没有 `group_id`，
     * 但上面第二条已经显式放行，所以不受影响。
     *
     * ## 创建者账号物理缺失时按「放行」处理（本批的口径选择，与 `AbilityGroupGate` 同一条）
     *
     * 那是脏数据（本项目没有物理删账号的入口）。拒绝它只会让一条**存在**的定义永远进不了清单，
     * 而它本来就找不到可比较的组——这与「候选端点也看不见它」自洽：两处用同一个判定，
     * 所以不会出现「下拉里没有、保存却说它不合法」。
     */
    private void assertCandidateable(String label, List<String> creatorIds, CandidateScope scope,
                                     Map<String, UserEntity> creators) {
        for (String creatorId : creatorIds) {
            if (!scope.covers(creatorId, creators)) {
                throw new BizException(ErrorCode.FORBIDDEN_CONTENT_NOT_ALLOWED,
                        label + "不属于可加入的范围（只能加同组店家或管理员建立的）");
            }
        }
    }

    /**
     * 候选范围的判定材料：**剧本创建者**的组 + 全部管理员账号 id。
     *
     * 一次替换只取一遍：`groupId` 重复比较与「管理员集合」都不该在循环里重查。
     */
    private CandidateScope candidateScope(ScenarioEntity scenario) {
        UserEntity creator = userService.findByIdOrNull(scenario.getCreatorId());
        Set<String> adminIds = new HashSet<>();
        for (UserEntity admin : userRepository.findByUserTypeInOrderByCreatedAtDesc(List.of(Roles.ADMIN))) {
            adminIds.add(admin.getUserId());
        }
        return new CandidateScope(creator == null ? null : blankToNull(creator.getGroupId()), adminIds);
    }

    /**
     * 候选范围的**判定本体**（第 82 条唯一落点）。
     *
     * 写成 record 而不是一个接一个的静态方法：「基准组 + 管理员集合」是这次判定的全部材料，
     * 绑在一起就没有"传错基准"的机会，也天然给两个调用点（candidates 过滤 / replace 抛错）
     * 同一份语义。
     *
     * @param scenarioCreatorGroup 剧本创建者的 `group_id`（账号缺失时为 null = 无组）
     * @param adminIds             全部管理员账号 id
     */
    private record CandidateScope(String scenarioCreatorGroup, Set<String> adminIds) {

        /**
         * @param creatorId 被检查定义的 `creator_id`，可为 null
         * @param creators  本批要检查的创建者账号（批量取好的，避免逐条查库）
         */
        boolean covers(String creatorId, Map<String, UserEntity> creators) {
            if (creatorId == null || creatorId.isBlank()) {
                // 历史定义 / 平台官方内容：没有组可判，对任何剧本都可用（§69.4 第一行）
                return true;
            }
            if (adminIds.contains(creatorId)) {
                // 管理员建的定义（`creator_id` 是他自己的 user_id）：官方内容，对全平台开放
                // （§69.4 第二行；与 §68.5 末条同源）。不能只靠「管理员没有组」推导——
                // 剧本创建者通常有组，按「只一侧 NULL 是不同组」会把这些官方内容全部锁死。
                return true;
            }
            UserEntity creator = creators.get(creatorId);
            if (creator == null) {
                // 创建者账号物理缺失（脏数据）：按「无组的历史定义」放行，见 {@link #assertCandidateable} 的注释
                return true;
            }
            return sameGroup(scenarioCreatorGroup, blankToNull(creator.getGroupId()));
        }
    }

    /**
     * 同组判定：**两侧都 NULL 视为同组**，只有一侧 NULL 是不同组（NULL 不是通配符）。
     *
     * 沿项目口径（`CampaignService#addMember` / `AbilityGroupGate#sameGroup` / `TradeService` 逐字同一条）。
     * 这里再写一遍而不去调 `AbilityGroupGate` 的那一份：它判的是「定义创建者 vs 卡主」，
     * 而本类判的是「定义创建者 vs 剧本创建者」——两处的**材料**不同，共用实现会让调用方
     * 分不清自己传的是哪个基准（`AbilityGroupGate` 的注释也明确这是刻意的分工）。
     */
    private static boolean sameGroup(String groupA, String groupB) {
        if (groupA == null && groupB == null) {
            return true;
        }
        return groupA != null && groupA.equals(groupB);
    }

    // ---------- 校验与装配 ----------

    /**
     * `forbiddenType` 必须取字典 `FORBIDDEN_TYPE` 的启用码值；缺失 / 空白 / 不认识 → `40000`。
     *
     * 复用 {@link DictService#requireCode}：全站「字段值必须取字典」只有这一处实现，
     * 这里另写一遍比对就等于把码值表抄了第二份。
     */
    private String requireForbiddenType(String forbiddenType) {
        if (forbiddenType == null || forbiddenType.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "forbiddenType 必填");
        }
        dictService.requireCode(ScenarioForbiddenTypes.DICT_TYPE, forbiddenType, "forbiddenType");
        return forbiddenType;
    }

    /**
     * `null` 与空列表都按「清空」处理；但列表里出现空 id 是参数错误——
     * 不能让 {@code findById(null)} 抛成 500（契约 §69.3 判序 ②）。
     */
    private static List<String> requireIdList(List<String> ids, String fieldName) {
        if (ids == null) {
            return List.of();
        }
        for (String id : ids) {
            if (id == null || id.isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID, fieldName + " 里不能有空 id");
            }
        }
        if (new HashSet<>(ids).size() != ids.size()) {
            // 重复 id 提前拦，否则整体替换插入时会撞 uq_t_scenario_forbidden 变成 500（判序 ③）
            throw new BizException(ErrorCode.PARAM_INVALID, fieldName + " 里不能有重复 id");
        }
        return ids;
    }

    /** 逐 id 取技能定义：不存在 → `40423`（沿用定义模块的错误码，不另造）。 */
    private List<SkillEntity> requireSkills(List<String> ids) {
        List<SkillEntity> skills = new ArrayList<>(ids.size());
        for (String id : ids) {
            skills.add(skillService.requireSkill(id));
        }
        return skills;
    }

    /** 逐 id 取天赋定义：不存在 → `40422`。 */
    private List<TalentEntity> requireTalents(List<String> ids) {
        List<TalentEntity> talents = new ArrayList<>(ids.size());
        for (String id : ids) {
            talents.add(talentService.requireTalent(id));
        }
        return talents;
    }

    /** 逐 id 取物品定义：不存在 → `40415`。 */
    private List<ItemEntity> requireItems(List<String> ids) {
        List<ItemEntity> items = new ArrayList<>(ids.size());
        for (String id : ids) {
            items.add(itemService.requireItem(id));
        }
        return items;
    }

    private void addRows(List<ScenarioForbiddenEntity> rows, String scenarioId, String type,
                         List<String> targetIds, LocalDateTime now) {
        for (String targetId : targetIds) {
            rows.add(ScenarioForbiddenEntity.create(
                    UserService.newId(), scenarioId, type, targetId, now));
        }
    }

    /** 清单行按类型分组（三份清单各自成段，顺序由 {@link #sortRows} 决定）。 */
    private static Map<String, List<ScenarioForbiddenEntity>> groupByType(List<ScenarioForbiddenEntity> rows) {
        Map<String, List<ScenarioForbiddenEntity>> byType = new LinkedHashMap<>();
        for (ScenarioForbiddenEntity row : rows) {
            String type = row.getForbiddenType();
            if (type == null) {
                // 类型缺失的行无从归类（脏数据）：不展示、也不参与拦截
                continue;
            }
            byType.computeIfAbsent(type, key -> new ArrayList<>()).add(row);
        }
        byType.values().forEach(ScenarioForbiddenService::sortRows);
        return byType;
    }

    /**
     * 契约 §69.3 冻结的清单顺序：`created_at` 升序，同值按 `scenario_forbidden_id` 升序，
     * `created_at` 为 NULL 的行排最后。
     *
     * 排序**只在这里**写一遍（`view` 与拦截都经过 `groupByType`）——同一份顺序口径写两遍
     * 迟早会出现"列表顺序与拦截顺序不同"这种没人想调试的事。
     */
    private static void sortRows(List<ScenarioForbiddenEntity> rows) {
        rows.sort(Comparator
                .comparing(ScenarioForbiddenEntity::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ScenarioForbiddenEntity::getScenarioForbiddenId,
                        Comparator.nullsLast(Comparator.naturalOrder())));
    }

    /** 一类清单行 → 视图列表：**定义已被物理删除的条目跳过**（脏数据不抛错，`targetName` 永不为 null）。 */
    private List<ScenarioForbiddenDtos.ForbiddenEntryView> entriesOf(
            String type, List<ScenarioForbiddenEntity> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<String> targetIds = rows.stream()
                .map(ScenarioForbiddenEntity::getTargetId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (targetIds.isEmpty()) {
            return List.of();
        }
        if (ScenarioForbiddenTypes.SKILL.equals(type)) {
            Map<String, SkillEntity> byId = new HashMap<>();
            skillRepository.findAllById(targetIds).forEach(skill -> byId.put(skill.getSkillId(), skill));
            return targetIds.stream()
                    .map(byId::get)
                    .filter(Objects::nonNull)
                    .map(ScenarioForbiddenService::entryOfSkill)
                    .toList();
        }
        if (ScenarioForbiddenTypes.TALENT.equals(type)) {
            Map<String, TalentEntity> byId = new HashMap<>();
            talentRepository.findAllById(targetIds).forEach(talent -> byId.put(talent.getTalentId(), talent));
            return targetIds.stream()
                    .map(byId::get)
                    .filter(Objects::nonNull)
                    .map(ScenarioForbiddenService::entryOfTalent)
                    .toList();
        }
        Map<String, ItemEntity> byId = new HashMap<>();
        itemRepository.findAllById(targetIds).forEach(item -> byId.put(item.getItemId(), item));
        return targetIds.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .map(ScenarioForbiddenService::entryOfItem)
                .toList();
    }

    private static ScenarioForbiddenDtos.ForbiddenEntryView entryOfSkill(SkillEntity skill) {
        return new ScenarioForbiddenDtos.ForbiddenEntryView(
                skill.getSkillId(), skill.getSkillName(), skill.getCreatorId(), skill.getStatus());
    }

    private static ScenarioForbiddenDtos.ForbiddenEntryView entryOfTalent(TalentEntity talent) {
        return new ScenarioForbiddenDtos.ForbiddenEntryView(
                talent.getTalentId(), talent.getTalentName(), talent.getCreatorId(), talent.getStatus());
    }

    private static ScenarioForbiddenDtos.ForbiddenEntryView entryOfItem(ItemEntity item) {
        return new ScenarioForbiddenDtos.ForbiddenEntryView(
                item.getItemId(), item.getItemName(), item.getCreatorId(), item.getStatus());
    }

    /** 批量取创建者账号（候选范围判定用；账号物理缺失的 id 不进 map）。 */
    private Map<String, UserEntity> creatorsOf(Collection<String> creatorIds) {
        List<String> ids = creatorIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, UserEntity> byId = new HashMap<>();
        userRepository.findAllById(ids).forEach(user -> byId.put(user.getUserId(), user));
        return byId;
    }

    /** 三个 id 列表拼接（三类定义一起批量取创建者，只查一次账号表）。 */
    @SafeVarargs
    private static List<String> concat(List<String>... lists) {
        List<String> all = new ArrayList<>();
        for (List<String> list : lists) {
            all.addAll(list);
        }
        return all;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
