package com.example.workbench.wiki;

import com.example.workbench.auth.AppUser;
import com.example.workbench.rag.DocumentCategory;
import com.example.workbench.rag.DocumentIndexEntry;
import com.example.workbench.rag.DocumentIngestionService;
import com.example.workbench.workspace.WorkspaceAccessContext;
import com.example.workbench.workspace.WorkspaceService;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 批量 Ingest：把知识库里已有的文档一次性沉淀成 wiki 页面（LLM Wiki 范式的 ingest 环节）。
 *
 * <p>单个文档沉淀要调用 LLM 十几秒，批量必然超时，因此走异步任务 + 进度轮询。
 * 生成分两阶段：
 * <ol>
 *   <li><b>标题规划</b>：一次模型调用，为整批文档统一规划页面标题。先有标题清单，
 *       才能让每篇正文用 {@code [[页面名]]} 互相链接，避免批量产出后整片页面都是孤立页。</li>
 *   <li><b>逐篇生成</b>：按标题生成四章节正文并落库，同时投影进 RAG 与知识图谱。</li>
 * </ol>
 *
 * <p>幂等：以 {@code source_type=DOCUMENT + source_ref=documentId} 判定该文档是否已沉淀，
 * 默认跳过（保留用户手工修改过的内容），{@code overwrite=true} 时才覆盖。
 * 任务状态存内存，重启后丢失可安全重跑——已成功落库的页面会被幂等跳过。
 */
@Service
public class WikiBatchIngestService {

    private static final Logger log = LoggerFactory.getLogger(WikiBatchIngestService.class);

    static final Duration FINISHED_TASK_RETENTION = Duration.ofMinutes(30);
    static final int DEFAULT_DOCUMENT_LIMIT = 10;
    static final int MAX_DOCUMENT_LIMIT = 50;
    private static final int TITLE_PLAN_MAX_CHARS = 4000;
    private static final int TITLE_MAX_LENGTH = 32;
    private static final int ERROR_MESSAGE_MAX_CHARS = 200;

    private final WikiDraftTaskService draftTaskService;
    private final WikiPageService wikiPageService;
    private final WikiPageRepository pageRepository;
    private final DocumentIngestionService ingestionService;
    private final WorkspaceService workspaceService;
    private final ObjectProvider<ChatClient> chatClientProvider;
    private final ObjectMapper objectMapper;
    private final TaskExecutor taskExecutor;
    private final Map<String, Task> tasks = new ConcurrentHashMap<>();

    public WikiBatchIngestService(WikiDraftTaskService draftTaskService,
                                  WikiPageService wikiPageService,
                                  WikiPageRepository pageRepository,
                                  DocumentIngestionService ingestionService,
                                  WorkspaceService workspaceService,
                                  ObjectProvider<ChatClient> chatClientProvider,
                                  ObjectMapper objectMapper,
                                  @Qualifier("ocrTaskExecutor") TaskExecutor taskExecutor) {
        this.draftTaskService = draftTaskService;
        this.wikiPageService = wikiPageService;
        this.pageRepository = pageRepository;
        this.ingestionService = ingestionService;
        this.workspaceService = workspaceService;
        this.chatClientProvider = chatClientProvider;
        this.objectMapper = objectMapper;
        this.taskExecutor = taskExecutor;
    }

    /** 单篇文档的沉淀结果。status：SUCCEEDED / FAILED / SKIPPED。 */
    public record Item(String documentId, String fileName, String status,
                       String pageId, String pageTitle, String error) { }

    /** 批量任务进度快照，供前端轮询渲染。 */
    public record View(String taskId, String status, int total, int processed,
                       int succeeded, int skipped, int failed, String current,
                       List<Item> items, String error) { }

    private static final class Task {
        private final AppUser user;
        private final Instant createdAt;
        private final List<Item> items = Collections.synchronizedList(new ArrayList<>());
        private volatile String status = "RUNNING";
        private volatile int total;
        private volatile int processed;
        private volatile int succeeded;
        private volatile int skipped;
        private volatile int failed;
        private volatile String current;
        private volatile String error;

        private Task(AppUser user, Instant createdAt) {
            this.user = user;
            this.createdAt = createdAt;
        }
    }

    private record Candidate(String documentId, String fileName) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TitlePlan(List<TitleItem> titles) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TitleItem(String documentId, String title) { }

    /**
     * 受理批量沉淀任务。
     *
     * @param documentIds 指定文档；为空表示按空间内全部已索引文档（受 limit 限制）
     * @param overwrite   已沉淀过的文档是否覆盖（默认 false，保留用户后续修改）
     * @param limit       本次最多处理多少篇
     */
    public String submit(AppUser user, String workspaceId, List<String> documentIds,
                         Boolean overwrite, Integer limit) {
        WorkspaceAccessContext access = workspaceService.access(user, workspaceId);
        ChatClient chatClient = requireChatClient();
        int boundedLimit = boundLimit(limit);
        List<String> requested = normalizeIds(documentIds);

        evictExpired();
        ensureNoRunningTask(user.getId());

        String taskId = UUID.randomUUID().toString();
        Task task = new Task(user, Instant.now());
        tasks.put(taskId, task);
        boolean overwriteExisting = Boolean.TRUE.equals(overwrite);
        try {
            taskExecutor.execute(() -> run(taskId, task, chatClient, access, requested, overwriteExisting, boundedLimit));
        } catch (RejectedExecutionException exception) {
            tasks.remove(taskId);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "沉淀任务队列已满，请稍后重试。");
        }
        return taskId;
    }

    /** 查询任务进度；任务不存在（重启/过期/非本人）返回 null。 */
    public View poll(AppUser user, String taskId) {
        Task task = tasks.get(taskId);
        if (task == null || !Objects.equals(task.user.getId(), user.getId())) {
            return null;
        }
        List<Item> snapshot;
        synchronized (task.items) {
            snapshot = List.copyOf(task.items);
        }
        return new View(taskId, task.status, task.total, task.processed,
                task.succeeded, task.skipped, task.failed, task.current, snapshot, task.error);
    }

    private void run(String taskId, Task task, ChatClient chatClient, WorkspaceAccessContext access,
                     List<String> requestedIds, boolean overwrite, int limit) {
        try {
            List<Candidate> candidates = selectCandidates(access, requestedIds, limit);
            task.total = candidates.size();
            if (candidates.isEmpty()) {
                task.status = "SUCCEEDED";
                return;
            }

            Map<String, String> plannedTitles = planTitles(chatClient, candidates);
            Set<String> linkPool = collectLinkPool(access.workspaceId(), plannedTitles);

            for (Candidate candidate : candidates) {
                task.current = candidate.fileName();
                processOne(task, task.user, chatClient, access, candidate, plannedTitles, linkPool, overwrite);
                task.processed = task.processed + 1;
            }
            task.status = "SUCCEEDED";
            task.current = null;
            log.info("Wiki batch ingest finished taskId={} workspaceId={} total={} succeeded={} skipped={} failed={}",
                    taskId, access.workspaceId(), task.total, task.succeeded, task.skipped, task.failed);
        } catch (Exception exception) {
            task.status = "FAILED";
            task.error = messageOf(exception);
            log.warn("Wiki batch ingest failed taskId={} workspaceId={} errorType={}",
                    taskId, access.workspaceId(), exception.getClass().getSimpleName());
        }
    }

    private void processOne(Task task, AppUser user, ChatClient chatClient, WorkspaceAccessContext access,
                            Candidate candidate, Map<String, String> plannedTitles,
                            Set<String> linkPool, boolean overwrite) {
        String documentId = candidate.documentId();
        try {
            var existing = pageRepository.findFirstByWorkspaceIdAndSourceTypeAndSourceRefOrderByUpdatedAtDesc(
                    access.workspaceId(), "DOCUMENT", documentId);
            if (existing.isPresent() && !overwrite) {
                task.skipped = task.skipped + 1;
                task.items.add(new Item(documentId, candidate.fileName(), "SKIPPED",
                        existing.get().getId(), existing.get().getTitle(), null));
                return;
            }

            String context = draftTaskService.loadDocumentContext(
                    user, access.workspaceId(), documentId);
            if (context == null || context.isBlank()) {
                throw new IllegalStateException("没有可读的文档内容");
            }

            String title = plannedTitles.getOrDefault(documentId, fallbackTitle(candidate.fileName()));
            Set<String> linkTargets = new LinkedHashSet<>(linkPool);
            linkTargets.remove(title);
            String output = chatClient.prompt().user(prompt(context, title, linkTargets)).call().content();
            WikiDraftParser.Draft draft = WikiDraftParser.parse(objectMapper, output);
            String pageTitle = draft.title().isBlank() ? title : draft.title().strip();

            WikiPageDto saved = existing
                    .map(page -> wikiPageService.update(user, access.workspaceId(), page.getId(),
                            new WikiPageRequest(pageTitle, null, null, draft.contentMd(), "DOCUMENT", documentId)))
                    .orElseGet(() -> wikiPageService.create(user, access.workspaceId(),
                            new WikiPageRequest(pageTitle, null, null, draft.contentMd(), "DOCUMENT", documentId)));

            task.succeeded = task.succeeded + 1;
            task.items.add(new Item(documentId, candidate.fileName(), "SUCCEEDED",
                    saved.id(), saved.title(), null));
        } catch (Exception exception) {
            task.failed = task.failed + 1;
            task.items.add(new Item(documentId, candidate.fileName(), "FAILED",
                    null, null, messageOf(exception)));
            log.warn("Wiki batch ingest item failed taskId-document={} errorType={}",
                    documentId, exception.getClass().getSimpleName());
        }
    }

    /** 选出本批要处理的文档：排除学习记录与既有 wiki 页面（避免自我循环沉淀）。 */
    private List<Candidate> selectCandidates(WorkspaceAccessContext access, List<String> requestedIds, int limit) {
        List<DocumentIndexEntry> indexed = ingestionService.listWorkspaceIndexedDocuments(access).stream()
                .filter(entry -> !DocumentCategory.WIKI_PAGE.equals(entry.category()))
                .filter(entry -> entry.documentId() != null && !entry.documentId().isBlank())
                .toList();
        List<Candidate> ordered = new ArrayList<>();
        if (requestedIds.isEmpty()) {
            indexed.forEach(entry -> ordered.add(new Candidate(entry.documentId(), entry.fileName())));
        } else {
            Map<String, DocumentIndexEntry> byId = new LinkedHashMap<>();
            indexed.forEach(entry -> byId.putIfAbsent(entry.documentId(), entry));
            for (String id : requestedIds) {
                DocumentIndexEntry entry = byId.get(id);
                if (entry != null) {
                    ordered.add(new Candidate(entry.documentId(), entry.fileName()));
                }
            }
        }
        return ordered.size() > limit ? new ArrayList<>(ordered.subList(0, limit)) : ordered;
    }

    /**
     * 第一阶段：为整批文档统一规划标题。失败或规划不完整时按文件名降级，
     * 保证任务不因标题规划这次「锦上添花」的调用而整体失败。
     */
    private Map<String, String> planTitles(ChatClient chatClient, List<Candidate> candidates) {
        Map<String, String> fallback = new LinkedHashMap<>();
        candidates.forEach(c -> fallback.put(c.documentId(), fallbackTitle(c.fileName())));
        if (candidates.size() < 2) {
            return fallback;
        }
        try {
            String output = chatClient.prompt().user(titlePrompt(candidates)).call().content();
            TitlePlan plan = objectMapper.readValue(WikiDraftParser.cleanJson(output), TitlePlan.class);
            if (plan == null || plan.titles() == null || plan.titles().isEmpty()) {
                return fallback;
            }
            Map<String, String> planned = new LinkedHashMap<>();
            Set<String> used = new LinkedHashSet<>();
            for (TitleItem item : plan.titles()) {
                if (item == null || item.documentId() == null || item.title() == null) continue;
                String title = normalizeTitle(item.title());
                if (title.isEmpty() || !fallback.containsKey(item.documentId())) continue;
                if (!used.add(title)) continue;
                planned.put(item.documentId(), title);
            }
            // 规划漏掉的文档用文件名补齐，避免第二阶段拿不到标题
            fallback.forEach(planned::putIfAbsent);
            return planned;
        } catch (Exception exception) {
            log.warn("Wiki batch ingest title planning degraded to file names errorType={}",
                    exception.getClass().getSimpleName());
            return fallback;
        }
    }

    /** 互链候选池：空间内已有页面标题 + 本批规划出的标题。 */
    private Set<String> collectLinkPool(String workspaceId, Map<String, String> plannedTitles) {
        Set<String> pool = new LinkedHashSet<>();
        wikiPageService.list(workspaceId).forEach(page -> {
            if (page.title() != null && !page.title().isBlank()) {
                pool.add(page.title().strip());
            }
        });
        pool.addAll(plannedTitles.values());
        return pool;
    }

    private String titlePrompt(List<Candidate> candidates) {
        StringBuilder names = new StringBuilder();
        int budget = TITLE_PLAN_MAX_CHARS;
        for (Candidate candidate : candidates) {
            String line = "- documentId=" + candidate.documentId() + " 文件名=" + candidate.fileName() + "\n";
            if (budget - line.length() < 0) break;
            budget -= line.length();
            names.append(line);
        }
        return """
                你是知识库整理助手。下面是一批待沉淀的知识库文档。
                请为每份文档规划一个 wiki 页面标题，要求：
                1. 名词短语，12 字以内，能准确概括文档主题，不写「学习笔记」「文档整理」这类套话。
                2. 同一批内标题不得重复；标题互不包含（避免「X」和「X 详解」这种模糊关系）。
                3. 只输出 JSON，不要 Markdown 代码块包裹。

                输出格式：
                {"titles": [{"documentId": "原文的 documentId", "title": "页面标题"}]}

                文档清单：
                %s
                """.formatted(names.toString().strip());
    }

    private String prompt(String context, String plannedTitle, Set<String> linkTargets) {
        String linkSection;
        if (linkTargets.isEmpty()) {
            linkSection = "（本知识库暂无其它页面，无需添加 [[链接]]）";
        } else {
            StringBuilder links = new StringBuilder("提到下列概念时用 [[页面名]] 显式链接，本篇至少建立 1 处链接：\n");
            int count = 0;
            for (String target : linkTargets) {
                if (count++ >= 30) break;
                links.append("- ").append(target).append('\n');
            }
            linkSection = links.toString().strip();
        }
        return """
                你是知识库整理助手。下面是一份知识库文档的内容摘录，请把它沉淀成一篇 wiki 知识页。

                要求：
                1. 页面标题固定为「%s」，title 字段原样返回该标题。
                2. 忠于原文，不要编造文档里没有的事实。
                3. 用 Markdown 输出，依次包含四个二级标题章节：摘要、核心要点、术语卡、延伸问题。
                4. 「核心要点」用无序列表，每条一句话；「术语卡」用表格（术语 | 解释）；「延伸问题」列出 2-3 个值得继续探究的问题。
                5. 只输出 JSON，不要 Markdown 代码块包裹。contentMd 字段内部用 \\n 表示换行。

                %s

                【互链要求】
                %s

                输出格式：
                {"title": "%s", "contentMd": "完整 Markdown 笔记"}

                文档内容：
                %s
                """.formatted(plannedTitle, WikiSchemaRules.INGEST, linkSection, plannedTitle, trimToContext(context));
    }

    private String trimToContext(String text) {
        if (text == null || text.length() <= 8000) return text == null ? "" : text;
        return text.substring(0, 8000) + "\n…（内容过长已截断）";
    }

    private String fallbackTitle(String fileName) {
        String base = fileName == null ? "" : fileName.replaceAll("\\.[^.]+$", "").strip();
        return normalizeTitle(base.isEmpty() ? "未命名文档" : base);
    }

    private String normalizeTitle(String title) {
        String cleaned = title == null ? "" : title.strip().replaceAll("[\\r\\n\\t]+", " ");
        if (cleaned.length() > TITLE_MAX_LENGTH) {
            cleaned = cleaned.substring(0, TITLE_MAX_LENGTH).strip();
        }
        return cleaned;
    }

    private ChatClient requireChatClient() {
        ChatClient chatClient = chatClientProvider.getIfAvailable();
        if (chatClient == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "当前没有可用的对话模型，无法批量沉淀");
        }
        return chatClient;
    }

    private int boundLimit(Integer limit) {
        if (limit == null || limit <= 0) return DEFAULT_DOCUMENT_LIMIT;
        return Math.min(limit, MAX_DOCUMENT_LIMIT);
    }

    private List<String> normalizeIds(List<String> documentIds) {
        if (documentIds == null || documentIds.isEmpty()) return List.of();
        return documentIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::strip)
                .distinct()
                .toList();
    }

    /** 同一用户不允许并发跑批量沉淀，避免重复生成同一批文档。 */
    private void ensureNoRunningTask(Long userId) {
        boolean running = tasks.values().stream()
                .anyMatch(task -> "RUNNING".equals(task.status) && Objects.equals(task.user.getId(), userId));
        if (running) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已有批量沉淀任务在执行，请等待其完成。");
        }
    }

    private String messageOf(Exception exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String cleaned = message.strip().replaceAll("\\s+", " ");
        return cleaned.length() > ERROR_MESSAGE_MAX_CHARS
                ? cleaned.substring(0, ERROR_MESSAGE_MAX_CHARS) + "…"
                : cleaned;
    }

    private void evictExpired() {
        Instant threshold = Instant.now().minus(FINISHED_TASK_RETENTION);
        tasks.entrySet().removeIf(item ->
                !"RUNNING".equals(item.getValue().status) && item.getValue().createdAt.isBefore(threshold));
    }
}
