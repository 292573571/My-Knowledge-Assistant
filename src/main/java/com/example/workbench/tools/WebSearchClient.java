package com.example.workbench.tools;

import java.util.List;

/**
 * 联网搜索客户端的统一契约。
 *
 * <p>实现方必须做到「失败不抛异常」：任何网络错误、非 200 响应、解析失败一律返回空列表，
 * 由 {@link WebSearchService} 据此切换到下一个备源。</p>
 */
public interface WebSearchClient {

    /** 供 {@code workbench.rag.web-search.provider-order} 排序用的小写标识。 */
    String name();

    boolean isConfigured();

    /**
     * 带时间范围的检索。
     *
     * @param query     检索词
     * @param freshness 时间范围；实现方不支持时可按自身默认处理
     */
    List<WebSearchResult> search(String query, SearchFreshness freshness);

    /** 默认时间范围的检索（近一周），供不关心时效的调用方使用。 */
    default List<WebSearchResult> search(String query) {
        return search(query, SearchFreshness.WEEK);
    }
}
