package com.flyfish.prd.asset;

/**
 * 资源模块的传输对象（批次 63，契约 §1.2）。
 *
 * 只有一个出参：上传成功后的**对外 URL**。刻意**不回** `fileId` / `size` / 原始文件名：
 * 前端需要的只有"这个图现在能用哪个地址画出来"，多回的东西迟早有人依赖上，
 * 而它们都不是本模块承诺的稳定形状。
 */
public final class AssetDtos {

    private AssetDtos() {
    }

    /** `POST /api/assets/images` 的成功响应体（契约 §1.2：`{ "url": "/api/assets/uploads/<fileId>" }`）。 */
    public record UploadedAssetView(String url) {
    }
}
