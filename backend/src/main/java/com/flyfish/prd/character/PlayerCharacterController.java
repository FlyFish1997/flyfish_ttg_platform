package com.flyfish.prd.character;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 玩家角色卡接口（契约 §14.2）。**8 个端点**（批次 106 / §98.1 起多了升级与加点两个），
 * 前缀 **`/api/characters`**：
 *
 * | 方法 | 路径 | 说明 |
 * |---|---|---|
 * | POST | `/api/characters` | 新建：类别强制 `PLAYER`、卡主 = 当前登录者 |
 * | GET | `/api/characters/mine` | 我名下的玩家卡 |
 * | GET | `/api/characters/{characterId}` | 详情（不可见 → 40406） |
 * | PUT | `/api/characters/{characterId}` | 编辑（**只身份类字段**） |
 * | POST | `/api/characters/{characterId}/enable` `/disable` | 启用 / 停用 |
 * | POST | `/api/characters/{characterId}/transfer` | 转让给**另一个玩家账号** |
 * | POST | `/api/characters/{characterId}/level-up` | 战役外手动升级（§98.1，批次 106） |
 * | POST | `/api/characters/{characterId}/attributes` | 战役外属性点加点（§98.1，批次 106） |
 *
 * 最后两行是**批次 106 新增**（契约 §98.1）：规则与战役桌面**完全同一套实现**
 * （`CharacterProgressService#levelUp` / `#allocateAttributes`），
 * 差别只在「谁调、判不判战役锁」——判序与日志在 {@link PlayerCharacterProgressService}。
 *
 * ## 为什么与 `/api/npc-characters` 分成两个前缀
 *
 * 那一套是**店家专属**（§14.1：读与写都收紧为 `SHOP_OR_ADMIN`），而玩家卡是**玩家自己的东西**
 * （用户原话：「玩家只能新建自己的角色卡、转让角色卡」）。把两者挤进同一个前缀，迟早要在
 * 同一个方法里判两种角色——分开之后，这里**一个 `@PreAuthorize` 都不需要**：
 * 权限轴只有一条，就是**归属**（服务层判：读不可见 → 40406、写非归属方 → 40302）。
 *
 * ⚠️ **没有复制端点**：应用层校验第 20 条——NPC 复制要经拥有者允许（还缺授权表 + Q-46），
 * **玩家卡一律不可复制**。所以这里不是"先开着以后再说"，而是压根没有这个方法。
 *
 * 类别与卡主都由服务端填，请求体里没有这两项；建卡可带**可选数值 6 项**（等级 + 五属性），
 * 规则与 NPC 卡完全一致（D35，契约 §28.2），响应数值 17 项**给了就填、没给仍 `null`**
 * （见 {@link CharacterDtos.NpcCharacterView}——那份视图两类卡共用）。改卡接口仍**不收**数值。
 * **响应一律经 {@link CharacterService#viewOf} 装配**（的 3 个派生字段，契约 §45.3）。
 */
@RestController
@RequestMapping("/api/characters")
public class PlayerCharacterController {

    private final CharacterService characterService;
    /** 批次 106（契约 §98.1）：战役外升级 / 加点的判序 + 规则复用 + 操作日志实现。 */
    private final PlayerCharacterProgressService playerCharacterProgressService;

    public PlayerCharacterController(CharacterService characterService,
                                     PlayerCharacterProgressService playerCharacterProgressService) {
        this.characterService = characterService;
        this.playerCharacterProgressService = playerCharacterProgressService;
    }

    /** 玩家角色卡的建卡等级：固定 1（批次 83 / D104，契约 §80.1 / 业务规则 §36 R2）。 */
    private static final int PLAYER_CARD_LEVEL = 1;

    /**
     * 新建玩家卡。**玩家与店家都能建自己的卡**——所以这里不挂角色注解，归属就是自己。
     * 数值 6 项打包给服务层：校验顺序与派生值都在 {@code CharacterService.applyNumbers}
     * 一处（与 NPC 建卡同一条规则，契约 §25.2 / §28.2）。
     *
     * **批次 83 / D104（契约 §80.1 / 业务规则 §36 R2）**：玩家卡**职业固定「无职业」、等级固定 1**——
     * 请求里带的 `professionId` / `level` **一律忽略**（不报错，静默覆盖）；**五属性照旧**按请求写入。
     * 服务层 `createPlayer` 保持通用（演示 / 验收种子数据走它直接种入，边界见契约 §80.1 末条）。
     */
    @PostMapping
    public ApiResponse<CharacterDtos.NpcCharacterView> create(
            @Valid @RequestBody CharacterDtos.CreatePlayerCharacterRequest request) {
        return ApiResponse.ok(characterService.viewOf(characterService.createPlayer(
                CurrentUser.id(),
                request.characterName(), request.gender(), request.raceId(),
                null,
                request.portraitUrl(), request.portraitLowUrl(), request.portraitDeadUrl(),
                request.background(),
                request.numbers().withLevel(PLAYER_CARD_LEVEL))));
    }

    /**
     * 我名下的玩家卡。
     *
     * `mine` 是字面路径，比 `{characterId}` 更具体——Spring 会优先匹配它，
     * 与 `/api/scenarios/mine` + `/api/scenarios/{scenarioId}` 是同一个写法。
     */
    @GetMapping("/mine")
    public ApiResponse<List<CharacterDtos.NpcCharacterView>> mine() {
        return ApiResponse.ok(characterService.listMine(CurrentUser.id(), CharacterKinds.PLAYER).stream()
                .map(characterService::viewOf)
                .toList());
    }

    /** 详情。**别人的卡 → 40406**（不可见即 404，不泄露存在性）。 */
    @GetMapping("/{characterId}")
    public ApiResponse<CharacterDtos.NpcCharacterView> get(@PathVariable String characterId) {
        return ApiResponse.ok(characterService.viewOf(characterService.requireVisibleTo(
                characterId, CurrentUser.id(), CharacterKinds.PLAYER)));
    }

    @PutMapping("/{characterId}")
    public ApiResponse<CharacterDtos.NpcCharacterView> update(
            @PathVariable String characterId,
            @Valid @RequestBody CharacterDtos.UpdatePlayerCharacterRequest request) {
        // （D165 / 契约 §135）：玩家卡的立绘三态与 NPC 同一条写入规则。
        return ApiResponse.ok(characterService.viewOf(characterService.updateOfKind(
                CharacterKinds.PLAYER, characterId, CurrentUser.id(),
                request.characterName(), request.gender(), request.raceId(),
                request.professionId(),
                request.portraitUrl(), request.portraitLowUrl(), request.portraitDeadUrl(),
                request.background(), null)));
    }

    @PostMapping("/{characterId}/enable")
    public ApiResponse<CharacterDtos.NpcCharacterView> enable(@PathVariable String characterId) {
        return ApiResponse.ok(characterService.viewOf(characterService.setStatusOfKind(
                CharacterKinds.PLAYER, characterId, CurrentUser.id(),
                CharacterStatuses.CHARACTER_ACTIVE)));
    }

    @PostMapping("/{characterId}/disable")
    public ApiResponse<CharacterDtos.NpcCharacterView> disable(@PathVariable String characterId) {
        return ApiResponse.ok(characterService.viewOf(characterService.setStatusOfKind(
                CharacterKinds.PLAYER, characterId, CurrentUser.id(),
                CharacterStatuses.CHARACTER_DISABLED)));
    }

    /** 转让（§14.2）：接收方必须是**玩家账号**；转给自己 → 40000。 */
    @PostMapping("/{characterId}/transfer")
    public ApiResponse<CharacterDtos.NpcCharacterView> transfer(
            @PathVariable String characterId,
            @Valid @RequestBody CharacterDtos.TransferPlayerCharacterRequest request) {
        return ApiResponse.ok(characterService.viewOf(characterService.transferToPlayer(
                characterId, CurrentUser.id(), request.toUserId())));
    }

    /**
     * **战役外手动升级**（批次 106，契约 §98.1 / §81.1）：空 body。
     *
     * <p>判序（顺序本身是判据）：卡不存在 / 类别不是 {@code PLAYER} → `40406`；
     * 不是卡主 → `40302`；该卡在**未结束战役**里有 `ACTIVE` 行 → `40960`；
     * 通过后规则**完全复用** {@code CharacterProgressService#levelUp}（与战役桌面同一条实现）。
     * 两轨都不可升 → `40958`，一个字段都不写。
     *
     * <p>写 `CHAR_LEVEL_UP` 操作日志（`target_type = CHARACTER`、`target_id = characterId`）。
     * 权限**刻意不挂** {@code Roles.SHOP_OR_ADMIN}：这是玩家操作自己的卡，
     * 归属判定在 {@link PlayerCharacterProgressService}（挂角色注解会把玩家这条路直接堵死）。
     */
    @PostMapping("/{characterId}/level-up")
    public ApiResponse<CharacterProgressDtos.CharacterProgressView> levelUp(
            @PathVariable String characterId) {
        return ApiResponse.ok(playerCharacterProgressService.levelUp(characterId, CurrentUser.id()));
    }

    /**
     * **战役外属性点加点**（批次 106，契约 §98.1 / §81.2）：body 五项增量
     * （每项可空、给了 ≥ 1 的整数、至少一项）。判序与 {@link #levelUp} 同一套；
     * 点数不足 → `40959`；加后超上限 / 增量非法 / 数值未初始化 → `40000`。
     *
     * <p>写 `CHAR_ATTR_ALLOCATE` 操作日志（`target_type = CHARACTER`、`target_id = characterId`）。
     * 增量解析与战役内**同一份**实现（{@code CharacterAttributeDeltaParser}），不重写第二份。
     */
    @PostMapping("/{characterId}/attributes")
    public ApiResponse<CharacterProgressDtos.CharacterProgressView> allocateAttributes(
            @PathVariable String characterId,
            @RequestBody(required = false) CharacterProgressDtos.AttributeAllocationRequest request) {
        return ApiResponse.ok(playerCharacterProgressService.allocateAttributes(
                characterId, CurrentUser.id(), request));
    }
}
