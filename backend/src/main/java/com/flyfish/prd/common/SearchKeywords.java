package com.flyfish.prd.common;

/**
 * 关键词过滤的唯一实现（批次 146 / D150）。
 *
 * <p>三个读端点（行动流水 {@code GET /actions}、对话 {@code GET /dialogues}、
 * 角色事件 {@code GET /events}）都接受可选的 {@code keyword}，规则完全相同：
 * <b>trim 后为空表示不过滤；超过 {@value #MAX_LENGTH} 字 → {@code 40000}</b>。
 *
 * <p>为什么单独成类：这三处若各写一遍 {@code length()} 判断与 {@code %...%} 拼装，
 * 上限迟早会改岔（改的人不会知道另外两处在哪）。这里给出一份，三个端点共用。
 * 注意它<b>只负责把字符串变成 LIKE 匹配串</b>，大小写归一与转义由调用方 SQL 的
 * {@code lower(...) like ?} 承担——本项目全库统一如此，不引入数据库方言差异。
 */
public final class SearchKeywords {

    /** 关键词上限：超过它不可能是想匹配的内容（最长的可筛选列是 say_text / effect_text，500 字），
     *  200 足够覆盖"半句话"且能挡住粘贴整段文本的误操作。 */
    public static final int MAX_LENGTH = 200;

    private SearchKeywords() {
    }

    /**
     * 关键词 → {@code lower(...) like} 的匹配串（已小写、已加两侧 {@code %}）。
     *
     * @return {@code null} = 不过滤（{@code null} / 空串 / 全空白）
     * @throws BizException {@code 40000}——trim 后超过 {@value #MAX_LENGTH} 字
     */
    public static String likeOrNull(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String trimmed = keyword.trim();
        if (trimmed.length() > MAX_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "keyword trim 后不得超过 " + MAX_LENGTH + " 字，收到 " + trimmed.length() + " 字");
        }
        return "%" + trimmed.toLowerCase() + "%";
    }
}
