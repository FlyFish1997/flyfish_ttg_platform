package com.flyfish.prd.shopgroup;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 店家分组（`T_SHOP_GROUP`，批次 22，契约 §29）。**全局库**：管理员维护，注册页匿名可读。
 *
 * 权限不在本类：写入口的「仅管理员」由 {@code ShopGroupController} 的 {@code @PreAuthorize} 判；
 * 匿名可读由 {@code SecurityConfig} 的 `permitAll` 放行（这是全站第 4 条匿名路径，特意写出来）。
 * 本类只做**字段、状态与名称唯一**的规则。
 *
 * ## 字段约束（§29.3，顺序本身是判据）
 *
 * 1. `groupName` 必填（`null` / 空白 → `40000`）、≤ 200；
 * 2. 新建 / 改名同名 → `40924`（**停用组也占名**：组名唯一索引不看状态）；
 * 3. 状态只走 `enable` / `disable`（**幂等**：重复调用仍 200）；
 * 4. 不存在 → `40419`（与通用 `40400` 分开：这是分组维护接口自己的「找不到这一行」）。
 *
 * ## 给别的模块用的入口（校验第 42 条落点）
 *
 * {@link #requireEnabledGroup(String)} 是「注册 / 建店家 / 改组时组必须存在且启用」的**唯一判定**——
 * `UserService` 只调它，不在自己的方法里再写一套「查存在 + 查状态」。
 *
 * ⚠️ **编号说明**：契约 §29.5 把这条写作「第 40 条」，但 `docs/表设计总览.md` 的清单在
 * 批次 17 / 18 已经先补了 40 / 41 两条——按清单实际序号，本批是 **42 / 43**（清单是正本，
 * 见它的「应用层校验清单」脚注）。代码注释统一用清单序号。
 */
@Service
public class ShopGroupService {

    /** 名称上限：契约 §29.2 的 `group_name varchar(200)`。 */
    private static final int MAX_NAME_LENGTH = 200;

    /** 公开列表的 keyword 上限：契约 §29.3「模糊匹配组名（≤ 20 字）」。 */
    private static final int MAX_PUBLIC_KEYWORD_LENGTH = 20;

    /** 公开列表一次最多给 50 条：契约 §29.3「不分页、最多 50 条」。 */
    private static final int MAX_PUBLIC_RESULTS = 50;

    private final ShopGroupRepository repository;

    public ShopGroupService(ShopGroupRepository repository) {
        this.repository = repository;
    }

    // ---------- 读 ----------

    /**
     * 公开列表（**匿名**可达，契约 §29.3）：**只出启用项**，`keyword` 模糊匹配组名。
     *
     * `keyword` 超过 20 字 → `40000`：契约写了上限，就不能静默截断——截断会让调用方以为
     * "按整串搜过了"。空 / 缺省 = 不过滤（注册页首屏就是全量启用组）。
     */
    @Transactional(readOnly = true)
    public List<ShopGroupDtos.ShopGroupPublicView> listEnabled(String keyword) {
        String kw = validatePublicKeyword(keyword);
        return repository.findByStatusOrderByCreatedAtAscGroupIdAsc(ShopGroupStatuses.ENABLED).stream()
                .filter(group -> matchesKeyword(group, kw))
                .limit(MAX_PUBLIC_RESULTS)
                .map(ShopGroupDtos.ShopGroupPublicView::of)
                .toList();
    }

    /** 管理员列表（契约 §29.3）：**含停用项**，`keyword` 同样模糊匹配组名。 */
    @Transactional(readOnly = true)
    public List<ShopGroupDtos.ShopGroupView> listAll(String keyword) {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        return repository.findAllByOrderByCreatedAtDescGroupIdAsc().stream()
                .filter(group -> matchesKeyword(group, kw))
                .map(ShopGroupDtos.ShopGroupView::of)
                .toList();
    }

    // ---------- 写 ----------

    /** 新建分组（管理员）：名称必填 → 长度 → 重名（`40924`）；新分组一律**启用**起步。 */
    @Transactional
    public ShopGroupDtos.ShopGroupView create(ShopGroupDtos.SaveShopGroupRequest request) {
        String groupName = validateName(request.groupName());
        requireNameFree(groupName, null);
        LocalDateTime now = LocalDateTime.now();

        ShopGroupEntity group = ShopGroupEntity.create(UserService.newId(), now);
        group.setGroupName(groupName);
        // 新分组从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        group.setStatus(ShopGroupStatuses.ENABLED);
        repository.save(group);

        return ShopGroupDtos.ShopGroupView.of(group);
    }

    /**
     * 改名（管理员）：不存在 → `40419`；空 / 超长 → `40000`；与**别的组**重名 → `40924`。
     *
     * 改成自己原来的名字是**允许**的（`requireNameFree` 把「自己」排除在外）——
     * 否则前端一次无改动的「保存」会莫名其妙报重名。
     */
    @Transactional
    public ShopGroupDtos.ShopGroupView rename(String groupId, ShopGroupDtos.SaveShopGroupRequest request) {
        ShopGroupEntity group = requireGroup(groupId);
        String groupName = validateName(request.groupName());
        requireNameFree(groupName, groupId);

        group.setGroupName(groupName);
        group.setUpdatedAt(LocalDateTime.now());
        repository.save(group);
        return ShopGroupDtos.ShopGroupView.of(group);
    }

    /** 启用（管理员，**幂等**）：已启用再调仍 200。 */
    @Transactional
    public ShopGroupDtos.ShopGroupView enable(String groupId) {
        return setStatus(groupId, ShopGroupStatuses.ENABLED);
    }

    /** 停用（管理员，**幂等**）：停用 = 注册 / 建店家下拉里不再出现，不是删除（约定 2）。 */
    @Transactional
    public ShopGroupDtos.ShopGroupView disable(String groupId) {
        return setStatus(groupId, ShopGroupStatuses.DISABLED);
    }

    private ShopGroupDtos.ShopGroupView setStatus(String groupId, String status) {
        ShopGroupEntity group = requireGroup(groupId);
        group.setStatus(status);
        group.setUpdatedAt(LocalDateTime.now());
        repository.save(group);
        return ShopGroupDtos.ShopGroupView.of(group);
    }

    // ---------- 给别的模块用的入口 ----------

    /** 取分组，不存在 → `40419`。 */
    @Transactional(readOnly = true)
    public ShopGroupEntity requireGroup(String groupId) {
        return repository.findById(groupId)
                .orElseThrow(() -> new BizException(ErrorCode.SHOP_GROUP_NOT_FOUND));
    }

    /**
     * **应用层校验第 42 条的唯一落点**：注册 / 建店家 / 改组时，组必须存在**且启用**。
     *
     * 不存在 → `40419`；已停用 → `40902`（停用组不能再被选，与「当前状态不允许这个操作」同义）。
     */
    @Transactional(readOnly = true)
    public ShopGroupEntity requireEnabledGroup(String groupId) {
        ShopGroupEntity group = requireGroup(groupId);
        if (!ShopGroupStatuses.ENABLED.equals(group.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED, "该店家分组已停用");
        }
        return group;
    }

    /** 演示数据按名幂等地拿默认组（`DemoDataSeeder` 用；不存在时返回 `null`）。 */
    @Transactional(readOnly = true)
    public ShopGroupEntity findByName(String groupName) {
        return repository.findByGroupName(groupName).orElse(null);
    }

    /** 批量取组名（管理员账号列表要把 `group_id` 渲染成组名）。 */
    @Transactional(readOnly = true)
    public Map<String, String> namesByIds(Collection<String> groupIds) {
        Map<String, String> names = new LinkedHashMap<>();
        if (groupIds == null || groupIds.isEmpty()) {
            return names;
        }
        for (ShopGroupEntity group : repository.findAllById(groupIds)) {
            names.put(group.getGroupId(), group.getGroupName());
        }
        return names;
    }

    // ---------- 校验 ----------

    private String validateName(String groupName) {
        if (groupName == null || groupName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "groupName 必填");
        }
        if (groupName.length() > MAX_NAME_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "groupName 最长 " + MAX_NAME_LENGTH + " 字，当前 " + groupName.length() + " 字");
        }
        return groupName;
    }

    /** 组名判重；`selfId` 是「改名时排除自己」（新建传 `null`）。 */
    private void requireNameFree(String groupName, String selfId) {
        repository.findByGroupName(groupName)
                .filter(existing -> !existing.getGroupId().equals(selfId))
                .ifPresent(existing -> {
                    throw new BizException(ErrorCode.SHOP_GROUP_NAME_TAKEN);
                });
    }

    private String validatePublicKeyword(String keyword) {
        if (keyword == null) {
            return "";
        }
        String kw = keyword.trim();
        if (kw.length() > MAX_PUBLIC_KEYWORD_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "keyword 最长 " + MAX_PUBLIC_KEYWORD_LENGTH + " 字，当前 " + kw.length() + " 字");
        }
        return kw.toLowerCase(Locale.ROOT);
    }

    private static boolean matchesKeyword(ShopGroupEntity group, String lowerCaseKeyword) {
        return lowerCaseKeyword.isEmpty()
                || (group.getGroupName() != null
                && group.getGroupName().toLowerCase(Locale.ROOT).contains(lowerCaseKeyword));
    }
}
