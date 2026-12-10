package com.example.workbench.tools;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 判断一个用户问题是否需要外部最新信息，以及该用多大时间窗。
 *
 * <p>RAG 聊天链路和教学模式共用这一份判定，避免两处规则漂移。
 * 判定只依赖问题文本本身，不做任何 IO。</p>
 */
public final class WebSearchNeedResolver {

    /**
     * 三组双向组合，任意一组命中即需要联网：
     * 时间词 × 强时效主题词（最新股价）、时间词 × 评价诉求（最近怎么样）、
     * 强时效主题词 × 评价诉求（财报怎么看）。单独出现「分析一下」不会触发。
     */
    private static final String TIME_TERM =
            "(?:今天|今日|实时|最新|当前|现在|目前|刚刚|最近|近期|这两天|这几天|本周|这周|本月|今年)";
    private static final String TOPIC_TERM =
            "(?:新闻|热点|要闻|资讯|动态|消息|公告|股价|行情|大盘|指数|基金|财报|业绩"
                    + "|政策|价格|汇率|金价|油价|走势|涨跌|市值|估值|股票|个股|板块|新股|IPO)";
    private static final String JUDGEMENT_TERM =
            "(?:怎么样|如何看|怎么看|怎样看|值不值|值得买|值得关注|能不能买|能不能卖"
                    + "|该不该买|该不该卖|前景|趋势|分析一下|分析下|帮我分析|点评|评价|看法|建议关注)";
    private static final Pattern NEEDS_FRESH_INFO = Pattern.compile(
            TIME_TERM + ".{0,16}" + TOPIC_TERM
                    + "|" + TOPIC_TERM + ".{0,16}" + TIME_TERM
                    + "|" + TIME_TERM + ".{0,16}" + JUDGEMENT_TERM
                    + "|" + JUDGEMENT_TERM + ".{0,16}" + TIME_TERM
                    + "|" + TOPIC_TERM + ".{0,16}" + JUDGEMENT_TERM
                    + "|" + JUDGEMENT_TERM + ".{0,20}" + TOPIC_TERM);

    /**
     * 明确指向本地文档/本地代码的问题不让时效词带去联网。
     * 这里只能是明确的技术/文档指向；「类/方法/配置」这类泛词会误伤「政策类新闻」等问题。
     */
    private static final Pattern LOCAL_DOC_CUE = Pattern.compile(
            "(?:文档|资料|知识库|文件|附件|PDF|pdf|这份|那份|该文档|上面的|前面的|刚才的|课件|笔记"
                    + "|代码|函数|接口|SQL|sql|报错|异常堆栈|日志|脚本|配置文件)");

    /**
     * 无实义的追问/指代：本身不带任何实体或时效信息，无法据此判定或搜索。
     * 与 RagService 的追问改写词表保持同类语义；只在当前问题本身不触发联网时才考虑借用历史。
     */
    private static final Pattern FOLLOW_UP = Pattern.compile(
            "^(?:还有(?:吗|呢|啥|没有|别的|其它|其他)?|然后呢|再说说?|再讲讲?|接着说|继续说?"
                    + "|详细(?:点|说说|讲讲)?|展开(?:说说|讲讲)?|细说|具体来说|怎么说|此|其"
                    + "|它|这个|那个|这支|这只|这家|该股|该股票|该公司|上一[个条点]|刚才那个)$");

    private WebSearchNeedResolver() {
    }

    public static boolean needsFreshWebInfo(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        String normalized = question.strip();
        if (LOCAL_DOC_CUE.matcher(normalized).find()) {
            return false;
        }
        return NEEDS_FRESH_INFO.matcher(normalized).find();
    }

    /**
     * 解析用于联网判定与搜索的有效问题，供教学模式追问使用（RAG 侧已有自己的 standaloneQuestion 链路）。
     *
     * <p>规则：当前问题本身就需要联网时原样返回；否则若它是无实义的纯追问（如「还有吗」「然后呢」「这支股票」），
     * 就从最近的若干条历史用户问题里，取最近一条真正含时效信息的问题作为搜索词——借不到就返回原问题，
     * 保持"不联网"。这样既让"追问上一轮的时效问题"能自动联网，又不会把本地问题或无关追问带去联网。</p>
     *
     * @param question          本轮用户问题
     * @param previousQuestions 最近的用户提问，按时间从新到旧
     * @return 用于判定与搜索的有效问题
     */
    public static String effectiveQuestion(String question, List<String> previousQuestions) {
        if (needsFreshWebInfo(question)) {
            return question;
        }
        if (question == null || !FOLLOW_UP.matcher(question.strip()).matches()) {
            return question;
        }
        if (previousQuestions != null) {
            for (String previous : previousQuestions) {
                if (needsFreshWebInfo(previous)) {
                    return previous;
                }
            }
        }
        return question;
    }

    /** 问「今天/刚刚/实时」取近一天，其余「最新」类问题取近一周；过窄无结果时由搜索服务自行放宽。 */
    public static SearchFreshness freshnessFor(String question) {
        String normalized = question == null ? "" : question;
        boolean today = normalized.contains("今天") || normalized.contains("今日")
                || normalized.contains("刚刚") || normalized.contains("实时")
                || normalized.contains("现在") || normalized.contains("目前");
        return today ? SearchFreshness.DAY : SearchFreshness.WEEK;
    }
}
