package com.example.workbench.rag;

import com.example.workbench.auth.AppUser;
import com.example.workbench.auth.AdminAuthorizationService;
import com.example.workbench.auth.AuthFilter;
import com.example.workbench.auth.UserConversationScope;
import com.example.workbench.workspace.WorkspaceAccessContext;
import com.example.workbench.workspace.WorkspaceService;
import com.example.workbench.conversation.ConversationService;
import com.example.workbench.audit.AuditAction;
import com.example.workbench.audit.AuditOutcome;
import com.example.workbench.audit.AuditService;
import com.example.workbench.config.HttpRequestLoggingFilter;
import jakarta.servlet.http.HttpServletRequest;
import com.example.workbench.config.AiConfig;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import com.example.workbench.pagination.PageResponse;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import java.util.Map;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.MediaType;

@RestController
@RequestMapping("/api")
public class RagController {

    private static final Logger log = LoggerFactory.getLogger(RagController.class);
    private final DocumentIngestionService documentIngestionService;
    private final RagService ragService;
    private final AiConfig aiConfig;
    private final ObjectProvider<ChatClient> chatClientProvider;
    private final ScopedVectorStore vectorStore;
    private final VectorEmbeddingBackfillService embeddingBackfillService;
    private final AdminAuthorizationService adminAuthorizationService;
    private final WorkspaceService workspaceService;
    private final AuditService auditService;
    private final DocumentTaskService documentTaskService;
    private final ConversationService conversationService;
    private final DocumentVisibilityService documentVisibilityService;
    private final DocumentHealthService documentHealthService;

    public RagController(
            DocumentIngestionService documentIngestionService,
            RagService ragService,
            AiConfig aiConfig,
            ObjectProvider<ChatClient> chatClientProvider,
            ScopedVectorStore vectorStore,
            VectorEmbeddingBackfillService embeddingBackfillService,
            AdminAuthorizationService adminAuthorizationService,
            WorkspaceService workspaceService,
            AuditService auditService,
            DocumentTaskService documentTaskService,
            ConversationService conversationService,
            DocumentVisibilityService documentVisibilityService,
            DocumentHealthService documentHealthService
    ) {
        this.documentIngestionService = documentIngestionService;
        this.ragService = ragService;
        this.aiConfig = aiConfig;
        this.chatClientProvider = chatClientProvider;
        this.vectorStore = vectorStore;
        this.embeddingBackfillService = embeddingBackfillService;
        this.adminAuthorizationService = adminAuthorizationService;
        this.workspaceService = workspaceService;
        this.auditService = auditService;
        this.documentTaskService = documentTaskService;
        this.conversationService = conversationService;
        this.documentVisibilityService = documentVisibilityService;
        this.documentHealthService = documentHealthService;
    }

    @PostMapping("/ingest")
    public IngestResponse ingest(HttpServletRequest request) throws IOException {
        requireAdmin(request);
        IngestResult result = documentIngestionService.ingestDocsDirectory();
        return new IngestResponse(result);
    }

    @PostMapping("/documents/ingest")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentTaskResponse ingestDocument(@RequestBody(required = false) IngestDocumentRequest request,
                                               @RequestParam(required = false) String workspaceId,
                                               HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        WorkspaceAccessContext workspace = access(httpRequest, workspaceId);
        if (request == null || request.path() == null || request.path().isBlank()) {
            return documentTaskService.createMaintenance(workspace, DocumentTaskType.INGEST_DIRECTORY, null);
        }

        return documentTaskService.createMaintenance(workspace, DocumentTaskType.INGEST_FILE, request.path());
    }

    @PostMapping("/documents/ingest-directory")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentTaskResponse ingestDirectory(@RequestBody(required = false) IngestDirectoryRequest request,
                                                @RequestParam(required = false) String workspaceId,
                                                HttpServletRequest httpRequest) {
        requireAdmin(httpRequest);
        return documentTaskService.createMaintenance(access(httpRequest, workspaceId),
                DocumentTaskType.INGEST_DIRECTORY, request == null ? null : request.path());
    }

    @PostMapping("/documents/rebuild")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentTaskResponse rebuildDocuments(@RequestParam(required = false) String workspaceId,
                                                 HttpServletRequest request) {
        requireAdmin(request);
        return documentTaskService.createMaintenance(access(request, workspaceId), DocumentTaskType.REBUILD, null);
    }

    @PostMapping("/documents/sync")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentTaskResponse syncDocuments(@RequestParam(required = false) String workspaceId,
                                              HttpServletRequest request) {
        requireAdmin(request);
        return documentTaskService.createMaintenance(access(request, workspaceId), DocumentTaskType.SYNC, null);
    }

    @GetMapping("/documents")
    public Object documents(@RequestParam(required = false) String workspaceId,
                            @RequestParam(required = false) Integer page,
                            @RequestParam(required = false) Integer size,
                            HttpServletRequest request) {
        List<DocumentIndexEntry> documents = documentIngestionService.listWorkspaceIndexedDocuments(access(request, workspaceId));
        return page == null && size == null ? documents : PageResponse.of(documents, page, size);
    }

    @PostMapping(path = "/documents/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentTaskResponse uploadDocument(
            @RequestPart("file") MultipartFile file,
            @RequestParam String clientRequestId,
            @RequestParam(required = false) String workspaceId,
            HttpServletRequest request
    ) {
        AppUser actor = authenticatedUser(request);
        String targetWorkspace = workspaceId == null || workspaceId.isBlank() ? "personal-" + actor.getId() : workspaceId;
        try {
            DocumentTaskResponse result = documentTaskService.createUpload(
                    workspaceService.access(actor, workspaceId), file, clientRequestId);
            record(actor, result.workspaceId(), AuditAction.DOCUMENT_UPLOAD, "DOCUMENT_TASK", result.taskId(),
                    AuditOutcome.SUCCESS, "NONE", requestId(request));
            return result;
        } catch (RuntimeException exception) {
            record(actor, targetWorkspace, AuditAction.DOCUMENT_UPLOAD, "DOCUMENT", "pending",
                    auditService.outcome(exception), auditService.reasonCode(exception), requestId(request));
            throw exception;
        }
    }

    @GetMapping("/document-tasks")
    public Object documentTasks(@RequestParam(required = false) String workspaceId,
                                                    @RequestParam(required = false) Integer page,
                                                    @RequestParam(required = false) Integer size,
                                                    HttpServletRequest request) {
        AppUser actor = authenticatedUser(request);
        WorkspaceAccessContext access = workspaceService.access(actor, workspaceId);
        return page == null && size == null
                ? documentTaskService.list(access, adminAuthorizationService.isAdmin(actor))
                : documentTaskService.page(access, adminAuthorizationService.isAdmin(actor), page, size);
    }

    @GetMapping("/document-tasks/{taskId}/batches")
    public List<DocumentTaskBatchResponse> documentTaskBatches(
            @PathVariable String taskId,
            @RequestParam(required = false) String workspaceId,
            HttpServletRequest request
    ) {
        AppUser actor = authenticatedUser(request);
        return documentTaskService.batches(taskId, workspaceService.access(actor, workspaceId),
                adminAuthorizationService.isAdmin(actor));
    }

    @PostMapping("/document-tasks/{taskId}/retry")
    public DocumentTaskResponse retryDocumentTask(@PathVariable String taskId,
                                                  @RequestParam(required = false) String workspaceId,
                                                  HttpServletRequest request) {
        AppUser actor = authenticatedUser(request);
        return documentTaskService.retry(taskId, workspaceService.access(actor, workspaceId),
                adminAuthorizationService.isAdmin(actor));
    }

    @GetMapping("/document-tasks/{taskId}/source")
    public org.springframework.http.ResponseEntity<byte[]> documentTaskSource(
            @PathVariable String taskId,
            @RequestParam(required = false) String workspaceId,
            HttpServletRequest request
    ) {
        AppUser actor = authenticatedUser(request);
        DocumentSourceFile source = documentTaskService.sourceFile(
                taskId, workspaceService.access(actor, workspaceId));
        // 源文件是用户上传的任意内容。前端会把它转成 blob URL 后直接导航打开，
        // 因此若按原始 MIME 返回 text/html，脚本将在应用同源下执行（存储型 XSS）。
        // 只允许可安全内联预览的类型保留原 MIME，其余一律降级为附件 + octet-stream。
        org.springframework.http.MediaType detected = org.springframework.http.MediaTypeFactory
                .getMediaType(source.fileName())
                .orElse(org.springframework.http.MediaType.APPLICATION_OCTET_STREAM);
        boolean inlineSafe = isInlineSafeSource(detected);
        org.springframework.http.MediaType mediaType = inlineSafe
                ? detected
                : org.springframework.http.MediaType.APPLICATION_OCTET_STREAM;
        org.springframework.http.ContentDisposition disposition = (inlineSafe
                ? org.springframework.http.ContentDisposition.inline()
                : org.springframework.http.ContentDisposition.attachment())
                .filename(source.fileName(), java.nio.charset.StandardCharsets.UTF_8)
                .build();
        return org.springframework.http.ResponseEntity.ok()
                .contentType(mediaType)
                .contentLength(source.content().length)
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(source.content());
    }

    /** 仅 PDF、常见位图和纯文本允许内联预览；HTML/SVG/XML 等主动内容必须强制下载。 */
    static boolean isInlineSafeSource(org.springframework.http.MediaType mediaType) {
        return org.springframework.http.MediaType.APPLICATION_PDF.isCompatibleWith(mediaType)
                || org.springframework.http.MediaType.IMAGE_PNG.isCompatibleWith(mediaType)
                || org.springframework.http.MediaType.IMAGE_JPEG.isCompatibleWith(mediaType)
                || org.springframework.http.MediaType.IMAGE_GIF.isCompatibleWith(mediaType)
                || org.springframework.http.MediaType.TEXT_PLAIN.isCompatibleWith(mediaType);
    }

    @GetMapping("/documents/health")
    public DocumentHealthService.DocumentHealthResponse documentHealth(HttpServletRequest request) {
        requireAdmin(request);
        return documentHealthService.report();
    }

    /**
     * 知识库健康治理：一键清理孤儿索引 / 重复文档。dryRun=true 只返回计划清单，不删除。
     */
    @PostMapping("/documents/health/cleanup")
    public DocumentHealthService.CleanupResult documentHealthCleanup(@RequestParam String scope,
                                                                     @RequestParam(defaultValue = "false") boolean dryRun,
                                                                     HttpServletRequest request) {
        requireAdmin(request);
        if (!"orphan".equals(scope) && !"duplicate".equals(scope)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "未知清理范围: " + scope);
        }
        if (dryRun) {
            return documentHealthService.planCleanup(scope);
        }
        return "orphan".equals(scope)
                ? documentHealthService.cleanupOrphans()
                : documentHealthService.cleanupDuplicates();
    }

    @GetMapping("/documents/{documentId}/content")
    public DocumentContentResponse documentContent(@PathVariable String documentId,
                                                   @RequestParam(required = false) String workspaceId,
                                                   HttpServletRequest request) {
        return documentIngestionService.documentContent(documentId, access(request, workspaceId));
    }

    @GetMapping("/health")
    public WorkbenchStatus health() {
        List<DocumentIndexEntry> documents = documentIngestionService.listPublicIndexedDocuments();
        // 配置存在 ≠ 可用：持久向量库挂掉时 Bean 仍在，必须实测连通性，否则故障期间 health 依旧一脸健康。
        boolean storeConfigured = vectorStore.persistentStoreConfigured();
        boolean storeReachable = storeConfigured && vectorStore.persistentStoreReachable();

        return new WorkbenchStatus(
                aiConfig.provider(),
                aiConfig.model(),
                chatClientProvider.getIfAvailable() != null,
                vectorStoreLabel(vectorStore.providerName(), storeConfigured, storeReachable),
                storeConfigured,
                storeReachable,
                documents.size(),
                documents.stream().mapToInt(DocumentIndexEntry::chunkCount).sum()
        );
    }

    /** 区分「未配置」「已配置且可用」「已配置但连不上」——故障时不能只显示商标名。 */
    private String vectorStoreLabel(String provider, boolean configured, boolean reachable) {
        if (!configured) {
            return "内存回退";
        }
        String label = provider == null || provider.isBlank() ? "向量存储" : provider;
        return reachable ? label : label + "(不可达)";
    }

    /**
     * 存量切片嵌入回填：为 embedding 为空的 document_chunks 行补算向量（无条件可用，
     * 两步发版的休眠期即可执行）。分批调用规避嵌入接口限速；幂等，可重复执行直至 done=true。
     */
    @PostMapping("/admin/vector-store/backfill")
    public Map<String, Object> backfillEmbeddings(
            @RequestParam(defaultValue = "32") int batchSize,
            HttpServletRequest request) {
        requireAdmin(request);
        long missingBefore = embeddingBackfillService.countMissingEmbeddings();
        int processed = embeddingBackfillService.backfillMissingEmbeddings(
                Math.min(Math.max(batchSize, 1), 128));
        long missingAfter = embeddingBackfillService.countMissingEmbeddings();
        return Map.of(
                "missingBefore", missingBefore,
                "processed", processed,
                "missingAfter", missingAfter,
                "done", missingAfter == 0);
    }

    @DeleteMapping("/documents/{documentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDocument(@PathVariable String documentId,
                               @RequestParam(required = false) String workspaceId,
                               HttpServletRequest request) {
        AppUser user = authenticatedUser(request);
        String targetWorkspace = workspaceId == null || workspaceId.isBlank() ? "personal-" + user.getId() : workspaceId;
        try {
            documentIngestionService.deleteDocument(documentId, workspaceService.access(user, workspaceId), adminAuthorizationService.isAdmin(user));
            record(user, targetWorkspace, AuditAction.DOCUMENT_DELETE, "DOCUMENT", documentId,
                    AuditOutcome.SUCCESS, "NONE", requestId(request));
        } catch (RuntimeException exception) {
            record(user, targetWorkspace, AuditAction.DOCUMENT_DELETE, "DOCUMENT", documentId,
                    auditService.outcome(exception), auditService.reasonCode(exception), requestId(request));
            throw exception;
        }
    }

    @PatchMapping("/documents/{documentId}/visibility")
    public DocumentIndexEntry changeDocumentVisibility(@PathVariable String documentId,
                                                       @RequestParam(required = false) String workspaceId,
                                                       @Valid @RequestBody DocumentVisibilityRequest body,
                                                       HttpServletRequest request) {
        AppUser user = authenticatedUser(request);
        String targetWorkspace = workspaceId == null || workspaceId.isBlank() ? "personal-" + user.getId() : workspaceId;
        try {
            DocumentIndexEntry updated = documentVisibilityService.change(
                    user, documentId, workspaceId, body.visibility());
            record(user, targetWorkspace, AuditAction.DOCUMENT_VISIBILITY_CHANGE, "DOCUMENT", documentId,
                    AuditOutcome.SUCCESS, body.visibility().name(), requestId(request));
            return updated;
        } catch (RuntimeException exception) {
            record(user, targetWorkspace, AuditAction.DOCUMENT_VISIBILITY_CHANGE, "DOCUMENT", documentId,
                    auditService.outcome(exception), auditService.reasonCode(exception), requestId(request));
            throw exception;
        }
    }

    @PostMapping("/rag/chat")
    public RagChatResponse chat(@Valid @RequestBody RagChatRequest request, HttpServletRequest httpRequest) {
        AppUser user = authenticatedUser(httpRequest);
        WorkspaceAccessContext workspace = workspaceService.access(user, request.workspaceId());
        String clientConversationId = request.normalizedConversationId();
        String mode = "rag";
        conversationService.recordUserMessage(user, workspace.workspaceId(), clientConversationId,
                request.message().strip().substring(0, Math.min(request.message().strip().length(), 24)), mode,
                request.message());
        RagChatResponse response = ragService.chat(user, new RagChatRequest(
                UserConversationScope.id(user, request.normalizedConversationId()), workspace.workspaceId(),
                clientConversationId, request.message()));
        conversationService.recordAssistantMessage(user, workspace.workspaceId(), clientConversationId,
                mode, response.answer(), response.sources(), List.of());
        return response;
    }

    @PostMapping("/rag/debug")
    public RetrievalDebugResponse debugRetrieval(@RequestBody Map<String, String> body, HttpServletRequest httpRequest) {
        AppUser user = authenticatedUser(httpRequest);
        WorkspaceAccessContext workspace = workspaceService.access(user, body == null ? null : body.get("workspaceId"));
        Set<String> readable = workspaceService.effectiveReadableWorkspaceIds(user, workspace.workspaceId());
        return ragService.debugRetrieval(body == null ? null : body.get("message"), workspace.userId(), readable);
    }

    private AppUser authenticatedUser(HttpServletRequest request) {
        return (AppUser) request.getAttribute(AuthFilter.AUTHENTICATED_USER_ATTRIBUTE);
    }

    private void requireAdmin(HttpServletRequest request) {
        adminAuthorizationService.requireAdmin(authenticatedUser(request));
    }

    private WorkspaceAccessContext access(HttpServletRequest request, String workspaceId) {
        return workspaceService.access(authenticatedUser(request), workspaceId);
    }

    private String requestId(HttpServletRequest request) {
        Object value = request.getAttribute(HttpRequestLoggingFilter.REQUEST_ID_ATTRIBUTE);
        return value == null ? "unknown" : value.toString();
    }

    private void record(AppUser actor, String workspaceId, AuditAction action, String resourceType,
                        String resourceId, AuditOutcome outcome, String reasonCode, String requestId) {
        try {
            auditService.record(actor, workspaceId, action, resourceType, resourceId, outcome, reasonCode, requestId);
        } catch (RuntimeException auditException) {
            log.error("Business audit persistence failed action={} outcome={}", action, outcome);
        }
    }
}
