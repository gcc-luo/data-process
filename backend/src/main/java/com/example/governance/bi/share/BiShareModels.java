package com.example.governance.bi.share;

import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.ChartQueryConfig;
import com.example.governance.bi.chart.BiChartModels.DashboardDetail;
import com.example.governance.bi.chart.BiChartModels.DrillStep;
import com.example.governance.bi.chart.BiChartModels.FilterCondition;
import com.example.governance.bi.screen.BiScreenModels.ScreenDetail;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request and response records for BI public sharing and workbook export. */
public final class BiShareModels {
    private BiShareModels() {}

    public record ShareRecord(
            long id,
            String token,
            String resourceType,
            long resourceId,
            String passwordHash,
            Instant expiresAt,
            boolean enabled,
            long createdBy,
            Instant createdAt,
            Instant updatedAt) {
        public boolean hasPassword() {
            return passwordHash != null && !passwordHash.isBlank();
        }

        public boolean isExpired(Instant now) {
            return expiresAt != null && expiresAt.isBefore(now);
        }
    }

    public record ShareView(
            long id,
            String token,
            String resourceType,
            long resourceId,
            boolean hasPassword,
            Instant expiresAt,
            boolean enabled,
            Instant updatedAt) {
        public static ShareView from(ShareRecord record) {
            return new ShareView(
                    record.id(),
                    record.token(),
                    record.resourceType(),
                    record.resourceId(),
                    record.hasPassword(),
                    record.expiresAt(),
                    record.enabled(),
                    record.updatedAt());
        }
    }

    public record SaveShareRequest(
            Boolean enabled,
            String password,
            Boolean clearPassword,
            Instant expiresAt,
            Boolean regenerateToken) {}

    public record PublicShareMeta(
            boolean valid,
            boolean expired,
            String resourceType,
            String name,
            boolean requiresPassword,
            Instant expiresAt) {}

    public record PublicShareVerifyRequest(String password) {}

    public record PublicShareVerifyResponse(
            String accessToken,
            Instant expiresAt) {}

    public record PublicShareContent(
            String resourceType,
            long resourceId,
            String name,
            String description,
            ScreenDetail screen,
            DashboardDetail dashboard,
            List<ChartDetail> charts) {}

    public record ExcelExportSheet(
            String name,
            Long datasetId,
            ChartQueryConfig queryConfig,
            Map<String, String> sqlParamValues,
            List<FilterCondition> extraFilters,
            List<DrillStep> drillPath) {}

    public record ExcelExportRequest(
            String title,
            List<ExcelExportSheet> sheets) {}
}
