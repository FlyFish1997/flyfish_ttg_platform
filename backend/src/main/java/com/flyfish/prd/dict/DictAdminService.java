package com.flyfish.prd.dict;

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
import java.util.regex.Pattern;

/**
 * 字典码值维护（**管理员写侧**，契约 §35.2 / §35.3，批次 28）。
 *
 * 与 {@link DictService} 的分工是刻意的：读侧（公开读 + `requireCode`）一行不改，
 * 写侧单独立类——读口径是**冻结契约**（只出启用项、排序固定），写入口的校验与错误码
 * 又是另一套规则；混在一个类里迟早有人把 `status = 1` 的过滤顺手带到写侧或反过来。
 *
 * 五条口径，每条都有判据盯住：
 *
 * 1. **全量含停用**只给管理员（`GET /api/admin/dicts`），排序与公开读同一条：
 *    `dictType` 升序、组内 `sortNo` 升序再 `itemCode` 升序（排序在 repository 方法名里）；
 * 2. **新建恒启用**（`status = 1`）：停用是管理员的显式动作（`/disable`），不是默认值；
 * 3. **`dictType` 必须已存在**（任意状态）：不存在 → `40000`。所以**不能借新增码值造新类型**
 *    （§35.1 的"不做"），也不能因为"某类型所有项都被停用"就认为类型不存在；
 * 4. **停用项仍占码值名**：同类型 `itemCode` 重复（含停用项）→ `40932`
 *    （唯一索引 `uq_t_dict_item_type_code` 的前置拦截，不能等数据库抛约束违例掉成 500）；
 * 5. **无删除**：只有启停；停用后立刻从公开读消失、历史数据不重写（§35.2 行为）。
 *
 * 权限不在本类：五个入口的「仅管理员」由 {@code DictController} 的 `@PreAuthorize` 判
 * （字典是全局码表，没有归属列，写权限只按角色判——与 `ItemController` 同一条口径）。
 */
@Service
public class DictAdminService {

    /** 码值格式（契约 §35.3 原文）：大写字母开头，后跟大写字母 / 数字 / 下划线，总长 1–64。 */
    private static final Pattern ITEM_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");

    /** 颜色格式（契约 §35.3 原文）：`#RRGGBB`，大小写十六进制都收。 */
    private static final Pattern COLOR_VALUE_PATTERN = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    /** 契约 §35.3：`itemLabel` ≤ 200、`sortNo` ∈ 0..9999（缺省 0）。 */
    private static final int MAX_ITEM_LABEL_LENGTH = 200;
    private static final int MIN_SORT_NO = 0;
    private static final int MAX_SORT_NO = 9999;
    private static final int DEFAULT_SORT_NO = 0;

    private final DictItemRepository repository;

    public DictAdminService(DictItemRepository repository) {
        this.repository = repository;
    }

    /**
     * 管理员全量列表（**含停用**，契约 §35.2）。
     *
     * 分组方式与 {@link DictService#listGrouped} 相同：查询已按 `dictType` 排好序，
     * `LinkedHashMap` 保持插入顺序，于是"分组"这一步不会打乱组序与组内顺序。
     */
    @Transactional(readOnly = true)
    public List<DictDtos.DictGroupView> listAllGrouped() {
        List<DictItemEntity> all = repository.findAllByOrderByDictTypeAscSortNoAscItemCodeAsc();

        Map<String, List<DictDtos.DictItemView>> grouped = new LinkedHashMap<>();
        for (DictItemEntity item : all) {
            grouped.computeIfAbsent(item.getDictType(), key -> new ArrayList<>())
                    .add(DictDtos.DictItemView.of(item));
        }

        return grouped.entrySet().stream()
                .map(entry -> new DictDtos.DictGroupView(entry.getKey(), List.copyOf(entry.getValue())))
                .toList();
    }

    /**
     * 新建码值（管理员）。新项恒 `status = 1`。
     *
     * 校验顺序（失败一律 `40000`，**只判不改**；顺序本身是判据，一次只错一项时原因才唯一）：
     * 1. `dictType` 已在表里存在（任意状态）；
     * 2. `itemCode` 匹配 `^[A-Z][A-Z0-9_]{0,63}$`；
     * 3. `itemLabel` 非空白、≤ 200；
     * 4. `sortNo` 缺省 0、范围 0..9999；
     * 5. `colorValue` null 或 `#RRGGBB`；
     * 6. 同类型码值重复 → `40932`。
     *
     * 第 6 步放在最后：输入本身不合法时应当先报 `40000`——否则"这个码值不合法"会被
     * "这个码值已被占用"盖住，调用方改不动。
     */
    @Transactional
    public DictDtos.DictItemView create(String dictType, DictDtos.CreateDictItemRequest request) {
        requireExistingType(dictType);
        String itemCode = requireValidItemCode(request.itemCode());
        String itemLabel = requireValidItemLabel(request.itemLabel());
        Integer sortNo = resolveSortNo(request.sortNo());
        String colorValue = resolveColorValue(request.colorValue());

        if (repository.existsByDictTypeAndItemCode(dictType, itemCode)) {
            // 先查再写：等唯一索引抛异常的话会掉成 500，前端就拿不到 40932 了
            throw new BizException(ErrorCode.DICT_ITEM_CODE_TAKEN);
        }

        DictItemEntity item = DictItemEntity.create(UserService.newId(), LocalDateTime.now());
        item.setDictType(dictType);
        item.setItemCode(itemCode);
        item.setItemLabel(itemLabel);
        item.setSortNo(sortNo);
        item.setColorValue(colorValue);
        // 新项从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        item.setStatus(DictItemEntity.STATUS_ENABLED);
        repository.save(item);

        return DictDtos.DictItemView.of(item);
    }

    /**
     * 改名称 / 排序 / 颜色（管理员，**整体替换**，契约 §35.2）。
     *
     * 先定位再校验：404 优先于 400——"这一行已经不在了"比"名称不合法"更该先报，
     * 否则前端会把"请刷新"提示成"名称填错了"。
     *
     * `colorValue` 不传 = **清空**（null），不是"这一项不改"；`sortNo` 不传 = 0。
     * 刻意不碰 `itemCode`（码值是落库真值）与 `status`（启停是独立端点）。
     */
    @Transactional
    public DictDtos.DictItemView update(String dictType, String dictId,
                                        DictDtos.UpdateDictItemRequest request) {
        DictItemEntity item = requireItem(dictType, dictId);

        String itemLabel = requireValidItemLabel(request.itemLabel());
        Integer sortNo = resolveSortNo(request.sortNo());
        String colorValue = resolveColorValue(request.colorValue());

        item.setItemLabel(itemLabel);
        item.setSortNo(sortNo);
        item.setColorValue(colorValue);
        item.setUpdatedAt(LocalDateTime.now());
        repository.save(item);
        return DictDtos.DictItemView.of(item);
    }

    /** 启用（管理员，**幂等**）：已启用再调仍成功，不改状态以外的东西。 */
    @Transactional
    public DictDtos.DictItemView enable(String dictType, String dictId) {
        return setStatus(dictType, dictId, DictItemEntity.STATUS_ENABLED);
    }

    /**
     * 停用（管理员，**幂等**）。
     *
     * 停用后**立刻**从公开读消失（{@link DictService} 只出 `status = 1`），再启用立刻恢复；
     * 已经被别的数据引用的历史记录**不重写**——那由 {@code requireCode} 管"新写入"（§35.2）。
     */
    @Transactional
    public DictDtos.DictItemView disable(String dictType, String dictId) {
        return setStatus(dictType, dictId, DictItemEntity.STATUS_DISABLED);
    }

    private DictDtos.DictItemView setStatus(String dictType, String dictId, int status) {
        DictItemEntity item = requireItem(dictType, dictId);
        item.setStatus(status);
        item.setUpdatedAt(LocalDateTime.now());
        repository.save(item);
        return DictDtos.DictItemView.of(item);
    }

    // ---------- 校验 ----------

    /**
     * `dictType` 必须已在表里存在（**任意状态**都算）——不存在的类型报 `40000`（契约 §35.2）。
     *
     * 判据必须是"存在性"而不是"有启用项"：某类型所有项都被停用时，它仍是合法类型，
     * 管理员应当能继续往里加码值；反过来，不存在的类型不能借新增码值顺手造出来。
     */
    private void requireExistingType(String dictType) {
        if (dictType == null || dictType.isBlank() || !repository.existsByDictType(dictType)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "dictType 不存在：" + dictType);
        }
    }

    /**
     * 定位路径参数指向的字典项：`dictId` 不存在，或它属于**别的** `dictType` → `40421`。
     *
     * 跨类型也报"不存在"而不报 `40000`：路径里两个参数互相矛盾，等价于"这个路径指向的项不存在"
     * （契约 §35.3），也不提供"这个 dictId 在别的类型下存在"的探测通道。
     */
    private DictItemEntity requireItem(String dictType, String dictId) {
        return repository.findById(dictId)
                .filter(item -> dictType != null && dictType.equals(item.getDictType()))
                .orElseThrow(() -> new BizException(ErrorCode.DICT_ITEM_NOT_FOUND));
    }

    /** 不做 trim：契约给的是精确格式 `^[A-Z][A-Z0-9_]{0,63}$`，前后空格本身就是违反格式。 */
    private static String requireValidItemCode(String itemCode) {
        if (itemCode == null || !ITEM_CODE_PATTERN.matcher(itemCode).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "itemCode 必须匹配 ^[A-Z][A-Z0-9_]{0,63}$");
        }
        return itemCode;
    }

    /** 空白（含全空格）与超长都报 `40000`；**不做 trim 后落库**，保持调用方给的原文（与物品名称同一口径）。 */
    private static String requireValidItemLabel(String itemLabel) {
        if (itemLabel == null || itemLabel.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "itemLabel 必填");
        }
        if (itemLabel.length() > MAX_ITEM_LABEL_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "itemLabel 最长 " + MAX_ITEM_LABEL_LENGTH + " 字，当前 " + itemLabel.length() + " 字");
        }
        return itemLabel;
    }

    /** `sortNo` 缺省 0；越界报 `40000`。 */
    private static Integer resolveSortNo(Integer sortNo) {
        if (sortNo == null) {
            return DEFAULT_SORT_NO;
        }
        if (sortNo < MIN_SORT_NO || sortNo > MAX_SORT_NO) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "sortNo 必须在 " + MIN_SORT_NO + ".." + MAX_SORT_NO + " 之间");
        }
        return sortNo;
    }

    /** `colorValue` null = 不设颜色；非 null 必须匹配 `#RRGGBB`，否则 `40000`。 */
    private static String resolveColorValue(String colorValue) {
        if (colorValue == null) {
            return null;
        }
        if (!COLOR_VALUE_PATTERN.matcher(colorValue).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "colorValue 必须匹配 ^#[0-9A-Fa-f]{6}$");
        }
        return colorValue;
    }
}
