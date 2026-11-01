package com.flyfish.prd.asset;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 资源（图片）配置（批次 63，契约 §1.2 末段）。
 *
 * 目前只有一个配置项：**上传图落盘目录**。为什么走配置项而不是写死常量：
 * 后端的工作目录在开发 / 测试 / 部署三种场景下不同（`mvn test` 跑在 `backend/`，
 * 测试库在 `target/it-db/`），写死一个相对路径就会让"同一个文件写到哪"随启动位置漂移。
 *
 * 目录**不在启动时创建**（契约 §1.2 末段）：只有真的发生一次上传才 `Files.createDirectories`。
 * 否则每次启动都会在磁盘上留一个空目录，测试里还会因为路径不同而留下垃圾。
 */
@Component
@ConfigurationProperties(prefix = "app.assets")
public class AssetsProperties {

    /** 上传图的落盘目录。默认 `./data/uploads`（相对后端工作目录，已被 `.gitignore` 的 `backend/data/` 覆盖）。 */
    private String uploadDir = "./data/uploads";

    public String getUploadDir() {
        // 配置成空串按默认值读：`APP_ASSETS_UPLOAD_DIR=` 这种"设了但没给值"的情况不该让上传直接炸
        return uploadDir == null || uploadDir.isBlank() ? "./data/uploads" : uploadDir;
    }

    public void setUploadDir(String uploadDir) {
        this.uploadDir = uploadDir;
    }
}
