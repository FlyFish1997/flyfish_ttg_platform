package com.flyfish.prd.mcp;

import org.springframework.ai.mcp.annotation.McpToolParam;

/**
 * MCP **价格表 / 图片上传**工具的专用入参形状。
 *
 * 与 {@link McpToolInputs} 同一条理由：Spring AI 生成工具入参 schema 时，
 * 字段的 `required` 先问 {@link McpToolParam#required()}，annotation 不在就回落成"必填"。
 * 所以这里给每个工具单独写一份 record，**逐个组件标 {@code required}**，不直接复用业务 DTO。
 *
 * 约束与 {@link McpToolInputs} 一致：
 *
 * - 数值一律用包装类型（`Integer`），`null` 原样交给 Service 判，不在这里补默认值；
 * - 不含身份字段（`operatorId` / `admin` 等）——身份只来自令牌（`CurrentUser`）；
 * - record 只负责「形状 + 必填标注」，不含任何业务规则；权限、归属、价格范围、
 *   物品/货币校验与图片校验全部由既有 Service 负责（映射见 {@link McpPriceAssetTools}）。
 */
public final class McpPriceAssetInputs {

    private McpPriceAssetInputs() {
    }

    /**
     * `set_shop_price` 的入参：设价 / 改价（upsert，覆盖旧价）。
     *
     * `shopId` 可空：不传 / 空白 = 当前登录店家自己的店；
     * 管理员代定价时必须传目标 SHOP 用户 id（目标非 SHOP / 不存在 / 店家改别家店，
     * 全部由 {@code ItemPriceService} 按既有判序拒绝）。
     *
     * `itemId` / `currencyItemId` / `price` 标为必填；其中 `price` 的类型与范围
     * （Integer、1..999999）仍交给 Service 判，这里不重复实现第二套校验。
     */
    public record SetShopPriceInput(
            @McpToolParam(description = "目标店家账号的用户ID（可选）。不传或空白 = 当前登录店家自己的店；"
                    + "管理员代定价时必须传目标 SHOP 用户 id（可先用 list_pricing_shops 拿名单）。"
                    + "店家传别家店 id 会被拒绝（40302）。", required = false)
            String shopId,
            @McpToolParam(description = "要定价的物品ID（必填）。物品必须存在且处于启用状态"
                    + "（可先用 list_items 拿 itemId）。", required = true)
            String itemId,
            @McpToolParam(description = "计价货币的物品ID（必填）。必须是存在、启用且 is_currency = 1 的货币物品。",
                    required = true)
            String currencyItemId,
            @McpToolParam(description = "单价（必填，整数 1..999999）。同一店家同一（物品, 货币）只有一行，"
                    + "已存在则覆盖旧价，改价无历史版本。", required = true)
            Integer price) {
    }

    /**
     * `upload_image` 的入参：图片原始字节以 Base64 文本传入。
     *
     * 不做文件路径读取——只解码 `contentBase64`，因此请求方只能上传自己显式提供的内容。
     * MIME 类型按 `fileName` 的扩展名判定（png / jpg / jpeg / webp），与 REST multipart
     * 上传时浏览器给出的 Content-Type 口径对应；校验顺序、错误文案、落盘全部交给
     * {@code AssetStorage.store(MultipartFile)}。
     */
    public record UploadImageInput(
            @McpToolParam(description = "原始文件名（必填，如 \"cover.png\"）。用于判定图片 MIME 类型："
                    + "支持 .png / .jpg / .jpeg / .webp（大小写不敏感）；其它扩展名会被拒绝。",
                    required = true)
            String fileName,
            @McpToolParam(description = "图片字节的 Base64 文本（必填）。可带 data:image/png;base64, 这类"
                    + " data URL 前缀（会自动剥离）。支持 PNG / JPEG / WebP，解码后字节数须 ≤ 2MB 且非空。"
                    + "成功返回 {url}，可直接作为图片地址使用。", required = true)
            String contentBase64) {
    }
}
