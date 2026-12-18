package com.flyfish.prd.battle;

import com.flyfish.prd.movement.MovementDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 战役层动作 / 桌面读口的传输对象。
 *
 * 一条纪律：**不适用的字段一律 `null`**（不是 0）——「没掷骰」与「掷了个 0」必须能分开；
 * 「没移动」与「移动到 0,0」也一样。所以视图里的整型全部是包装类型。
 */
public final class BattleDtos {

    private BattleDtos() {
    }

    // ---------- 请求 ----------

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
            List<com.flyfish.prd.characterability.CharacterAbilityDtos.CostItemChoice> costItems,

            /**
             * **赠予物品数量**（契约 §158.3；**仅 `GIVE_ITEM`** 使用，其它行动忽略）。
             * 可堆叠物品 1 ≤ quantity ≤ 源行数量；不可堆叠恒为 1。缺省 `null` 在 GIVE_ITEM 下 → `40000`。
             */
            Integer quantity) {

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
                    targetCampaignCharacterId, skillId, characterItemId, null, null, null, null,
                    null, null, null);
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
                    targetCampaignCharacterId, skillId, characterItemId, sayText, null, null, null,
                    null, null, null);
        }
    }

    // ---------- 响应 ----------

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
            String itemName,
            /**
             * 本次行动的所有命中骰值（骰子动画数据）：即时回执按作用目标顺序给出，
             * 历史读口 {code null}。适用动作为 `SKILL_DAMAGE` / `WEAPON_DAMAGE` /
             * `SKILL_CAST`（有伤害）；其它行动为 `null`。
             */
            List<HitRollView> hitRolls,
            /**
             * **本次行动的逐目标结果**（D184 / 契约 §162，即时回执专属）：对作用集合内
             * 每个目标各给一条——伤害 / 治疗 / 生命变化 / 命中。适用动作为
             * `SKILL_DAMAGE` / `WEAPON_DAMAGE` / `SKILL_CAST` / `ITEM_USE`（即使只有
             * 一个目标也返回单元素数组）；其余行动与历史读口（`GET .../actions`）一律 `null`。
             * 前端动作反馈表演库只读它 + `hitRolls[]`，不自行推算每个目标的血量变化。
             */
            List<TargetResultView> targetResults) {

        /** 一枚骰子的展示数据。 */
        public record HitRollView(
                String targetCampaignCharacterId,
                Integer hitValue,
                Integer hitRoll,
                Integer isHit,
                Boolean critical) {
        }

        /**
         * 一个作用目标的即时结果（D184 / 契约 §162）。
         *
         * <p>不适用本行动 / 本目标的字段一律 `null`：
         * - 需要掷命的行动（`SKILL_DAMAGE` / `WEAPON_DAMAGE` / 带伤害的 `SKILL_CAST`）：
         *   `isHit` / `hitValue` / `hitRoll` / `critical` 有值；命中时再带 `damageValue` /
         *   `healthBefore` / `healthAfter`，未命中时这三个保持 `null`；
         * - `ITEM_USE`（治疗 / 复活物品）：`healthBefore` / `healthAfter` 有值，
         *   `healValue = max(0, healthAfter − healthBefore)`；不掷命中，命中类字段为 `null`；
         * - 纯增益 / 状态类 `SKILL_CAST`：只有目标 ID，其余全 `null`。
         */
        public record TargetResultView(
                String targetCampaignCharacterId,
                Integer isHit,
                Integer hitValue,
                Integer hitRoll,
                Boolean critical,
                Integer damageValue,
                Integer healValue,
                Integer healthBefore,
                Integer healthAfter) {
        }

        /** 非 MOVE 行动 / 历史读回的装配（`triggeredBuffs = null`）。 */
        public static BattleActionView of(CampaignActionEntity entity) {
            return of(entity, null, null, null, null, null);
        }

        /** MOVE 与其它的装配点（`triggeredBuffs` 由调用方给：MOVE 给数组、其余给 null）。 */
        public static BattleActionView of(CampaignActionEntity entity,
                                          List<MovementDtos.TriggeredBuffView> triggeredBuffs) {
            return of(entity, triggeredBuffs, null, null, null, null);
        }

        /** 历史读口 / 无逐目标结果的装配点（`targetResults = null`）。 */
        public static BattleActionView of(CampaignActionEntity entity,
                                          List<MovementDtos.TriggeredBuffView> triggeredBuffs,
                                          String skillName, String itemName,
                                          List<HitRollView> hitRolls) {
            return of(entity, triggeredBuffs, skillName, itemName, hitRolls, null);
        }

        /** 唯一装配点：`triggeredBuffs` + 读口批量补的技能名 / 物品名 + 即时回执逐目标结果。 */
        public static BattleActionView of(CampaignActionEntity entity,
                                          List<MovementDtos.TriggeredBuffView> triggeredBuffs,
                                          String skillName, String itemName,
                                          List<HitRollView> hitRolls,
                                          List<TargetResultView> targetResults) {
            return new BattleActionView(
                    entity.getActionId(), entity.getCampaignId(),
                    entity.getRoundNo(), entity.getActionType(),
                    entity.getActorCampaignCharacterId(), entity.getTargetCampaignCharacterId(),
                    entity.getFromRowNo(), entity.getFromColNo(), entity.getToRowNo(), entity.getToColNo(),
                    entity.getStaminaCost(), entity.getSkillId(), entity.getItemId(),
                    entity.getHitValue(), entity.getHitRoll(), entity.getIsHit(),
                    entity.getDamageValue(), entity.getHealthBefore(), entity.getHealthAfter(),
                    entity.getCreatedAt(), entity.getSayText(), triggeredBuffs, skillName, itemName,
                    hitRolls, targetResults);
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
     * **新角色落位请求**（批次 153 / 契约 §144.2，端点
     * `POST /api/campaigns/{campaignId}/actions/place-character`）。
     *
     * <p>形状：`{ campaignCharacterId, chapterNo, rowNo, colNo }`——与换章换位同形，
     * 但它的语义是「第一次把角色放上地图」，不消耗回合、不扣体力。
     */
    public record PlaceCampaignCharacterRequest(
            String campaignCharacterId,
            Integer chapterNo,
            Integer rowNo,
            Integer colNo) {
    }

    /**
     * **新角色落位响应**（批次 153 / 契约 §144.2）。
     *
     * <p>`participatesFromRoundNo` = 这个角色**从第几回合开始**参与行动排序：
     * 战役已经排过顺序时是「当前回合 + 1」（用户口径：放置后的下一个回合），
     * 战役还没开始（全场 turn_order 为空）时是 `null`——由「开始战役」一次排完。
     */
    public record PlaceCampaignCharacterView(
            String campaignCharacterId,
            Integer chapterNo,
            Integer rowNo,
            Integer colNo,
            Integer roundNo,
            Integer participatesFromRoundNo) {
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

    /**
     * **主持人发放物品请求**（D183 / 契约 §158.2，端点
     * `POST /api/campaigns/{campaignId}/actions/grant-item`）。
     *
     * <p>形状：`{ campaignCharacterId, itemId, quantity? }`——`quantity` 可省（服务层按 1 读）；
     * 物品按定义凭空发到目标的背包（散放），不经仓库、不写行动流水。
     */
    public record GrantItemRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String campaignCharacterId,
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String itemId,
            Integer quantity) {
    }
}
