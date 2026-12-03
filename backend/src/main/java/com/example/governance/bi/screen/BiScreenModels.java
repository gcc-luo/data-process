package com.example.governance.bi.screen;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;

/** Request/response records for BI data screens. */
public final class BiScreenModels {
    private BiScreenModels() {}

    public record TreeNode(
            long id, Long parentId, String name, String nodeType, int sortOrder,
            Long screenId, String status, Instant updatedAt) {}

    public record ScreenDetail(
            long id,
            long groupId,
            Long parentId,
            String name,
            String description,
            String status,
            JsonNode config,
            JsonNode pages,
            Instant createdAt,
            Instant updatedAt) {}

    public record SaveScreenRequest(
            Long parentId,
            String name,
            String description,
            JsonNode config,
            JsonNode pages) {}
}
