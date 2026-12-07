package com.example.governance.askdata.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Heading-aware Markdown and prose chunker with configurable chunk size and character overlap. */
public final class DocumentChunker {

    public static final int DEFAULT_CHUNK_SIZE = 500;
    public static final int MIN_CHUNK_SIZE = 100;
    public static final int MAX_CHUNK_SIZE = 2000;
    public static final int DEFAULT_OVERLAP = 80;

    private static final Pattern HEADING_LINE = Pattern.compile("^#{1,3}\\s+.*");
    private static final String SENTENCE_DELIMITERS = "。！？；.!?\n";

    private DocumentChunker() {}

    public static int clampChunkSize(Integer requested) {
        if (requested == null || requested <= 0) {
            return DEFAULT_CHUNK_SIZE;
        }
        return Math.max(MIN_CHUNK_SIZE, Math.min(MAX_CHUNK_SIZE, requested));
    }

    public static int clampOverlap(Integer requested, int effectiveChunkSize) {
        int raw = requested == null || requested < 0 ? DEFAULT_OVERLAP : requested;
        return Math.min(raw, effectiveChunkSize / 2);
    }

    public static List<String> chunk(String content, int chunkSize, int overlap) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        int effectiveSize = clampChunkSize(chunkSize);
        int effectiveOverlap = clampOverlap(overlap, effectiveSize);
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n').trim();

        List<String> units = splitIntoUnits(normalized);
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();

        for (String unit : units) {
            if (unit.length() > effectiveSize) {
                flushWithOverlap(chunks, current, effectiveSize, effectiveOverlap, false);
                splitOversizedUnit(unit, effectiveSize, effectiveOverlap, chunks);
                continue;
            }
            int separatorLen = current.isEmpty() ? 0 : 2;
            if (current.length() + separatorLen + unit.length() <= effectiveSize) {
                if (!current.isEmpty()) {
                    current.append("\n\n");
                }
                current.append(unit);
            } else {
                flushWithOverlap(chunks, current, effectiveSize, effectiveOverlap, true);
                if (!current.isEmpty() && current.length() + 2 + unit.length() <= effectiveSize) {
                    current.append("\n\n").append(unit);
                } else {
                    current.setLength(0);
                    current.append(unit);
                }
            }
        }
        if (!current.isEmpty()) {
            String tail = current.toString().trim();
            if (!tail.isEmpty()) {
                chunks.add(tail);
            }
        }
        return chunks;
    }

    private static List<String> splitIntoUnits(String text) {
        List<String> sections = splitByHeadings(text);
        List<String> units = new ArrayList<>();
        for (String section : sections) {
            String[] paragraphs = section.split("\\n{2,}");
            String pendingHeading = null;
            for (String raw : paragraphs) {
                String p = raw.trim();
                if (p.isEmpty()) {
                    continue;
                }
                if (HEADING_LINE.matcher(p).matches() && !p.contains("\n")) {
                    pendingHeading = pendingHeading == null ? p : pendingHeading + "\n" + p;
                } else if (pendingHeading != null) {
                    units.add(pendingHeading + "\n\n" + p);
                    pendingHeading = null;
                } else {
                    units.add(p);
                }
            }
            if (pendingHeading != null) {
                units.add(pendingHeading);
            }
        }
        return units;
    }

    private static List<String> splitByHeadings(String text) {
        List<String> sections = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            if (HEADING_LINE.matcher(line.trim()).matches() && !buf.isEmpty()) {
                String s = buf.toString().trim();
                if (!s.isEmpty()) {
                    sections.add(s);
                }
                buf.setLength(0);
            }
            if (!buf.isEmpty()) {
                buf.append('\n');
            }
            buf.append(line);
        }
        String last = buf.toString().trim();
        if (!last.isEmpty()) {
            sections.add(last);
        }
        return sections;
    }

    private static void flushWithOverlap(
            List<String> chunks,
            StringBuilder current,
            int effectiveSize,
            int effectiveOverlap,
            boolean keepOverlap) {
        String text = current.toString().trim();
        current.setLength(0);
        if (text.isEmpty()) {
            return;
        }
        chunks.add(text);
        if (keepOverlap && effectiveOverlap > 0) {
            String tail = extractOverlapTail(text, effectiveOverlap);
            if (!tail.isEmpty() && tail.length() < effectiveSize) {
                current.append(tail);
            }
        }
    }

    private static void splitOversizedUnit(
            String unit,
            int effectiveSize,
            int effectiveOverlap,
            List<String> out) {
        int start = 0;
        int len = unit.length();
        while (start < len) {
            int maxEnd = Math.min(len, start + effectiveSize);
            int end = maxEnd < len ? findSentenceBoundary(unit, start, maxEnd) : len;
            if (end <= start) {
                end = maxEnd;
            }
            String piece = unit.substring(start, end).trim();
            if (!piece.isEmpty()) {
                out.add(piece);
            }
            if (end >= len) {
                break;
            }
            int nextStart = effectiveOverlap > 0 ? Math.max(start + 1, end - effectiveOverlap) : end;
            while (nextStart < end && Character.isWhitespace(unit.charAt(nextStart))) {
                nextStart++;
            }
            start = nextStart < end ? nextStart : end;
        }
    }

    private static int findSentenceBoundary(String text, int start, int maxEnd) {
        int minPreferred = start + Math.max(1, (maxEnd - start) / 2);
        for (int i = maxEnd - 1; i >= minPreferred; i--) {
            if (SENTENCE_DELIMITERS.indexOf(text.charAt(i)) >= 0) {
                return i + 1;
            }
        }
        return maxEnd;
    }

    private static String extractOverlapTail(String text, int overlap) {
        if (text.length() <= overlap) {
            return text;
        }
        int start = text.length() - overlap;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        return text.substring(start).trim();
    }
}
