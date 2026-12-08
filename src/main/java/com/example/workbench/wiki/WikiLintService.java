package com.example.workbench.wiki;

import com.example.workbench.kg.KnowledgeGraphService;
import com.example.workbench.workspace.WorkspaceService;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * LLM Wiki 的 Lint（知识体检）：扫描一个空间内所有 wiki 页，报告四类问题——
 * 断链（[[链接]] 指向不存在的页面）、孤立页（无任何邻接）、过时（源文档已更新）、
 * 矛盾（同主题结论冲突，交给 LLM 判断）。
 *
 * <p>设计纪律：
 * <ul>
 *   <li>断链/孤立/过时用确定性规则，零 token；只有矛盾走一次 LLM，上下文封顶。</li>
 *   <li>只报告不修改——绝不替用户改页面内容，与运维 agent「确认后执行」同款安全流。</li>
 *   <li>权限：调用方需先通过 {@link WorkspaceService#access} 校验，本服务只按 workspaceId 扫描。</li>
 * </ul>
 */
@Service
public class WikiLintService {

    private static final Logger log = LoggerFactory.getLogger(WikiLintService.class);
    private static final Pattern WIKI_LINK_PATTERN = Pattern.compile("\\[\\[([^\\]|]+)(?:\\|[^\\]]*)?\\]\\]");
    private static final int MAX_LLM_CONTEXT_CHARS = 8000;
    private static final int MAX_TITLE_SUMMARY_CHARS = 400;
    /** 源文档 ingestedAt 比 wiki 页 updatedAt 新超过此阈值才算过时，避免同批次微小时间差误报。 */
    private static final Duration STALE_THRESHOLD = Duration.ofMinutes(2);

    public record Issue(String type, String pageId, String pageTitle, String detail, String relatedPageId) { }
    public record LintReport(String workspaceId, Instant generatedAt, int pageCount,
                             List<Issue> issues, Map<String, Integer> counts, boolean llmAvailable) { }

    private final WikiPageRepository wikiPageRepository;
    private final KnowledgeGraphService graphService;
    private final EntityManager entityManager;
    private final ObjectProvider<ChatClient> chatClientProvider;

    public WikiLintService(WikiPageRepository wikiPageRepository,
                           KnowledgeGraphService graphService,
                           EntityManager entityManager,
                           ObjectProvider<ChatClient> chatClientProvider) {
        this.wikiPageRepository = wikiPageRepository;
        this.graphService = graphService;
        this.entityManager = entityManager;
        this.chatClientProvider = chatClientProvider;
    }

    /** 扫描一个空间，返回体检报告。只读，不做任何修改。 */
    public LintReport lint(String workspaceId) {
        List<WikiPageEntity> pages = wikiPageRepository.findByWorkspaceIdOrderByTitleAsc(workspaceId);
        Map<String, String> titleToId = new LinkedHashMap<>();
        for (WikiPageEntity page : pages) {
            titleToId.put(page.getTitle().toLowerCase(Locale.ROOT), page.getId());
            if (page.getSlug() != null && !page.getSlug().isBlank()) {
                titleToId.putIfAbsent(page.getSlug().toLowerCase(Locale.ROOT), page.getId());
            }
        }

        List<Issue> issues = new ArrayList<>();
        issues.addAll(detectBrokenLinks(pages, titleToId));
        issues.addAll(detectOrphanPages(pages, workspaceId));
        issues.addAll(detectStalePages(pages));

        ChatClient chatClient = chatClientProvider.getIfAvailable();
        boolean llmAvailable = chatClient != null;
        if (llmAvailable) {
            issues.addAll(detectContradictions(pages, chatClient));
        } else {
            log.info("wiki lint skipped contradiction detection: no chat client");
        }

        issues.sort(Comparator.comparing(Issue::type).thenComparing(Issue::pageTitle));
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Issue issue : issues) {
            counts.merge(issue.type(), 1, Integer::sum);
        }
        return new LintReport(workspaceId, Instant.now(), pages.size(), issues, counts, llmAvailable);
    }

    /** 断链：[[目标]] 既匹配不到页面标题也匹配不到 slug。 */
    private List<Issue> detectBrokenLinks(List<WikiPageEntity> pages, Map<String, String> titleToId) {
        List<Issue> issues = new ArrayList<>();
        for (WikiPageEntity page : pages) {
            Set<String> alreadyReported = new HashSet<>();
            Matcher matcher = WIKI_LINK_PATTERN.matcher(page.getContentMd() == null ? "" : page.getContentMd());
            while (matcher.find()) {
                String target = matcher.group(1).trim();
                if (target.isEmpty() || alreadyReported.contains(target.toLowerCase(Locale.ROOT))) continue;
                alreadyReported.add(target.toLowerCase(Locale.ROOT));
                if (!titleToId.containsKey(target.toLowerCase(Locale.ROOT))) {
                    issues.add(new Issue("断链", page.getId(), page.getTitle(),
                            "链接 [[" + target + "]] 指向不存在的页面，建议新建该页或修正链接。", null));
                }
            }
        }
        return issues;
    }

    /** 孤立页：既无出边 WIKI_LINK/PARENT_CHILD，也无入边 PARENT_CHILD。 */
    private List<Issue> detectOrphanPages(List<WikiPageEntity> pages, String workspaceId) {
        List<Issue> issues = new ArrayList<>();
        Set<String> pagesWithParent = new HashSet<>();
        for (WikiPageEntity page : pages) {
            if (page.getParentId() != null && !page.getParentId().isBlank()) {
                pagesWithParent.add(page.getId());
            }
        }
        for (WikiPageEntity page : pages) {
            if (pagesWithParent.contains(page.getId())) continue;
            if (graphService.neighborWikiPageIds(workspaceId, page.getId()).isEmpty()) {
                issues.add(new Issue("孤立页", page.getId(), page.getTitle(),
                        "该页未与任何页面互链，也不是任何页面的子页，建议补充 [[链接]] 或调整层级。", null));
            }
        }
        return issues;
    }

    /** 过时：sourceType=DOCUMENT 的页面，若源文档的 ingestedAt 明显晚于 wiki.updatedAt。 */
    private List<Issue> detectStalePages(List<WikiPageEntity> pages) {
        List<Issue> issues = new ArrayList<>();
        for (WikiPageEntity page : pages) {
            if (!"DOCUMENT".equalsIgnoreCase(page.getSourceType() == null ? "" : page.getSourceType())
                    || page.getSourceRef() == null || page.getSourceRef().isBlank()) {
                continue;
            }
            @SuppressWarnings("unchecked")
            List<Object[]> rows = entityManager.createNativeQuery(
                    "select file_name, ingested_at from document_indexes "
                            + "where document_id = :documentId and workspace_id = :workspaceId limit 1")
                    .setParameter("documentId", page.getSourceRef())
                    .setParameter("workspaceId", page.getWorkspaceId())
                    .getResultList();
            if (rows.isEmpty()) continue;
            Object[] row = rows.get(0);
            Instant ingestedAt = toInstant(row[1]);
            Instant updatedAt = page.getUpdatedAt();
            if (ingestedAt != null && updatedAt != null
                    && ingestedAt.isAfter(updatedAt.plus(STALE_THRESHOLD))) {
                issues.add(new Issue("待核实", page.getId(), page.getTitle(),
                        "来源文档「" + String.valueOf(row[0]) + "」在本笔记更新后又被重新入库，"
                                + "内容可能已过时，建议重新生成笔记。", null));
            }
        }
        return issues;
    }

    /** 矛盾：把各页标题 + 正文摘要拼成上下文（封顶），请 LLM 找互相冲突的结论。 */
    private List<Issue> detectContradictions(List<WikiPageEntity> pages, ChatClient chatClient) {
        if (pages.size() < 2) return List.of();
        Map<String, String> idByTitle = new LinkedHashMap<>();
        StringBuilder context = new StringBuilder();
        for (WikiPageEntity page : pages) {
            idByTitle.put(page.getTitle().toLowerCase(Locale.ROOT), page.getId());
            String body = page.getContentMd() == null ? "" : page.getContentMd().strip();
            if (body.length() > MAX_TITLE_SUMMARY_CHARS) body = body.substring(0, MAX_TITLE_SUMMARY_CHARS);
            String section = "【页：" + page.getTitle() + "】\n" + body + "\n\n";
            if (context.length() + section.length() > MAX_LLM_CONTEXT_CHARS) break;
            context.append(section);
        }
        String output;
        try {
            output = chatClient.prompt().user(lintPrompt(context.toString())).call().content();
        } catch (Exception exception) {
            log.warn("wiki lint contradiction detection failed: {}", exception.getClass().getSimpleName());
            return List.of();
        }
        if (output == null || output.isBlank()) return List.of();
        List<Issue> issues = new ArrayList<>();
        String[] lines = output.split("\\R");
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || !trimmed.contains("|")) continue;
            String[] parts = trimmed.split("\\|", -1);
            if (parts.length < 3) continue;
            String titleA = parts[0].strip();
            String titleB = parts[1].strip();
            String detail = parts[2].strip();
            String pageIdA = idByTitle.get(titleA.toLowerCase(Locale.ROOT));
            if (pageIdA == null) continue;
            String pageIdB = idByTitle.get(titleB.toLowerCase(Locale.ROOT));
            issues.add(new Issue("矛盾", pageIdA, titleA,
                    "与「" + titleB + "」冲突：" + detail, pageIdB));
        }
        return issues;
    }

    /** Hibernate 原生查询对 timestamp 的返回类型因版本而异，兼容常见三种。 */
    private static Instant toInstant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant instant) return instant;
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toInstant();
        if (value instanceof java.util.Date date) return date.toInstant();
        return null;
    }

    private String lintPrompt(String context) {
        return """
                %s

                %s

                只输出冲突行，每行格式：页面A标题|页面B标题|冲突的具体陈述
                没有冲突就输出空。不要输出解释、标题或代码块。只报告，不修改。
                """.formatted(WikiSchemaRules.LINT, context);
    }
}
