package com.flyfish.prd.common;

import org.springframework.http.HttpStatus;

/**
 * 错误码。
 *
 * 编号约定：<b>5 位数字</b>，前 3 位对齐 HTTP 状态码类别，后 2 位是同类的细分。
 * 例如 40101 表示"未通过认证"这一类（401）里的"账号或密码不正确"。
 *
 * 为什么不用纯 HTTP 状态码：业务错误需要细分（40001 账号重复 vs 40002 参数不合法），
 * 而 HTTP 状态码分不到这么细。两者一起给：状态码给机器和网关，code 给业务代码与前端。
 */
public enum ErrorCode {

    PARAM_INVALID(40000, HttpStatus.BAD_REQUEST, "参数不合法"),
    LOGIN_NAME_TAKEN(40001, HttpStatus.CONFLICT, "登录账号已被占用"),
    BUILDING_NEEDS_ENTRANCE(40002, HttpStatus.BAD_REQUEST, "建筑至少要有一个出入口"),
    CELL_COORD_OUT_OF_RANGE(40003, HttpStatus.BAD_REQUEST, "格子坐标超出地图范围"),
    PLACEMENT_OUT_OF_BOUNDS(40004, HttpStatus.BAD_REQUEST, "建筑落位超出地图范围"),
    MAP_TOO_LARGE(40005, HttpStatus.BAD_REQUEST, "地图尺寸超出上限"),
    ENTRANCE_NO_PASSABLE_NEIGHBOUR(40006, HttpStatus.BAD_REQUEST, "出入口格在建筑内没有可通行的相邻格（进门后进不了楼里）"),
    ENTRANCE_NOT_ON_EDGE(40007, HttpStatus.BAD_REQUEST, "出入口格必须在建筑边缘（四周都被自己的格子包住就没人能踏上它）"),
    ENTRANCE_NOT_PASSABLE(40008, HttpStatus.BAD_REQUEST, "出入口格自身必须可通行（门口是你要踏上去的那一格）"),
    /** （契约 §16）：移动时目标格不可通行（`passable = 0`）。 */
    TARGET_CELL_NOT_PASSABLE(40009, HttpStatus.BAD_REQUEST, "目标格不可通行"),
    /**
     * （契约 §25.2 / §25.6；批次 97 / §90.2 修订文案）：建卡时**属性自由分配点不合法**——
     * 某一项低于该种族的种族值，或者 `Σ(属性 − 种族值) > 额度`。
     *
     * <p>额度 = `10 + 5 × max(0, 等级 − 1)`（等级空按 0），与 NPC 编辑入口同一公式
     * （业务规则 §40 R2 / §42 R1，唯一实现 `CharacterService#quotaOf`）。
     * **批次 97 起只拦「超过」**：少于额度不拒（§42 R2 前端严格 / 后端宽松）。
     *
     * 为什么单给一个码而不是复用 {@link #PARAM_INVALID}：这是**业务规则**不满足
     * （额度是口径，不是格式），前端要据此把提示打到属性区、并显示「剩余几点」；
     * 而 40000 是「字段本身不合法」（负值、只给一部分）。两者混用会让表单错误定位变模糊。
     */
    ATTRIBUTE_ALLOCATION_INVALID(40010, HttpStatus.BAD_REQUEST, "属性自由分配点超出额度"),

    /**
     * （契约 §26.4 / §5.4 第 8 条，应用层校验第 9 条）：装备槽与物品类型 / 部位不匹配。
     *
     * 「把剑穿在身上、把头盔拿在手里」是**业务规则**不满足（这件东西不该在这个位置），
     * 不是字段格式问题，所以单给一个码——前端才能提示「这件东西不能放这里」。
     */
    EQUIP_SLOT_MISMATCH(40011, HttpStatus.BAD_REQUEST, "装备槽与物品类型 / 部位不匹配"),

    /**
     * （契约 §95.3 / 应用层校验第 90 条）：**卸下 / 移除已装备的背包、且背包里还有散放物品**
     * 时必须带 `confirm=true`（人工确认）——这个动作会把散放物品全部搬走（玩家卡回仓库、NPC 卡移除）。
     *
     * 为什么单给一个码：它是「不可撤销的连带动作」的唯一业务出口。前端据此弹确认框再重发；
     * 脚本或误触漏了确认时服务端必须**直接拒绝**，不能静默搬走别人的东西。
     * 与 40000（字段格式错误）分开：这不是参数写错，而是「这一步需要人看过后果」。
     */
    CONFIRM_REQUIRED(40012, HttpStatus.BAD_REQUEST, "该操作会清空背包并搬走散放物品，必须经人工确认（confirm=true）"),

    /**
     * （契约 §26.4 / §5.4 第 6 条，应用层校验第 10 条）：没装备背包却要散放非背包类物品。
     *
     * 背包类物品**豁免**（否则角色永远没法起步——先有背包才谈得上装东西）。
     */
    NO_BACKPACK_FOR_LOOSE_ITEM(40013, HttpStatus.BAD_REQUEST, "未装备背包，不能散放非背包类物品"),

    /** （契约 §26.4 / 应用层校验第 17 条）：散放物品体积之和超过背包容量。 */
    BACKPACK_CAPACITY_EXCEEDED(40014, HttpStatus.BAD_REQUEST, "散放物品体积之和超过背包容量"),

    /** （契约 §26.4 / Q-29）：可堆叠物品不得上装备槽。 */
    STACKABLE_CANNOT_EQUIP(40015, HttpStatus.BAD_REQUEST, "可堆叠物品不得上装备槽"),

    /**
     * （契约 §31.6 / 应用层校验第 45 条）：**仓库剩余容量不足**——
     * 发放、卸下 / 移除回仓库都会落在这条上（取货失败走的是其它码）。
     *
     * 为什么单给一个码：它是「仓库内 HELD 物品体积之和 ≤ 容量」这条规则的唯一业务出口。
     * 前端要据此提示「仓库放不下，先清空或让店家扩容」，而 40000 是字段格式错误，两者不该混。
     */
    WAREHOUSE_CAPACITY_EXCEEDED(40017, HttpStatus.BAD_REQUEST, "仓库剩余容量不足"),

    /**
     * （契约 §39.5 / D53）：**该物品不能使用**——不是消耗品、`heal_amount ≤ 0`、或物品定义已停用。
     * 与「物品不存在」（40415）分开：前端才能提示「这件物品没有使用效果」而不是「物品没了」。
     */
    ITEM_NOT_USABLE(40018, HttpStatus.BAD_REQUEST, "该物品不能使用"),

    /**
     * （契约 §95.4 / 应用层校验第 91 条）：**换装背包时新背包容积小于当前已装备背包**。
     *
     * 口径（用户 2026-11-17 拍板）：已装备背包时，只允许换成**容积 ≥ 当前**的背包。
     * 为什么单给一个码而不是并进 40014：40014 是「散放物品体积之和超过背包容量」（装东西装不下），
     * 这里是「这两个背包之间不能这么换」（换容器），前端要提示「先腾空再换」而不是「东西太多了」。
     */
    BACKPACK_SWAP_SHRINK_FORBIDDEN(40019, HttpStatus.BAD_REQUEST,
            "换装的背包容积必须大于等于当前已装备的背包"),

    /**
     * .1（契约 §19.1 第三行）：`Content-Type` 不是 JSON（如 `text/plain`）。
     *
     * 为什么单独给 415 而不是并进 40000：HTTP 语义上「媒体类型不受支持」与「参数不合法」
     * 不是一回事，前端据此能区分"我该换个 Content-Type"和"我的字段值不对"。
     * 这个码是**实测后**才加的（改前实测：`text/plain` 打到 `POST /api/auth/login` 得
     * `500` / `50000`，见 `.probe/b101-impl-red.log`），不是凭推测加的。
     */
    UNSUPPORTED_MEDIA_TYPE(41500, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "请求的媒体类型不受支持"),

    /**
     * （契约 §20.1，待办 D15）：客户端用 `Accept` 头**只接受**本项目产不出的表示
     * （如 `application/xml` / `text/html`）。
     *
     * 为什么单给 406 而不是并进 401：HTTP 语义上「我产不出你要的表示」与「你没登录」不是一回事。
     * 改前实测：这一路掉进安全出口，全站（**连 `permitAll` 的 `GET /api/health`**）答
     * `401` / `40100`，把调用方引向"重新登录"这个错误方向。这个码是**实测后**才加的，
     * 证据见 `docs/批次文档/批次20-验证报告.md` 与本批红日志。
     */
    NOT_ACCEPTABLE(40600, HttpStatus.NOT_ACCEPTABLE, "无法按请求的 Accept 头产出响应"),

    UNAUTHORIZED(40100, HttpStatus.UNAUTHORIZED, "未登录或登录已失效"),
    BAD_CREDENTIALS(40101, HttpStatus.UNAUTHORIZED, "账号或密码不正确"),
    /**
     * （契约 §22.1）：改密时 `oldPassword` 与当前密码不一致。
     *
     * 为什么单给一个码而不是复用 {@link #BAD_CREDENTIALS}：改密是**已登录**状态的校验——
     * 调用方必须能区分「原密码填错了」与「登录失效了（40100）」，前者是表单错误、后者要跳登录页。
     */
    OLD_PASSWORD_WRONG(40103, HttpStatus.UNAUTHORIZED, "原密码不正确"),

    FORBIDDEN(40300, HttpStatus.FORBIDDEN, "没有权限"),
    USER_DISABLED(40301, HttpStatus.FORBIDDEN, "账号已被禁用或注销"),
    NOT_OWNER(40302, HttpStatus.FORBIDDEN, "只能修改自己创建的内容"),
    SCENARIO_NOT_SHELVABLE(40303, HttpStatus.FORBIDDEN, "只能上架自己创作的、或别人分享给你的剧本"),
    BUILDING_NOT_SHARED(40304, HttpStatus.FORBIDDEN, "没有这个建筑的复制授权"),
    ADMIN_PLAYER_READONLY(40305, HttpStatus.FORBIDDEN, "玩家账号只能查看，不能启用 / 禁用"),

    NOT_FOUND(40400, HttpStatus.NOT_FOUND, "资源不存在"),
    SCENARIO_NOT_FOUND(40401, HttpStatus.NOT_FOUND, "剧本不存在"),
    CHAPTER_NOT_FOUND(40402, HttpStatus.NOT_FOUND, "章节不存在"),
    BOOKSHELF_NOT_FOUND(40403, HttpStatus.NOT_FOUND, "书架不存在"),
    SHARE_NOT_FOUND(40404, HttpStatus.NOT_FOUND, "分享记录不存在"),
    SHELF_ENTRY_NOT_FOUND(40405, HttpStatus.NOT_FOUND, "这个剧本不在该书架上"),
    CHARACTER_NOT_FOUND(40406, HttpStatus.NOT_FOUND, "角色卡不存在"),
    MAP_NOT_FOUND(40407, HttpStatus.NOT_FOUND, "地图不存在"),
    BUILDING_NOT_FOUND(40408, HttpStatus.NOT_FOUND, "建筑不存在"),
    PLACEMENT_NOT_FOUND(40409, HttpStatus.NOT_FOUND, "建筑落位不存在"),
    POSITION_NOT_FOUND(40410, HttpStatus.NOT_FOUND, "角色在这张地图上没有位置记录"),
    CAMPAIGN_NOT_FOUND(40411, HttpStatus.NOT_FOUND, "战役不存在（或不可见）"),
    /** （契约 §18）：战役角色卡（`T_CAMPAIGN_CHARACTER` 的一行）不存在，或不属于这个战役（§18.5）。 */
    CAMPAIGN_CHARACTER_NOT_FOUND(40414, HttpStatus.NOT_FOUND, "战役角色卡不存在（或不属于这个战役）"),
    /** （契约 §26.4）：物品定义（`T_ITEM`）不存在。 */
    ITEM_NOT_FOUND(40415, HttpStatus.NOT_FOUND, "物品不存在"),
    /** （契约 §26.4）：角色物品记录（`T_CHARACTER_ITEM` 的一行）不存在，或不属于这个角色。 */
    CHARACTER_ITEM_NOT_FOUND(40416, HttpStatus.NOT_FOUND, "角色物品记录不存在（或不属于这个角色）"),
    /**
     * （契约 §27.4）：种族定义（`T_RACE`）不存在。
     *
     * 与通用的 {@link #NOT_FOUND} 分开：建卡时 `raceId` 指向不存在的种族仍是 `40400`
     * （引用校验第 8 条不变，§27.7），只有**种族定义维护接口自己**找不到这一行时才是本码。
     */
    RACE_NOT_FOUND(40417, HttpStatus.NOT_FOUND, "种族不存在"),
    /** （契约 §27.4）：职业定义（`T_PROFESSION`）不存在（与 {@link #RACE_NOT_FOUND} 同理）。 */
    PROFESSION_NOT_FOUND(40418, HttpStatus.NOT_FOUND, "职业不存在"),
    /**
     * （契约 §29.4 / §29.3）：店家分组（`T_SHOP_GROUP`）不存在。
     *
     * 与通用的 {@link #NOT_FOUND} 分开：分组维护接口、改组、注册 / 建店家选组这几条路
     * 都要让前端把提示打到「组」这个字段上，通用的 40400 分不出来。
     */
    SHOP_GROUP_NOT_FOUND(40419, HttpStatus.NOT_FOUND, "店家分组不存在"),
    /**
     * （契约 §31.6）：仓库物品记录不存在，或不属于本人（取货到卡时用）。
     *
     * 「不存在」与「是别人的」给同一个答案——不提供"这个 warehouseItemId 存不存在"的探测通道
     * （与角色物品行的 40416 同一条做法，§31.3 明文要求）。
     */
    WAREHOUSE_ITEM_NOT_FOUND(40420, HttpStatus.NOT_FOUND, "仓库物品记录不存在（或不属于本人）"),

    /**
     * （契约 §35.3 / D30）：**字典项不存在**——`dictId` 查不到，或它属于别的 `dictType`
     * （路径参数矛盾）。与通用 `40400` 分开：字典维护页要据此把提示打到「这一行已经不在了，请刷新」。
     */
    DICT_ITEM_NOT_FOUND(40421, HttpStatus.NOT_FOUND, "字典项不存在"),

    CONFLICT(40900, HttpStatus.CONFLICT, "状态冲突"),
    CHAPTER_NO_TAKEN(40901, HttpStatus.CONFLICT, "该剧本下已存在这个章节序号"),
    STATUS_TRANSITION_NOT_ALLOWED(40902, HttpStatus.CONFLICT, "当前状态不允许这个操作"),
    SCENARIO_NOT_PUBLISHED(40903, HttpStatus.CONFLICT, "剧本必须先「已发布」才能上架"),
    CHAPTER_MAP_EXISTS(40904, HttpStatus.CONFLICT, "该章节已经有地图了"),
    PLACEMENT_OVERLAPS(40905, HttpStatus.CONFLICT, "落位与已有建筑重叠"),
    BUILDING_NOT_DESTRUCTIBLE(40906, HttpStatus.CONFLICT, "这个建筑不可被摧毁"),
    BUILDING_IN_USE(40907, HttpStatus.CONFLICT, "这栋建筑上有生效的落位（完好 / 已摧毁），不能删除"),
    CELL_OCCUPIED_BY_BUILDING(40908, HttpStatus.CONFLICT, "这个格子被建筑占用：只能逐格变废墟或恢复原状"),
    OUTSIDE_CANNOT_WALK_BUILDING(40909, HttpStatus.CONFLICT, "还没进入建筑，不能在建筑格上行动"),
    INSIDE_CANNOT_LEAVE_BUILDING(40910, HttpStatus.CONFLICT, "正在建筑内，不能走到建筑外（要从出入口格出去）"),
    MUST_USE_ENTRANCE(40911, HttpStatus.CONFLICT, "进出建筑必须经过出入口格"),
    CAMPAIGN_MEMBER_EXISTS(40912, HttpStatus.CONFLICT, "这个玩家已经在这个战役里了"),
    /** （契约 §16）：一般情况下一个格只站一个角色（应用层校验第 35 条；刻意不加数据库唯一约束）。 */
    CELL_OCCUPIED_BY_CHARACTER(40913, HttpStatus.CONFLICT, "这一格已经有角色了"),
    /** （契约 §16）：例外失效后的同格排斥——争格或无处可放，必须由店家指定（本批只定义、暂不产出）。 */
    CELL_ASSIGN_NEEDS_SHOP(40914, HttpStatus.CONFLICT, "同格排斥后争格或无处可放，必须由店家指定"),
    /** （契约 §16）：按目标格的 move_cost 扣体力点，不足则拒绝（应用层校验第 27 条）。 */
    STAMINA_NOT_ENOUGH(40915, HttpStatus.CONFLICT, "体力点不足，走不进这一格"),
    /** （契约 §16）：生命值归零 → 本场战役「不可战斗」，不得再发起战斗行动（应用层校验第 39 条）。 */
    CHARACTER_NOT_FIGHTABLE(40916, HttpStatus.CONFLICT, "这个角色已进入「不可战斗」，不能发起战斗行动"),
    /** （契约 §18）（校验 14）：这张玩家卡已在**另一个未结束的战役**里在用（§18.5）。 */
    CARD_IN_OTHER_OPEN_CAMPAIGN(40919, HttpStatus.CONFLICT, "这张玩家卡已在另一个未结束的战役里在用"),
    /** （契约 §18）（R5）：这张卡已经在这个战役里了（唯一约束 uq_t_campaign_character 的业务码）。 */
    CARD_ALREADY_IN_CAMPAIGN(40920, HttpStatus.CONFLICT, "这张卡已经在这个战役里了"),
    /** （契约 §18）（校验 19）：这个战役里，同一卡主已有一张在用的玩家卡（§18.5）。 */
    CARD_ALREADY_ACTIVE_IN_CAMPAIGN(40921, HttpStatus.CONFLICT, "这个战役里你已有一张在用的卡"),
    /**
     * （契约 §22.1）：改密时新密码与原密码相同。
     *
     * 相同就是"没改"，而改密会 `token_version + 1` 把用户踢下线——那等于**把无操作变成掉登录**，
     * 所以这里直接拒绝（否证判据：报这个码时令牌必须仍然有效）。
     */
    SAME_AS_OLD_PASSWORD(40922, HttpStatus.CONFLICT, "新密码与原密码相同"),
    /**
     * （契约 §26.4）：该装备槽已经有一件物品——唯一约束
     * `uq_t_character_item_slot (character_id,equip_slot)` 的前置拦截。
     *
     * 为什么要有前置拦截而不只靠约束：约束违例在事务提交时才炸，表达不成「这个槽被占了」，
     * 会掉进 500；这里先查一次给业务码，约束仍留作并发下的最终防线。
     */
    EQUIP_SLOT_OCCUPIED(40923, HttpStatus.CONFLICT, "该装备槽已经有一件物品"),
    /**
     * （契约 §29.4）：分组名重复——唯一索引 `uq_t_shop_group_group_name` 的前置拦截。
     *
     * **停用组也占名**（§29.2）：唯一索引不看状态，所以判重也不能加 `status = ENABLED` 的条件；
     * 否则「停用 A → 再建同名 A → 数据库报 500」。
     */
    SHOP_GROUP_NAME_TAKEN(40924, HttpStatus.CONFLICT, "店家分组名已存在"),
    /**
     * （契约 §29.4 / 应用层校验第 43 条）：拉人进战役时，目标玩家与该战役店家**不同组**。
     *
     * 两侧 group 都为 NULL 视为同组（兼容历史 / 测试数据，见 `CampaignService.addMember`）；
     * 只有一侧为 NULL 是**不同组**——NULL 不是通配符。
     */
    SHOP_GROUP_MISMATCH(40925, HttpStatus.CONFLICT, "目标玩家不在本店家的店家组"),

    /**
     * （契约 §31.6 / 应用层校验第 45 条）：**目标容量低于当前已占体积**。
     *
     * 已占体积 = `Σ(T_ITEM.volume × quantity)`，只算 `T_WAREHOUSE_ITEM.status = HELD` 的行；
     * 低于它就是"调完立刻违反容量规则"，必须拒绝（调低到恰好等于已占是允许的）。
     */
    WAREHOUSE_CAPACITY_BELOW_USED(40926, HttpStatus.CONFLICT, "目标容量低于当前已占体积"),

    /**
     * （契约 §32.6 / 校验第 49 条）：**仓库内货币数量不足**——购买付款时，
     * 仓库里该货币的 HELD 数量合计 < `单价 × 数量`。
     *
     * 为什么单给一个码：它是「钱不够」这件事的唯一业务出口，前端要据此提示「余额不足」；
     * 而容量不足（`40017`）是另一件事，两者不该混。
     */
    TRADE_CURRENCY_INSUFFICIENT(40927, HttpStatus.CONFLICT, "仓库内货币数量不足"),

    /**
     * （契约 §32.6 / 校验第 50 条）：**交易物品数量不足**——出售、P2P 发起、P2P 确认时，
     * 仓库里该物品的 HELD 数量合计 < 本次要付的数量。
     */
    TRADE_ITEM_INSUFFICIENT(40928, HttpStatus.CONFLICT, "交易物品数量不足"),

    /** （契约 §32.6 / 校验第 50 条）：**不能与自己交易**（P2P 对方必须是别人）。 */
    TRADE_SELF_FORBIDDEN(40929, HttpStatus.CONFLICT, "不能与自己交易"),

    /**
     * （契约 §34.3 / Q-43）：**剧本发布前置**——该剧本下还有章节不是「已发布」。
     *
     * 为什么单给一个码：前端要据此把提示打到「章节还在草稿」这件事上（并引导去发布章节），
     * 与「当前状态不允许这个操作」（`40902`）不是一回事——后者是剧本自己的状态机。
     */
    SCENARIO_CHAPTERS_NOT_PUBLISHED(40930, HttpStatus.CONFLICT, "剧本下的章节必须全部已发布才能发布剧本"),

    /**
     * （契约 §34.3 / Q-58）：**停用书架不能开新团**——剧本只出现在停用书架的上架条目上。
     *
     * 与 `40405`（根本不在书架上）分开：前端要提示「去启用书架」而不是「去上架剧本」。
     */
    BOOKSHELF_DISABLED(40931, HttpStatus.CONFLICT, "剧本所在书架已停用，不能开新团"),

    /**
     * （契约 §35.3 / D30）：**同一 `dictType` 下码值重复**——唯一索引
     * `uq_t_dict_item_type_code (dict_type,item_code)` 的前置拦截。
     *
     * **停用项也占名**（与店家分组名同一条道理：唯一索引不看状态），所以判重不能加 `status = 1` 条件。
     */
    DICT_ITEM_CODE_TAKEN(40932, HttpStatus.CONFLICT, "该字典类型下已存在这个码值"),

    /**
     * （契约 §36.4 / D44-a）：**天赋定义不存在**——定义详情 / 启停 / 自带清单里的 talentId
     * 都走这一条。与通用 `40400` 分开：天赋维护页要据此把提示打到「这条天赋已经不在了」。
     */
    TALENT_NOT_FOUND(40422, HttpStatus.NOT_FOUND, "天赋不存在"),

    /** （契约 §36.4 / D44-a）：**技能定义不存在**（与 {@link #TALENT_NOT_FOUND} 同理）。 */
    SKILL_NOT_FOUND(40423, HttpStatus.NOT_FOUND, "技能不存在"),

    /**
     * （契约 §37.5 / D44-b）：**角色能力行不存在**——行 id 查不到，或它不属于这张角色卡。
     * 与「天赋 / 技能定义不存在」（40422 / 40423）分开：前端才能区分「卡上的行过期了，刷新」与「定义被删了」。
     */
    CHARACTER_ABILITY_NOT_FOUND(40424, HttpStatus.NOT_FOUND, "角色能力行不存在"),

    /**
     * （契约 §37.5 / 第 52 条）：**技能装配数量已达职业上限**——
     * 装配后 `EQUIPPED` 行数会超过卡当前职业的 `skill_slot_limit`（库内空 / 无职业按 3）。
     */
    SKILL_SLOT_LIMIT_REACHED(40933, HttpStatus.CONFLICT, "技能装配数量已达职业上限"),

    /**
     * （契约 §37.5）：**重复授予**——同一张卡上同一个天赋 / 技能已有一行（任意状态）。
     * 口径不提供「收回 / 删除行」：天赋走「禁用 / 启用」、技能走「拆下 / 装配」，所以重复授予必须报错而不是静默复用旧行。
     */
    ABILITY_ALREADY_GRANTED(40934, HttpStatus.CONFLICT, "该角色已经拥有这个天赋 / 技能"),


    /**
     * （契约 §39.5 / D53）：**点数不足**——施放技能要扣职业点 / 心灵点，剩余不足时拒绝。
     * 与「体力点不足」（40915）分开：两者是不同点数池，前端提示与恢复路径都不同。
     */
    POINT_NOT_ENOUGH(40937, HttpStatus.CONFLICT, "点数不足，不能施放这个技能"),

    /**
     * （契约 §39.5 / D53）：**这个技能当前不能施放**——战斗内施放但技能定义没配持续回合
     * （`buff_duration_rounds ≤ 0`），或技能没有任何可施放的效果行。
     */
    SKILL_NOT_CASTABLE(40938, HttpStatus.CONFLICT, "这个技能当前不能施放"),

    /**
     * （契约 §42.5 / D31）：**世界观没有授权给你**——既不是创建者，也没有一条
     * 「状态有效、且授权者 = 世界观当前创建者」的授权（§42.4.5）。
     */
    WORLDVIEW_NOT_AUTHORIZED(40306, HttpStatus.FORBIDDEN, "这个世界观没有授权给你"),

    /**
     * （契约 §42.5 / D31）：**世界观不存在，或调用方看不到它**。
     *
     * 「看不到」与「不存在」共用一个码（§42.4.8）：分开就等于给了一条探测"这个 worldviewId
     * 存不存在"的通道。详情 / 挂载校验的「世界观必须存在」都走它。
     */
    WORLDVIEW_NOT_FOUND(40425, HttpStatus.NOT_FOUND, "世界观不存在（或不可见）"),

    /**
     * （契约 §42.5 / D31）：**授权记录不存在，或不属于这个世界观**（路径参数矛盾）。
     * 与通用 {@link #SHARE_NOT_FOUND}（剧本分享 40404）分开：前端才能区分世界观授权页的两种失效。
     */
    WORLDVIEW_SHARE_NOT_FOUND(40426, HttpStatus.NOT_FOUND, "授权记录不存在（或不属于这个世界观）"),

    /**
     * （契约 §42.5 / D31）：**世界观已停用，不能新挂载**——只拦"新挂载 / 换挂"，
     * 已挂剧本的发布 / 读取 / 快照都不受影响（§42.4.6）。
     */
    WORLDVIEW_DISABLED(40939, HttpStatus.CONFLICT, "世界观已停用，不能新挂载"),

    /**
     * （契约 §42.5 / D31）：**剧本的世界观已冻结**——已发布过（存在快照），
     * 换挂 / 解挂 / 重挂一律拒绝。冻结判定只看「快照是否存在」，**不看剧本当前状态**
     * （回退草稿也不解冻，§42.4.2）。
     */
    WORLDVIEW_LOCKED(40940, HttpStatus.CONFLICT, "剧本的世界观已冻结（已发布过），不能换挂 / 解挂"),

    /**
     * （契约 §43.5 / D61）：**没有这个 NPC 的复制授权**——没有授权记录、授权已使用、或已撤回。
     *
     * 与「角色卡不存在 / 类别不符」（{@link #CHARACTER_NOT_FOUND}，40406）分开：卡对调用方不可见
     * 是 404；卡存在但没有复制许可才是本码（§43.4 第 3 条）。
     */
    CHARACTER_NOT_SHARED(40307, HttpStatus.FORBIDDEN, "没有这个 NPC 的复制授权（或授权已使用 / 已撤回）"),

    /**
     * （契约 §43.5 / D61）：**授权记录不存在，或不属于这个 NPC**（路径参数矛盾）。
     * 与通用 {@link #SHARE_NOT_FOUND}（剧本分享 40404）分开：前端才能区分两种授权记录失效。
     */
    CHARACTER_SHARE_NOT_FOUND(40427, HttpStatus.NOT_FOUND, "授权记录不存在（或不属于这个 NPC）"),

    /**
     * （契约 §46.6 / D28）：**AI 决策不存在，或不属于这个战役**。
     */
    AI_DECISION_NOT_FOUND(40428, HttpStatus.NOT_FOUND, "AI 决策不存在（或不属于该战役）"),

    /**
     * （契约 §50.4 / D70）：**职业曲线行不存在，或不属于路径里的那个职业**。
     *
     * 两种失效给同一个答案：不提供"这个 levelExpId 存不存在"的探测通道（与 `40416` / `40426` 同一条做法）。
     * 与 `40418`（职业本身不存在）分开：前端才能区分「职业没了，刷新列表」与「这一行过期了，刷新曲线」。
     */
    PROFESSION_LEVEL_EXP_NOT_FOUND(40429, HttpStatus.NOT_FOUND, "职业曲线行不存在（或不属于这个职业）"),

    /**
     * （契约 §46.6 / D28）：**该战役未开启 AI 托管**——没有配置行、或 `ai_enabled = 0`。
     * 也覆盖「配置项里 AI 中心未启用」：两种情况都不允许发起决策。
     */
    AI_DISABLED(40941, HttpStatus.CONFLICT, "该战役未开启 AI 托管"),

    /**
     * （契约 §46.6 / D28）：**存在待审决策 / 前位行动未完成，当前不能继续行动**。
     * 依据业务规则 §18.1：一个回合里前位角色未完成行动时，后位角色不能行动。
     */
    AI_PENDING_BLOCKS(40942, HttpStatus.CONFLICT, "存在待审决策（前位行动未完成），当前不能继续行动"),

    /**
     * （契约 §46.6 / D28）：**决策当前状态不允许该操作**（状态机外的转换）。
     */
    AI_DECISION_STATE_INVALID(40943, HttpStatus.CONFLICT, "决策当前状态不允许该操作"),

    /**
     * （契约 §46.6 / D28）：**打回次数已达上限（3 次）**，只能主持人代打。
     */
    AI_RETRY_EXHAUSTED(40944, HttpStatus.CONFLICT, "打回次数已达上限（3 次），只能主持人代打"),

    /**
     * （契约 §46.6 / D28）：**决策已超时暂停**，需先恢复为待审。
     */
    AI_REVIEW_TIMEOUT(40945, HttpStatus.CONFLICT, "决策已超时暂停，需先恢复"),

    /**
     * （契约 §46.6 / D28）：**该决策已有异议**（同一决策只允许一条异议）。
     */
    AI_OBJECTION_DUPLICATED(40946, HttpStatus.CONFLICT, "该决策已有异议（同一决策只允许一条）"),

    /**
     * （契约 §50.3 / §50.4 / D70）：**该职业已存在同等级的曲线行**——
     * 唯一索引 `uq_t_profession_level_exp (profession_id,profession_level)` 的前置拦截。
     *
     * 为什么要有前置拦截而不只靠约束：约束违例在事务提交时才炸，表达不成「这个等级已经配过」，
     * 会掉进 500；这里先查一次给业务码，约束仍留作并发下的最终防线（§50.10 末行）。
     * **停用行也占等级**（索引不看状态），所以判重不能加 `status = ENABLED` 条件——
     * 否则「停用第 N 级 → 再建第 N 级 → 数据库报 500」（与契约 §35 字典 `40932` 同形）。
     */
    PROFESSION_LEVEL_EXP_LEVEL_TAKEN(40947, HttpStatus.CONFLICT, "该职业已存在同等级的曲线行"),

    /**
     * （契约 §54.3 / §54.9）：**还没轮到这个角色行动**。
     *
     * 严格回合下，只有「当前行动者」能发起战斗行动（依据业务规则 §18.1「前位角色未完成行动，
     * 后位角色不能行动」）。与「本回合已行动过」（同码）不区分：两种情形对前端的提示一样
     * ——「等轮到它 / 它这一轮已经动过了」。
     *
     * **先手未结算时本码不产出**（§54.13 效力边界：回合严格顺序只在已结算先手的战斗上生效）。
     */
    NOT_YOUR_TURN(40948, HttpStatus.CONFLICT, "还没轮到这个角色行动"),

    /**
     * 引入、**（契约 §59）改语义（契约 §60.1）改距离算法**：目标超出距离。
     *
     * 旧口径（§54.7）是「物品 / 技能目标必须邻格（曼哈顿距离 = 1）」；
     * 契约 §59 起改为**按各自的距离上限判定**：`ITEM_USE` ≤ 物品 `use_range`、
     * `SKILL_CAST` / `SKILL_DAMAGE` ≤ 技能 `use_range`、`WEAPON_DAMAGE` ≤ 武器 `attack_range`
     * （空手 = 1）。`SAY` 仍要求邻格（契约 §60 起：8 邻，切比雪夫距离 **≤ 1**）。
     *
     * （业务规则 §21.1）起**距离一律是切比雪夫 `max(|行差|,|列差|)`**（邻格 = 8 邻，含对角），
     * 所以对角相邻是合法邻格、对角隔两格 = 2。码值**保持不变**（40949），
     * 只把枚举名与 message 从「不在邻格」改为「超出距离」。
     *
     * **任一方没有位置行时不判**（沿用契约 §54 的「能判才判」与 §54.13 的效力边界）；
     * 目标 = 施放者本人时也跳过（对自身使用 / 施放恒合法）。
     *
     * （契约 §77 / 业务规则 §34）`use_range = 0` 时这条码就是「距离 ≥ 1」的唯一收口：
     * 距离 0（释放点 = 行动者所在格）恒合法，距离 ≥ 1 → 本码。**不新增错误码**。
     */
    TARGET_OUT_OF_RANGE(40949, HttpStatus.CONFLICT, "目标超出距离"),

    /**
     * （契约 §64.3 / ③.2）：**本回合已经行动过了，不能再换章节站位**。
     *
     * 换章会把该角色本回合直接结束掉（写一条 `END_TURN`），所以必须先证明它本回合还没动过
     * （本回合 `T_CAMPAIGN_ACTION` 里没有它的任何非 `END_TURN` 行）——否则「换章」就成了
     * 一条免费的重置手段：动完再换章，等于白拿一个回合。
     *
     * 与「还没轮到它」（40948）分开：那个是顺序问题，这个是本回合额度问题，前端提示不同。
     */
    TURN_ACTION_ALREADY_TAKEN(40950, HttpStatus.CONFLICT, "本回合已执行过行动，不能再换章节站位"),

    /**
     * （契约 §64.3 / ②.3）：**章节进度只能往前推进**。
     *
     * 主持人推进章节（`PUT /api/campaigns/{id}/current-chapter`）的请求值小于当前进度时给这个码。
     * 与「该章节尚未推进到」（40952）分开：那是"要看未来章节"，这是"想把进度倒回去"——两件事前端提示不同。
     */
    CHAPTER_PROGRESS_BACKWARD(40951, HttpStatus.CONFLICT, "章节进度只能往前推进"),

    /**
     * （契约 §64.3 / ②.2）：**该章节尚未推进到**，不能查看或进入它的地图。
     *
     * 两处共用：`GET /board?chapterNo=` 传了进度之后的章节、跨章换位传了进度之后的章节。
     * 「第 X 章以后不能切换」在接口层挡两次（章节清单里不出现 + 这里直接拒），
     * 防止前端被改坏后越权读未来章节的地图（契约 §64.2 末段）。
     */
    CHAPTER_NOT_SWITCHABLE(40952, HttpStatus.CONFLICT, "该章节尚未推进到，不能查看或进入其地图"),

    /**
     * （契约 §64.3 / ③.3）：**跨章节换位必须由主持人用「换章」操作**。
     *
     * 旧的 `PUT /api/characters/{id}/position` 只允许「同一张图内移动」：角色已经有 `ON_MAP` 行
     * 时，目标图与当前所在图不同就给这个码——跨图换位要消耗该角色本回合（写 `END_TURN`），
     * 只能走 `POST /api/campaigns/{id}/actions/transfer-chapter`。
     * 「一次落位（本来就不在任何图上）」不受此限，用户口径明确要求首次落位不消耗回合。
     */
    CROSS_CHAPTER_PLACE_FORBIDDEN(40953, HttpStatus.CONFLICT,
            "跨章节换位必须由主持人用「换章」操作（会消耗该角色本回合）"),

    /**
     * （契约 §68.5 末段 / 业务规则 §26 R8）：**玩家卡的能力只能通过商城购买获得**。
     *
     * 「授予天赋 / 授予技能」两个端点只留作**店家内部渠道**（给自己的 NPC 卡配能力，免付费）；
     * 玩家卡（`character_kind = PLAYER`）直接调用 → 本码。玩家要拿能力：商城购买 → 我的待授予 → 授予。
     */
    ABILITY_NOT_OBTAINED(40309, HttpStatus.FORBIDDEN,
            "没有获得这个技能 / 天赋：玩家卡请先在技能天赋商城购买"),

    /**
     * （契约 §68.5 / D91）：**店家创建的能力定义只能授予给同组玩家**。
     *
     * 判定见 {@code AbilityGroupGate}：定义 `creator_id` 为空 → 放行；否则取创建者 `group_id`
     * 与**目标卡卡主的 `group_id`** 比较，两侧都 NULL 视为同组、只一侧 NULL 是不同组。
     * 作用点只有「授予天赋 / 授予技能」两条写路径；种族 / 职业自带刷新同步不拦（用户拍板）。
     */
    ABILITY_GROUP_MISMATCH(40308, HttpStatus.FORBIDDEN,
            "这个技能 / 天赋只能授予给同组玩家"),

    /**
     * （契约 §68.6 / D91）：**待授予记录不存在**（或不属于本人）。
     */
    ABILITY_GRANT_NOT_FOUND(40430, HttpStatus.NOT_FOUND, "待授予记录不存在（或不属于本人）"),

    /**
     * （契约 §68.4 / D91）：**价格行不存在**（或不属于这个技能 / 天赋）。
     */
    ABILITY_PRICE_NOT_FOUND(40431, HttpStatus.NOT_FOUND,
            "价格行不存在（或不属于这个技能 / 天赋）"),

    /**
     * （契约 §68.6 / D91 引入）：**待授予记录已经用掉了**。
     *
     * **批次 106（契约 §98.2）起不再抛出，仅为历史兼容**：「一份凭据可授予多张卡」之后，
     * `status = GRANTED` 不是拒绝再次授予的理由，服务层已删掉这一步判定。
     * 枚举与码值都**保留**（码值不复用、不删除，§98.5 效力边界），这样旧客户端拿到的历史
     * 错误码含义不变、新客户端也不必处理一个从没出现过的码。
     * 「同一张卡不能重复授予」由 {@link #ABILITY_ALREADY_GRANTED}（`40934`）表达。
     */
    ABILITY_GRANT_ALREADY_USED(40954, HttpStatus.CONFLICT, "这条待授予记录已经用掉了"),

    /**
     * （契约 §69.6 / 业务规则 §27，应用层校验**第 82 条**）：**这个定义不能进剧本的禁用清单**。
     *
     * 候选范围只有三种说法：`creator_id` 为空（历史定义 / 平台官方内容）、创建者是管理员、
     * 创建者与**剧本创建者**同组。三者都不满足时给这个码，而不是 {@code 40000}：
     * 前者说「你没资格把这件东西列为禁用品」（业务规则），后者说「字段本身不合法」（格式），
     * 前端据此的提示与下一步动作完全不同。
     *
     * 判定唯一实现在 {@code ScenarioForbiddenService}（第 82 条只有一处落点，别在 Controller 再判一遍）。
     */
    FORBIDDEN_CONTENT_NOT_ALLOWED(40310, HttpStatus.FORBIDDEN,
            "不能把这个定义加进剧本的禁用清单（只能加同组店家或管理员建立的）"),

    /**
     * （契约 §69.5 / 业务规则 §27，应用层校验**第 83 条**）：**角色卡命中了剧本的禁用清单**。
     *
     * 只在「把卡放进战役」这一刻判（{@code CampaignCharacterService#add} 的判序 ⑦，在 40920 之后）：
     * `activate` 不判、战斗与桌面动作不判、改清单不回溯存量行——所以这个码**只会**从加卡那一条路出现。
     *
     * 默认文案只是兜底：实际 message 由 {@code ScenarioForbiddenService} 按契约 §69.5 的格式覆盖，
     * 带上卡名与被命中的技能 / 天赋 / 物品名（前端直接展示，不另造文案）。
     */
    CARD_FORBIDDEN_IN_SCENARIO(40955, HttpStatus.CONFLICT,
            "角色卡有该剧本禁用的技能 / 天赋 / 物品，不能拉进这个战役"),

    /**
     * （契约 §70.5 / 业务规则 §28 R3，应用层校验**第 85 条**）：**这条增减益不能挂到这张图上**。
     *
     * 口径与 {@code AbilityGroupGate} 同形：增减益 `creator_id` 为空 → 放行；创建者账号是管理员 → 放行；
     * 否则比较「创建者的组」与「**地图归属方**（章节所属剧本创建者 / 独立章节创建者）的组」，
     * 两侧都 NULL 视为同组。不同组时给这个码而不是 {@code 40432}：图与增减益都看得见，
     * 只是不许可把别组的增减益挂在自己的图上。
     */
    BUFF_GROUP_MISMATCH(40311, HttpStatus.FORBIDDEN,
            "这个增减益只能挂到同组店家的地图上"),

    /**
     * （契约 §70.3 / 业务规则 §28）：**增减益定义不存在**（或不在调用者的可见范围内）。
     *
     * 沿「不可见即 404」的口径（§68.4 同一条）：范围外与不存在都给这个码，不暴露存在性。
     */
    BUFF_NOT_FOUND(40432, HttpStatus.NOT_FOUND, "增减益不存在（或不可见）"),

    /**
     * （契约 §70.8）：**战役增减益行不存在**（或不属于这个战役）。
     */
    CAMPAIGN_BUFF_NOT_FOUND(40433, HttpStatus.NOT_FOUND,
            "战役增减益不存在（或不属于这个战役）"),

    /**
     * 规则书章节不存在（或传入的是卷级目录节点而不是可阅读的章）。
     */
    RULE_CHAPTER_NOT_FOUND(40434, HttpStatus.NOT_FOUND, "规则书章节不存在"),

    /**
     * （契约 §72 / 业务规则 §29，D95 战役镜像）：**战役镜像（副本）不存在**。
     *
     * 按 {@code campaignCharacterId} 取「生效卡面」时，该战役角色卡不是 NPC（没有副本）
     * 且实际角色卡也不可用（被外力删除），或副本行被停用 → 本码。
     * 与「战役角色卡不存在」（{@code 40414}）分开：那边是 {@code T_CAMPAIGN_CHARACTER} 的行没了，
     * 这边是「行还在、但镜像侧读不出一份可用的卡面」。
     */
    CAMPAIGN_SNAPSHOT_NOT_FOUND(40956, HttpStatus.CONFLICT, "战役镜像不存在"),

    /**
     * （契约 §72 / 业务规则 §29，D95 战役镜像）：**镜像后不允许的操作**。
     *
     * 镜像一旦落成，实际卡与副本两侧「各自变化互不影响」：不许把实际卡的当前值再同步进副本
     * （那等于把「镜像后实际变化不进战役」的口径拆掉），也不许把副本值回写实际卡（反向同理）。
     * 需要一份新数值的战役，走「重新拉一张卡」而不是「刷新既有镜像」。
     */
    SNAPSHOT_IMMUTABLE(40957, HttpStatus.CONFLICT, "镜像后不可再从实际同步，也不允许回写实际卡"),

    /**
     * （批次 84，契约 §81.3 / 业务规则 §37 R1）：**没有可升级的等级**——手动升级时两轨都未达门槛。
     *
     * 与「经验不足」分开成一个码：前端要据此把「升级」按钮置灰并提示「经验不足」，
     * 而不是当成普通参数错误。**不写任何字段**（一个等级、一点属性点都不发）。
     */
    LEVEL_UP_NOT_AVAILABLE(40958, HttpStatus.CONFLICT, "经验不足，没有可升级的等级"),

    /**
     * （批次 84，契约 §81.3 / 业务规则 §37 R2）：**未分配属性点不足**——
     * 本次加点的增量合计 > `attr_point`（NULL 按 0 读）。
     *
     * 与「超过属性上限」（沿用业务规则 §19.3 的 `40000`）分开：前者是点数不够（攒级再来），
     * 后者是这项属性已经到顶（换一项加），前端提示与下一步动作不同。
     */
    ATTRIBUTE_POINT_NOT_ENOUGH(40959, HttpStatus.CONFLICT, "未分配属性点不足"),

    /**
     * （批次 99 第二部分，契约 §91.9）：**角色卡在战役中，战役外不得调整**。
     *
     * 玩家卡在未结束战役（`PREPARING` / `ONGOING`）里有 `ACTIVE` 行时，卡级的物品 / 装备 / 技能 / 天赋
     * 写端点只接受**带战役上下文**（查询参数 `campaignId`）的调用；不带 = 战役外的管理界面 → 本码。
     * 前端据此提示「请在战役内调整」；店家 / 管理员不受限。
     */
    CHARACTER_IN_CAMPAIGN_LOCKED(40960, HttpStatus.CONFLICT,
            "角色卡已在战役中：物品 / 装备 / 技能 / 天赋 / 立绘请在战役内调整"),

    /**
     * （契约 §39.6 / 业务规则 §12.2）：**技能消耗的物品需要指定**——
     * 技能里有「物品」消耗行，且行动者身上有多件符合条件的物品（`HELD`、未装备、数量够）。
     *
     * 口径是「由行动者自行决定消耗哪一件」：界面弹出选择器后带上 `costItems` 重试；
     * 只有一件候选时服务端自动选中，不报本码。
     */
    SKILL_COST_ITEM_REQUIRED(40961, HttpStatus.CONFLICT, "这个技能有多件可消耗的物品，请指定消耗哪一件"),

    /**
     * （批次 123，2026-11-23 用户口径）：**角色卡在战役中，不能从仓库取物品**。
     *
     * <p>用户原话：「角色处于战役中时，不允许从仓库取物品。」
     * 与 {@link #CHARACTER_IN_CAMPAIGN_LOCKED}（40960）分开：那个说「战役外不许改、请进战役里改」，
     * 本码说的是**战役内也不许取**——两个提示的下一步动作完全不同（一个是「去战役桌面」，
     * 一个是「脱战后再取」），合成一个码前端就没法说清。
     */
    CAMPAIGN_WAREHOUSE_TAKEOUT_FORBIDDEN(40962, HttpStatus.CONFLICT,
            "角色卡已在战役中：不能从仓库取物品，只能用卡上已有的物品（战役结束后再取）"),

    /**
     * （批次 123，2026-11-23 用户口径）：**角色卡在战役中，不能卸下 / 移除背包**。
     *
     * <p>用户原话：「不允许卸下背包（可以按已有口径，用容量大于等于当前背包的背包来替换）。」
     * 与 40019（换装变小）分开：那个是「换小了」，本码是「不许空着」，
     * 前端据此把「卸下 / 移除」按钮禁用、只留「换装」这条路。
     */
    CAMPAIGN_BACKPACK_DETACH_FORBIDDEN(40963, HttpStatus.CONFLICT,
            "角色卡已在战役中：不能卸下 / 移除背包，只能换成容量 ≥ 当前的背包"),

    /**
     * （批次 126，2026-11-26 用户口径）：**店家不能给玩家角色升级 / 加点**。
     *
     * <p>用户原话：「店家在行动者面板切换玩家角色进行查看时，不能对玩家角色进行升级和加点」。
     * 与 40960（战役外不许改）和 40302（不是本战役店家）都不同：这里是「本战役店家也不能替玩家成长」——
     * 成长是**卡主自己的事**，店家只能查看。前端据此把两个动作置灰并说明原因。
     */
    PLAYER_CARD_GROWTH_OWNER_ONLY(40964, HttpStatus.CONFLICT,
            "这是玩家的角色卡：升级与加点只能由卡主自己在「我的战役」里操作，店家只能查看"),

    /**
     * （批次 135，契约 §128.4 / 业务规则 §75）：**技能冷却中，暂时不能施放**。
     *
     * <p>冷却按「战役角色卡 × 技能」各自计算：同一技能在别的角色卡上照常可用。
     * T_CAMPAIGN_SKILL_COOLDOWN.ready_round_no 是当前战役回合号时即恢复；
     * 与 40938（技能当前不能施放：被动 / 没有可施放效果）分开——那个是定义本身不能放，这个是**时候未到**。
     */
    SKILL_ON_COOLDOWN(40965, HttpStatus.CONFLICT, "技能冷却中，暂时不能施放"),

    /**
     * （D162，契约 §132）：**固定物建筑不参与行动**——不能发起任何战役动作，
     * 也不能成为战斗参战者。它与「还没轮到你」（40948）不同：那个是时机，这个是类别不适用。
     */
    FIXED_BUILDING_NOT_ACTABLE(40966, HttpStatus.CONFLICT,
            "固定物建筑不参与行动（不能发起动作、不进入行动顺序、不参战）"),

    /**
     * （D162，契约 §132）：**固定物建筑不可被对话，也不可被复活**。
     * 与 40966 分开：那个是「建筑发起动作」，这个是「其它角色对建筑施加交互」。
     */
    FIXED_BUILDING_NOT_INTERACTABLE(40967, HttpStatus.CONFLICT,
            "固定物建筑不可被对话，也不可被复活"),

    /**
     * （D162，契约 §132）：**这个增减益不能对固定物建筑生效**——
     * T_BUFF.affect_building = 0（缺省）的定义不得施加到固定物建筑上。
     */
    BUFF_NOT_APPLICABLE_TO_BUILDING(40968, HttpStatus.CONFLICT,
            "这个增减益不能对固定物建筑生效（增减益定义未开启「可对固定物建筑生效」）"),

    /**
     * （批次 147 用户口径③，契约 §139.1 / 业务规则 §83）：**本回合已经说过话了**——
     * 每个角色**每回合只能说一次**。
     *
     * <p>为什么用独立错误码而不是复用 40000：前端要能就这一条给出「本回合已经说过话了」的提示，
     * 与「台词内容本身不合法」（40000）区分开——内容可能完全合法，只是**时机**不对。
     *
     * <p>统计口径：`T_CAMPAIGN_ACTION` 上 `campaign_id + actor_campaign_character_id +
     * round_no = 当前战役回合 + action_type = SAY` 的行数 ≥ 1 即拒。
     * 战斗内 `say()` 与战役层 `campaignSay()` 都走同一条判定（实现只有一份）。
     */
    SAY_ONCE_PER_ROUND(40969, HttpStatus.CONFLICT,
            "本回合已经说过话了：每个角色每回合只能说一次"),

    /**
     * （批次 153 / 契约 §144.3，用户 2026-12-07 第 1、3 条）：**战役里还有没放上地图的角色**。
     *
     * <p>口径：角色在战役中时，必须存在确切的地图位置；只要有一张「在用」的角色卡
     * （玩家卡 / NPC / 固定物建筑都算）还没有任何 {@code ON_MAP} 位置行，就不许点「开始战役」。
     * 它与 40902（战役状态不对）不同：那是状态闸门，这是**数据没准备好**——
     * 前端据此把按钮禁用，并列出缺口角色，指引主持人先用「新角色落位」放好。
     */
    CAMPAIGN_CHARACTER_POSITION_REQUIRED(40970, HttpStatus.CONFLICT,
            "战役里还有角色没有确定地图位置：请先用「新角色落位」放好，再开始战役"),

    /**
     * （批次 153 / 契约 §144.2）：**这个角色已经有地图位置了**，「新角色落位」只收首次落位。
     *
     * <p>与 40953（跨章节换位禁止）不同：40953 说的是「旧的位置写口不能跨图」，
     * 本码说的是「新角色落位只服务还没上图的角色；已经在图上的换位走『换章落位』」——
     * 前端要能就这一条引导到另一个按钮。
     */
    CAMPAIGN_CHARACTER_ALREADY_PLACED(40971, HttpStatus.CONFLICT,
            "这个角色已经有地图位置：换格 / 换章节请用「换章落位」"),

    /**
     * （批次 162 / 契约 §152，用户 2026-12-10 口径）：**目标不在视野中**。
     *
     * <p>用户原话：「角色不能对不在视野中的对象使用物品、施放技能、对话、攻击。」
     * 与 40949（超出距离）分开：那个是「太远了」，这个是「看不见」——距离可能完全够，
     * 但被建筑分区或固定物建筑遮挡，或者根本超出该阵营的视野范围。前端提示不同。
     *
     * <p>**范围技能 / 物品的溢出目标不适用本码**：释放点在视野内时，效果覆盖到的
     * 超视野目标照常结算（用户原话「此时也对超视野区域结算伤害与增减益」）。
     *
     * <p>移动不走本码（移动只看地形与「未探索」闸，见 40973）。
     */
    TARGET_NOT_IN_VISION(40972, HttpStatus.CONFLICT, "目标不在视野中"),

    /**
     * （批次 162 / 契约 §152.2）：**不能移动到未探索的格子**。
     *
     * <p>用户 2026-12-10 口径：「角色不能移动到超视野区域」；并进一步确认
     * 「未探索不能走，已探索但当前不可见可以走」——所以本码只针对**未探索**格。
     *
     * <p>为什么与 40972 分开：那条是「不能对看不见的对象行动」，这条是「不能走进从没见过的区域」。
     * 已探索格（薄雾）可以走进去，所以不能复用 40972 的语义。
     */
    MOVE_TO_UNEXPLORED_DENIED(40973, HttpStatus.CONFLICT,
            "不能移动到未探索的区域：请先让视野覆盖那里"),

    /**
     * （契约 §46.6 / D28）：**AI 中心不可用**（连接失败 / 地址未配置）。
     */
    AI_CENTER_UNAVAILABLE(50200, HttpStatus.BAD_GATEWAY, "AI 中心不可用（连接失败）"),

    /**
     * （契约 §46.6 / D28）：**AI 中心决策超时**（默认 5 秒）。
     */
    AI_CENTER_TIMEOUT(50201, HttpStatus.BAD_GATEWAY, "AI 中心决策超时"),

    /**
     * （契约 §46.6 / D28）：**AI 回执不合协议**（非 2xx / 不可解析 / 字段缺失 / 动作越界）。
     */
    AI_CENTER_BAD_RESPONSE(50202, HttpStatus.BAD_GATEWAY, "AI 回执不合协议"),

    /**
     * 内容创作「人格」不存在、已被软删除，或不属于当前用户。
     */
    PERSONA_NOT_FOUND(40435, HttpStatus.NOT_FOUND, "人格不存在"),

    INTERNAL(50000, HttpStatus.INTERNAL_SERVER_ERROR, "服务器内部错误");

    private final int code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int code() {
        return code;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}
