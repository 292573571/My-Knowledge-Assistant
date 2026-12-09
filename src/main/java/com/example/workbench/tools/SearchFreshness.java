package com.example.workbench.tools;

/**
 * 联网搜索的时间范围。
 *
 * <p>此前博查固定传 {@code freshness=noLimit}、Tavily 不传 {@code days}，等于完全不按时间过滤，
 * 搜索结果可能来自几个月前，模型据此作答就会出现「内容滞后」。这里把时间窗口显式化，
 * 由调用方按问题时效性选择。</p>
 *
 * <p>{@link #code()} 用于博查（{@code noLimit/oneDay/oneWeek/oneMonth/oneYear}），
 * {@link #days()} 用于 Tavily（{@code days} 参数，0 表示不限制）。</p>
 */
public enum SearchFreshness {

    /** 近一天：明确问「今天/刚刚/实时」时使用。 */
    DAY("oneDay", 1),
    /** 近一周：默认的时效窗口，兼顾新鲜度与召回量。 */
    WEEK("oneWeek", 7),
    /** 近一月：一周内无结果时放宽，或问题只要求「最新」但不强调当天。 */
    MONTH("oneMonth", 30),
    /** 近一年。 */
    YEAR("oneYear", 365),
    /** 不限制时间（兼容旧行为，仅作兜底）。 */
    NONE("noLimit", 0);

    private final String code;
    private final int days;

    SearchFreshness(String code, int days) {
        this.code = code;
        this.days = days;
    }

    public String code() {
        return code;
    }

    public int days() {
        return days;
    }
}
