package com.flyfish.prd.character;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * **玩家角色卡的战役外升级 / 加点**（批次 106，契约 §98.1 / 业务规则 §37、§50）。
 *
 * <p>用户原话：「玩家角色卡在不处于战役中且拥有待分配属性点时，允许在角色卡详情功能中进行加点，
 * 类似于 NPC 角色卡的加点。」并按当轮拍板（q1 = B）**同时给「升级」和「加点」两个动作**。
 *
 * <h2>为什么允许战役外升级、又不新增成长路径</h2>
 *
 * 两个动作都**直接调用** {@link CharacterProgressService#levelUp} / {@link CharacterProgressService#allocateAttributes}
 * 那一对实现——与战役桌面（{@code campaign.CharacterGrowthService}）走的是**同一条规则**。
 * 本类只做四件事：**谁可以调、能不能调、记什么日志、拼什么回执**。
 * 规则一律不在这里重写：门槛、属性点发放、上限公式、错误码都在 {@link CharacterProgressService}。
 *
 * <h2>判序（顺序本身是判据，契约 §98.1）</h2>
 *
 * <ol>
 *   <li>卡不存在 / 类别不是 {@code PLAYER} → {@link ErrorCode#CHARACTER_NOT_FOUND}（`40406`）
 *       （与 `PUT /api/characters/{id}` 同一判定口径，实现也是同一个
 *       {@link CharacterService#requireOwnedBy(String, String, String)} 里的 {@code requireOfKind}）；</li>
 *   <li>不是卡主 → {@link ErrorCode#NOT_OWNER}（`40302`）；</li>
 *   <li>该卡在**未结束战役**（`PREPARING` / `ONGOING`）里有 `ACTIVE` 行 →
 *       {@link ErrorCode#CHARACTER_IN_CAMPAIGN_LOCKED}（`40960`）。
 *       判定唯一实现在 {@link CharacterCampaignLockService#isLocked(String)}——与 §91.9 的战役锁
 *       **同一份**，本类不重写 SQL。口径按当轮拍板 q2 = A：**只看这张卡自己**，
 *       玩家名下另一张卡在战役里不影响本卡；</li>
 *   <li>通过后按 §81.1 / §81.2 的规则执行（`40958` / `40959` / `40000`）。</li>
 * </ol>
 *
 * <p>特别注意第 3 步的判据与「战役上下文」无关：这两个端点是**战役外入口**（没有
 * `campaignId` 查询参数），所以这里**只问 isLocked，不问 assertAdjustable**——
 * 后者会放行「带匹配战役上下文」的调用，而本前缀压根不接受上下文。
 *
 * <h2>操作日志（契约 §98.1）</h2>
 *
 * 升级写 {@link OperationLogActions#CHAR_LEVEL_UP}、加点写
 * {@link OperationLogActions#CHAR_ATTR_ALLOCATE}；`target_type = CHARACTER`、
 * `target_id = characterId`，`detail` 与 §81.3 同形但**不含 `campaignId`**
 * （战役内那两条的 `target_type` 是 `CAMPAIGN_CHARACTER`，两者可区分）。
 *
 * <p>日志与业务写**同一事务**（{@link OperationLogService} 刻意不加 {@code @Transactional}，
 * 见它的注释）：日志写失败 → 数值也不落库。
 */
@Service
public class PlayerCharacterProgressService {

    private final CharacterService characterService;
    private final CharacterCampaignLockService campaignLockService;
    private final CharacterProgressService characterProgressService;
    private final OperationLogService operationLogService;

    public PlayerCharacterProgressService(CharacterService characterService,
                                          CharacterCampaignLockService campaignLockService,
                                          CharacterProgressService characterProgressService,
                                          OperationLogService operationLogService) {
        this.characterService = characterService;
        this.campaignLockService = campaignLockService;
        this.characterProgressService = characterProgressService;
        this.operationLogService = operationLogService;
    }

    /**
     * 战役外手动升级（契约 §98.1 / §81.1）：升级规则与战役内**完全一致**
     * （每条达标轨各 +1、角色轨每级 +5 未分配点、重算上限且当前值不动）。
     *
     * @param characterId 玩家角色卡 id
     * @param operatorId  当前登录用户（必须是卡主）
     * @throws BizException `40406` 卡不存在 / 类别不是 PLAYER；`40302` 不是卡主；
     *                      `40960` 卡在未结束战役里 ACTIVE；`40958` 没有可升级的轨
     */
    @Transactional
    public CharacterProgressDtos.CharacterProgressView levelUp(String characterId, String operatorId) {
        CharacterEntity character = requireAdjustablePlayerCard(characterId, operatorId);
        CharacterGrowthModels.Change change = characterProgressService.levelUp(characterId);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("characterId", characterId);
        detail.put("roleLevelBefore", change.before().level());
        detail.put("roleLevelAfter", change.after().level());
        detail.put("roleLevelsGained", change.levelsGained());
        detail.put("professionLevelBefore", change.before().professionLevel());
        detail.put("professionLevelAfter", change.after().professionLevel());
        detail.put("professionLevelsGained", change.professionLevelsGained());
        detail.put("attrPointBefore", change.before().attrPoint());
        detail.put("attrPointAfter", change.after().attrPoint());
        operationLogService.record(operatorId, OperationLogActions.CHAR_LEVEL_UP,
                OperationLogActions.TARGET_CHARACTER, characterId, detail);

        return toView(character, change);
    }

    /**
     * 战役外属性点加点（契约 §98.1 / §81.2）：五项增量每项可空、给了 ≥ 1 的整数、至少一项；
     * 五项未初始化 / 增量非法 / 加后超「等级 × 10」→ `40000`；点数不足 → `40959`。
     *
     * <p>请求体的解析走 {@link CharacterAttributeDeltaParser}（与战役内**同一份实现**）。
     */
    @Transactional
    public CharacterProgressDtos.CharacterProgressView allocateAttributes(
            String characterId, String operatorId,
            CharacterProgressDtos.AttributeAllocationRequest request) {
        CharacterEntity character = requireAdjustablePlayerCard(characterId, operatorId);
        if (request == null) {
            // 与战役内那一份同一句 message：空 body / 没有请求体都是「至少给一项」
            throw new BizException(ErrorCode.PARAM_INVALID, "至少要给一项属性增量");
        }
        CharacterGrowthModels.AttributeDeltas deltas = CharacterAttributeDeltaParser.parse(
                request.strength(), request.constitution(), request.spirit(),
                request.agility(), request.charm());
        CharacterGrowthModels.Change change =
                characterProgressService.allocateAttributes(characterId, deltas);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("characterId", characterId);
        detail.put("strengthBefore", change.before().strength());
        detail.put("strengthAfter", change.after().strength());
        detail.put("constitutionBefore", change.before().constitution());
        detail.put("constitutionAfter", change.after().constitution());
        detail.put("spiritBefore", change.before().spirit());
        detail.put("spiritAfter", change.after().spirit());
        detail.put("agilityBefore", change.before().agility());
        detail.put("agilityAfter", change.after().agility());
        detail.put("charmBefore", change.before().charm());
        detail.put("charmAfter", change.after().charm());
        detail.put("attrPointBefore", change.before().attrPoint());
        detail.put("attrPointAfter", change.after().attrPoint());
        operationLogService.record(operatorId, OperationLogActions.CHAR_ATTR_ALLOCATE,
                OperationLogActions.TARGET_CHARACTER, characterId, detail);

        return toView(character, change);
    }

    // ==================== 判序（唯一实现，两个端点共用） ====================

    /**
     * 契约 §98.1 的前三步：**卡主与类别**（`40406` / `40302`）→ **战役锁**（`40960`）。
     *
     * <p>两步的顺序是判据：例如「不是我的卡」且「还在战役里」时，先报 `40302`
     * （卡主判定先于状态判定，与 {@code CharacterService#updateOfKind} 的判序一致）。
     *
     * @return 通过判定的角色卡（回执要它的角色名）
     */
    private CharacterEntity requireAdjustablePlayerCard(String characterId, String operatorId) {
        // 卡不存在 / 类别不是 PLAYER → 40406；不是卡主 → 40302
        CharacterEntity character = characterService.requireOwnedBy(
                characterId, operatorId, CharacterKinds.PLAYER);
        // 在未结束战役里 ACTIVE → 40960（判定唯一实现在 CharacterCampaignLockService#isLocked）
        if (campaignLockService.isLocked(characterId)) {
            throw new BizException(ErrorCode.CHARACTER_IN_CAMPAIGN_LOCKED);
        }
        return character;
    }

    // ==================== 回执装配（与 §81.3 逐项同形，首项换成 characterId） ====================

    private CharacterProgressDtos.CharacterProgressView toView(CharacterEntity character,
                                                               CharacterGrowthModels.Change change) {
        CharacterGrowthModels.State before = change.before();
        CharacterGrowthModels.State after = change.after();
        return new CharacterProgressDtos.CharacterProgressView(
                character.getCharacterId(), character.getCharacterName(),
                after.level(), before.level(), after.level(), change.levelsGained(),
                before.professionLevel(), after.professionLevel(), change.professionLevelsGained(),
                after.exp(), after.professionExp(),
                before.attrPoint(), after.attrPoint(),
                attributeValues(before), attributeValues(after),
                characterProgressService.attrCapOf(after.level()),
                after.maxHealthPoint(), after.maxSpiritPoint(), after.maxStaminaPoint());
    }

    private static CharacterProgressDtos.AttributeValues attributeValues(
            CharacterGrowthModels.State state) {
        return new CharacterProgressDtos.AttributeValues(
                state.strength(), state.constitution(), state.spirit(),
                state.agility(), state.charm());
    }
}
