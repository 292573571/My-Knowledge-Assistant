package com.example.workbench.wiki;

import com.example.workbench.auth.AppUser;
import com.example.workbench.auth.AuthFilter;
import com.example.workbench.workspace.WorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/wiki-pages")
public class WikiPageController {

    private final WikiPageService wikiPageService;
    private final WorkspaceService workspaceService;
    private final WikiImportTaskService importTaskService;
    private final WikiPageExportService exportService;
    private final WikiDraftTaskService draftTaskService;
    private final WikiLintService lintService;
    private final WikiBatchIngestService batchIngestService;

    public WikiPageController(WikiPageService wikiPageService, WorkspaceService workspaceService,
                              WikiImportTaskService importTaskService, WikiPageExportService exportService,
                              WikiDraftTaskService draftTaskService, WikiLintService lintService,
                              WikiBatchIngestService batchIngestService) {
        this.wikiPageService = wikiPageService;
        this.workspaceService = workspaceService;
        this.importTaskService = importTaskService;
        this.exportService = exportService;
        this.draftTaskService = draftTaskService;
        this.lintService = lintService;
        this.batchIngestService = batchIngestService;
    }

    /** 文档 → 笔记 AI 沉淀：受理异步任务，前端轮询 GET /draft/{taskId}。 */
    @PostMapping("/draft-from-document")
    public java.util.Map<String, String> submitDraft(@RequestParam String workspaceId,
                                                     @RequestBody java.util.Map<String, String> body,
                                                     HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        String taskId = draftTaskService.submit(user, workspaceId,
                body == null ? null : body.get("documentId"));
        return java.util.Map.of("taskId", taskId);
    }

    /**
     * 问答 → 笔记 AI 沉淀（LLM Wiki 的 Query 好答案回填）：受理异步任务，
     * 前端轮询 GET /draft/{taskId}，成功后拿草稿填入 wiki 编辑器。
     */
    @PostMapping("/draft-from-chat")
    public java.util.Map<String, String> submitChatDraft(@RequestParam String workspaceId,
                                                         @RequestBody WikiChatDraftRequest body,
                                                         HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        String taskId = draftTaskService.submitFromChat(
                user, workspaceId,
                body == null ? null : body.question(),
                body == null ? null : body.answer(),
                body == null ? null : body.sources());
        return java.util.Map.of("taskId", taskId);
    }

    /** 问答沉淀请求体：question/answer/sources 由前端从当前对话消息取。 */
    public record WikiChatDraftRequest(String question, String answer, java.util.List<String> sources) { }

    /** 知识体检（LLM Wiki Lint）：手动触发，只读不改页面。断链/孤立/过时用规则，矛盾用 LLM。 */
    @PostMapping("/lint")
    public WikiLintService.LintReport lint(@RequestParam String workspaceId, HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        return lintService.lint(workspaceId);
    }

    /**
     * 批量沉淀（LLM Wiki 的 Ingest）：把空间内已有文档一次性生成 wiki 页面。
     * 异步执行，前端轮询 {@code GET /batch-ingest/{taskId}} 获取逐篇进度。
     */
    @PostMapping("/batch-ingest")
    public java.util.Map<String, String> submitBatchIngest(@RequestParam String workspaceId,
                                                           @RequestBody(required = false) BatchIngestRequest body,
                                                           HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        String taskId = batchIngestService.submit(user, workspaceId,
                body == null ? null : body.documentIds(),
                body == null ? null : body.overwrite(),
                body == null ? null : body.limit());
        return java.util.Map.of("taskId", taskId);
    }

    /** 轮询批量沉淀进度：RUNNING / SUCCEEDED / FAILED，含逐篇结果。 */
    @GetMapping("/batch-ingest/{taskId}")
    public WikiBatchIngestService.View batchIngestTask(@PathVariable String taskId,
                                                       @RequestParam String workspaceId,
                                                       HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        WikiBatchIngestService.View view = batchIngestService.poll(user, taskId);
        if (view == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "批量沉淀任务不存在或已过期，请重新发起。");
        }
        return view;
    }

    /** 批量沉淀请求体：documentIds 为空表示全空间；overwrite 默认 false；limit 默认 10、上限 50。 */
    public record BatchIngestRequest(java.util.List<String> documentIds, Boolean overwrite, Integer limit) { }

    @GetMapping("/draft/{taskId}")
    public WikiDraftTaskService.DraftTaskView draftTask(@PathVariable String taskId,
                                                        @RequestParam String workspaceId,
                                                        HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        return draftTaskService.poll(user, taskId);
    }

    @PostMapping
    public WikiPageDto create(@RequestParam String workspaceId, @RequestBody WikiPageRequest body, HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        return wikiPageService.create(user, workspaceId, body);
    }

    @GetMapping
    public List<WikiPageDto> list(@RequestParam String workspaceId, HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        return wikiPageService.list(workspaceId);
    }

    @GetMapping("/{id}")
    public WikiPageDto get(@PathVariable String id, @RequestParam String workspaceId, HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        return wikiPageService.get(workspaceId, id);
    }

    @PutMapping("/{id}")
    public WikiPageDto update(@PathVariable String id, @RequestParam String workspaceId,
                              @RequestBody WikiPageRequest body, HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        return wikiPageService.update(user, workspaceId, id, body);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable String id, @RequestParam String workspaceId, HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        wikiPageService.delete(user, workspaceId, id);
    }

    /**
     * 受理 wiki 导入任务：立即返回 taskId，后台解析（大文件 OCR 可能耗时数分钟）。
     * 前端用 {@code GET /import/{taskId}} 轮询，SUCCEEDED 后拿草稿填入编辑器。
     */
    @PostMapping("/import")
    public WikiImportTaskResponse importFromFile(@RequestParam String workspaceId,
                                                 @RequestPart("file") MultipartFile file,
                                                 HttpServletRequest request) throws IOException {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        String taskId = importTaskService.submit(user, workspaceId, file);
        return WikiImportTaskResponse.running(taskId);
    }

    /** 轮询导入任务：任务不存在（重启丢失 / 过期清理 / 非本人）返回 404。 */
    @GetMapping("/import/{taskId}")
    public WikiImportTaskResponse importTask(@PathVariable String taskId,
                                             @RequestParam String workspaceId,
                                             HttpServletRequest request) {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        WikiImportTaskResponse response = importTaskService.poll(user, taskId);
        if (response == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "导入任务不存在或已过期，请重新导入。");
        }
        return response;
    }

    /** 一键导出空间内全部 Wiki 页面为 Markdown zip（含 _manifest.json 层级清单）。 */
    @GetMapping("/export")
    public void export(@RequestParam String workspaceId, HttpServletRequest request,
                       jakarta.servlet.http.HttpServletResponse response) throws IOException {
        AppUser user = user(request);
        workspaceService.access(user, workspaceId);
        response.setContentType("application/zip");
        response.setHeader("Content-Disposition",
                "attachment; filename=wiki-" + workspaceId.replaceAll("[^A-Za-z0-9_-]", "") + ".zip");
        exportService.export(workspaceId, response.getOutputStream());
    }

    private AppUser user(HttpServletRequest request) {
        return (AppUser) request.getAttribute(AuthFilter.AUTHENTICATED_USER_ATTRIBUTE);
    }
}
