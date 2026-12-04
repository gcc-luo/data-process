package com.example.governance.bi.chart;

import com.example.governance.bi.chart.BiChartModels.ChartDataRequest;
import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.FieldValuesRequest;
import com.example.governance.bi.chart.BiChartModels.SaveChartRequest;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/** REST API for BI chart definitions, chart data queries, and filter candidate-value queries. */
@RestController
@RequestMapping("/api/bi")
public class BiChartController {

    private final BiChartStore charts;
    private final BiChartQueryEngine engine;
    private final AuditLog audit;

    public BiChartController(
            BiChartStore charts,
            BiChartQueryEngine engine,
            AuditLog audit) {
        this.charts = charts;
        this.engine = engine;
        this.audit = audit;
    }

    @GetMapping("/charts/dashboard/{dashboardId}")
    public List<ChartDetail> listByDashboard(@PathVariable long dashboardId) {
        return charts.listByDashboard(dashboardId);
    }

    @PostMapping("/charts")
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody(required = false) SaveChartRequest req,
            Authentication auth) {
        userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("图表请求不能为空");
        }
        long id = charts.create(req);
        audit.success(auth, "bi.chart.create", "bi_chart", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/charts/{id}")
    public ResponseEntity<Void> update(
            @PathVariable long id,
            @RequestBody(required = false) SaveChartRequest req,
            Authentication auth) {
        userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("图表请求不能为空");
        }
        if (!charts.update(id, req)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.chart.update", "bi_chart", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/charts/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!charts.delete(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.chart.delete", "bi_chart", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping({"/charts/data", "/screens/chart-data"})
    public ResponseEntity<?> data(@RequestBody(required = false) ChartDataRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("图表查询请求不能为空");
        }
        try {
            return ResponseEntity.ok(engine.queryChartData(req));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", safeMessage(ex.getMessage(), "图表数据查询失败")));
        }
    }

    @PostMapping({"/charts/field-values", "/screens/field-values"})
    public ResponseEntity<?> fieldValues(@RequestBody(required = false) FieldValuesRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("字段候选值查询请求不能为空");
        }
        try {
            return ResponseEntity.ok(engine.queryFieldValues(req));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", safeMessage(ex.getMessage(), "字段候选值查询失败")));
        }
    }

    @ExceptionHandler(BiQueryEngine.BiQueryTimeoutException.class)
    ResponseEntity<Map<String, String>> timeout(BiQueryEngine.BiQueryTimeoutException ex) {
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(Map.of("error", safeMessage(ex.getMessage(), "查询执行超时")));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", safeMessage(ex.getMessage(), "请求参数无效")));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String, String>> conflict(DataIntegrityViolationException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "操作与现有数据冲突"));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> internalError(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", safeMessage(ex.getMessage(), "图表内部状态异常")));
    }

    private static long userId(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof AccountPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return principal.id();
    }

    private static String safeMessage(String message, String fallback) {
        return (message == null || message.isBlank()) ? fallback : message;
    }
}
