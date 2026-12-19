package com.flyfish.prd.mcp;

import com.flyfish.prd.building.BuildingDtos;
import com.flyfish.prd.building.BuildingService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * MCP 适配层：**建筑域**的读详情与改 / 管类工具（12 个）。
 *
 * ## 这一层刻意做得很薄
 *
 * 每个工具都是 {@link BuildingService} 既有方法的**一层包装**——权限判定、可见性、
 * 形状校验、状态机、授权有效性全都在 Service 里，这里一条都不重写。
 * 理由与 {@link McpTools} / {@link McpCreateTools} 相同：那套规则已经有整套测试盯着，
 * 在这里再实现一遍就是第二套真源，早晚漂移。
 *
 * 与 REST 的 {@code BuildingController} 一一对应，**调用顺序与返回类型照抄 Controller**：
 * - 详情 / 复制：`buildingService.detail(...)` 装配成 {@code BuildingDetailView}；
 * - 改 / 启停 / 转让 / 删除：`BuildingDtos.BuildingView.of(service 返回的实体)`；
 * - 授权 / 撤回 / 放弃：`BuildingDtos.BuildingShareView.of(service 返回的实体)`；
 * - 授权列表：`listShares(...).stream().map(BuildingShareView::of).toList()`；
 * - 可复制列表：`listCopyable(...)` 本身已返回 `CopyableBuildingView` 列表，原样序列化。
 * MCP 层**不定义新的响应形状**，客户端拿到的 JSON 就是 REST 的 `data`。
 *
 * ## 身份与权限：与 REST 同源，不在这里重写
 *
 * - 每个工具**第一行**都调 {@link #assertShopRole()}，与 {@link McpTools} 用的是同一句判据与同一段文案；
 * - 身份一律取 {@link CurrentUser#id()}，请求里没有 `ownerId` / `fromUserId` / `creatorId`；
 * - 归属与可见性（不可见 → 40408、看得见但不许写 → 40302、无授权复制 → 40304、
 *   有生效落位不能删 → 40907……）全部由 Service 抛出，这里**没有一处 try/catch**，
 *   让 {@link BizException} 直接冒到 MCP 层转成 `isError=true` 的可读结果。
 *
 * ## 注解口径
 *
 * - 只读查询（详情 / 授权列表 / 可复制列表）：`readOnlyHint = true, destructiveHint = false,
 *   idempotentHint = true, openWorldHint = false`；
 * - 复制：追加语义（每次生成一栋新建筑），`readOnlyHint = false, destructiveHint = false,
 *   idempotentHint = false`；
 * - 改 / 启停 / 转让 / 分享 / 撤回 / 放弃 / 删除：写既有记录，`readOnlyHint = false,
 *   destructiveHint = true`；幂等性按 Service 语义：
 *   - 启用 / 停用：把状态置为目标值，重复调用结果不变 → `idempotentHint = true`；
 *   - 撤回 / 放弃：把授权置为 `REVOKED`（Service 文档明写重复放弃幂等）→ `idempotentHint = true`；
 *   - 更新：同一份 patch 重复应用得到同一组字段值 → `idempotentHint = true`；
 *   - 分享：按 `(buildingId, toUserId)` upsert，重复授权同一人命中同一行 → `idempotentHint = true`；
 *   - 转让：只换 `owner_id`，第二次调用时原所有者已不是所有者（Service 会拒），且不可逆
 *     → `idempotentHint = false`；
 *   - 删除：删除后对所有人不可见，第二次调用是 40408 → `idempotentHint = false`。
 */
@Component
public class McpBuildingTools {

    private final BuildingService buildingService;
    private final ObjectMapper objectMapper;

    public McpBuildingTools(BuildingService buildingService, ObjectMapper objectMapper) {
        this.buildingService = buildingService;
        this.objectMapper = objectMapper;
    }

    // ---------- 读 ----------

    @McpTool(name = "get_building",
            description = "查看一栋建筑的详情（元信息 + 形状格子 cells）。"
                    + "可见范围与 REST 一致：所有者或被有效授权者可看；看不到（含已删除）返回 40408。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getBuilding(
            @McpToolParam(description = "建筑ID", required = true) String buildingId) {
        assertShopRole();
        BuildingDtos.BuildingDetailView view =
                buildingService.detail(buildingService.requireVisibleBy(buildingId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "list_copyable_buildings",
            description = "列出**被授权给我复制**的建筑（含 shareId，可直接用于 copy_building / abandon_building_share）。"
                    + "不需要参数。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listCopyableBuildings() {
        assertShopRole();
        return toJson(buildingService.listCopyable(CurrentUser.id()));
    }

    @McpTool(name = "list_building_shares",
            description = "列出某栋建筑的复制授权记录（含 shareId）。只有建筑所有者能看；"
                    + "看得见但不是所有者返回 40302，不可见返回 40408。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listBuildingShares(
            @McpToolParam(description = "建筑ID", required = true) String buildingId) {
        assertShopRole();
        List<BuildingDtos.BuildingShareView> views =
                buildingService.listShares(buildingId, CurrentUser.id()).stream()
                        .map(BuildingDtos.BuildingShareView::of)
                        .toList();
        return toJson(views);
    }

    // ---------- 改（形状不可改）----------

    @McpTool(name = "update_building",
            description = "修改自己名下建筑的名称 / 说明 / 是否可摧毁（形状不可改，入参里没有 cells）。"
                    + "三项都可选：不传 = 不改这一项；buildingName 空白视为不改名。"
                    + "destructible 只接受 0（不可摧毁）/ 1（可摧毁）。返回建筑元信息视图（不含形状）。"
                    + "只有所有者能改；看得见但不是所有者返回 40302，不可见返回 40408。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateBuilding(McpBuildingInputs.UpdateBuildingInput input) {
        assertShopRole();
        BuildingDtos.UpdateBuildingRequest request = new BuildingDtos.UpdateBuildingRequest(
                input.buildingName(), input.buildingDesc(), input.destructible());
        BuildingDtos.BuildingView view = BuildingDtos.BuildingView.of(
                buildingService.update(input.buildingId(), CurrentUser.id(), request));
        return toJson(view);
    }

    // ---------- 启停 ----------

    @McpTool(name = "enable_building",
            description = "启用自己名下的一栋建筑（状态置为 ENABLED）。返回建筑元信息视图。"
                    + "只有所有者能操作；看得见但不是所有者返回 40302，不可见返回 40408。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String enableBuilding(
            @McpToolParam(description = "建筑ID", required = true) String buildingId) {
        assertShopRole();
        BuildingDtos.BuildingView view = BuildingDtos.BuildingView.of(
                buildingService.enable(buildingId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "disable_building",
            description = "停用自己名下的一栋建筑（状态置为 DISABLED）；停用的建筑不能被摆放（40902）。"
                    + "返回建筑元信息视图。只有所有者能操作；看得见但不是所有者返回 40302，不可见返回 40408。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String disableBuilding(
            @McpToolParam(description = "建筑ID", required = true) String buildingId) {
        assertShopRole();
        BuildingDtos.BuildingView view = BuildingDtos.BuildingView.of(
                buildingService.disable(buildingId, CurrentUser.id()));
        return toJson(view);
    }

    // ---------- 转让 ----------

    @McpTool(name = "transfer_building",
            description = "把自己名下的建筑转让给另一位店家（只更换所有者，不影响地图上已经落位的实例）。"
                    + "接收方必须是店家账号（不存在 40400、不是店家 40000）；原有的复制授权会一并作废。"
                    + "转让不可逆，返回建筑元信息视图（ownerId 已是接收方）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String transferBuilding(
            @McpToolParam(description = "要转让的建筑ID（必须是当前身份所有的建筑）", required = true)
            String buildingId,
            @McpToolParam(description = "接收方用户ID（必须是店家账号）", required = true) String toUserId) {
        assertShopRole();
        BuildingDtos.BuildingView view = BuildingDtos.BuildingView.of(
                buildingService.transfer(buildingId, CurrentUser.id(), toUserId));
        return toJson(view);
    }

    // ---------- 授权 ----------

    @McpTool(name = "share_building",
            description = "把自己名下的建筑授权给某位店家复制（持久授权、单向、即刻生效；同一接收方重复授权为 upsert）。"
                    + "不能授权给自己（40000）；接收方不存在 40400、不是店家 40000。"
                    + "返回授权记录视图（含 shareId）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String shareBuilding(
            @McpToolParam(description = "要授权的建筑ID（必须是当前身份所有的建筑）", required = true)
            String buildingId,
            @McpToolParam(description = "被授权复制方的用户ID（必须是店家账号，且不能是本人）",
                    required = true) String toUserId) {
        assertShopRole();
        BuildingDtos.BuildingShareView view = BuildingDtos.BuildingShareView.of(
                buildingService.share(buildingId, CurrentUser.id(), toUserId));
        return toJson(view);
    }

    @McpTool(name = "revoke_building_share",
            description = "作为建筑所有者，撤回自己给出的一条复制授权（状态置为 REVOKED；撤回后对方不能再复制，40304）。"
                    + "授权记录不存在或不属于该建筑返回 40404；只有所有者能撤回。返回授权记录视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String revokeBuildingShare(
            @McpToolParam(description = "建筑ID（必须是当前身份所有的建筑）", required = true)
            String buildingId,
            @McpToolParam(description = "要撤回的授权记录ID（可通过 list_building_shares 或 list_copyable_buildings 拿到）",
                    required = true) String shareId) {
        assertShopRole();
        BuildingDtos.BuildingShareView view = BuildingDtos.BuildingShareView.of(
                buildingService.revoke(buildingId, shareId, CurrentUser.id()));
        return toJson(view);
    }

    @McpTool(name = "abandon_building_share",
            description = "作为被授权者，放弃别人授权给我的一条复制授权（状态置为 REVOKED，与作者撤回落到同一状态）。"
                    + "只有被授权者本人能放弃（别人 40302 / 40408）；重复放弃幂等；"
                    + "不影响已经复制出来的副本。授权记录不存在或不属于该建筑返回 40404。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String abandonBuildingShare(
            @McpToolParam(description = "授权记录所属的建筑ID", required = true) String buildingId,
            @McpToolParam(description = "要放弃的授权记录ID（可先从 list_copyable_buildings 拿到 shareId）",
                    required = true) String shareId) {
        assertShopRole();
        BuildingDtos.BuildingShareView view = BuildingDtos.BuildingShareView.of(
                buildingService.abandon(buildingId, shareId, CurrentUser.id()));
        return toJson(view);
    }

    // ---------- 复制 ----------

    @McpTool(name = "copy_building",
            description = "把**别人授权给我复制**的建筑复制成自己名下的一栋新建筑（独立副本：新 buildingId、"
                    + "ownerId = 当前身份、状态启用、不记来源）。须有有效授权：无授权或不可见 40408；"
                    + "所有者自己复制自己的建筑 40304。每次调用都新建一栋，不幂等。"
                    + "返回新建筑的详情（含新 buildingId 与逐格 cells）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String copyBuilding(
            @McpToolParam(description = "被授权复制的源建筑ID", required = true) String buildingId) {
        assertShopRole();
        BuildingDtos.BuildingDetailView view =
                buildingService.detail(buildingService.copy(buildingId, CurrentUser.id()));
        return toJson(view);
    }

    // ---------- 删除 ----------

    @McpTool(name = "delete_building",
            description = "删除自己名下的一栋建筑：状态置为 DELETED（不是物理删行），删除后对所有人不可见、"
                    + "不能再摆放 / 授权 / 复制，仍有效的授权一并作废。"
                    + "若该建筑在任何地图上还有生效落位（完好 / 已摧毁）则拒绝（40907），"
                    + "需先撤下那些落位。返回建筑元信息视图（status = DELETED）。"
                    + "只有所有者能删；看得见但不是所有者返回 40302，不可见返回 40408。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String deleteBuilding(
            @McpToolParam(description = "要删除的建筑ID（必须是当前身份所有的建筑）", required = true)
            String buildingId) {
        assertShopRole();
        BuildingDtos.BuildingView view = BuildingDtos.BuildingView.of(
                buildingService.delete(buildingId, CurrentUser.id()));
        return toJson(view);
    }

    // ---------- 权限闸门 / 序列化 ----------

    /**
     * **MCP 的权限闸门**，与 {@link McpTools#assertShopRole()} 同一句判据、同一段文案。
     *
     * 角色取自 {@link CurrentUser#isShop()}——就是调用者在 `/mcp` 上出示的那张令牌，
     * 没有另造一套鉴权上下文；「管理员算店家」这条口径也在 `isShop()` 里。
     * 抛业务异常而不是返回空结果，MCP 会把它变成 `isError=true` + 这句可读文本。
     */
    private void assertShopRole() {
        if (!CurrentUser.isShop()) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "没有权限（" + ErrorCode.FORBIDDEN.code() + "）：MCP 工具与 REST 同源，"
                            + "只对店家/管理员开放");
        }
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}
