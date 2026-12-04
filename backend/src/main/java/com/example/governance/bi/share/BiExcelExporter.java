package com.example.governance.bi.share;

import com.example.governance.bi.chart.BiChartModels.ChartDataColumn;
import com.example.governance.bi.chart.BiChartModels.ChartDataRequest;
import com.example.governance.bi.chart.BiChartModels.ChartDataResult;
import com.example.governance.bi.chart.BiChartQueryEngine;
import com.example.governance.bi.share.BiShareModels.ExcelExportRequest;
import com.example.governance.bi.share.BiShareModels.ExcelExportSheet;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Shared multi-sheet Excel (.xlsx) workbook exporter for BI screens, dashboards, and public shares. */
public final class BiExcelExporter {
    private static final int MAX_SHEETS = 24;
    private static final int MAX_COLUMN_WIDTH_CHARS = 44;
    private static final int MIN_COLUMN_WIDTH_CHARS = 10;
    private static final Pattern INVALID_SHEET_CHARS = Pattern.compile("[:\\\\/?*\\[\\]]");
    private static final Pattern INVALID_FILE_CHARS = Pattern.compile("[\\\\/:*?\"<>|]");
    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private BiExcelExporter() {}

    public static byte[] buildWorkbookBytes(
            ExcelExportRequest request,
            BiChartQueryEngine engine,
            Set<Long> allowedDatasetIds) {
        if (request == null || request.sheets() == null || request.sheets().isEmpty()) {
            throw new IllegalArgumentException("没有可导出的图表数据");
        }
        List<ExcelExportSheet> sheets = request.sheets();
        if (sheets.size() > MAX_SHEETS) {
            throw new IllegalArgumentException("单次最多导出 " + MAX_SHEETS + " 个工作表");
        }

        try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = createHeaderStyle(workbook);
            Set<String> usedNames = new HashSet<>();

            for (int idx = 0; idx < sheets.size(); idx++) {
                ExcelExportSheet sheetReq = sheets.get(idx);
                if (sheetReq == null || sheetReq.datasetId() == null || sheetReq.queryConfig() == null) {
                    throw new IllegalArgumentException("工作表配置无效");
                }
                if (allowedDatasetIds != null && !allowedDatasetIds.contains(sheetReq.datasetId())) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权导出未授权数据集");
                }

                ChartDataResult result = engine.queryChartData(new ChartDataRequest(
                        sheetReq.datasetId(),
                        sheetReq.queryConfig(),
                        sheetReq.sqlParamValues(),
                        sheetReq.extraFilters(),
                        sheetReq.drillPath()));

                String sheetName = uniqueSheetName(sheetReq.name(), idx + 1, usedNames);
                Sheet sheet = workbook.createSheet(sheetName);
                writeResultSheet(sheet, headerStyle, result);
            }

            workbook.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("生成 Excel 文件失败", ex);
        }
    }

    public static ResponseEntity<byte[]> toDownloadResponse(String title, byte[] bytes) {
        String safeTitle = sanitizeFileTitle(title);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(
                ContentDisposition.attachment()
                        .filename(safeTitle + ".xlsx", StandardCharsets.UTF_8)
                        .build());
        headers.setContentLength(bytes.length);
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    private static void writeResultSheet(Sheet sheet, CellStyle headerStyle, ChartDataResult result) {
        List<ChartDataColumn> columns = result.columns();
        int[] widths = new int[columns.size()];

        Row header = sheet.createRow(0);
        for (int c = 0; c < columns.size(); c++) {
            ChartDataColumn col = columns.get(c);
            String label = (col.label() != null && !col.label().isBlank()) ? col.label() : col.key();
            Cell cell = header.createCell(c);
            cell.setCellValue(label);
            cell.setCellStyle(headerStyle);
            widths[c] = Math.max(MIN_COLUMN_WIDTH_CHARS, displayLength(label));
        }

        List<Map<String, Object>> rows = result.rows();
        for (int r = 0; r < rows.size(); r++) {
            Row excelRow = sheet.createRow(r + 1);
            Map<String, Object> rowData = rows.get(r);
            for (int c = 0; c < columns.size(); c++) {
                String key = columns.get(c).key();
                Object val = rowData == null ? null : rowData.get(key);
                Cell cell = excelRow.createCell(c);
                int len = writeCellValue(cell, val);
                if (len > widths[c]) {
                    widths[c] = len;
                }
            }
        }

        for (int c = 0; c < widths.length; c++) {
            int bounded = Math.min(MAX_COLUMN_WIDTH_CHARS, Math.max(MIN_COLUMN_WIDTH_CHARS, widths[c] + 3));
            sheet.setColumnWidth(c, bounded * 256);
        }
    }

    private static int writeCellValue(Cell cell, Object val) {
        if (val == null) {
            cell.setBlank();
            return 0;
        }
        if (val instanceof Number num) {
            double d = num.doubleValue();
            if (Double.isFinite(d)) {
                cell.setCellValue(d);
                return num.toString().length();
            }
        }
        if (val instanceof Boolean b) {
            cell.setCellValue(b);
            return 5;
        }
        String text = String.valueOf(val);
        if (text.length() > 32767) {
            text = text.substring(0, 32767);
        }
        cell.setCellValue(text);
        return displayLength(text);
    }

    private static int displayLength(String text) {
        if (text == null || text.isEmpty()) return 0;
        int len = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            len += ch > 127 ? 2 : 1;
        }
        return len;
    }

    private static CellStyle createHeaderStyle(XSSFWorkbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setBorderBottom(BorderStyle.THIN);
        return style;
    }

    private static String uniqueSheetName(String rawName, int index, Set<String> usedNames) {
        String base = rawName == null ? "" : INVALID_SHEET_CHARS.matcher(rawName).replaceAll("_").trim();
        if (base.isEmpty()) {
            base = "工作表" + index;
        }
        if (base.length() > 31) {
            base = base.substring(0, 31);
        }
        String candidate = base;
        int seq = 2;
        while (!usedNames.add(candidate.toLowerCase())) {
            String suffix = "_" + seq++;
            int maxBaseLen = Math.max(1, 31 - suffix.length());
            candidate = (base.length() > maxBaseLen ? base.substring(0, maxBaseLen) : base) + suffix;
        }
        return candidate;
    }

    private static String sanitizeFileTitle(String title) {
        String clean = title == null ? "" : INVALID_FILE_CHARS.matcher(title).replaceAll("_").trim();
        return clean.isEmpty() ? "bi-export" : (clean.length() > 80 ? clean.substring(0, 80) : clean);
    }
}
