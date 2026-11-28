package com.flyfish.prd.map;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictItemEntity;
import com.flyfish.prd.dict.DictItemRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「格类型体力」基础数据（`T_CELL_TYPE_STAMINA` 契约 §59；
 * 契约 §62 改为**码值来源 = 字典**、读权限开放店家）。
 *
 * 四条口径：
 *
 * 1. **码值唯一真源 = 字典 `MAP_CELL_TYPE`**：`GET` 返回该字典的**全部**行（含停用，
 *    按 `sortNo` 升序、同值再按 `itemCode`），每行带 `cellType` / `cellTypeLabel` / `status` /
 *    `staminaCost`。不再硬编码「五行」——管理员在字典页签新增类型，这里自动出现（§62.1 第 1、2 条）。
 * 2. **库中无行时返回默认值**：`SWAMP` = 2，**其余码值（含新增类型）= 1**
 *    （D158 / 批次 134 拍板：沼泽难走、消耗 2；`WATER` 不再特判——它默认不可通行，
 *    走不进去，再给它单列一个消耗值没有意义）；
 *    所以「表里没有这一行」与「它的消耗是默认值」对调用方是同一件事，管理员不必先初始化。
 * 3. **PUT 是 upsert**：`(cellType)` 上有唯一索引，存在则改、不存在则建；
 *    范围 0~99（**0 合法**：穿越该格不耗体力），越界 → `40000`。
 *    码值必须**存在于字典 `MAP_CELL_TYPE`（含已停用）**，否则 `40000`——停用只影响「能不能新建 / 由
 *    编辑器选到」，不拦管理员给历史类型改值（§62.1 第 3 条）。
 * 4. **读 / 写权限分开**：`GET` 由 `Roles.SHOP_OR_ADMIN` 挡（地图编辑器要自动带入消耗），
 *    `PUT` 仍仅管理员——权限在 {@link CellTypeStaminaController} 的注解上，本类不判。
 *
 * 建图侧读 {@link #costOf(String)}：`T_MAP_CELL.move_cost` 的默认值来自这里，
 * 显式逐格 upsert 仍以请求体为准（{@link MapService}）——（契约 §62）只改「数据从哪来」，不改优先序。
 */
@Service
public class CellTypeStaminaService {

    /** 格类型码值所属字典（契约 §62.1 第 1 条：唯一真源）。 */
    private static final String MAP_CELL_TYPE_DICT = "MAP_CELL_TYPE";

    /** 体力消耗默认值：除 `SWAMP` 外的全部码值（含管理员新增的类型）都是 1（§62.1 第 2 条）。 */
    private static final int DEFAULT_STAMINA_COST = 1;

    /**
     * `SWAMP`（沼泽）的默认消耗 = 2（D158 / 批次 134 拍板）。
     *
     * 这个位置此前放的是 `WATER`，批次 134 把水域改成**默认不可通行**之后，
     * 「难走但能走」的那一类变成沼泽，2 点消耗跟着换到它身上。
     */
    private static final int SWAMP_DEFAULT_STAMINA_COST = 2;

    /** 体力消耗范围（契约 §59：0~99，含两端）。 */
    private static final int MIN_STAMINA_COST = 0;
    private static final int MAX_STAMINA_COST = 99;

    private final CellTypeStaminaRepository repository;

    /**
     * 字典项只读仓储（契约 §62）：码值集合与中文标签 / 启停状态的唯一真源。
     *
     * 为什么注入**仓储**而不是 `DictService`：要的是「含停用项的单个类型全量」，
     * 而 `DictService` 的两个读口径（公开读只出启用项）是冻结契约，不能为了这里放宽；
     * `DictAdminService` 的全量只有「按类型分组」的一版。本类只读、不写字典，
     * 与 `PositionService` 注入 building 模块仓储同一条做法。
     */
    private final DictItemRepository dictItemRepository;

    public CellTypeStaminaService(CellTypeStaminaRepository repository,
                                  DictItemRepository dictItemRepository) {
        this.repository = repository;
        this.dictItemRepository = dictItemRepository;
    }

    /**
     * 字典 `MAP_CELL_TYPE` 的全部码值（含停用），每行带上体力消耗：
     * 库中有行用行值，无行用默认值（`SWAMP` = 2、其余 = 1）。
     *
     * 顺序由仓储方法名保证（`sortNo` 升序、同值 `itemCode` 升序）；码值为空的历史坏行直接跳过，
     * 不让一个 null 码值出现在列表里。
     */
    @Transactional(readOnly = true)
    public List<CellTypeStaminaDtos.CellTypeStaminaView> list() {
        Map<String, Integer> stored = new LinkedHashMap<>();
        for (CellTypeStaminaEntity row : repository.findAll()) {
            stored.put(row.getCellType(), row.getStaminaCost());
        }
        List<CellTypeStaminaDtos.CellTypeStaminaView> views = new ArrayList<>();
        for (DictItemEntity item : dictItemRepository
                .findByDictTypeOrderBySortNoAscItemCodeAsc(MAP_CELL_TYPE_DICT)) {
            String cellType = item.getItemCode();
            if (cellType == null || cellType.isBlank()) {
                continue;   // 字典坏行（码值为空）不参与列表
            }
            Integer cost = stored.get(cellType);
            views.add(new CellTypeStaminaDtos.CellTypeStaminaView(
                    cellType, item.getItemLabel(), item.getStatus(),
                    cost == null ? defaultCostOf(cellType) : cost));
        }
        return views;
    }

    /**
     * 改一行的体力消耗（upsert）。
     *
     * 判序：**未知格类型 → `40000`** 先于数值校验——「你要改的这个类型不存在」比「数值不合法」
     * 更该先说，否则调用方会去调数值而不知道类型本身错了。数值缺失 / 越界同样 `40000`。
     *
     * 「存在」= 字典 `MAP_CELL_TYPE` 里有这个码值（**含已停用**，§62.1 第 3 条）。
     * 返回的行带字典里的标签与启停状态，与 `GET` 同一形状。
     */
    @Transactional
    public CellTypeStaminaDtos.CellTypeStaminaView update(String cellType, Integer staminaCost) {
        DictItemEntity definition = requireDictCellType(cellType);
        Integer cost = requireValidCost(staminaCost);
        String code = definition.getItemCode();

        LocalDateTime now = LocalDateTime.now();
        CellTypeStaminaEntity row = repository.findByCellType(code).orElse(null);
        if (row == null) {
            row = CellTypeStaminaEntity.create(UserService.newId(), code, now);
        }
        row.setStaminaCost(cost);
        row.setUpdatedAt(now);
        repository.save(row);
        return new CellTypeStaminaDtos.CellTypeStaminaView(
                code, definition.getItemLabel(), definition.getStatus(), row.getStaminaCost());
    }

    /**
     * 一个格类型的默认体力消耗（建图 / 补建格子用）：有行取行的值，无行取默认值。
     *
     * 兜底方向与「库中无行 = 默认值」同一口径：**不会因为表没初始化就建出 move_cost = 0 的地图**。
     * 新增码值（字典里有、表里没行）同样按 1 兜底（§62.1 第 2 条）。
     */
    @Transactional(readOnly = true)
    public int costOf(String cellType) {
        Integer stored = repository.findByCellType(cellType)
                .map(CellTypeStaminaEntity::getStaminaCost)
                .orElse(null);
        if (stored != null) {
            return stored;
        }
        return defaultCostOf(cellType);
    }

    /** 无行时的默认消耗：`SWAMP` = 2，其余（含新增码值）= 1。 */
    private static int defaultCostOf(String cellType) {
        return MapCellTypes.SWAMP.equals(cellType) ? SWAMP_DEFAULT_STAMINA_COST : DEFAULT_STAMINA_COST;
    }

    /**
     * 格类型必须是字典 `MAP_CELL_TYPE` 里存在的码值（**含已停用**），否则 `40000`。
     *
     * 返回字典行：调用方要复用它的 `itemLabel` / `status`，也免得同一个码值查两次。
     */
    private DictItemEntity requireDictCellType(String cellType) {
        String code = cellType == null ? null : cellType.trim();
        if (code != null && !code.isEmpty()) {
            for (DictItemEntity item : dictItemRepository
                    .findByDictTypeOrderBySortNoAscItemCodeAsc(MAP_CELL_TYPE_DICT)) {
                if (code.equals(item.getItemCode())) {
                    return item;
                }
            }
        }
        throw new BizException(ErrorCode.PARAM_INVALID,
                "未知格类型：" + cellType + "（必须取字典 " + MAP_CELL_TYPE_DICT + " 的码值，含已停用）");
    }

    /** 体力消耗必填、0~99，否则 `40000`。 */
    private static Integer requireValidCost(Integer staminaCost) {
        if (staminaCost == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "staminaCost 必填");
        }
        if (staminaCost < MIN_STAMINA_COST || staminaCost > MAX_STAMINA_COST) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "staminaCost 必须在 " + MIN_STAMINA_COST + " ~ " + MAX_STAMINA_COST
                            + " 之间，当前 " + staminaCost);
        }
        return staminaCost;
    }
}
