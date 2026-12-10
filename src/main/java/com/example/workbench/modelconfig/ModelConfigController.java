package com.example.workbench.modelconfig;

import com.example.workbench.auth.AppUser;
import com.example.workbench.auth.AuthFilter;
import com.example.workbench.audit.AuditAction;
import com.example.workbench.audit.AuditOutcome;
import com.example.workbench.audit.AuditService;
import com.example.workbench.config.HttpRequestLoggingFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/model-config")
public class ModelConfigController {

    private static final Logger log = LoggerFactory.getLogger(ModelConfigController.class);

    private final AiModelService aiModelService;
    private final UserModelConfigService userModelConfigService;
    private final AuditService auditService;

    public ModelConfigController(AiModelService aiModelService, UserModelConfigService userModelConfigService,
                                 AuditService auditService) {
        this.aiModelService = aiModelService;
        this.userModelConfigService = userModelConfigService;
        this.auditService = auditService;
    }

    @GetMapping("/pool")
    public List<AiModelResponse> pool(HttpServletRequest request) {
        return aiModelService.list(user(request));
    }

    @GetMapping("/me/pool")
    public List<AiModelResponse> personalPool(HttpServletRequest request) {
        return aiModelService.listPersonal(user(request));
    }

    @PostMapping("/me/pool")
    @ResponseStatus(HttpStatus.CREATED)
    public AiModelResponse createPersonal(@Valid @RequestBody AiModelRequest body, HttpServletRequest request) {
        return aiModelService.createPersonal(user(request), body);
    }

    @PutMapping("/me/pool/{id}")
    public AiModelResponse updatePersonal(@PathVariable Long id, @Valid @RequestBody AiModelRequest body,
                                          HttpServletRequest request) {
        return aiModelService.updatePersonal(user(request), id, body);
    }

    @PostMapping("/me/pool/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void testPersonalConfig(@Valid @RequestBody AiModelRequest body, HttpServletRequest request) {
        aiModelService.testPersonalConfig(user(request), body);
    }

    @DeleteMapping("/me/pool/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePersonal(@PathVariable Long id, HttpServletRequest request) {
        aiModelService.deletePersonal(user(request), id);
    }

    @PostMapping("/me/pool/{id}/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void testPersonal(@PathVariable Long id, HttpServletRequest request) {
        aiModelService.testConnect(user(request), id);
    }

    @PostMapping("/pool")
    @ResponseStatus(HttpStatus.CREATED)
    public AiModelResponse create(@Valid @RequestBody AiModelRequest body, HttpServletRequest request) {
        return audited(request, AuditAction.MODEL_CONFIG_CREATE, "pending", () -> {
            AiModelResponse result = aiModelService.create(user(request), body);
            audit(request, AuditAction.MODEL_CONFIG_CREATE, String.valueOf(result.id()), AuditOutcome.SUCCESS, "NONE");
            return result;
        });
    }

    @PutMapping("/pool/{id}")
    public AiModelResponse update(@PathVariable Long id, @Valid @RequestBody AiModelRequest body,
                                  HttpServletRequest request) {
        return audited(request, AuditAction.MODEL_CONFIG_UPDATE, String.valueOf(id), () -> {
            AiModelResponse result = aiModelService.update(user(request), id, body);
            audit(request, AuditAction.MODEL_CONFIG_UPDATE, String.valueOf(id), AuditOutcome.SUCCESS, "NONE");
            return result;
        });
    }

    @DeleteMapping("/pool/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id, HttpServletRequest request) {
        audited(request, AuditAction.MODEL_CONFIG_DELETE, String.valueOf(id), () -> {
            aiModelService.delete(user(request), id);
            audit(request, AuditAction.MODEL_CONFIG_DELETE, String.valueOf(id), AuditOutcome.SUCCESS, "NONE");
            return null;
        });
    }

    @PutMapping("/pool/{id}/default")
    public AiModelResponse setDefault(@PathVariable Long id, HttpServletRequest request) {
        return audited(request, AuditAction.MODEL_CONFIG_DEFAULT_CHANGE, String.valueOf(id), () -> {
            AiModelResponse result = aiModelService.setDefault(user(request), id);
            audit(request, AuditAction.MODEL_CONFIG_DEFAULT_CHANGE, String.valueOf(id), AuditOutcome.SUCCESS, "NONE");
            return result;
        });
    }

    @PostMapping("/pool/{id}/test")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void test(@PathVariable Long id, HttpServletRequest request) {
        aiModelService.testConnect(user(request), id);
    }

    @GetMapping("/me")
    public UserModelConfigResponse get(HttpServletRequest request) {
        return userModelConfigService.get(user(request));
    }

    @PutMapping("/me")
    public UserModelConfigResponse save(@Valid @RequestBody UserModelConfigRequest body, HttpServletRequest request) {
        return audited(request, AuditAction.PERSONAL_MODEL_CONFIG_CHANGE, String.valueOf(user(request).getPublicId()), () -> {
            UserModelConfigResponse result = userModelConfigService.save(user(request), body);
            audit(request, AuditAction.PERSONAL_MODEL_CONFIG_CHANGE, user(request).getPublicId(), AuditOutcome.SUCCESS, "NONE");
            return result;
        });
    }

    private AppUser user(HttpServletRequest request) {
        AppUser user = (AppUser) request.getAttribute(AuthFilter.AUTHENTICATED_USER_ATTRIBUTE);
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        return user;
    }

    private <T> T audited(HttpServletRequest request, AuditAction action, String resourceId, Action<T> operation) {
        try {
            return operation.run();
        } catch (RuntimeException exception) {
            audit(request, action, resourceId, auditService.outcome(exception), auditService.reasonCode(exception));
            throw exception;
        }
    }

    private void audit(HttpServletRequest request, AuditAction action, String resourceId, AuditOutcome outcome,
                       String reasonCode) {
        try {
            auditService.record(user(request), "system", action, "MODEL_CONFIG", resourceId, outcome, reasonCode,
                    requestId(request));
        } catch (RuntimeException exception) {
            // 审计失败留痕但不阻断模型配置操作，避免日志完全静默、事后无从追查。
            log.warn("审计写入失败 action={} resourceId={} outcome={} error={}",
                    action, resourceId, outcome, exception.toString());
        }
    }

    private String requestId(HttpServletRequest request) {
        Object value = request.getAttribute(HttpRequestLoggingFilter.REQUEST_ID_ATTRIBUTE);
        return value == null ? "unknown" : value.toString();
    }

    @FunctionalInterface
    private interface Action<T> {
        T run();
    }
}
