package com.flyfish.prd.trade;

import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 技能 / 天赋购买的**交易落库**（接口契约 §68.7 第 ⑤ 步）。
 *
 * ## 为什么单独一个组件，而不是往 {@code TradeService} 里加方法
 *
 * `TradeService` 的口径是「交易本质是物品交换」（契约 §32.4：一条主记录 + 多行物品明细，
 * 出入量守恒、体积 / 容量校验全在物品轴上）。技能天赋购买**没有物品入库**：付出货币、
 * 收到的是「待授予凭据」，体积校验、持有量校验都不适用。把它塞进 `TradeService` 会给那个类
 * 装上一整条与物品无关的判序。
 *
 * ## 为什么明细用 JDBC 写
 *
 * `T_TRADE_DETAIL` 本批加了 `ability_type` / `ability_id` 两列，但 {@link TradeDetailEntity}
 * 只映射物品轴（`item_id` + `quantity`）——那是物品交易的既有映射，本批**刻意不动它**
 * （物品交易那一侧没有任何口径变化，改它的实体等于给一条没需求的路径加字段）。
 * 所以能力购买的明细行直接 INSERT，一次写全 4 个语义列。
 *
 * 主记录仍然复用 {@link TradeEntity} / {@link TradeRepository}：`T_TRADE` 本批没加列，
 * 只是多了两个 `trade_type` 码值（`SKILL_BUY` / `TALENT_BUY`），复用是零成本的。
 *
 * ## 事界
 *
 * 本类**不自建事务语义**：`@Transactional` 默认 `REQUIRED`，从 `AbilityShopService` 的事务里
 * 进来会加入同一个事务——「扣货币 + 写交易 + 写待授予行」必须同生共死（§68.7 第 ⑤ 步）。
 */
@Component
public class AbilityTradeWriter {

    /** 交易类型码值，取字典 {@code TRADE_TYPE}（§68.2 新增的两个码值）。 */
    public static final String TYPE_SKILL_BUY = "SKILL_BUY";
    public static final String TYPE_TALENT_BUY = "TALENT_BUY";

    /** 交易状态码值，取字典 {@code TRADE_STATUS}：购买即成交，没有待确认态（§68.7）。 */
    private static final String STATUS_COMPLETED = "COMPLETED";

    /** 明细方向，取字典 {@code TRADE_DIRECTION}，**相对发起人**：OUT = 付出，IN = 收到。 */
    private static final String DIRECTION_OUT = "OUT";
    private static final String DIRECTION_IN = "IN";

    private final TradeRepository tradeRepository;
    private final JdbcTemplate jdbc;

    public AbilityTradeWriter(TradeRepository tradeRepository, JdbcTemplate jdbc) {
        this.tradeRepository = tradeRepository;
        this.jdbc = jdbc;
    }

    /**
     * 写一笔「买能力」的交易：主记录 + 两条明细，返回 `tradeId`。
     *
     * `counterparty_user_id` **留空**（= 系统方），与物品购买同一口径（§32.2）：
     * 卖的是店家挂的价，但成交对手方是"系统"——本批不做把钱结算给店家的账务，
     * 也不做库存与限购（§68.11）。
     *
     * 明细两行（§68.7 原文）：
     * - `OUT` 货币行：走 `item_id`（`ability_type` / `ability_id` 留空）；
     * - `IN` 能力行：走 `ability_type` + `ability_id`（`item_id` 留空）。
     *
     * @param buyerUserId    买家（= 交易发起人）
     * @param tradeType      {@link #TYPE_SKILL_BUY} 或 {@link #TYPE_TALENT_BUY}
     * @param currencyItemId 付出的货币物品
     * @param paidAmount     付出的货币数量（本批 = 单价，数量恒 1）
     * @param abilityType    字典 {@code ABILITY_TYPE} 的码值
     * @param abilityId      能力定义 id
     */
    @Transactional
    public String recordPurchase(String buyerUserId,
                                 String tradeType,
                                 String currencyItemId,
                                 int paidAmount,
                                 String abilityType,
                                 String abilityId) {
        LocalDateTime now = LocalDateTime.now();
        TradeEntity trade = tradeRepository.save(TradeEntity.create(
                UserService.newId(), tradeType, buyerUserId, null, STATUS_COMPLETED, now));

        // OUT：买家付出的货币（物品轴，走 item_id）
        insertDetail(trade.getTradeId(), DIRECTION_OUT, currencyItemId, null, null, paidAmount, now);
        // IN：买家收到的能力（能力轴，item_id 留空）
        insertDetail(trade.getTradeId(), DIRECTION_IN, null, abilityType, abilityId, 1, now);
        return trade.getTradeId();
    }

    /**
     * 写一条明细。`quantity` 对能力行恒 **1**（一件凭据，§68.11 不做批量）。
     *
     * 两个轴**互斥**（应用层约定，不加 CHECK，§68.2 末行）：货币行走 `item_id`，
     * 能力行走 `ability_type` + `ability_id`。这里靠调用方传 null 保证，方法本身不替它猜。
     */
    private void insertDetail(String tradeId, String direction, String itemId,
                              String abilityType, String abilityId, int quantity,
                              LocalDateTime now) {
        jdbc.update("insert into public.t_trade_detail "
                        + "(trade_detail_id, trade_id, direction, item_id, ability_type, ability_id,"
                        + " quantity, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UserService.newId(), tradeId, direction, itemId, abilityType, abilityId,
                quantity, now, now);
    }
}
