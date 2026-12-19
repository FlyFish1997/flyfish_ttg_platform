package com.flyfish.prd.persona;

/**
 * 人格状态码值，对应字典 {@code PERSONA_STATUS}。
 */
public final class PersonaStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";
    /** 软删除：行保留留痕，但列表 / 详情 / 启停都不再可见或可用。 */
    public static final String DELETED = "DELETED";

    private PersonaStatuses() {
    }
}
