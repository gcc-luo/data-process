package com.example.governance.agent.file;

import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.CellValue;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Safe Excel (.xlsx/.xls) and CSV inspection and paginated reading service.
 * Enforces file size, row count, and directory-confinement limits.
 */
@Service
public class ExcelInspectionService {

    public static final long MAX_FILE_SIZE_BYTES = 20L * 1024 * 1024;
    public static final int MAX_ROWS_PER_SHEET = 5000;
    public static final int MAX_COLUMNS = 200;
    public static final int SAMPLE_ROW_COUNT = 3;
    public static final Set<String> SUPPORTED_EXTENSIONS = Set.of("xlsx", "xls", "csv");

    private static final int MAX_CSV_FIELD_CHARS = 65_536;
    private static final int MAX_CSV_LINE_CHARS = 262_144;
    private static final int TYPE_INFERENCE_LIMIT = 200;
    private static final String CSV_SHEET_NAME = "Sheet1";
    private static final Charset GB18030 = Charset.forName("GB18030");

    static {
        ZipSecureFile.setMinInflateRatio(0.05);
        ZipSecureFile.setMaxEntrySize(64L * 1024 * 1024);
        ZipSecureFile.setMaxTextSize(16L * 1024 * 1024);
    }

    private static final Pattern INTEGER_PATTERN = Pattern.compile("^-?\\d+$");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("^-?\\d+\\.\\d+$");
    private static final Pattern DATE_PATTERN = Pattern.compile(
            "^\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}([ T]\\d{1,2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?)?$");

    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter ISO_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record SheetMeta(
            String name,
            List<String> headers,
            int totalRows,
            Map<String, String> inferredTypes,
            List<Map<String, Object>> sampleRows,
            boolean truncated
    ) {}

    public record ExcelInspection(
            String fileName,
            String format,
            List<SheetMeta> sheets
    ) {}

    public record SheetPage(
            String sheetName,
            List<String> headers,
            int offset,
            int limit,
            int totalRows,
            List<Map<String, Object>> rows,
            boolean hasMore,
            boolean truncated
    ) {}

    /**
     * Resolves {@code storagePath} against {@code baseDir} and rejects path traversal,
     * out-of-bounds absolute paths, null bytes, and symlink escapes.
     */
    public Path resolveSafePath(Path baseDir, String storagePath) {
        Objects.requireNonNull(baseDir, "baseDir");
        if (storagePath == null || storagePath.isBlank()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        if (storagePath.indexOf('\0') >= 0) {
            throw new SecurityException("非法文件路径：包含空字节");
        }
        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        Path candidate = Path.of(storagePath.trim());
        Path resolved = candidate.isAbsolute()
                ? candidate.normalize()
                : normalizedBase.resolve(candidate).normalize();
        if (!resolved.startsWith(normalizedBase)) {
            throw new SecurityException("非法文件路径：超出允许目录");
        }
        // Reject any symbolic link (including dangling symlinks) at the target or any ancestor below baseDir.
        Path cursor = resolved;
        while (cursor != null && !cursor.equals(normalizedBase) && cursor.startsWith(normalizedBase)) {
            if (Files.isSymbolicLink(cursor)) {
                throw new SecurityException("非法文件路径：不允许符号链接");
            }
            cursor = cursor.getParent();
        }
        if (Files.exists(normalizedBase, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Path realBase = normalizedBase.toRealPath();
                Path ancestor = resolved;
                while (ancestor != null && !Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
                    ancestor = ancestor.getParent();
                }
                if (ancestor != null && !ancestor.toRealPath().startsWith(realBase)) {
                    throw new SecurityException("非法文件路径：检测到符号链接越界");
                }
            } catch (IOException ex) {
                throw new SecurityException("校验文件路径失败", ex);
            }
        }
        return resolved;
    }

    /** Extracts lowercase file extension without leading dot, or empty string if absent. */
    public static String extractExtension(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }

    /** Inspects an Excel (.xlsx/.xls) or CSV file and returns sheet metadata and samples. */
    public ExcelInspection inspect(Path path) throws IOException {
        String format = validateFileAndFormat(path);
        String fileName = path.getFileName().toString();
        if ("csv".equals(format)) {
            SheetMeta sheet = inspectCsv(path);
            return new ExcelInspection(fileName, "csv", List.of(sheet));
        }
        try (Workbook workbook = WorkbookFactory.create(path.toFile(), null, true)) {
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            FormulaEvaluator evaluator = safeCreateEvaluator(workbook);
            List<SheetMeta> sheets = new ArrayList<>();
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                Sheet sheet = workbook.getSheetAt(i);
                sheets.add(inspectExcelSheet(sheet, formatter, evaluator));
            }
            return new ExcelInspection(fileName, format, sheets);
        } catch (IOException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("无法解析 Excel 文件: " + ex.getMessage(), ex);
        }
    }

    /** Reads a slice of rows as ordered maps keyed by column header. */
    public List<Map<String, Object>> readRows(Path path, String sheetName, int offset, int limit) throws IOException {
        return readPage(path, sheetName, offset, limit).rows();
    }

    /** Reads a paginated slice of rows along with header and total row metadata. */
    public SheetPage readPage(Path path, String sheetName, int offset, int limit) throws IOException {
        if (offset < 0) {
            throw new IllegalArgumentException("offset 不能为负数");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        String format = validateFileAndFormat(path);
        if ("csv".equals(format)) {
            if (sheetName != null && !sheetName.isBlank() && !CSV_SHEET_NAME.equals(sheetName.trim())) {
                throw new IllegalArgumentException("Sheet 不存在: " + sheetName);
            }
            return readCsvPage(path, offset, limit);
        }
        try (Workbook workbook = WorkbookFactory.create(path.toFile(), null, true)) {
            Sheet sheet = resolveExcelSheet(workbook, sheetName);
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            FormulaEvaluator evaluator = safeCreateEvaluator(workbook);
            return readExcelPage(sheet, formatter, evaluator, offset, limit);
        } catch (IOException ex) {
            throw ex;
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("无法读取 Excel 文件: " + ex.getMessage(), ex);
        }
    }

    private String validateFileAndFormat(Path path) throws IOException {
        if (path == null || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException("附件文件不存在");
        }
        long size = Files.size(path);
        if (size > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("文件大小超过 20MB 限制");
        }
        String ext = extractExtension(path.getFileName().toString());
        if (!SUPPORTED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("不支持的文件类型: " + (ext.isEmpty() ? "(无扩展名)" : "." + ext));
        }
        return ext;
    }

    private Sheet resolveExcelSheet(Workbook workbook, String sheetName) {
        if (workbook.getNumberOfSheets() == 0) {
            throw new IllegalArgumentException("Excel 文件不包含任何工作表");
        }
        if (sheetName == null || sheetName.isBlank()) {
            return workbook.getSheetAt(0);
        }
        Sheet target = workbook.getSheet(sheetName.trim());
        if (target == null) {
            throw new IllegalArgumentException("Sheet 不存在: " + sheetName);
        }
        return target;
    }

    private SheetMeta inspectExcelSheet(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        HeaderLayout headerLayout = findExcelHeader(sheet, formatter, evaluator);
        if (headerLayout == null) {
            return new SheetMeta(sheet.getSheetName(), List.of(), 0, Map.of(), List.of(), false);
        }
        List<String> headers = headerLayout.headers();
        List<Integer> colIndices = headerLayout.colIndices();
        List<String> columnTypes = new ArrayList<>(headers.size());
        for (int i = 0; i < headers.size(); i++) {
            columnTypes.add(null);
        }
        List<Map<String, Object>> sampleRows = new ArrayList<>(SAMPLE_ROW_COUNT);
        int totalRows = 0;
        boolean truncated = false;

        int lastRow = sheet.getLastRowNum();
        for (int r = headerLayout.rowIndex() + 1; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (isExcelRowEmpty(row, colIndices, formatter, evaluator)) {
                continue;
            }
            if (totalRows >= MAX_ROWS_PER_SHEET) {
                truncated = true;
                break;
            }
            boolean needSample = sampleRows.size() < SAMPLE_ROW_COUNT;
            boolean needType = totalRows < TYPE_INFERENCE_LIMIT;
            Map<String, Object> mapped = needSample ? new LinkedHashMap<>(headers.size()) : null;

            for (int c = 0; c < headers.size(); c++) {
                Cell cell = row.getCell(colIndices.get(c));
                String text = (needSample || needType) ? formatCell(cell, formatter, evaluator) : "";
                if (needSample) {
                    mapped.put(headers.get(c), text);
                }
                if (needType && !text.isBlank()) {
                    String cellKind = inferExcelCellType(cell, text, evaluator);
                    columnTypes.set(c, mergeType(columnTypes.get(c), cellKind));
                }
            }
            if (needSample) {
                sampleRows.add(mapped);
            }
            totalRows++;
        }

        Map<String, String> inferredTypes = new LinkedHashMap<>(headers.size());
        for (int c = 0; c < headers.size(); c++) {
            String t = columnTypes.get(c);
            inferredTypes.put(headers.get(c), t == null ? "STRING" : t);
        }
        return new SheetMeta(sheet.getSheetName(), headers, totalRows, inferredTypes, sampleRows, truncated);
    }

    private SheetPage readExcelPage(
            Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator, int offset, int limit) {
        HeaderLayout headerLayout = findExcelHeader(sheet, formatter, evaluator);
        if (headerLayout == null) {
            return new SheetPage(sheet.getSheetName(), List.of(), offset, limit, 0, List.of(), false, false);
        }
        List<String> headers = headerLayout.headers();
        List<Integer> colIndices = headerLayout.colIndices();
        List<Map<String, Object>> pageRows = new ArrayList<>();
        int totalRows = 0;
        boolean truncated = false;

        int lastRow = sheet.getLastRowNum();
        for (int r = headerLayout.rowIndex() + 1; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (isExcelRowEmpty(row, colIndices, formatter, evaluator)) {
                continue;
            }
            if (totalRows >= MAX_ROWS_PER_SHEET) {
                truncated = true;
                break;
            }
            if (totalRows >= offset && pageRows.size() < limit) {
                Map<String, Object> mapped = new LinkedHashMap<>(headers.size());
                for (int c = 0; c < headers.size(); c++) {
                    Cell cell = row.getCell(colIndices.get(c));
                    mapped.put(headers.get(c), formatCell(cell, formatter, evaluator));
                }
                pageRows.add(mapped);
            }
            totalRows++;
        }
        boolean hasMore = offset + pageRows.size() < totalRows;
        return new SheetPage(sheet.getSheetName(), headers, offset, limit, totalRows, pageRows, hasMore, truncated);
    }

    private HeaderLayout findExcelHeader(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        int firstRow = sheet.getFirstRowNum();
        int lastRow = sheet.getLastRowNum();
        for (int r = firstRow; r <= lastRow; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            short firstCell = row.getFirstCellNum();
            short lastCell = row.getLastCellNum();
            if (firstCell < 0 || lastCell <= firstCell) {
                continue;
            }
            List<String> rawHeaders = new ArrayList<>();
            List<Integer> colIndices = new ArrayList<>();
            int lastNonBlank = -1;
            int colLimit = Math.min(lastCell, firstCell + MAX_COLUMNS);
            for (int c = firstCell; c < colLimit; c++) {
                String value = formatCell(row.getCell(c), formatter, evaluator).trim();
                if (!value.isEmpty()) {
                    lastNonBlank = rawHeaders.size();
                }
                rawHeaders.add(value);
                colIndices.add(c);
            }
            if (lastNonBlank >= 0) {
                return new HeaderLayout(
                        r,
                        normalizeHeaders(rawHeaders.subList(0, lastNonBlank + 1)),
                        List.copyOf(colIndices.subList(0, lastNonBlank + 1)));
            }
        }
        return null;
    }

    private boolean isExcelRowEmpty(
            Row row, List<Integer> colIndices, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (row == null) {
            return true;
        }
        for (int colIndex : colIndices) {
            if (!formatCell(row.getCell(colIndex), formatter, evaluator).isBlank()) {
                return false;
            }
        }
        return true;
    }

    private FormulaEvaluator safeCreateEvaluator(Workbook workbook) {
        try {
            return workbook.getCreationHelper().createFormulaEvaluator();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private String formatCell(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType();
        if (type == CellType.BLANK) {
            return "";
        }
        if (type == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            return formatExcelDate(cell);
        }
        if (type == CellType.FORMULA) {
            if (evaluator != null) {
                try {
                    CellValue evaluated = evaluator.evaluate(cell);
                    if (evaluated == null) {
                        return "";
                    }
                    return switch (evaluated.getCellType()) {
                        case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                                ? formatLocalDateTime(DateUtil.getLocalDateTime(evaluated.getNumberValue()))
                                : formatter.formatCellValue(cell, evaluator);
                        case STRING -> evaluated.getStringValue() == null ? "" : evaluated.getStringValue();
                        case BOOLEAN -> String.valueOf(evaluated.getBooleanValue());
                        default -> "";
                    };
                } catch (RuntimeException ex) {
                    return formatCachedFormula(cell);
                }
            }
            return formatCachedFormula(cell);
        }
        return formatter.formatCellValue(cell);
    }

    private String formatCachedFormula(Cell cell) {
        try {
            return switch (cell.getCachedFormulaResultType()) {
                case NUMERIC -> DateUtil.isCellDateFormatted(cell)
                        ? formatExcelDate(cell)
                        : formatPlainNumber(cell.getNumericCellValue());
                case STRING -> cell.getStringCellValue();
                case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
                default -> "";
            };
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private String formatExcelDate(Cell cell) {
        return formatLocalDateTime(cell.getLocalDateTimeCellValue());
    }

    private String formatLocalDateTime(LocalDateTime dt) {
        if (dt == null) {
            return "";
        }
        boolean hasTime = dt.getHour() != 0 || dt.getMinute() != 0 || dt.getSecond() != 0;
        return hasTime ? dt.format(ISO_DATE_TIME) : dt.format(ISO_DATE);
    }

    private String formatPlainNumber(double value) {
        if (Double.isFinite(value) && Math.floor(value) == value
                && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
            return String.valueOf((long) value);
        }
        return String.valueOf(value);
    }

    private String inferExcelCellType(Cell cell, String text, FormulaEvaluator evaluator) {
        if (cell != null) {
            CellType effectiveType = cell.getCellType();
            if (effectiveType == CellType.FORMULA) {
                if (evaluator != null) {
                    try {
                        CellValue evaluated = evaluator.evaluate(cell);
                        effectiveType = evaluated == null ? CellType.BLANK : evaluated.getCellType();
                    } catch (RuntimeException ex) {
                        effectiveType = cell.getCachedFormulaResultType();
                    }
                } else {
                    effectiveType = cell.getCachedFormulaResultType();
                }
            }
            if (effectiveType == CellType.BOOLEAN) {
                return "BOOLEAN";
            }
            if (effectiveType == CellType.NUMERIC) {
                if (DateUtil.isCellDateFormatted(cell)) {
                    return "DATE";
                }
                double value = cell.getNumericCellValue();
                if (Double.isFinite(value) && Math.floor(value) == value
                        && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
                    return "INTEGER";
                }
                return "DECIMAL";
            }
        }
        return inferStringType(text);
    }

    private SheetMeta inspectCsv(Path path) throws IOException {
        try (BufferedReader reader = openCsvReader(path)) {
            List<String> headers = null;
            List<String> columnTypes = null;
            List<Map<String, Object>> sampleRows = new ArrayList<>(SAMPLE_ROW_COUNT);
            int totalRows = 0;
            boolean truncated = false;
            boolean firstRecord = true;

            List<String> record;
            while ((record = readCsvRecord(reader, firstRecord)) != null) {
                firstRecord = false;
                if (isCsvRowEmpty(record)) {
                    continue;
                }
                if (headers == null) {
                    headers = normalizeHeaders(record);
                    columnTypes = new ArrayList<>(headers.size());
                    for (int i = 0; i < headers.size(); i++) {
                        columnTypes.add(null);
                    }
                    continue;
                }
                if (totalRows >= MAX_ROWS_PER_SHEET) {
                    truncated = true;
                    break;
                }
                boolean needSample = sampleRows.size() < SAMPLE_ROW_COUNT;
                boolean needType = totalRows < TYPE_INFERENCE_LIMIT;
                Map<String, Object> mapped = needSample ? new LinkedHashMap<>(headers.size()) : null;
                for (int c = 0; c < headers.size(); c++) {
                    String value = c < record.size() ? record.get(c) : "";
                    if (needSample) {
                        mapped.put(headers.get(c), value);
                    }
                    if (needType && !value.isBlank()) {
                        columnTypes.set(c, mergeType(columnTypes.get(c), inferStringType(value)));
                    }
                }
                if (needSample) {
                    sampleRows.add(mapped);
                }
                totalRows++;
            }

            if (headers == null) {
                return new SheetMeta(CSV_SHEET_NAME, List.of(), 0, Map.of(), List.of(), false);
            }
            Map<String, String> inferredTypes = new LinkedHashMap<>(headers.size());
            for (int c = 0; c < headers.size(); c++) {
                String t = columnTypes.get(c);
                inferredTypes.put(headers.get(c), t == null ? "STRING" : t);
            }
            return new SheetMeta(CSV_SHEET_NAME, headers, totalRows, inferredTypes, sampleRows, truncated);
        }
    }

    private SheetPage readCsvPage(Path path, int offset, int limit) throws IOException {
        try (BufferedReader reader = openCsvReader(path)) {
            List<String> headers = null;
            List<Map<String, Object>> pageRows = new ArrayList<>();
            int totalRows = 0;
            boolean truncated = false;
            boolean firstRecord = true;

            List<String> record;
            while ((record = readCsvRecord(reader, firstRecord)) != null) {
                firstRecord = false;
                if (isCsvRowEmpty(record)) {
                    continue;
                }
                if (headers == null) {
                    headers = normalizeHeaders(record);
                    continue;
                }
                if (totalRows >= MAX_ROWS_PER_SHEET) {
                    truncated = true;
                    break;
                }
                if (totalRows >= offset && pageRows.size() < limit) {
                    Map<String, Object> mapped = new LinkedHashMap<>(headers.size());
                    for (int c = 0; c < headers.size(); c++) {
                        mapped.put(headers.get(c), c < record.size() ? record.get(c) : "");
                    }
                    pageRows.add(mapped);
                }
                totalRows++;
            }
            if (headers == null) {
                return new SheetPage(CSV_SHEET_NAME, List.of(), offset, limit, 0, List.of(), false, false);
            }
            boolean hasMore = offset + pageRows.size() < totalRows;
            return new SheetPage(CSV_SHEET_NAME, headers, offset, limit, totalRows, pageRows, hasMore, truncated);
        }
    }

    /**
     * Detects CSV encoding: UTF-8 BOM, UTF-16LE/BE BOM, strict UTF-8 streaming check,
     * falling back to GB18030 for legacy Chinese CSV files.
     */
    private BufferedReader openCsvReader(Path path) throws IOException {
        Charset charset = detectCsvCharset(path);
        BufferedInputStream bis = new BufferedInputStream(Files.newInputStream(path));
        skipBom(bis, charset);
        return new BufferedReader(new InputStreamReader(bis, charset));
    }

    private Charset detectCsvCharset(Path path) throws IOException {
        byte[] bom = new byte[3];
        int read;
        try (InputStream in = Files.newInputStream(path)) {
            read = in.read(bom);
        }
        if (read >= 3 && (bom[0] & 0xFF) == 0xEF && (bom[1] & 0xFF) == 0xBB && (bom[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (read >= 2 && (bom[0] & 0xFF) == 0xFF && (bom[1] & 0xFF) == 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        if (read >= 2 && (bom[0] & 0xFF) == 0xFE && (bom[1] & 0xFF) == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        return isValidUtf8(path) ? StandardCharsets.UTF_8 : GB18030;
    }

    private boolean isValidUtf8(Path path) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        byte[] inBuf = new byte[8192];
        char[] outBuf = new char[8192];
        ByteBuffer leftover = ByteBuffer.allocate(0);
        try (InputStream in = Files.newInputStream(path)) {
            int n;
            while ((n = in.read(inBuf)) != -1) {
                ByteBuffer input;
                if (leftover.hasRemaining()) {
                    input = ByteBuffer.allocate(leftover.remaining() + n);
                    input.put(leftover);
                    input.put(inBuf, 0, n);
                    input.flip();
                } else {
                    input = ByteBuffer.wrap(inBuf, 0, n);
                }
                CharBuffer out = CharBuffer.wrap(outBuf);
                while (true) {
                    out.clear();
                    CoderResult result = decoder.decode(input, out, false);
                    if (result.isMalformed() || result.isUnmappable()) {
                        return false;
                    }
                    if (result.isUnderflow()) {
                        break;
                    }
                }
                if (input.hasRemaining()) {
                    leftover = ByteBuffer.allocate(input.remaining());
                    leftover.put(input);
                    leftover.flip();
                } else {
                    leftover = ByteBuffer.allocate(0);
                }
            }
            CharBuffer out = CharBuffer.wrap(outBuf);
            CoderResult tail = decoder.decode(leftover, out, true);
            if (tail.isMalformed() || tail.isUnmappable()) {
                return false;
            }
            CoderResult flush = decoder.flush(out);
            return !flush.isMalformed() && !flush.isUnmappable();
        }
    }

    private void skipBom(BufferedInputStream bis, Charset charset) throws IOException {
        if (charset.equals(StandardCharsets.UTF_8)) {
            bis.mark(3);
            byte[] b = new byte[3];
            int n = bis.read(b);
            if (!(n == 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF)) {
                bis.reset();
            }
        } else if (charset.equals(StandardCharsets.UTF_16LE)) {
            bis.mark(2);
            byte[] b = new byte[2];
            int n = bis.read(b);
            if (!(n == 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE)) {
                bis.reset();
            }
        } else if (charset.equals(StandardCharsets.UTF_16BE)) {
            bis.mark(2);
            byte[] b = new byte[2];
            int n = bis.read(b);
            if (!(n == 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF)) {
                bis.reset();
            }
        }
    }

    /**
     * Reads one RFC 4180 CSV record with bounded field/line/column limits.
     * Supports quoted fields, escaped double quotes ({@code ""}), embedded commas, and embedded newlines.
     */
    private List<String> readCsvRecord(BufferedReader reader, boolean stripBom) throws IOException {
        int ch = reader.read();
        if (ch == -1) {
            return null;
        }
        if (stripBom && ch == '\uFEFF') {
            ch = reader.read();
            if (ch == -1) {
                return null;
            }
        }
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        boolean startedQuoted = false;
        int lineChars = 0;

        while (true) {
            if (inQuotes) {
                if (ch == '"') {
                    reader.mark(1);
                    int next = reader.read();
                    if (next == '"') {
                        appendCsvChar(current, '"');
                        lineChars = incrementCsvLineChars(lineChars);
                    } else {
                        inQuotes = false;
                        ch = next;
                        continue;
                    }
                } else if (ch == -1) {
                    throw new IllegalArgumentException("CSV 格式错误：存在未闭合的双引号");
                } else {
                    appendCsvChar(current, (char) ch);
                    lineChars = incrementCsvLineChars(lineChars);
                }
            } else {
                if (ch == '"' && current.length() == 0 && !startedQuoted) {
                    inQuotes = true;
                    startedQuoted = true;
                } else if (ch == ',') {
                    addCsvField(fields, current.toString());
                    current.setLength(0);
                    startedQuoted = false;
                } else if (ch == '\r') {
                    reader.mark(1);
                    int next = reader.read();
                    if (next != '\n' && next != -1) {
                        reader.reset();
                    }
                    addCsvField(fields, current.toString());
                    return fields;
                } else if (ch == '\n' || ch == -1) {
                    addCsvField(fields, current.toString());
                    return fields;
                } else {
                    appendCsvChar(current, (char) ch);
                    lineChars = incrementCsvLineChars(lineChars);
                }
            }
            ch = reader.read();
        }
    }

    private static void appendCsvChar(StringBuilder current, char ch) {
        if (current.length() >= MAX_CSV_FIELD_CHARS) {
            throw new IllegalArgumentException("CSV 单个字段长度超过上限: " + MAX_CSV_FIELD_CHARS);
        }
        current.append(ch);
    }

    private static int incrementCsvLineChars(int lineChars) {
        int next = lineChars + 1;
        if (next > MAX_CSV_LINE_CHARS) {
            throw new IllegalArgumentException("CSV 单行长度超过上限: " + MAX_CSV_LINE_CHARS);
        }
        return next;
    }

    private static void addCsvField(List<String> fields, String value) {
        if (fields.size() >= MAX_COLUMNS) {
            throw new IllegalArgumentException("CSV 列数超过上限: " + MAX_COLUMNS);
        }
        fields.add(value);
    }

    private boolean isCsvRowEmpty(List<String> record) {
        if (record == null || record.isEmpty()) {
            return true;
        }
        for (String cell : record) {
            if (cell != null && !cell.isBlank()) {
                return false;
            }
        }
        return true;
    }

    private List<String> normalizeHeaders(List<String> rawHeaders) {
        List<String> normalized = new ArrayList<>(rawHeaders.size());
        Map<String, Integer> seen = new HashMap<>();
        for (int i = 0; i < rawHeaders.size(); i++) {
            String raw = rawHeaders.get(i) == null ? "" : rawHeaders.get(i).trim();
            String base = raw.isEmpty() ? "col_" + (i + 1) : raw;
            int count = seen.getOrDefault(base, 0);
            if (count == 0) {
                seen.put(base, 1);
                normalized.add(base);
            } else {
                int suffix = count + 1;
                while (seen.containsKey(base + "_" + suffix)) {
                    suffix++;
                }
                String unique = base + "_" + suffix;
                seen.put(base, suffix);
                seen.put(unique, 1);
                normalized.add(unique);
            }
        }
        return List.copyOf(normalized);
    }

    static String inferStringType(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return "STRING";
        }
        if ("true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s)) {
            return "BOOLEAN";
        }
        if (INTEGER_PATTERN.matcher(s).matches()) {
            return "INTEGER";
        }
        if (DECIMAL_PATTERN.matcher(s).matches()) {
            return "DECIMAL";
        }
        if (DATE_PATTERN.matcher(s).matches()) {
            return "DATE";
        }
        return "STRING";
    }

    private static String mergeType(String existing, String next) {
        if (existing == null) {
            return next;
        }
        if (existing.equals(next)) {
            return existing;
        }
        if (("INTEGER".equals(existing) && "DECIMAL".equals(next))
                || ("DECIMAL".equals(existing) && "INTEGER".equals(next))) {
            return "DECIMAL";
        }
        return "STRING";
    }

    private record HeaderLayout(int rowIndex, List<String> headers, List<Integer> colIndices) {}
}
