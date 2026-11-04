package com.flyfish.prd.buff;

/**
 * 增减益启用状态码值（字典 {@code ENABLE_STATUS} 的取值；批次 71 / D74）。
 *
 * 只列本项目**新增代码**会用到的两项，不重复定义整张字典：字典项由 `tools/schema/seeds/dict.json`
 * 播种、由基础数据维护页维护，这里只是一个让 `"ENABLED"` 不散落在各处的常量入口。
 */
public final class BuffStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private BuffStatuses() {
    }
}
