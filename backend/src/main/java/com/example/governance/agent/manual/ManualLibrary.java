package com.example.governance.agent.manual;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 平台使用手册的运行时读取入口，供 AI 助手在回答操作类问题时按需读取。
 *
 * <p>设计要点：手册 markdown 就是唯一真源，与 VitePress 在线手册共用同一批文件，不导入知识库、
 * 不切块、不建索引。因此不存在「副本与原文脱节」的问题。
 *
 * <p>两种取源方式：
 * <ul>
 *   <li>外部目录（推荐）：配置 {@code governance.manual-dir} 指向 {@code website/docs/manual}，
 *       每次调用实时读盘，改完 md 下一轮对话即生效，无需重启或重新打包。</li>
 *   <li>classpath 内置：未配置时读 jar 内的 {@code manual/} 资源，随版本发布一起更新。</li>
 * </ul>
 *
 * <p>本地缓存策略刻意保持极简：外部目录模式完全不做内容缓存（宁可每次多几毫秒 IO，也绝不让助手
 * 拿着过期手册作答）；classpath 模式仅缓存目录清单，因为 jar 内容变化必然伴随进程重启，缓存是安全的。
 */
@Component
public class ManualLibrary {

    private static final Logger log = LoggerFactory.getLogger(ManualLibrary.class);

    /** 打包与回退读取的 classpath 位置，对应 pom 中 website/docs/manual -> manual 的资源映射。 */
    private static final String CLASSPATH_PATTERN = "classpath*:manual/**/*.md";
    private static final String CLASSPATH_MARKER = "/manual/";

    private static final Pattern FRONTMATTER = Pattern.compile("\\A---\\R(.*?)\\R---\\s*(?:\\R|\\z)", Pattern.DOTALL);
    private static final Pattern TITLE_LINE = Pattern.compile("(?m)^title:\\s*(.+?)\\s*$");
    private static final Pattern ORDER_LINE = Pattern.compile("(?m)^order:\\s*(\\d+)\\s*$");
    private static final Pattern MD_IMAGE = Pattern.compile("!\\[([^\\]]*)\\]\\([^)]*\\)");
    private static final Pattern MD_LINK = Pattern.compile("\\[([^\\]]+)\\]\\([^)]*\\)");
    /** 匹配单行容器语法：{@code ::: tip 标题}、{@code ::: info 标题}、结束行 {@code :::}。 */
    private static final Pattern CONTAINER_LINE = Pattern.compile("^:::\\s*([a-zA-Z]*)\\s*(.*)$");

    /** 目录名 -> 面向用户的中文模块名，用于目录清单分组。 */
    private static final Map<String, String> MODULE_LABELS;
    static {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("guide", "快速入门");
        labels.put("home", "首页工作台");
        labels.put("assets", "数据资产");
        labels.put("processing", "处理任务");
        labels.put("service", "数据服务");
        labels.put("bi", "BI 与看板");
        labels.put("askdata", "智能问数");
        labels.put("agent", "AI 助手");
        labels.put("system", "系统管理");
        labels.put("faq", "常见问题");
        MODULE_LABELS = labels;
    }

    /**
     * 一个手册页面。
     *
     * @param fileName 相对 manual 根的文件名，如 {@code guide/quickstart.md}，也是 manual.read 的入参
     * @param module   一级目录名，如 {@code guide}
     * @param title    取自 frontmatter 的 title，缺失时回退为一级标题
     * @param route    在线手册的可访问路径，如 {@code /manual/guide/quickstart/}
     * @param order    frontmatter 中的排序值，缺省为 999
     * @param body     已剥离 frontmatter、已去除 VitePress 语法噪声的纯文本正文
     */
    public record ManualPage(String fileName, String module, String title, String route, int order, String body) {}

    private final Path externalDir;
    private final String siteBase;

    /** classpath 模式的目录清单缓存；外部目录模式不使用。 */
    private volatile List<ManualPage> classpathCache;

    public ManualLibrary(
            @Value("${governance.manual-dir:}") String manualDir,
            @Value("${governance.manual-site-base:/manual}") String siteBase) {
        this.externalDir = (manualDir == null || manualDir.isBlank()) ? null : Path.of(manualDir.trim());
        String base = (siteBase == null || siteBase.isBlank()) ? "/manual" : siteBase.trim();
        this.siteBase = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        if (this.externalDir != null) {
            boolean exists = Files.isDirectory(this.externalDir);
            log.info("Manual library source: external dir {} (exists={})", this.externalDir, exists);
        } else {
            log.info("Manual library source: classpath {}", CLASSPATH_PATTERN);
        }
    }

    /** 当前是否使用外部目录取源（实时生效）；false 表示读 jar 内置副本。 */
    public boolean isExternal() {
        return externalDir != null && Files.isDirectory(externalDir);
    }

    /** 返回全部手册页面，已按模块与 order 排序。 */
    public List<ManualPage> pages() {
        if (isExternal()) {
            try {
                return scanExternal();
            } catch (IOException e) {
                log.warn("Failed to scan manual dir {}, falling back to classpath", externalDir, e);
            }
        }
        return scanClasspathCached();
    }

    /**
     * 按文件名读取单个页面整页正文（不切块），用于让模型拿到完整的步骤顺序。
     *
     * <p>入参来源可能是三种写法，都接受：目录清单里的 {@code guide/quickstart.md}、
     * 手册链接 {@code /manual/guide/quickstart/}、以及简写 {@code guide/quickstart}。
     * 目录形式两种可能（{@code assets/lineage.md} 与 {@code assets/index.md}）会依次尝试。
     */
    public Optional<ManualPage> read(String fileName) {
        for (String candidate : candidateNames(fileName)) {
            Optional<ManualPage> page = readExact(candidate);
            if (page.isPresent()) {
                return page;
            }
        }
        return Optional.empty();
    }

    private Optional<ManualPage> readExact(String normalized) {
        if (normalized == null) {
            return Optional.empty();
        }
        if (isExternal()) {
            Path target = externalDir.resolve(normalized).normalize();
            if (!target.startsWith(externalDir.normalize()) || !Files.isRegularFile(target)) {
                return Optional.empty();
            }
            try {
                return Optional.of(buildPage(normalized, Files.readString(target, StandardCharsets.UTF_8)));
            } catch (IOException e) {
                log.warn("Failed to read manual page {}", normalized, e);
                return Optional.empty();
            }
        }
        // classpath 兜底：直接读资源，不回退到缓存，保证拿到的就是当前 jar 内的内容
        Resource resource = new PathMatchingResourcePatternResolver()
                .getResource("classpath:manual/" + normalized);
        if (!resource.exists()) {
            return Optional.empty();
        }
        try (InputStream in = resource.getInputStream()) {
            return Optional.of(buildPage(normalized, new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        } catch (IOException e) {
            log.warn("Failed to read classpath manual page {}", normalized, e);
            return Optional.empty();
        }
    }

    /**
     * 生成注入系统提示词的手册目录清单。只含标题与文件名，不含正文，
     * 让模型知道「有什么、在哪」，由它自己判断该读哪几页。
     */
    public String catalog() {
        List<ManualPage> all = pages();
        if (all.isEmpty()) {
            return "";
        }
        Map<String, List<ManualPage>> grouped = new LinkedHashMap<>();
        for (ManualPage page : all) {
            grouped.computeIfAbsent(page.module(), k -> new ArrayList<>()).add(page);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("平台使用手册（共 ").append(all.size())
                .append(" 页，与对外发布的在线用户手册同一份源）。需要了解操作步骤时，用 manual.read 读取对应文件的整页内容：\n");
        for (var entry : grouped.entrySet()) {
            String label = MODULE_LABELS.getOrDefault(entry.getKey(), entry.getKey());
            sb.append("- ").append(label).append("：");
            List<ManualPage> group = entry.getValue();
            for (int i = 0; i < group.size(); i++) {
                if (i > 0) {
                    sb.append("；");
                }
                sb.append(group.get(i).title()).append("（").append(group.get(i).fileName()).append("）");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private List<ManualPage> scanExternal() throws IOException {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(externalDir)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".md"))
                    .sorted()
                    .toList();
        }
        List<ManualPage> pages = new ArrayList<>(files.size());
        for (Path file : files) {
            String relative = externalDir.relativize(file).toString().replace('\\', '/');
            try {
                pages.add(buildPage(relative, Files.readString(file, StandardCharsets.UTF_8)));
            } catch (IOException e) {
                log.warn("Skipping unreadable manual page {}", relative, e);
            }
        }
        return sortPages(pages);
    }

    private List<ManualPage> scanClasspathCached() {
        List<ManualPage> cached = classpathCache;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (classpathCache != null) {
                return classpathCache;
            }
            classpathCache = sortPages(scanClasspath());
            log.info("Indexed {} manual pages from classpath", classpathCache.size());
            return classpathCache;
        }
    }

    private List<ManualPage> scanClasspath() {
        List<ManualPage> pages = new ArrayList<>();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver().getResources(CLASSPATH_PATTERN);
            for (Resource resource : resources) {
                String relative = relativeOf(resource);
                if (relative == null) {
                    continue;
                }
                try (InputStream in = resource.getInputStream()) {
                    pages.add(buildPage(relative, new String(in.readAllBytes(), StandardCharsets.UTF_8)));
                } catch (IOException e) {
                    log.warn("Skipping unreadable classpath manual page {}", relative, e);
                }
            }
        } catch (IOException e) {
            log.warn("Failed to scan classpath manual resources", e);
        }
        return pages;
    }

    /** 从 file: 或 jar: URL 中截出 {@code manual/} 之后的相对路径。 */
    private static String relativeOf(Resource resource) {
        try {
            String url = resource.getURL().toString();
            int idx = url.lastIndexOf(CLASSPATH_MARKER);
            if (idx < 0) {
                return null;
            }
            String tail = url.substring(idx + CLASSPATH_MARKER.length());
            int bang = tail.indexOf('!');
            if (bang >= 0) {
                tail = tail.substring(0, bang);
            }
            return tail.isEmpty() ? null : tail;
        } catch (IOException e) {
            return null;
        }
    }

    private ManualPage buildPage(String fileName, String raw) {
        String body = raw;
        String title = null;
        int order = 999;

        Matcher fm = FRONTMATTER.matcher(raw);
        if (fm.find()) {
            String header = fm.group(1);
            Matcher tm = TITLE_LINE.matcher(header);
            if (tm.find()) {
                title = unquote(tm.group(1));
            }
            Matcher om = ORDER_LINE.matcher(header);
            if (om.find()) {
                try {
                    order = Integer.parseInt(om.group(1));
                } catch (NumberFormatException ignored) {
                    order = 999;
                }
            }
            body = raw.substring(fm.end());
        }

        String plain = plainify(body);
        if (title == null || title.isBlank()) {
            title = firstHeading(plain);
        }
        if (title == null || title.isBlank()) {
            title = fileName;
        }
        return new ManualPage(fileName, moduleOf(fileName), title, routeOf(fileName), order, plain.strip());
    }

    /**
     * 把 VitePress markdown 转成便于模型阅读的纯文本：去掉容器语法标记、把图片换成
     * 可读的占位说明（模型看不到图，但需要知道此处有界面示意）、链接只留文字。
     * 标题层级、列表与表格全部保留，因为步骤顺序和表格正是新手最需要的信息。
     */
    private static String plainify(String text) {
        String out = text;
        // ::: tip 标题  ->  保留标题文字；单独的 ::: 结束行 -> 删除。
        // 逐行处理而不是整体正则替换：跨行替换时 \s* 会吞掉换行，导致相邻的容器起始行被前一次匹配吃掉。
        StringBuilder containerOut = new StringBuilder(out.length());
        for (String line : out.split("\n", -1)) {
            Matcher cm = CONTAINER_LINE.matcher(line);
            if (cm.matches()) {
                String body = cm.group(2) == null ? "" : cm.group(2).trim();
                containerOut.append(body.isEmpty() ? "" : "【" + body + "】");
            } else {
                containerOut.append(line);
            }
            containerOut.append('\n');
        }
        out = containerOut.toString();
        out = MD_IMAGE.matcher(out).replaceAll(m -> {
            String alt = m.group(1) == null ? "" : m.group(1).trim();
            return alt.isEmpty() ? "" : "[界面截图：" + alt + "]";
        });
        out = MD_LINK.matcher(out).replaceAll("$1");
        // 压缩因移除语法产生的连续空行，避免浪费上下文
        out = out.replaceAll("(?m)[ \\t]+$", "");
        out = out.replaceAll("\\n{3,}", "\n\n");
        return out;
    }

    private static String firstHeading(String text) {
        Matcher m = Pattern.compile("(?m)^#\\s+(.+?)\\s*$").matcher(text);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String unquote(String value) {
        String v = value == null ? "" : value.trim();
        if (v.length() >= 2 && ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))) {
            return v.substring(1, v.length() - 1).trim();
        }
        return v;
    }

    private static String moduleOf(String fileName) {
        int slash = fileName.indexOf('/');
        return slash > 0 ? fileName.substring(0, slash) : "root";
    }

    private String routeOf(String fileName) {
        String noExt = fileName.endsWith(".md") ? fileName.substring(0, fileName.length() - 3) : fileName;
        if (noExt.equals("index")) {
            return siteBase + "/";
        }
        if (noExt.endsWith("/index")) {
            return siteBase + "/" + noExt.substring(0, noExt.length() - "index".length());
        }
        return siteBase + "/" + noExt + "/";
    }

    /**
     * 把模型可能给的写法归一到候选文件名列表：容忍路由形式的尾斜杠、{@code /manual} 前缀、
     * 省略的 .md 后缀；目录路径同时尝试 {@code x.md} 与 {@code x/index.md}。
     */
    private List<String> candidateNames(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return List.of();
        }
        String value = fileName.trim().replace('\\', '/');
        if (value.contains("..")) {
            return List.of();
        }
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        if (value.startsWith("manual/")) {
            value = value.substring("manual/".length());
        }
        if (value.endsWith(".md")) {
            return List.of(value);
        }
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty() || value.equals("manual")) {
            return List.of("index.md");
        }
        return List.of(value + ".md", value + "/index.md");
    }

    private static List<ManualPage> sortPages(List<ManualPage> pages) {
        List<String> moduleOrder = new ArrayList<>(MODULE_LABELS.keySet());
        pages.sort(Comparator
                .comparingInt((ManualPage p) -> {
                    int idx = moduleOrder.indexOf(p.module());
                    return idx < 0 ? moduleOrder.size() : idx;
                })
                .thenComparingInt(ManualPage::order)
                .thenComparing(ManualPage::fileName));
        return pages;
    }
}
