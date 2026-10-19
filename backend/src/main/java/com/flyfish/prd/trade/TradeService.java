package com.flyfish.prd.trade;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.ItemEntity;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.warehouse.WarehouseDtos;
import com.flyfish.prd.warehouse.WarehouseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 交易（`T_TRADE` + `T_TRADE_DETAIL`，批次 25 / D41，契约 §32.4 / §32.5）。
 *
 * 交易**本质是物品交换**：一条主记录 + 多行明细（方向相对发起人 IN / OUT）。
 * 购买 / 出售是「玩家 ↔ 系统」即时成交（`COMPLETED`，counterparty 为空）；P2P 是
 * 「发起（`PENDING`，**不预扣**）→ 对方确认（`COMPLETED`）/ 拒绝（`REJECTED`）」。
 *
 * ## 三条不会变的边界
 *
 * 1. **只动仓库**（§32.5 末段）：所有扣 / 加都走 {@link WarehouseService}，角色卡身上的物品与货币不参与；
 * 2. **货币 = 物品**（§32.2）：没有余额表，持有量一律按 `T_WAREHOUSE_ITEM` 的 HELD 行数量合计；
 * 3. **记录只增不改**：不退款 / 不撤销 / 无超时；P2P 状态只允许 `PENDING → COMPLETED / REJECTED` 一次。
 *
 * ## 判序（顺序本身是判据，见 §32.5）
 *
 * - 购买：未定价 `40000` → 物品启用 → 货币合法 → `quantity ≥ 1` → 货币够 `40927` → 入库体积 ≤ 容量 `40017`；
 * - 出售：未定价 `40000` → 物品启用 → 货币合法 → `quantity ≥ 1` → 回收价 `floor(price/2)` 为 0 `40000`
 *   → 持有量够 `40928`；
 * - P2P 发起：对方存在 `40400` / 是玩家 `40000` → 非自己 `40929` → 同组 `40925` → 明细合法 `40000`
 *   → 发起人持有 give 够 `40928` → 对方接收 give 后体积 ≤ 容量 `40017`；
 * - P2P 确认：非对方 `40302` → 状态非 PENDING `40902` → 发起人仍持 give `40928` → 确认人仍持 receive `40928`
 *   → 双方接收后的最终体积 ≤ 各自容量 `40017`（按「先扣后加」的最终态算，不是中间态）。
 *
 * 价格来自 {@link ItemPriceService}（本组店家最低价，另一个成员负责）；本类**不重算**价格口径。
 */
@Service
public class TradeService {

    // 字典码值（真源是 tools/schema/seeds/dict.json，这里是代码引用名，与项目其它模块同一条做法）
    private static final String TYPE_BUY = "BUY";
    private static final String TYPE_SELL = "SELL";
    private static final String TYPE_P2P = "P2P";

    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_REJECTED = "REJECTED";

    /** 方向**相对发起人**：OUT = 发起人给出，IN = 发起人收到。 */
    private static final String DIRECTION_OUT = "OUT";
    private static final String DIRECTION_IN = "IN";

    /** 待确认列表的默认方向（§32.4：默认 incoming）。 */
    private static final String DIRECTION_INCOMING = "incoming";
    private static final String DIRECTION_OUTGOING = "outgoing";

    /** 明细数量在表里是 `int`；金额同理——超过 int 说明数量不现实，按参数错误拒绝而不是静默溢出。 */
    private static final long MAX_AMOUNT = Integer.MAX_VALUE;

    private final TradeRepository tradeRepository;
    private final TradeDetailRepository detailRepository;
    private final WarehouseService warehouseService;
    private final ItemPriceService itemPriceService;
    private final ItemService itemService;
    private final UserService userService;
    private final UserRepository userRepository;

    public TradeService(TradeRepository tradeRepository,
                        TradeDetailRepository detailRepository,
                        WarehouseService warehouseService,
                        ItemPriceService itemPriceService,
                        ItemService itemService,
                        UserService userService,
                        UserRepository userRepository) {
        this.tradeRepository = tradeRepository;
        this.detailRepository = detailRepository;
        this.warehouseService = warehouseService;
        this.itemPriceService = itemPriceService;
        this.itemService = itemService;
        this.userService = userService;
        this.userRepository = userRepository;
    }

    // ---------- 购买 / 出售 ----------

    /**
     * 购买（§32.4 第 4 行）：按**本组店家最低价**付款，物品入本人仓库；系统方凭空生成物品、收走货币。
     *
     * 判序严格按 §32.5：① 未定价 `40000` → ② 物品启用 → ③ 货币合法 → ④ `quantity ≥ 1`
     * → ⑤ 货币够 `40927` → ⑥ 入库体积 ≤ 容量 `40017` → ⑦ 同一事务里扣币、入物品、写记录与明细。
     */
    @Transactional
    public TradeDtos.TradeView buy(String playerUserId, TradeDtos.BuySellRequest request) {
        // ① 本组最低价（未定价 → 40000「该物品未定价」）
        String itemId = requireText(request == null ? null : request.itemId(), "itemId");
        String currencyItemId = requireText(request == null ? null : request.currencyItemId(), "currencyItemId");
        int unitPrice = requirePrice(playerUserId, itemId, currencyItemId);

        // ② 物品存在且启用（40415 / 40000）
        ItemEntity item = itemService.requireEnabled(itemId);
        // ③ 货币物品存在、启用、is_currency = 1
        requireCurrency(currencyItemId);
        // ④ 数量
        int quantity = requireQuantity(request.quantity());

        // ⑤ 货币数量 ≥ price × quantity
        long amount = requireAmount((long) unitPrice * quantity);
        int heldCurrency = warehouseService.quantityOf(playerUserId, currencyItemId);
        if (heldCurrency < amount) {
            throw new BizException(ErrorCode.TRADE_CURRENCY_INSUFFICIENT,
                    "仓库内货币不足：需要 " + amount + "，持有 " + heldCurrency);
        }

        // ⑥ 入库体积（物品体积 × 数量）≤ 仓库剩余容量
        assertIncomingFits(playerUserId, List.of(new Line(item, quantity)));

        // ⑦ 事务：扣币 + 入物品 + 写主记录 + 明细（OUT 货币 / IN 物品）
        LocalDateTime now = LocalDateTime.now();
        warehouseService.deduct(playerUserId, currencyItemId, (int) amount);
        warehouseService.receive(playerUserId, itemId, quantity);
        TradeEntity trade = tradeRepository.save(TradeEntity.create(
                UserService.newId(), TYPE_BUY, playerUserId, null, STATUS_COMPLETED, now));
        saveDetail(trade.getTradeId(), DIRECTION_OUT, currencyItemId, (int) amount, now);
        saveDetail(trade.getTradeId(), DIRECTION_IN, itemId, quantity, now);
        return viewOf(trade);
    }

    /**
     * 出售（§32.4 第 5 行）：回收价 = **floor(本组最低价 / 2)**；物品从仓库扣、货币凭空生成入仓库。
     *
     * 判序严格按 §32.5：① 未定价 `40000` → ② 物品启用 → ③ 货币合法 → ④ `quantity ≥ 1`
     * → ⑤ 回收单价为 0 `40000` → ⑥ 持有量够 `40928` → ⑦ 同一事务扣物品、加货币、写记录与明细。
     */
    @Transactional
    public TradeDtos.TradeView sell(String playerUserId, TradeDtos.BuySellRequest request) {
        String itemId = requireText(request == null ? null : request.itemId(), "itemId");
        String currencyItemId = requireText(request == null ? null : request.currencyItemId(), "currencyItemId");
        // ① 本组最低价
        int unitPrice = requirePrice(playerUserId, itemId, currencyItemId);
        // ② 物品启用 / ③ 货币合法
        itemService.requireEnabled(itemId);
        requireCurrency(currencyItemId);
        // ④ 数量
        int quantity = requireQuantity(request.quantity());
        // ⑤ 回收单价 = floor(price / 2)，为 0 不能卖
        long recycleUnitPrice = unitPrice / 2L;
        if (recycleUnitPrice == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "回收价为 0，不能出售");
        }
        long amount = requireAmount(recycleUnitPrice * quantity);
        // ⑥ 仓库持有量够
        int held = warehouseService.quantityOf(playerUserId, itemId);
        if (held < quantity) {
            throw new BizException(ErrorCode.TRADE_ITEM_INSUFFICIENT,
                    "仓库内物品数量不足：需要 " + quantity + "，持有 " + held);
        }

        // ⑦ 事务：扣物品 + 加货币 + 写主记录 + 明细（OUT 物品 / IN 货币）
        LocalDateTime now = LocalDateTime.now();
        warehouseService.deduct(playerUserId, itemId, quantity);
        warehouseService.receive(playerUserId, currencyItemId, (int) amount);
        TradeEntity trade = tradeRepository.save(TradeEntity.create(
                UserService.newId(), TYPE_SELL, playerUserId, null, STATUS_COMPLETED, now));
        saveDetail(trade.getTradeId(), DIRECTION_OUT, itemId, quantity, now);
        saveDetail(trade.getTradeId(), DIRECTION_IN, currencyItemId, (int) amount, now);
        return viewOf(trade);
    }

    // ---------- 玩家间交易（P2P） ----------

    /**
     * 发起 P2P（§32.4 第 6 行）：写 `PENDING` 主记录 + 明细，**不预扣任何物品**（§32.5 末条）。
     *
     * 判序：对方存在 `40400` / 是玩家 `40000` → 非自己 `40929` → 同组 `40925` → 明细合法 `40000`
     * → 发起人持有 `give` 够 `40928` → 对方接收 `give` 后体积 ≤ 容量 `40017`。
     */
    @Transactional
    public TradeDtos.TradeView createRequest(String playerUserId, TradeDtos.CreateTradeRequest request) {
        // ① 对方存在（40400）且是 PLAYER（40000）
        String counterpartyUserId = requireText(
                request == null ? null : request.counterpartyUserId(), "counterpartyUserId");
        UserEntity counterparty = userService.requireById(counterpartyUserId);
        if (!Roles.PLAYER.equals(counterparty.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是玩家");
        }
        // ② 不能与自己交易
        if (playerUserId.equals(counterpartyUserId)) {
            throw new BizException(ErrorCode.TRADE_SELF_FORBIDDEN);
        }
        // ③ 同组（双 NULL 视为同组，单 NULL 不同组 → 40925）
        UserEntity initiator = userService.requireById(playerUserId);
        if (!sameGroup(initiator.getGroupId(), counterparty.getGroupId())) {
            throw new BizException(ErrorCode.SHOP_GROUP_MISMATCH, "只能与同组玩家交易");
        }
        // ④ 明细合法（两侧同一物品只出现一次、quantity ≥ 1、物品存在且启用、总行数 ≥ 1）
        List<Line> gives = parseLines(request.give(), "give");
        List<Line> receives = parseLines(request.receive(), "receive");
        if (gives.isEmpty() && receives.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "交易明细不能为空：give / receive 至少一侧要有物品");
        }
        // ⑤ 发起人仓库持有 give 数量足（40928）
        for (Line line : gives) {
            int held = warehouseService.quantityOf(playerUserId, line.itemId());
            if (held < line.quantity()) {
                throw new BizException(ErrorCode.TRADE_ITEM_INSUFFICIENT,
                        "发起人仓库内物品数量不足：itemId=" + line.itemId()
                                + "，需要 " + line.quantity() + "，持有 " + held);
            }
        }
        // ⑥ 对方接收 give 后体积 ≤ 对方仓库容量（40017）
        assertIncomingFits(counterpartyUserId, gives);

        // ⑦ 写 PENDING 主记录 + 明细（give → OUT、receive → IN）；不预扣
        LocalDateTime now = LocalDateTime.now();
        TradeEntity trade = tradeRepository.save(TradeEntity.create(
                UserService.newId(), TYPE_P2P, playerUserId, counterpartyUserId, STATUS_PENDING, now));
        for (Line line : gives) {
            saveDetail(trade.getTradeId(), DIRECTION_OUT, line.itemId(), line.quantity(), now);
        }
        for (Line line : receives) {
            saveDetail(trade.getTradeId(), DIRECTION_IN, line.itemId(), line.quantity(), now);
        }
        return viewOf(trade);
    }

    /**
     * 待确认请求列表（§32.4 第 7 行）：只出 `PENDING`；`direction` 默认 `incoming`。
     *
     * `incoming` = 我是对方（别人发给我）；`outgoing` = 我是发起人。其它值 → `40000`。
     */
    @Transactional(readOnly = true)
    public List<TradeDtos.TradeRequestView> listRequests(String playerUserId, String direction) {
        String resolved = direction == null || direction.isBlank()
                ? DIRECTION_INCOMING : direction.trim();
        List<TradeEntity> trades;
        if (DIRECTION_INCOMING.equals(resolved)) {
            trades = tradeRepository.findByCounterpartyUserIdAndStatusOrderByCreatedAtDesc(
                    playerUserId, STATUS_PENDING);
        } else if (DIRECTION_OUTGOING.equals(resolved)) {
            trades = tradeRepository.findByInitiatorUserIdAndStatusOrderByCreatedAtDesc(
                    playerUserId, STATUS_PENDING);
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID, "direction 只能是 incoming 或 outgoing");
        }
        Map<String, List<TradeDtos.TradeDetailView>> details = detailsByTrade(trades);
        Map<String, String> nicknames = nicknamesOf(trades);
        return trades.stream()
                .map(trade -> new TradeDtos.TradeRequestView(
                        trade.getTradeId(), trade.getTradeType(), trade.getStatus(),
                        trade.getInitiatorUserId(), nicknames.get(trade.getInitiatorUserId()),
                        trade.getCounterpartyUserId(), nicknames.get(trade.getCounterpartyUserId()),
                        trade.getCreatedAt(), trade.getUpdatedAt(),
                        details.getOrDefault(trade.getTradeId(), List.of())))
                .toList();
    }

    /**
     * 确认 P2P（§32.4 第 8 行）：只有 `counterparty` 能确认（`40302`），状态必须 `PENDING`（`40902`）。
     *
     * 确认时**重新硬校验**（§32.5）：发起人仍持 `give`（`40928`）、确认人仍持 `receive`（`40928`）、
     * 双方**接收后的最终体积** ≤ 各自容量（`40017`）。校验全过才在**同一事务**里双方各扣各加。
     *
     * 先扣后加：中间态的已占体积只会变小，不会因为「先加后扣」出现瞬时超容量而假报 40017；
     * 最终态与上面的预校验一致，真的放不下仍然会由 `receive` 抛 40017 并整笔回滚。
     */
    @Transactional
    public TradeDtos.TradeView confirm(String playerUserId, String tradeId) {
        TradeEntity trade = requireTrade(tradeId);
        // 只有对方能确认（发起人 / 路人都不行）
        if (trade.getCounterpartyUserId() == null || !trade.getCounterpartyUserId().equals(playerUserId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有交易的对方能确认这笔交易");
        }
        if (!STATUS_PENDING.equals(trade.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED, "这笔交易不是待确认状态");
        }

        String initiatorId = trade.getInitiatorUserId();
        List<Line> gives = itemLines(tradeId, DIRECTION_OUT);
        List<Line> receives = itemLines(tradeId, DIRECTION_IN);

        // ① 发起人仍持 give（40928）
        for (Line line : gives) {
            assertHolds(initiatorId, line, "发起人仓库内物品数量不足");
        }
        // ② 确认人仍持 receive（40928）
        for (Line line : receives) {
            assertHolds(playerUserId, line, "确认人仓库内物品数量不足");
        }
        // ③ 双方接收后的最终体积 ≤ 各自容量（40017）——扣掉各自给出的、加上各自收到的
        long giveVolume = volumeOf(gives);
        long receiveVolume = volumeOf(receives);
        assertFinalFits(initiatorId, usedVolumeOf(initiatorId) - giveVolume + receiveVolume);
        assertFinalFits(playerUserId, usedVolumeOf(playerUserId) - receiveVolume + giveVolume);

        // ④ 同一事务：先双方各扣，再双方各加
        LocalDateTime now = LocalDateTime.now();
        for (Line line : gives) {
            warehouseService.deduct(initiatorId, line.itemId(), line.quantity());
        }
        for (Line line : receives) {
            warehouseService.deduct(playerUserId, line.itemId(), line.quantity());
        }
        for (Line line : gives) {
            warehouseService.receive(playerUserId, line.itemId(), line.quantity());
        }
        for (Line line : receives) {
            warehouseService.receive(initiatorId, line.itemId(), line.quantity());
        }
        trade.setStatus(STATUS_COMPLETED);
        trade.setUpdatedAt(now);
        tradeRepository.save(trade);
        return viewOf(trade);
    }

    /**
     * 拒绝 P2P（§32.4 第 9 行）：只有 `counterparty` 能拒绝（`40302`）。
     *
     * `PENDING → REJECTED`；**已 REJECTED 幂等 200**（不重复改时间戳）；已 COMPLETED → `40902`。
     * 拒绝不动任何仓库行（发起时本就没预扣）。
     */
    @Transactional
    public TradeDtos.TradeView reject(String playerUserId, String tradeId) {
        TradeEntity trade = requireTrade(tradeId);
        if (trade.getCounterpartyUserId() == null || !trade.getCounterpartyUserId().equals(playerUserId)) {
            throw new BizException(ErrorCode.NOT_OWNER, "只有交易的对方能拒绝这笔交易");
        }
        // 幂等：已经拒过就直接返回（状态已是 REJECTED，不改时间戳）
        if (STATUS_REJECTED.equals(trade.getStatus())) {
            return viewOf(trade);
        }
        if (!STATUS_PENDING.equals(trade.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED, "只有待确认的交易能拒绝");
        }
        trade.setStatus(STATUS_REJECTED);
        trade.setUpdatedAt(LocalDateTime.now());
        tradeRepository.save(trade);
        return viewOf(trade);
    }

    /**
     * 交易记录（§32.4 第 10 行）：**本人参与**（发起人或对方）、创建时间倒序、最多 200 条、含明细。
     *
     * 本批不做分页、不做管理员审计视图（§32.3 / §32.1「不做」）。
     */
    @Transactional(readOnly = true)
    public List<TradeDtos.TradeView> listTrades(String playerUserId) {
        List<TradeEntity> trades =
                tradeRepository.findTop200ByInitiatorUserIdOrCounterpartyUserIdOrderByCreatedAtDesc(
                        playerUserId, playerUserId);
        Map<String, List<TradeDtos.TradeDetailView>> details = detailsByTrade(trades);
        return trades.stream()
                .map(trade -> new TradeDtos.TradeView(
                        trade.getTradeId(), trade.getTradeType(), trade.getStatus(),
                        trade.getInitiatorUserId(), trade.getCounterpartyUserId(),
                        trade.getCreatedAt(), trade.getUpdatedAt(),
                        details.getOrDefault(trade.getTradeId(), List.of())))
                .toList();
    }

    // ---------- 取值与判定 ----------

    /** 取价格（§32.5「价格查找」）：本组店家最低价；没有定价 → `40000`「该物品未定价」。 */
    private int requirePrice(String playerUserId, String itemId, String currencyItemId) {
        return itemPriceService.lowestPriceForPlayer(playerUserId, itemId, currencyItemId)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "该物品未定价"));
    }

    /**
     * 货币物品校验（§32.5 ③）：存在 / 启用（`40415` / `40000`）之外，还必须 `is_currency = 1`（`40000`）。
     *
     * `is_currency` 由物品模块拥有（应用层校验第 47 条保证它 ⟺ `item_type = CURRENCY`），交易模块只读它。
     */
    private void requireCurrency(String itemId) {
        ItemEntity item = itemService.requireEnabled(itemId);
        if (item.getIsCurrency() == null || item.getIsCurrency() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "currencyItemId 必须是货币物品");
        }
    }

    /** 发起人 / 确认人仓库持有量校验（`40928`）。 */
    private void assertHolds(String playerUserId, Line line, String messagePrefix) {
        int held = warehouseService.quantityOf(playerUserId, line.itemId());
        if (held < line.quantity()) {
            throw new BizException(ErrorCode.TRADE_ITEM_INSUFFICIENT,
                    messagePrefix + "：itemId=" + line.itemId()
                            + "，需要 " + line.quantity() + "，持有 " + held);
        }
    }

    /** 「接收后体积 ≤ 容量」的发起时软校验（`40017`）：当前已占 + 本次接收量。 */
    private void assertIncomingFits(String playerUserId, List<Line> incoming) {
        long after = usedVolumeOf(playerUserId) + volumeOf(incoming);
        int capacity = capacityOf(playerUserId);
        if (after > capacity) {
            throw new BizException(ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED,
                    "仓库容量 " + capacity + "，接收之后已占体积 " + after);
        }
    }

    /** 最终态体积校验（确认时用，`40017`）。 */
    private void assertFinalFits(String playerUserId, long afterUsed) {
        int capacity = capacityOf(playerUserId);
        if (afterUsed > capacity) {
            throw new BizException(ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED,
                    "仓库容量 " + capacity + "，交易之后已占体积 " + afterUsed);
        }
    }

    /** 仓库已占体积（实时算；仓库未懒建时 `viewForPlayer` 会按契约懒建一行，已占为 0）。 */
    private long usedVolumeOf(String playerUserId) {
        WarehouseDtos.WarehouseView view = warehouseService.viewForPlayer(playerUserId);
        return view.usedVolume() == null ? 0L : view.usedVolume();
    }

    private int capacityOf(String playerUserId) {
        WarehouseDtos.WarehouseView view = warehouseService.viewForPlayer(playerUserId);
        return view.capacity() == null ? 0 : view.capacity();
    }

    private long volumeOf(List<Line> lines) {
        long sum = 0;
        for (Line line : lines) {
            sum += (long) volumeOf(line.item()) * line.quantity();
        }
        return sum;
    }

    private static int volumeOf(ItemEntity item) {
        return item.getVolume() == null ? 0 : item.getVolume();
    }

    // ---------- 明细 / 视图 ----------

    /** 把交易明细转成响应行（物品名从 `T_ITEM` 摊进来；物品被删/坏引用时名字给 null，不让记录页炸）。 */
    private List<TradeDtos.TradeDetailView> detailsOf(String tradeId) {
        List<TradeDetailEntity> rows =
                detailRepository.findByTradeIdOrderByCreatedAtAscTradeDetailIdAsc(tradeId);
        Map<String, ItemEntity> items = itemService.itemsById(
                rows.stream().map(TradeDetailEntity::getItemId).toList());
        return rows.stream().map(row -> detailView(row, items)).toList();
    }

    /** 记录列表用：一次取一批交易的明细并按 tradeId 分组（保持明细创建顺序）。 */
    private Map<String, List<TradeDtos.TradeDetailView>> detailsByTrade(Collection<TradeEntity> trades) {
        if (trades.isEmpty()) {
            return Map.of();
        }
        List<String> tradeIds = trades.stream().map(TradeEntity::getTradeId).toList();
        List<TradeDetailEntity> rows =
                detailRepository.findByTradeIdInOrderByCreatedAtAscTradeDetailIdAsc(tradeIds);
        Map<String, ItemEntity> items = itemService.itemsById(
                rows.stream().map(TradeDetailEntity::getItemId).toList());
        Map<String, List<TradeDtos.TradeDetailView>> byTrade = new LinkedHashMap<>();
        for (TradeDetailEntity row : rows) {
            byTrade.computeIfAbsent(row.getTradeId(), key -> new ArrayList<>())
                    .add(detailView(row, items));
        }
        return byTrade;
    }

    private static TradeDtos.TradeDetailView detailView(TradeDetailEntity row, Map<String, ItemEntity> items) {
        ItemEntity item = items.get(row.getItemId());
        return new TradeDtos.TradeDetailView(
                row.getDirection(), row.getItemId(),
                item == null ? null : item.getItemName(), row.getQuantity());
    }

    /** 单笔交易的完整视图（购买 / 出售 / 发起 / 确认 / 拒绝的响应）。 */
    private TradeDtos.TradeView viewOf(TradeEntity trade) {
        return new TradeDtos.TradeView(
                trade.getTradeId(), trade.getTradeType(), trade.getStatus(),
                trade.getInitiatorUserId(), trade.getCounterpartyUserId(),
                trade.getCreatedAt(), trade.getUpdatedAt(), detailsOf(trade.getTradeId()));
    }

    /** 待确认列表的双方昵称（缺账号时给 null，前端回退显示 userId）。 */
    private Map<String, String> nicknamesOf(Collection<TradeEntity> trades) {
        Set<String> userIds = new HashSet<>();
        for (TradeEntity trade : trades) {
            if (trade.getInitiatorUserId() != null) {
                userIds.add(trade.getInitiatorUserId());
            }
            if (trade.getCounterpartyUserId() != null) {
                userIds.add(trade.getCounterpartyUserId());
            }
        }
        Map<String, String> nicknames = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (UserEntity user : userRepository.findAllById(userIds)) {
                nicknames.put(user.getUserId(), user.getNickname());
            }
        }
        return nicknames;
    }

    /** 确认时把明细读成 `Line`（带物品定义，供体积校验）；物品不存在 → `40415`。 */
    private List<Line> itemLines(String tradeId, String direction) {
        List<TradeDetailEntity> rows =
                detailRepository.findByTradeIdOrderByCreatedAtAscTradeDetailIdAsc(tradeId);
        List<Line> lines = new ArrayList<>();
        for (TradeDetailEntity row : rows) {
            if (!direction.equals(row.getDirection())) {
                continue;
            }
            lines.add(new Line(itemService.requireItem(row.getItemId()), row.getQuantity()));
        }
        return lines;
    }

    private TradeEntity requireTrade(String tradeId) {
        if (tradeId == null || tradeId.isBlank()) {
            throw new BizException(ErrorCode.NOT_FOUND, "交易不存在");
        }
        return tradeRepository.findById(tradeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "交易不存在"));
    }

    private void saveDetail(String tradeId, String direction, String itemId, int quantity, LocalDateTime now) {
        detailRepository.save(TradeDetailEntity.create(
                UserService.newId(), tradeId, direction, itemId, quantity, now));
    }

    // ---------- 入参与小工具 ----------

    /**
     * P2P 明细解析（§32.5 P2P ④）：同一侧同一物品只出现一次、`quantity ≥ 1`、物品存在且启用。
     *
     * 顺序按契约：先判「物品是不是同一个」（重复项），再判数量，最后查物品定义（`40415` / `40000`）。
     */
    private List<Line> parseLines(List<TradeDtos.TradeItemInput> inputs, String side) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }
        List<Line> lines = new ArrayList<>(inputs.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < inputs.size(); i++) {
            TradeDtos.TradeItemInput input = inputs.get(i);
            if (input == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, side + "[" + i + "] 不能为空");
            }
            String itemId = requireText(input.itemId(), side + "[" + i + "].itemId");
            // 同侧同一物品只出现一次（否则「给两行同一物品」会变成一次交易里的重复扣减）
            if (!seen.add(itemId)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        side + " 里同一物品不能出现两次：" + itemId);
            }
            int quantity = requireQuantity(input.quantity());
            ItemEntity item = itemService.requireEnabled(itemId);
            lines.add(new Line(item, quantity));
        }
        return lines;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 必填");
        }
        return value;
    }

    /** 交易数量必填且 ≥ 1（契约 §32.5 各判序第 ④ 步；与「发放省略按 1」不同，这里没有缺省口径）。 */
    private static int requireQuantity(Integer quantity) {
        if (quantity == null || quantity < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "quantity 必须 ≥ 1");
        }
        return quantity;
    }

    /** 金额 / 数量落库前不越 int：超过 int 说明数量不现实，按参数错误拒绝而不是静默溢出。 */
    private static int requireAmount(long amount) {
        if (amount > MAX_AMOUNT) {
            throw new BizException(ErrorCode.PARAM_INVALID, "交易金额 / 数量过大");
        }
        return (int) amount;
    }

    /** 同组判定：**两侧都为 NULL 视为同组**（兼容历史 / 测试数据），单 NULL 是不同组（NULL 不是通配符）。 */
    private static boolean sameGroup(String leftGroupId, String rightGroupId) {
        if (leftGroupId == null && rightGroupId == null) {
            return true;
        }
        return leftGroupId != null && leftGroupId.equals(rightGroupId);
    }

    /** P2P 明细一行（已带物品定义：数量 = 交易数量，体积 = 物品定义的 volume）。 */
    private record Line(ItemEntity item, int quantity) {

        String itemId() {
            return item.getItemId();
        }
    }
}
