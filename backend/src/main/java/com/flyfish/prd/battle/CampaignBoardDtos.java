package com.flyfish.prd.battle;

import com.flyfish.prd.buff.BuffDtos;
import com.flyfish.prd.characterability.CharacterAbilityDtos;

import java.util.List;

/**
 * 战役桌面的聚合视图（契约 §54.5，端点 `GET /api/campaigns/{campaignId}/board`）。
 *
 * # 形状为什么这样定
 *
 * 契约 §54.5 的字段是**按组列**的（战役 / 地图 / 地形 / 落位 / 角色），并明确
 * 「派生字段在服务端拼好；前端不做多接口 join」。落地成 Java 时有两个选择：
 *
 * 战役与地图摊平在顶层；战斗功能已整体删除（批次 150 / D168），不再有战斗层。
 *
 * 摊平的 `mapId` 等五项在地图缺失（该章没画图）时**全为 `null`**，不再给一个空对象：
 * 「没有图」与「有一张什么都没画的图」对前端是两件事（§54.10 空态提示「这一节还没有地图」）。
 *
 * # 一条纪律
 *
 * 这里**只放读视图**，没有任何写请求体：桌面是只读聚合，所有写操作仍走各自的端点
 * （战斗行动 / 位置 / 场次），聚合接口不承担第二份写入口。
 */
public final class CampaignBoardDtos {

    private CampaignBoardDtos() {
    }

    /**
     * 整张桌面。
     *
     */
    public record CampaignBoardView(
            // ---- 战役 ----
            String campaignId,
            String campaignName,
            String status,
            /** 战役层回合号（`T_CAMPAIGN.round_no` 契约 §57.6；回合号的唯一真源）。 */
            Integer roundNo,
            /** 战役层当前行动者（战役角色卡 ID）；未结算先手或全员已结束回合时为 `null`（§57.3）。 */
            String currentActorCampaignCharacterId,
            String progressChapterId,
            String progressChapterName,
            // ---- 地图（正在查看的那一章的地图；该章无图 → 五项全 null）----
            String mapId,
            String mapName,
            Integer rowCount,
            Integer colCount,
            String mapType,
            // ---- 地形 / 落位 / 角色 ----
            List<CellView> cells,
            List<BuildingView> buildings,
            List<CharacterView> characters,
            // ---- （契约 §64.2 / ②.2）：章节切换 ----
            /**
             * **本次展示的地图所在章节号**（批次 85 / D107 起；不再是「请求里的 chapterNo 或默认进度章」）。
             *
             * - 显式 `?chapterNo=n` → `n`；
             * - 跟随行动者（默认）→ 行动者所在地图那一章的章节号（**可能是旧章**，见 {@link #mapSource}）；
             * - 回退 → 当前进度章节号。
             *
             * 消费方要靠它把「当前画的是哪一章」画到画布上（`data-chapter-no`），
             * 所以默认路径下也**必须给值**，不能只在传参时才有。
             */
            Integer chapterNo,
            /**
             * 本战役可切换的章节清单（按 `chapterNo` 升序；第 1 章 ~ 当前进度章节）。
             *
             * 「第 X 章以后不能切换」靠**清单里根本不出现** 来实现（§64.2 末段的两道门之一：
             * 另一道是传 X 之后的 `chapterNo` 直接 `40952`）。没有章节时是**空数组**，不是 `null`。
             */
            List<BoardChapterView> chapters,
            /**
             * 本章地图上**已物化**的格增减益实例（契约 §73 / 批次 76 §1）。
             *
             * 刻意**不**塞进 {@link CellView}：桌面画布 200×200 最多 4 万格，逐格带说明文本会把响应打爆
             * （§54.5 与 `frontend/src/api/types.ts` 记录的体积纪律）。这里只给**挂了实例行的格子**，
             * 大多数战役是空数组；空数组 = 本章地图上没有已物化的格增减益，**不是 `null`**。
             *
             * 物化时机沿用 §70.8（建战役 / 开章时从 `T_MAP_CELL_BUFF` 复制）：战役建立后再挂模板
             * **不会**回溯出现在这里——本字段只读已存在的实例行。
             */
            List<CellBuffView> cellBuffs,
            /**
             * （批次 85 / D107，契约 §82）**桌面地图的来源**——前端据此显示提示文案，也是判据的读点：
             *
             * - `ACTOR`：跟随**当前回合行动者**所在地图（行动者在旧章图上时 `chapterNo` 就是旧章号）；
             * - `ACTOR_FALLBACK`：行动者为空 / 没有 `ON_MAP` 站位行 / 站位图不属于本剧本或超出进度章
             *   → **回退当前进度章节地图**（与批次 64 起的默认一致，是正常空态而非错误）；
             * - `CHAPTER`：显式 `?chapterNo=n` 的手动查看（只影响读，不影响动作判定地图）。
             *
             * **恒有值**（服务端永远填；`null` 只可能出现在尚未升级的旧客户端缓存里）。
             */
            String mapSource,
            /**
             * **视野块**（D167 / 契约 §140.3）：玩家视角给「当前可见 / 已探索」两张按行位掩码表；
             * 主持人 `enabled = false`（看全图、不受限）。
             *
             * 判定唯一实现在 {@code VisionService}。`cells[]` / `characters[]` / `buildings[]` /
             * `cellBuffs[]` 的形状**全部不变**——本批只做前端滤镜（契约 §140.6）。
             */
            VisionView vision,
            /**
             * **行动者阵营视野**（批次 163 / 契约 §153）：桌面目标预过滤与可达格预过滤的读点。
             *
             * 与 {@link #vision} 分开两块：{@code vision} 是「看的人能看见什么」（画迷雾），
             * 本块是「动的这个角色能感知什么」（判动作）。店家视角 {@code vision} 不可用时本块照常有值。
             */
            ActorVisionView actorVision) {
    }

    /** `/board.vision` 的一行位掩码：第 `c` 个字符对应 `colNo = c`，`'1'` = 命中。 */
    public record VisionRowView(int rowNo, String mask) {
    }

    /**
     * 战役桌面的视野块（契约 §140.3）。
     *
     * <p>为什么用按行位掩码而不是坐标数组：200×200 的图探索记忆最多 4 万格，
     * 坐标数组会把响应打爆（§54.5 / §73.1 的体积纪律）。
     */
    public record VisionView(boolean enabled, int visionRange, List<VisionRowView> visibleRows,
                             List<VisionRowView> exploredRows, List<String> sharedCampaignCharacterIds,
                             /**
                              * **是不是店家的「雾预览」**（批次 161 / 契约 §151）：
                              * 主持人打开预览时按玩家口径算掩码，前端据此显示「预览」角标。
                              * 玩家视角恒为 false。
                              */
                             boolean fogPreview) {
    }

    /**
     * **行动者阵营视野**（批次 163 / 契约 §153）：桌面预过滤的读点。
     *
     * <p>与 {@link VisionView} 的区别：那个是「**看的人**能看见什么」（画迷雾），
     * 这个是「**动的这个角色**能感知什么」（判动作）。店家视角的 vision.enabled = false
     * （不画迷雾），但他**代打 NPC** 时仍要按 NPC 阵营判——所以本块与观看者无关，恒按行动者算。
     *
     * <p>{@code enabled = false} = 没有可用掩码（无行动者 / 无地图 / 行动者不是在用卡），
     * 前端此时**不得**预过滤（后端仍是唯一判定方）。
     */
    public record ActorVisionView(
            /** 这份掩码是给哪个战役角色行算的；没有行动者时为 null。 */
            String actorCampaignCharacterId,
            /** 掩码是否可用；false 时两个数组都是空数组。 */
            boolean enabled,
            /** PLAYER / NPC；enabled = false 时为 null。 */
            String faction,
            int visionRange,
            /** 当前阵营视野。 */
            List<VisionRowView> visibleRows,
            /** 可走范围 = 探索记忆 ∪ 当前阵营视野（与 40973 的判据同口径）。 */
            List<VisionRowView> exploredRows,
            /** 逐目标可见性：**已排除目标自己**，前端不得用并集掩码代替（见下）。 */
            List<TargetVisibilityView> targets) {
    }

    /**
     * 一个可交互目标对**行动者阵营**是否可见（批次 163 / 契约 §153.1）。
     *
     * <p>为什么不给「一张掩码让前端自己查」：**目标自己也是观察者**，
     * 并集掩码里必然包含目标自己的格，前端拿它过滤等于没过滤。
     * 批次 162 的后端闸门就踩过这一次（`isCellVisible` 的不含自己参数）。
     */
    public record TargetVisibilityView(
            /** 目标的战役角色行 id。 */
            String campaignCharacterId,
            /** 除它自己以外的同阵营观察者里，有任何一个看得见它吗；行动者本人恒 `true`。 */
            boolean visible) {
    }

    /**
     * 一格的增减益（契约 §73 出参元素）。
     *
     * `rowNo` / `colNo` 来自本章地图的 `T_MAP_CELL`（实例行只存 `map_cell_id`，不存坐标）；
     * 不属于本章地图的 `targetId` 在装配时被**跳过**（脏数据不该让整张桌面 500）。
     *
     * `effects` 直接复用 {@link BuffDtos.BuffEffectView}（与 `/campaigns/{id}/buffs` 同一形状）：
     * 效果在读取时按定义展开（实例行不存效果数值，契约 §70.7 第 3 条），所以定义被改后未到期的实例
     * 立刻跟着变。只列 `target_type = MAP_CELL` 的实例行；角色实例行由 `/campaigns/{id}/buffs` 出。
     */
    public record CellBuffView(
            Integer rowNo,
            Integer colNo,
            String buffId,
            String buffName,
            String buffCategory,
            Integer remainingRounds,
            List<BuffDtos.BuffEffectView> effects) {
    }

    /**
     * 章节切换器里的一项（契约 §64.2 / ②.2，形状逐字来自契约）。
     *
     * `switchable` 目前**恒为 `true`**（清单里只放 1..currentChapterNo）：它存在是为了让前端
     * 按字段判断而不是按"在不在数组里"判断，将来若出现"可看不可进"的章节不必改前端。
     */
    public record BoardChapterView(
            Integer chapterNo,
            String chapterId,
            String chapterName,
            /** 该章是否已有地图（无图的章仍可切，只是桌面为空——契约 §64.2 的无图章节规则）。 */
            boolean hasMap,
            /** 是否可切换：恒为 true（清单里只放 1..currentChapterNo）。 */
            boolean switchable,
            /** 是否是当前进度章节（默认展示的那一个）。 */
            boolean isCurrent) {
    }

    /** 一格地形（`T_MAP_CELL` 原样；不与落位格合并——前端按「生效落位覆盖地形」画）。 */
    public record CellView(
            Integer rowNo,
            Integer colNo,
            String cellType,
            Integer passable,
            Integer moveCost) {
    }

    /**
     * 一栋**生效落位**（`INTACT` ∪ `DESTROYED`；`REMOVED` 不返回——撤下就是让位，不画）。
     *
     * 物化格是**落位时的快照**，不与地形合并：与地图编辑器 / 定位面板同一口径（跨表决策 29）。
     * `isEntrance` 用来画入口 ▲，`passable` 供前端判断格子能不能站。
     */
    public record BuildingView(
            String mapBuildingId,
            String buildingName,
            String status,
            List<BuildingCellView> cells) {
    }

    /**
     * 落位物化格（绝对坐标）。
     *
     * <p>`passable` / `moveCost` 是**这一格的物理地形**（批次 154 / 契约 §145.2）：前端用它覆盖
     * `/board.cells[]` 里同坐标的地图格，`passable` 判能不能进、`moveCost` 累加路径体力——
     * 与 `PositionService#cellTraitsAt`「物化格优先、撤下才回落地图格」同一口径。
     */
    public record BuildingCellView(
            Integer rowNo,
            Integer colNo,
            String cellType,
            Integer isEntrance,
            Integer passable,
            Integer moveCost) {
    }

    /**
     * 一个在场角色（契约 §54.5）：**战役角色卡行 + 角色卡 + 本战斗地图上的位置**。
     *
     * `status` 是战役角色卡自己的状态（在用 / 已停用）；本接口**只返回「在用」的行**
     * （§54.5 的「全部在场角色」）——已停用的卡不该出现在桌面上。
     * 无位置记录时 `rowNo` / `colNo` 为 `null`（§54.5 逐字：无位置时行列 `null`）。
     *
     * （契约 §60.1 第 3 条）扩了 15 个字段，供桌面「状态」页一次展示角色详情：
     * 卡主昵称、等级 / 职业 / 职业等级 / 两轨经验、生命 / 精神 / 职业点 / 心灵点及其上限。
     * 数据仍由 `/board` 的这一次查询补（`T_CHARACTER` + `T_PROFESSION.profession_name`
     * + `T_USER.nickname`），**不新增接口**。
     *
     * （契约 §61）再追加两个数组：`talents` / `skills`——元素形状**直接复用**
     * {@link com.flyfish.prd.characterability.CharacterAbilityDtos.CharacterTalentView} /
     * {@link com.flyfish.prd.characterability.CharacterAbilityDtos.CharacterSkillView}，
     * 与 `GET /api/characters/{id}/abilities` 的 `talents[]` / `skills[]` **完全一致**
     * （同源实现：`CharacterAbilityService#abilityRowsOf`）。**包含未装配 / 失效行**，
     * `status` 反映行的真实状态；没有行时是**空数组**（不是 `null`）。
     */
    public record CharacterView(
            String campaignCharacterId,
            String characterId,
            String characterName,
            String characterKind,
            /**
             * 立绘**生效值**（契约 §5）：自定义立绘，或服务端按「种族 × 性别」补的默认立绘。
             * **永不为 `null`**——桌面要能画（3D 棋子贴图 / 状态页头像）。
             *
             * 与其他读口同一口径：`T_CHARACTER.portrait_url` 存的仍是用户填的值，
             * 生效值只在读侧换算（契约 §4.3）。
             *
             * **鬼魂态例外**（契约 §75.3）：`ghost = true` 时这里**恒为**鬼魂立绘
             * `/api/assets/defaults/portrait-ghost.png`，不是「按种族 × 性别」那张默认立绘——
             * 见 {@link #ghost}。
             */
            String portraitUrl,
            /** `true` = 这张卡**没有**自定义立绘，`portraitUrl` 是默认图（契约 §5）。 */
            boolean portraitIsDefault,
            String ownerUserId,
            String combatStatus,
            String status,
            /** 战役层行动顺序（`T_CAMPAIGN_CHARACTER.turn_order` 契约 §57.6）；未结算为 `null`。 */
            Integer turnOrder,
            Integer rowNo,
            Integer colNo,
            /**
             * 当前体力点（经 {@code CharacterStaminaStore} 读；空值按 0，批次 95 / 契约 §88.2）。
             *
             * 契约 §60 起与 `maxStaminaPoint` 一起是**推导口径**：上限 = 等级 × 2 + 有效敏捷
             * （契约 §60.1 第 2 条，等级 / 敏捷空按 0），当前值取库存值（空按 0）。
             */
            Integer staminaPoint,
            /** 体力上限（推导值：`等级 × 2 + 有效敏捷`；`max_stamina_point` 只作落点列；等级 / 敏捷空按 0）。 */
            Integer maxStaminaPoint,
            /** 卡主昵称（`T_USER.nickname`；卡主账号不存在 / 历史行 → `null`）。 */
            String ownerNickname,
            // ---- （批次 95 / 契约 §88.2 第 2 条）：数值段与成长字段一律「空值按 0」 ----
            /** 等级（`T_CHARACTER.level`；**空 → 0**，批次 95 起不分「未初始化」与「显式 0」）。 */
            Integer level,
            /** 职业 ID（未选职业 → `null`）。 */
            String professionId,
            /** 职业名（`T_PROFESSION.profession_name`；无职业 / 职业行缺失 → `null`）。 */
            String professionName,
            /** 职业等级（空 → 0）。 */
            Integer professionLevel,
            /** 角色经验（空 → 0）。 */
            Integer exp,
            /** 职业经验（空 → 0）。 */
            Integer professionExp,
            /** 当前生命值（空 → 0）。 */
            Integer healthPoint,
            /** 生命值上限（空 → 0）。 */
            Integer maxHealthPoint,
            /** 当前精神值（空 → 0）。 */
            Integer spiritPoint,
            /** 精神值上限（空 → 0）。 */
            Integer maxSpiritPoint,
            /** 职业点（空 → 0）。 */
            Integer professionPoint,
            /**
             * 职业点上限（推导值：`floor(max(0, 职业等级) / 10) + 1`，职业等级空 / 负按 0 → 下限 1；
             * 批次 121 起入参改为**职业等级**；与战斗侧 `professionCap` 同一公式实现）。
             */
            Integer maxProfessionPoint,
            /** 心灵点（空 → 0）。 */
            Integer mindPoint,
            /**
             * 心灵点上限（批次 96，契约 §89.3 / 业务规则 §41 R3；批次 105 起改公式）：`floor(max(0, 生效等级) / 10)`，
             * 等级空按 0，**0 就是 0**（不表示无上限）。推导值、不建列，**恒非空**；
             * 唯一公式实现在 {@code CharacterCapService#mindCapOf}（NPC 用副本等级、玩家卡用实际卡）。
             */
            Integer maxMindPoint,
            /**
             * 天赋行（契约 §61）：与 abilities 端点的 `talents[]` 同源同形状，
             * **含 `INVALID`（失效）行**，`status` 是行的真实状态；没有行 → 空数组。
             */
            List<CharacterAbilityDtos.CharacterTalentView> talents,
            /**
             * 技能行（契约 §61）：与 abilities 端点的 `skills[]` 同源同形状，
             * **含 `UNEQUIPPED`（未装配）行**，`status` 是行的真实状态；没有行 → 空数组。
             */
            List<CharacterAbilityDtos.CharacterSkillView> skills,
            /**
             * 是否**鬼魂态**（契约 §75.3 / 业务规则 §32 R1；批次 95 / 契约 §88.2 第 4 条改口径）：
             * **生效生命值 ≤ 0（空按 0）**。
             *
             * - `true` 时 `portraitUrl` 恒为鬼魂立绘、`portraitIsDefault = false`
             *   （正在展示的不是「默认立绘」，而是状态派生的一张图）；
             * - `healthPoint` 空按 0 → **也在鬼魂态**：「未初始化」与「生命值真的是 0」不再区分
             *   （D100「NULL 不算鬼魂态」旧口径已废止）；
             * - **派生、不落库**：生命值一变（伤害 / 治疗 / 复活）下一次 `/board` 立刻跟着变，
             *   不新增「是否鬼魂」列，也不写任何状态码。
             *
             * 作用范围只到这张卡：参战者块 {@link BoardParticipantView} **不带**这个标记
             * （它没有生命值字段，桌面 3D 也只消费 `characters[]`，契约 §75.6）。
             */
            boolean ghost,
            // ---- （批次 84，契约 §81.4）：手动升级 / 属性点加点要在状态页画的东西 ----
            /**
             * 五项**基础**属性（战役生效值：NPC 读副本行、玩家卡读实际卡；与数值段同一份
             * `CampaignSnapshotReader.EffectiveStats`）。**空值按 0**（批次 95 / 契约 §88.2）。
             *
             * 与「有效属性」的差别：这里是建卡时定下、加点入口唯一可写的基础值；
             * 天赋 / 装备 / 状态叠加出的有效属性走 `GET .../effective-attrs`，不在本字段。
             */
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm,
            /**
             * 未分配属性点（战役生效值；**空值按 0**——批次 95 / 契约 §88.2，
             * 「还没发过点」与「显式 0」对桌面没有区别）。
             */
            Integer attrPoint,
            /** 属性上限 = `等级(空按 0) × 10`（业务规则 §4.2；**恒非空**）。 */
            Integer attrCap,
            /** 角色轨「从当前等级升下一级所需」= `100 × 等级(空按 0)`（同 §45.3 语义）。 */
            Integer expToNextLevel,
            /** 职业轨「从当前职业等级升下一级所需」；无职业 / 曲线为空 → **0**（§88.2 第 2 条）。 */
            Integer professionExpToNextLevel,
            /** 角色轨**现在可升**（`exp ≥ 累计门槛`；经验空按 0、等级空按 0）。 */
            boolean roleLevelUpAvailable,
            /** 职业轨**现在可升**（有职业 + 曲线非空 + 累计门槛满足；无职业 / 曲线空 → false）。 */
            boolean professionLevelUpAvailable,
            // ---- （批次 86，契约 §83.3 / 业务规则 §39）：行动点两项 ----
            /**
             * 当前行动点（**生效卡面**：NPC 读副本行、玩家卡读实际卡）。
             * **NULL 列按上限读**（历史卡 / 未初始化 = 满值，不是 0），所以这一项**恒非空**。
             */
            Integer actionPoint,
            /**
             * 行动点上限（推导值、恒非空）：`floor(生效等级 / 10) + floor(生效职业等级 / 10) + 1`
             * （等级空按 0、职业等级空 / 无职业按 0）。唯一公式实现在
             * {@code CharacterProgressService#actionPointCapOf}。
             */
            Integer actionPointCap,
            /**
             * 角色介绍（批次 118；**生效值**）：NPC 读战役镜像行里的 `background`（拉卡那一刻的快照），
             * 玩家卡读 `T_CHARACTER.background`（实际卡）。**空按空串**，不是 `null`——
             * 桌面状态页直接渲染这段文本，不需要再为 `null` 写兜底。
             */
            String background,
            /**
             * 该角色**当前所在地图**（`T_CHARACTER_POSITION` 最近一条 `ON_MAP` 行的 `map_id`；
             * 没有位置行 → `null`）。批次 132：前端据此拦截「切到别的图后仍能交互」。
             */
            String mapId,
            /**
             * 该角色**当前所在地图属于第几章**（批次 153 / 契约 §144.5；没有位置行 → `null`）。
             *
             * <p>用途：桌面点行动顺序立绘要「自动跳转到选中角色所在的地图」——`/board` 一次只画一张图，
             * 前端据这一项切 `chapterNo` 再高亮。`mapId` 仍给「不在本图不可交互」的判定，两者同源同一次查询。
             */
            Integer mapChapterNo,
            /**
             * 立绘头顶气泡里的台词（批次 147 用户口径①②）；没有气泡 → `null`。
             *
             * **派生值、不落库、不新增列**：判据 = 本回合该角色**最后一条行动**是不是 `SAY`；
             * 是且 `say_text` 非空 → 这里是那句台词，否则 `null`（含「说完话之后又做了别的行动」——
             * 那种情况下气泡必须消失）。回合号以 {@code T_CAMPAIGN.round_no} 为准。
             *
             * 唯一实现是 `CampaignBoardService#charactersOf`：一次查询把本回合全部行动按时间顺序读出来，
             * 逐角色覆盖成「最后一条」，所以 /board 不会因为角色数变多而多查。
             */
            String speechBubbleText,
            /**
             * 气泡台词所属的战役回合号（派生值、不落库）；没有气泡 → `null`。
             *
             * 为什么连回合号一起给：前端要能区分「这句话是本回合说的」与「历史回合留下的残影」，
             * 回合推进后若不刷新 /board，可据此自行判断气泡该不该画。
             */
            Integer speechBubbleRoundNo,
            /** 视野距离（D167 / 契约 §140.3）：NPC / 固定物建筑读镜像、玩家卡读实际卡；空按 5。 */
            Integer visionRange,
            /** 视野是否共享给玩家（D167 / 契约 §140.3）：0 / 1，空按 0。 */
            Integer visionSharedToPlayers,
            /**
             * 主持人指定参与行动排序（用户 2026-12-19）：0 = 未指定，1 = 指定；空按 0。
             * 只对 NPC 有意义；主持人面板据此显示开关。
             */
            Integer turnDesignated,
            /** 本战役该角色是否被指定 AI 托管：0 / 1，空按 0（决策协议 v2.0）。 */
            Integer aiHosted,
            /** 最近一次 AI 调用的失败原因（降级后显示；未降级 / 已重新托管时为 null）。 */
            String aiFailureReason,
            /** 不可指定 AI 托管的原因（仅在用普通 NPC；可指定 / 非适用类别时为 null）。 */
            String aiHostingBlockedReason) {
    }


}
