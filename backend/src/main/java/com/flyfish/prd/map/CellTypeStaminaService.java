package com.flyfish.prd.map;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「格类型体力」基础数据（`T_CELL_TYPE_STAMINA`，批次 55 / 契约 §59）。
 *
 * 三条口径：
 *
 * 1. **五行固定**：可取值的格类型就是字典 {@code MAP_CELL_TYPE} 的五个码值
 *    （{@link MapCellTypes}），`GET` 按固定顺序返回五行；未知 `cellType` → `40000`。
 * 2. **库中无行时返回默认值**：FLOOR 1 / WALL 1 / OBSTACLE 1 / WATER 2 / RUINS 1。
 *    所以「表是空的」与「都是默认值」对调用方是同一件事，管理员不必先初始化五行。
 * 3. **PUT 是 upsert**：`(cellType)` 上有唯一索引，存在则改、不存在则建；
 *    范围 0~99（**0 合法**：穿越该格不耗体力），越界 → `40000`。
 *
 * 建图侧读 {@link #costOf(String)}：`T_MAP_CELL.move_cost` 的默认值来自这里，
 * 显式逐格 upsert 仍以请求体为准（{@link MapService}）。
 */
@Service
public class CellTypeStaminaService {

    /** 五个格类型及其默认体力消耗（契约 §59 冻结值；顺序 = `GET` 的返回顺序）。 */
    private static final Map<String, Integer> DEFAULTS;

    static {
        Map<String, Integer> defaults = new LinkedHashMap<>();
        defaults.put(MapCellTypes.FLOOR, 1);
        defaults.put(MapCellTypes.WALL, 1);
        defaults.put(MapCellTypes.OBSTACLE, 1);
        defaults.put(MapCellTypes.WATER, 2);
        defaults.put(MapCellTypes.RUINS, 1);
        DEFAULTS = java.util.Collections.unmodifiableMap(defaults);
    }

    /** 体力消耗范围（契约 §59：0~99，含两端）。 */
    private static final int MIN_STAMINA_COST = 0;
    private static final int MAX_STAMINA_COST = 99;

    private final CellTypeStaminaRepository repository;

    public CellTypeStaminaService(CellTypeStaminaRepository repository) {
        this.repository = repository;
    }

    /** 五行（固定顺序），库中无行的格类型回默认值。 */
    @Transactional(readOnly = true)
    public List<CellTypeStaminaDtos.CellTypeStaminaView> list() {
        Map<String, Integer> stored = new LinkedHashMap<>();
        for (CellTypeStaminaEntity row : repository.findAll()) {
            stored.put(row.getCellType(), row.getStaminaCost());
        }
        List<CellTypeStaminaDtos.CellTypeStaminaView> views = new ArrayList<>(DEFAULTS.size());
        DEFAULTS.forEach((cellType, fallback) -> {
            Integer cost = stored.get(cellType);
            views.add(new CellTypeStaminaDtos.CellTypeStaminaView(
                    cellType, cost == null ? fallback : cost));
        });
        return views;
    }

    /**
     * 改一行的体力消耗（upsert）。
     *
     * 判序：**未知格类型 → `40000`** 先于数值校验——「你要改的这个类型不存在」比「数值不合法」
     * 更该先说，否则调用方会去调数值而不知道类型本身错了。数值缺失 / 越界同样 `40000`。
     */
    @Transactional
    public CellTypeStaminaDtos.CellTypeStaminaView update(String cellType, Integer staminaCost) {
        String code = requireKnownCellType(cellType);
        Integer cost = requireValidCost(staminaCost);

        LocalDateTime now = LocalDateTime.now();
        CellTypeStaminaEntity row = repository.findByCellType(code).orElse(null);
        if (row == null) {
            row = CellTypeStaminaEntity.create(UserService.newId(), code, now);
        }
        row.setStaminaCost(cost);
        row.setUpdatedAt(now);
        repository.save(row);
        return new CellTypeStaminaDtos.CellTypeStaminaView(code, row.getStaminaCost());
    }

    /**
     * 一个格类型的默认体力消耗（建图 / 补建格子用）：有行取行的值，无行取默认值。
     *
     * 兜底方向与「库中无行 = 默认值」同一口径：**不会因为表没初始化就建出 move_cost = 0 的地图**。
     */
    @Transactional(readOnly = true)
    public int costOf(String cellType) {
        Integer stored = repository.findByCellType(cellType)
                .map(CellTypeStaminaEntity::getStaminaCost)
                .orElse(null);
        if (stored != null) {
            return stored;
        }
        Integer fallback = DEFAULTS.get(cellType);
        return fallback == null ? MapDefaults.MOVE_COST : fallback;
    }

    /** 格类型必须是五个已知码值之一，否则 `40000`。 */
    private static String requireKnownCellType(String cellType) {
        String code = cellType == null ? null : cellType.trim();
        if (code == null || code.isEmpty() || !DEFAULTS.containsKey(code)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "未知格类型：" + cellType + "（只接受 " + DEFAULTS.keySet() + "）");
        }
        return code;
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
