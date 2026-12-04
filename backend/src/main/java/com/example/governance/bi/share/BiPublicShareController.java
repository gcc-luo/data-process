package com.example.governance.bi.share;

import com.example.governance.bi.chart.BiChartModels.ChartDataRequest;
import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.DashboardDetail;
import com.example.governance.bi.chart.BiChartModels.FieldValuesRequest;
import com.example.governance.bi.chart.BiChartQueryEngine;
import com.example.governance.bi.chart.BiChartStore;
import com.example.governance.bi.dashboard.BiDashboardStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.bi.screen.BiScreenModels.ScreenDetail;
import com.example.governance.bi.screen.BiScreenStore;
import com.example.governance.bi.share.BiShareModels.ExcelExportRequest;
import com.example.governance.bi.share.BiShareModels.PublicShareContent;
import com.example.governance.bi.share.BiShareModels.PublicShareMeta;
import com.example.governance.bi.share.BiShareModels.PublicShareVerifyRequest;
import com.example.governance.bi.share.BiShareModels.PublicShareVerifyResponse;
import com.example.governance.bi.share.BiShareModels.ShareRecord;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Unauthenticated endpoints to inspect, unlock, query, and export publicly shared BI screens/dashboards. */
@RestController
@RequestMapping("/api/public/bi/shares/{token}")
public class BiPublicShareController {
    private static final String ACCESS_TOKEN_HEADER = "X-Share-Access-Token";

    private final BiShareStore shares;
    private final BiScreenStore screens;
    private final BiDashboardStore dashboards;
    private final BiChartStore charts;
    private final BiChartQueryEngine queryEngine;

    public BiPublicShareController(
            BiShareStore shares,
            BiScreenStore screens,
            BiDashboardStore dashboards,
            BiChartStore charts,
            BiChartQueryEngine queryEngine) {
        this.shares = shares;
        this.screens = screens;
        this.dashboards = dashboards;
        this.charts = charts;
        this.queryEngine = queryEngine;
    }

    @GetMapping("/meta")
    public ResponseEntity<?> meta(@PathVariable String token) {
        ResolvedShare resolved = resolvePublishedShare(token);
        return ResponseEntity.ok(new PublicShareMeta(
                true,
                false,
                resolved.share().resourceType(),
                resolved.name(),
                resolved.share().hasPassword(),
                resolved.share().expiresAt()));
    }

    @PostMapping("/verify")
    public ResponseEntity<?> verify(
            @PathVariable String token,
            @RequestBody(required = false) PublicShareVerifyRequest req) {
        ResolvedShare resolved = resolvePublishedShare(token);
        String rawPassword = req == null ? "" : req.password();
        if (!shares.matchesPassword(resolved.share(), rawPassword)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "访问密码错误"));
        }
        BiShareStore.IssuedAccessToken issued = shares.issueAccessToken(resolved.share());
        return ResponseEntity.ok(new PublicShareVerifyResponse(issued.accessToken(), issued.expiresAt()));
    }

    @GetMapping("/content")
    public PublicShareContent content(
            @PathVariable String token,
            @RequestHeader(value = ACCESS_TOKEN_HEADER, required = false) String accessToken) {
        ResolvedShare resolved = requireAuthorizedShare(token, accessToken);
        if ("SCREEN".equals(resolved.share().resourceType())) {
            ScreenDetail screen = resolved.screen();
            return new PublicShareContent(
                    "SCREEN", screen.id(), screen.name(), screen.description(), screen, null, List.of());
        }
        DashboardDetail dashboard = resolved.dashboard();
        List<ChartDetail> chartList = charts.listByDashboard(dashboard.id());
        return new PublicShareContent(
                "DASHBOARD", dashboard.id(), dashboard.name(), dashboard.description(), null, dashboard, chartList);
    }

    @PostMapping("/chart-data")
    public ResponseEntity<?> chartData(
            @PathVariable String token,
            @RequestHeader(value = ACCESS_TOKEN_HEADER, required = false) String accessToken,
            @RequestBody(required = false) ChartDataRequest req) {
        ResolvedShare resolved = requireAuthorizedShare(token, accessToken);
        if (req == null || req.datasetId() == null) {
            throw new IllegalArgumentException("图表查询请求不能为空");
        }
        assertDatasetAllowed(resolved, req.datasetId());
        try {
            return ResponseEntity.ok(queryEngine.queryChartData(req));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", safe(ex.getMessage(), "图表数据查询失败")));
        }
    }

    @PostMapping("/field-values")
    public ResponseEntity<?> fieldValues(
            @PathVariable String token,
            @RequestHeader(value = ACCESS_TOKEN_HEADER, required = false) String accessToken,
            @RequestBody(required = false) FieldValuesRequest req) {
        ResolvedShare resolved = requireAuthorizedShare(token, accessToken);
        if (req == null || req.datasetId() == null) {
            throw new IllegalArgumentException("字段候选值查询请求不能为空");
        }
        assertDatasetAllowed(resolved, req.datasetId());
        try {
            return ResponseEntity.ok(queryEngine.queryFieldValues(req));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", safe(ex.getMessage(), "字段候选值查询失败")));
        }
    }

    @PostMapping("/export/excel")
    public ResponseEntity<byte[]> exportExcel(
            @PathVariable String token,
            @RequestHeader(value = ACCESS_TOKEN_HEADER, required = false) String accessToken,
            @RequestBody(required = false) ExcelExportRequest req) {
        ResolvedShare resolved = requireAuthorizedShare(token, accessToken);
        Set<Long> allowed = allowedDatasetIds(resolved);
        byte[] bytes = BiExcelExporter.buildWorkbookBytes(req, queryEngine, allowed);
        String title = (req != null && req.title() != null && !req.title().isBlank()) ? req.title() : resolved.name();
        return BiExcelExporter.toDownloadResponse(title, bytes);
    }

    private ResolvedShare requireAuthorizedShare(String token, String accessToken) {
        ResolvedShare resolved = resolvePublishedShare(token);
        if (resolved.share().hasPassword() && !shares.verifyAccessToken(resolved.share(), accessToken)) {
            throw new ShareUnauthorizedException("请输入正确的分享访问密码");
        }
        return resolved;
    }

    private ResolvedShare resolvePublishedShare(String token) {
        ShareRecord share = shares.findByToken(token)
                .filter(ShareRecord::enabled)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "分享链接不存在或已关闭"));
        if (share.isExpired(Instant.now())) {
            throw new ShareExpiredException("分享链接已过期");
        }
        if ("SCREEN".equals(share.resourceType())) {
            ScreenDetail screen = screens.find(share.resourceId(), true)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "分享的大屏未发布或已撤回"));
            return new ResolvedShare(share, screen.name(), screen, null);
        }
        DashboardDetail dashboard = dashboards.find(share.resourceId())
                .filter(d -> "PUBLISHED".equals(d.status()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "分享的仪表板未发布或已撤回"));
        return new ResolvedShare(share, dashboard.name(), null, dashboard);
    }

    private void assertDatasetAllowed(ResolvedShare resolved, long datasetId) {
        if (!allowedDatasetIds(resolved).contains(datasetId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前分享链接无权访问该数据集");
        }
    }

    private Set<Long> allowedDatasetIds(ResolvedShare resolved) {
        if ("SCREEN".equals(resolved.share().resourceType())) {
            return BiScreenStore.extractDatasetIds(resolved.screen().pages());
        }
        Set<Long> ids = new HashSet<>();
        for (ChartDetail chart : charts.listByDashboard(resolved.dashboard().id())) {
            if (chart.datasetId() > 0) {
                ids.add(chart.datasetId());
            }
        }
        // Also collect datasetIds from filter widgets in dashboard layout
        if (resolved.dashboard().layout() != null && resolved.dashboard().layout().isArray()) {
            for (var item : resolved.dashboard().layout()) {
                if ("filter".equals(item.path("type").asText())) {
                    long dsId = item.path("widget").path("datasetId").longValue();
                    if (dsId > 0) ids.add(dsId);
                }
            }
        }
        return Set.copyOf(ids);
    }

    private record ResolvedShare(
            ShareRecord share,
            String name,
            ScreenDetail screen,
            DashboardDetail dashboard) {}

    private static class ShareExpiredException extends RuntimeException {
        ShareExpiredException(String message) { super(message); }
    }

    private static class ShareUnauthorizedException extends RuntimeException {
        ShareUnauthorizedException(String message) { super(message); }
    }

    @ExceptionHandler(ShareExpiredException.class)
    ResponseEntity<Map<String, Object>> expired(ShareExpiredException ex) {
        return ResponseEntity.status(HttpStatus.GONE)
                .body(Map.of("error", ex.getMessage(), "expired", true));
    }

    @ExceptionHandler(ShareUnauthorizedException.class)
    ResponseEntity<Map<String, Object>> unauthorized(ShareUnauthorizedException ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", ex.getMessage(), "requiresPassword", true));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", safe(ex.getMessage(), "请求参数无效")));
    }

    @ExceptionHandler(BiQueryEngine.BiQueryTimeoutException.class)
    ResponseEntity<Map<String, String>> timeout(BiQueryEngine.BiQueryTimeoutException ex) {
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(Map.of("error", safe(ex.getMessage(), "查询执行超时")));
    }

    private static String safe(String msg, String fallback) {
        return msg == null || msg.isBlank() ? fallback : msg;
    }
}
