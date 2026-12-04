package com.example.governance.bi.share;

import com.example.governance.bi.chart.BiChartQueryEngine;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.bi.share.BiShareModels.ExcelExportRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Authenticated endpoints for exporting BI screens and dashboards as Excel workbooks. */
@RestController
@RequestMapping("/api/bi")
public class BiExportController {
    private final BiChartQueryEngine queryEngine;

    public BiExportController(BiChartQueryEngine queryEngine) {
        this.queryEngine = queryEngine;
    }

    @PostMapping({"/screens/export/excel", "/charts/export/excel"})
    public ResponseEntity<byte[]> exportExcel(@RequestBody(required = false) ExcelExportRequest request) {
        byte[] bytes = BiExcelExporter.buildWorkbookBytes(request, queryEngine, null);
        String title = request == null ? null : request.title();
        return BiExcelExporter.toDownloadResponse(title, bytes);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", safe(ex.getMessage(), "导出参数无效")));
    }

    @ExceptionHandler(BiQueryEngine.BiQueryTimeoutException.class)
    ResponseEntity<Map<String, String>> timeout(BiQueryEngine.BiQueryTimeoutException ex) {
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(Map.of("error", safe(ex.getMessage(), "导出查询超时")));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> internalError(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("error", safe(ex.getMessage(), "导出 Excel 失败")));
    }

    private static String safe(String msg, String fallback) {
        return msg == null || msg.isBlank() ? fallback : msg;
    }
}
