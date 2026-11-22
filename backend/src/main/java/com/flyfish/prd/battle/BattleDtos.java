package com.flyfish.prd.battle;

import com.flyfish.prd.movement.MovementDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 战斗模块的传输对象。字段名**逐字照**契约 §16.2 与 §38.3（前端要照它写 `types.ts`）。
 *
 * 一条纪律：**不适用的字段一律 `null`**（不是 0）——「没掷骰」与「掷了个 0」必须能分开；
 * 「没移动」与「移动到 0,0」也一样。所以视图里的整型全部是包装类型。
 *
 * 契约 §38（D42 战斗扩展）在这里加了：
 * `result`（战斗视图 / 详情）、参战者三列（`joinRound` / `participantStatus` / `leftRound`）、
 * `BattleBuffView`、`BattleFinishView` + `ExpAwardView`，以及两个请求体。
 */
public final class BattleDtos {

    private BattleDtos() {
    }

    // ---------- 请求 ----------

    /**
     * 建战斗。`mapId` 必填；`randomSeed` **可选**（测试注入）。
     *
     * `randomSeed` 声明成 {@link Object} 是**故意的**：契约要求「`randomSeed` 不是整数 → `40000`」，
     * 而若声明成 `Integer`，`{"randomSeed":"abc"}` 会在反序列化阶段就抛
     * `HttpMessageNotReadableException`，被全局兜底接成 `50000`（服务器内部错误），
     * 把一个明确的调用方错误报成"服务器坏了"。收到 `Object` 之后由服务层判类型 → `40000`。
     */
    public record CreateBattleRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String mapId,

            Object randomSeed) {
    }

    /** 加参战者：只能加**本战役**里**在用**（`ACTIVE`）的角色卡。 */
    public record AddParticipantRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String campaignCharacterId) {
    }

    /**
     * 执行一次行动。
     *
     * `actionType` 只收 `MOVE` / `SKILL_DAMAGE` 的 `WEAPON_DAMAGE`（契约 §44.3）
     * 与（契约 §39）的 `ITEM_USE` / `SKILL_CAST`；别的值都是 `40000`。
     * 坐标 / 目标 / 技能 / 物品字段**按行动类型分派**校验，所以都不用 `@NotNull`：
     * 缺字段同样是 `40000`，但判断写在服务层、与 `actionType` 的校验在同一处。
     *
     * （D53，契约 §39.3）：
     * - `ITEM_USE` 用 {@code characterItemId}（新增；行动者角色卡身上的消耗品）；
     * - `SKILL_CAST` 用既有 {@code skillId}（行动者角色已装配的技能）；
     * - 两者都要求 {@code targetCampaignCharacterId}（目标可以是「不可战斗」的参战者，但不能已退出）。
     *
     * （契约 §44.3）：`WEAPON_DAMAGE` 也要求 {@code targetCampaignCharacterId}；
     * {@code characterItemId} **可省**（省 = 空手、武器修正按 0），给了才校验
     * 「行动者身上的 HELD 武器 + 已装备在左右手槽 + 定义启用」。
     *
     * （契约 §54.6）：`SAY` 用 {@code sayText}（新增）——**不给 `@Size`**：契约的口径是
     * 「**trim 后** 1~500」，而 `@Size` 判的是原始长度，`"  " + 500 字 + `"  "` 这种合法输入会被它误杀、
     * 对不上「先 trim 再判」。所以长度判定只在服务层一处（统一 40000）。
     * `targetCampaignCharacterId` 对 `SAY` 仍可选：给了就必须是邻格角色。
     */
    public record BattleActionRequest(
            @jakarta.validation.constraints.NotBlank String actionType,

            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String actorCampaignCharacterId,

            Integer toRowNo,

            Integer toColNo,

            @jakarta.validation.constraints.Size(max = 32) String targetCampaignCharacterId,

            @jakarta.validation.constraints.Size(max = 32) String skillId,

            @jakarta.validation.constraints.Size(max = 32) String characterItemId,

            /** 对话内容（仅 `SAY` 用；trim 后 1~500，其余行动忽略）。 */
            String sayText,

            /**
             * **代打**（契约 §55.5）：`true` = 「我要替**别人的卡**行动」。
             *
             * 缺省 `false`。默认口径下**店家不能操作玩家的卡**（§55.4）；
             * 玩家缺席时店家可代打，但要显式声明这一位并留审计日志。
             * 卡主自己声明 `true` 没有意义（等价普通动作，不写日志）。
             */
            Boolean hosting,

            /**
             * **战斗上下文**（契约 §57.4）：可选。战斗内动作由服务端按
             * 「该战役进行中的战斗」判定，**不信任请求体**——请求体给了就校验它确实是
             * 本战役进行中的那一场，否则 `40000`；不给则由服务端自动取本战役进行中的战斗。
             */
            String battleId,

            /**
             * **途经格**（批次 77 / D97 契约 §2；**仅 `MOVE` 使用**，其余行动忽略）。
             *
             * 前端按行走顺序上送，**不含起点、含目标格**；缺省 / `null` / `[]` → 后端按 8 邻最短路径算
             * （AI / 旧调用方兼容）。传了就**以它为准**（经 §3 校验后，允许比最短路径更长的绕行），
             * 体力也按这条路径累计——见 `MovementManager#resolveMove`。
             */
            List<MovementDtos.PathCell> pathCells,

            /**
             * **释放点行号**（批次 79 / D99 契约 §76.2 / §76.3；**仅 `SKILL_DAMAGE` / `SKILL_CAST` /
             * `ITEM_USE` 适用**，其余行动给值 → `40000`）。
             *
             * 与 {@link #releaseColNo} **成对**：只给一个 → `40000`；两个都不给 = 释放点按
             * 「目标所在格 → 行动者所在格」回退（旧调用方零改动）。作用范围 = 以释放点为中心的
             * 切比雪夫距离 ≤ 定义 `effect_range` 的地图格（业务规则 §33 R1 / R2）。
             */
            Integer releaseRowNo,

            /** **释放点列号**（契约 §76.3；与 {@link #releaseRowNo} 成对，同上）。 */
            Integer releaseColNo,

            /**
             * **技能消耗的物品选择**（契约 §39.6；**仅 `SKILL_CAST`**）：技能有「物品」消耗行
             * 且候选多于一件时，由行动者指定扣哪一件；其余行动忽略。
             *
             * 缺省 / `null` = 每行只有一件候选时自动选中；多件候选且没给 → `40961`。
             */
            List<com.flyfish.prd.characterability.CharacterAbilityDtos.CostItemChoice> costItems) {

        /**
         * 7 参构造器（不含 `sayText`）：留给**战斗内非对话**的程序化调用方
         * （`ai/AiDecisionService` 执行 AI 决策时按旧签名构造）。
         *
         * 为什么不改那个调用方：AI 的台词走 `T_AI_NARRATIVE_MESSAGE`（`writeNarrative`），
         * 从来不经战斗行动写 `say_text`；契约 §54 的战斗动作清单（MOVE / ATTACK / USE_ITEM）
         * 里也没有 SAY。所以「不给 sayText」在语义上就是 `null`，加一个重载比在 ai 包里
         * 塞一个恒 null 的实参更清楚，也不会让 ai 包多知道一个列。
         *
         * （批次 77）再补 `pathCells = null`：AI 不发路径，走后端最短路径。
         * （批次 79 / D99 契约 §76.2）再补 `releaseRowNo = null` / `releaseColNo = null`：
         * AI 决策不指定释放点，按「目标所在格 → 行动者所在格」回退。
         */
        public BattleActionRequest(String actionType, String actorCampaignCharacterId,
                                   Integer toRowNo, Integer toColNo,
                                   String targetCampaignCharacterId, String skillId,
                                   String characterItemId) {
            this(actionType, actorCampaignCharacterId, toRowNo, toColNo,
                    targetCampaignCharacterId, skillId, characterItemId, null, null, null, null, null,
                    null, null);
        }

        /**
         * 8 参构造器（不含 `hosting`）：留给（契约 §54）及以前的调用方（含 `sayText` 但不代打）。
         * 缺省 `hosting = null` → 服务层按 `false` 读，语义与（契约 §54）完全一致。
         * （批次 79）`releaseRowNo` / `releaseColNo` 同样缺省 `null`（释放点跟随目标）。
         */
        public BattleActionRequest(String actionType, String actorCampaignCharacterId,
                                   Integer toRowNo, Integer toColNo,
                                   String targetCampaignCharacterId, String skillId,
                                   String characterItemId, String sayText) {
            this(actionType, actorCampaignCharacterId, toRowNo, toColNo,
                    targetCampaignCharacterId, skillId, characterItemId, sayText, null, null, null, null,
                    null, null);
        }
    }

    /**
     * 施加一条增益（契约 §38.3 第 2 行）。
     *
     * `modifierValue` / `remainingRounds` 声明成 {@link Object}，理由同
     * {@link CreateBattleRequest#randomSeed()}：非法类型要在服务层落 `40000`，
     * 而不是在反序列化阶段变成 `50000`。其余字段的「空 / 非字典码值 / 来源不存在」
     * 也都在服务层逐条判（40000 / 40423 / 40415）。
     *
     * （契约 §52.5）加 `firstStrike`：**可选、缺省 0**；与两个数值字段一样声明成
     * {@link Object}，非整数 / 非 0、1 → 服务层 `40000`（应用层校验第 68 条）。
     */
    public record ApplyBuffRequest(
            String targetCampaignCharacterId,
            String attrCode,
            Object modifierValue,
            String sourceType,
            String sourceId,
            Object remainingRounds,
            Object firstStrike) {
    }

    /**
     * 结束战斗的**可选 body**（契约 §38.3 最后一行）。
     *
     * `result` 取 `BATTLE_RESULT` 四值；**缺省 / 为空 → `ABORTED`**。非法值 → `40000`。
     */
    public record FinishBattleRequest(String result) {
    }

    // ---------- 响应 ----------

    /** 战斗视图（契约 §16.2 + §38.3 加 `result`）。 */
    public record BattleView(
            String battleId,
            String campaignId,
            String mapId,
            String status,
            String result,
            Integer roundNo,
            Integer randomSeed,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        public static BattleView of(BattleEntity entity) {
            return new BattleView(
                    entity.getBattleId(), entity.getCampaignId(), entity.getMapId(), entity.getStatus(),
                    entity.getResult(), entity.getRoundNo(), entity.getRandomSeed(), entity.getStartedAt(),
                    entity.getEndedAt(), entity.getCreatedAt(), entity.getUpdatedAt());
        }
    }

    /**
     * 参战者视图（契约 §16.2 + §38.3 加 `joinRound` / `participantStatus` / `leftRound`）。
     *
     * `characterName` 从 `T_CHARACTER` **派生**、`combatStatus` 从
     * `T_CAMPAIGN_CHARACTER.combat_status` **派生**——前端要能一眼看出谁已经不可战斗。
     * `initiativeOrder` 在**先手结算前为 `null`**；`leftRound` 未退出为 `null`。
     */
    public record BattleParticipantView(
            String participantId,
            String battleId,
            String campaignCharacterId,
            String characterName,
            String combatStatus,
            Integer initiativeOrder,
            Integer joinRound,
            String participantStatus,
            Integer leftRound,
            LocalDateTime createdAt) {
    }

    /**
     * 战斗详情 = 战斗 + 参战者（含先手顺序）。
     *
     * 战斗那 11 个字段**摊平在同一层**（与 {@link BattleView} 同名同义），只多一个 `participants`：
     * 嵌套一层 `battle` 会让前端为"详情"再学一套形状，而契约只说要"战斗 + 参战者"。
     */
    public record BattleDetailView(
            String battleId,
            String campaignId,
            String mapId,
            String status,
            String result,
            Integer roundNo,
            Integer randomSeed,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<BattleParticipantView> participants) {

        public static BattleDetailView of(BattleEntity entity, List<BattleParticipantView> participants) {
            return new BattleDetailView(
                    entity.getBattleId(), entity.getCampaignId(), entity.getMapId(), entity.getStatus(),
                    entity.getResult(), entity.getRoundNo(), entity.getRandomSeed(), entity.getStartedAt(),
                    entity.getEndedAt(), entity.getCreatedAt(), entity.getUpdatedAt(), participants);
        }
    }

    /**
     * 行动结果视图（契约 §16.2 / §39.3）：不适用本行动的字段都是 `null`。
     *
     * 契约 §39 加 `itemId`：`ITEM_USE` 非空（使用物品行动）；
     * `ITEM_USE` 的 `healthBefore` / `healthAfter` 填**目标**治疗前后的生命值，
     * `damageValue` / `hit*` 仍为 `null`。
     *
     * （契约 §44.3）：`WEAPON_DAMAGE` 也填 `itemId`（所用武器的定义 ID；**空手 `null`**），
     * 命中 / 伤害 / 生命字段与 `SKILL_DAMAGE` 同形——未命中时伤害相关字段全 `null`。
     *
     * （契约 §54.6）：`sayText` 落在末尾——`SAY` 行动有值，其余行动 `null`
     * （与「不适用的字段一律 `null`」同一条纪律）。
     */
    public record BattleActionView(
            String actionId,
            String campaignId,
            String battleId,
            Integer roundNo,
            String actionType,
            String actorCampaignCharacterId,
            String targetCampaignCharacterId,
            Integer fromRowNo,
            Integer fromColNo,
            Integer toRowNo,
            Integer toColNo,
            Integer staminaCost,
            String skillId,
            String itemId,
            Integer hitValue,
            Integer hitRoll,
            Integer isHit,
            Integer damageValue,
            Integer healthBefore,
            Integer healthAfter,
            LocalDateTime createdAt,
            String sayText,
            /**
             * 本趟移动触发的格增减益（批次 77 / D97 契约 §2，**仅 `MOVE`**）。
             *
             * `MOVE` 返回数组（没触发 → **空数组**）；其它行动与历史读回（`GET .../actions`）
             * 一律 `null`（「不适用本行动的字段是 `null`」这条纪律）。前端据此拼
             * 「途经格触发增减益：A（剩 N 回合）」提示，不需要再单独请求 `/buffs`。
             */
            List<MovementDtos.TriggeredBuffView> triggeredBuffs,
            /**
             * 技能名（批次 120）：`skill_id` 对应的 `T_SKILL.skill_name`；只有**行动流水读口**
             * （`GET /campaigns/{id}/actions`）会批量补名，写动作的即时回执为 `null`（前端不靠回执拼历史）。
             */
            String skillName,
            /** 物品名（批次 120）：`item_id` 对应的 `T_ITEM.item_name`（物品使用 / 武器伤害用）；读口补名。 */
            String itemName) {

        /** 非 MOVE 行动 / 历史读回的装配（`triggeredBuffs = null`）。 */
        public static BattleActionView of(CampaignActionEntity entity) {
            return of(entity, null, null, null);
        }

        /** MOVE 与其它的装配点（`triggeredBuffs` 由调用方给：MOVE 给数组、其余给 null）。 */
        public static BattleActionView of(CampaignActionEntity entity,
                                          List<MovementDtos.TriggeredBuffView> triggeredBuffs) {
            return of(entity, triggeredBuffs, null, null);
        }

        /** 唯一装配点：`triggeredBuffs` + 读口批量补的技能名 / 物品名。 */
        public static BattleActionView of(CampaignActionEntity entity,
                                          List<MovementDtos.TriggeredBuffView> triggeredBuffs,
                                          String skillName, String itemName) {
            return new BattleActionView(
                    entity.getActionId(), entity.getCampaignId(), entity.getBattleId(),
                    entity.getRoundNo(), entity.getActionType(),
                    entity.getActorCampaignCharacterId(), entity.getTargetCampaignCharacterId(),
                    entity.getFromRowNo(), entity.getFromColNo(), entity.getToRowNo(), entity.getToColNo(),
                    entity.getStaminaCost(), entity.getSkillId(), entity.getItemId(),
                    entity.getHitValue(), entity.getHitRoll(), entity.getIsHit(),
                    entity.getDamageValue(), entity.getHealthBefore(), entity.getHealthAfter(),
                    entity.getCreatedAt(), entity.getSayText(), triggeredBuffs, skillName, itemName);
        }
    }

    /**
     * 增益视图（契约 §38.3）。
     *
     * `campaignCharacterId` / `characterName` 是**派生字段**（增益挂在参战者身上，
     * 前端不该再自己 join 一次）；`remainingRounds = 0` 的行仍然返回（约定 2：行保留）。
     *
     * （契约 §52.5）加 `firstStrike`（按列顺序落在 `remainingRounds` 之后）：
     * **统一返回归一化后的整数**（NULL → 0），前端不必区分 `null` 与 0。
     */
    public record BattleBuffView(
            String buffId,
            String battleId,
            String participantId,
            String campaignCharacterId,
            String characterName,
            String attrCode,
            Integer modifierValue,
            String sourceType,
            String sourceId,
            Integer remainingRounds,
            Integer firstStrike,
            LocalDateTime createdAt) {
    }

    /**
     * 一条经验发放结果（契约 §38.3）：`BattleFinishView.expAwards` 的元素。
     *
     * `expNow` = 发放后的 `T_CHARACTER.exp`（**经验只累加、不扣减**）。
     *
     * （D65，契约 §45.3）追加升级结果 4 项：`levelAfter` / `levelsGained` /
     * `professionLevelAfter` / `professionLevelsGained`。经验到账后会**自动升级**
     * （`CharacterProgressService#applyExperience` 是唯一实现点），所以「发完经验等级是多少」
     * 必须随回执返回；无职业时后两项为 `null`（职业轨根本不动）。
     */
    public record ExpAwardView(
            String campaignCharacterId,
            String characterId,
            String characterName,
            Integer expAwarded,
            Integer expNow,
            Integer levelAfter,
            Integer levelsGained,
            Integer professionLevelAfter,
            Integer professionLevelsGained) {
    }

    /**
     * 结束战斗的响应（契约 §38.3）：`BattleView` 全部字段摊平 + `expAwards`。
     *
     * `ABORTED` 时 `expAwards` 是**空数组**（不是 `null`）——「中止」的战斗不结算经验。
     */
    public record BattleFinishView(
            String battleId,
            String campaignId,
            String mapId,
            String status,
            String result,
            Integer roundNo,
            Integer randomSeed,
            LocalDateTime startedAt,
            LocalDateTime endedAt,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<ExpAwardView> expAwards) {

        public static BattleFinishView of(BattleEntity entity, List<ExpAwardView> expAwards) {
            return new BattleFinishView(
                    entity.getBattleId(), entity.getCampaignId(), entity.getMapId(), entity.getStatus(),
                    entity.getResult(), entity.getRoundNo(), entity.getRandomSeed(), entity.getStartedAt(),
                    entity.getEndedAt(), entity.getCreatedAt(), entity.getUpdatedAt(), expAwards);
        }
    }

    /**
     * 跨章节换位请求（契约 §64.3 / ③.2，端点
     * `POST /api/campaigns/{campaignId}/actions/transfer-chapter`）。
     *
     * 形状逐字来自契约：`{ actorCampaignCharacterId,chapterNo,rowNo,colNo }`。
     *
     * **刻意不用 Bean Validation**：契约要求拒绝顺序是
     * 归属 → 闸门（战役必须 `ONGOING`，`40902`）→ 角色卡 / `turn_order` → 回合 → 本回合已行动 → 章节范围 → …
     * 缺字段属"参数"（`40000`），但它排在归属与闸门之后——挂 `@NotNull` 会让 Spring 在进服务层前
     * 就答 `40000`，把「已完结战役 + 缺字段」的答案变成 `40000` 而不是 `40902`。
     * 所以必填判定写在服务层（与 {@link BattleActionRequest} 同一条做法）。
     */
    public record TransferChapterRequest(
            String actorCampaignCharacterId,
            Integer chapterNo,
            Integer rowNo,
            Integer colNo) {
    }

    /**
     * 跨章节换位的成功响应（契约 §64.3 第 6 步冻结的形状）。
     *
     * `roundNo` 是**换位完成后**的战役回合号：该角色本回合被结束，若因此全员结束则回合已自动 +1，
     * 前端拿这个数直接刷新回合条。`nextActorCampaignCharacterId` 同理是完成后重算的当前行动者
     * （`null` = 先手未结算 / 本回合已无人可动，与 `/board` 同口径）。
     */
    public record TransferChapterView(
            String campaignCharacterId,
            Integer chapterNo,
            Integer rowNo,
            Integer colNo,
            Integer roundNo,
            String nextActorCampaignCharacterId) {
    }

    /**
     * 战役级「结算行动顺序」的响应（契约 §1.3，端点
     * `POST /api/campaigns/{campaignId}/initiative`）。
     *
     * `roundNo` / `currentActorCampaignCharacterId` 都是**结算之后**从战役层重算的值
     * （与 `/board` 同源同口径）：`currentActorCampaignCharacterId = null` 有且只有两种语义——
     * 本回合全员已行动完（该推进回合），或候选角色全部不可战斗。
     *
     * `order` 按 `turnOrder` 升序（`1..N`），与 `T_CAMPAIGN_CHARACTER.turn_order` 同值。
     */
    public record CampaignInitiativeView(
            String campaignId,
            Integer roundNo,
            String currentActorCampaignCharacterId,
            List<InitiativeEntry> order) {
    }

    /**
     * 行动顺序里的一位（契约 §1.3）。
     *
     * `characterName` 从 `T_CHARACTER` 派生（前端不再为了一个名字多请求一次）；
     * `turnOrder` 从 1 起，与 `T_CAMPAIGN_CHARACTER.turn_order` 逐值相等。
     */
    public record InitiativeEntry(
            String campaignCharacterId,
            String characterName,
            Integer turnOrder) {
    }
}
