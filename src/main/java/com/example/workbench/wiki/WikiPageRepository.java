package com.example.workbench.wiki;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface WikiPageRepository extends JpaRepository<WikiPageEntity, String> {

    List<WikiPageEntity> findByWorkspaceIdOrderByTitleAsc(String workspaceId);

    Optional<WikiPageEntity> findByWorkspaceIdAndSlug(String workspaceId, String slug);

    Optional<WikiPageEntity> findByWorkspaceIdAndTitleIgnoreCase(String workspaceId, String title);

    /** 批量沉淀的幂等查询：同一份来源文档已沉淀过的页面（可能被用户手工改过）。 */
    Optional<WikiPageEntity> findFirstByWorkspaceIdAndSourceTypeAndSourceRefOrderByUpdatedAtDesc(
            String workspaceId, String sourceType, String sourceRef);

    List<WikiPageEntity> findByParentId(String parentId);

    long countByWorkspaceIdAndSlug(String workspaceId, String slug);

    long countByWorkspaceIdAndSlugAndIdNot(String workspaceId, String slug, String id);
}
