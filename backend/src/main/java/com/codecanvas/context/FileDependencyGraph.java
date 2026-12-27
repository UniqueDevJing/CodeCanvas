package com.codecanvas.context;

import com.codecanvas.project.ProjectFile;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量级文件依赖图 + Personalized PageRank（灵感来自 Aider Repo Map）。
 *
 * <p>纯 Java 词法抽取，不依赖原生 tree-sitter 二进制，可在任意 JDK 17/21 环境零配置运行。
 * 识别 HTML {@code <script src>} / {@code <link href>}、ES {@code import/export from}、
 * CommonJS {@code require()} 及 CSS {@code @import}，并提取未入选文件的精简签名骨架。
 */
public class FileDependencyGraph {

    private static final double DAMPING = 0.85;
    private static final int ITERATIONS = 15;

    private static final Pattern HTML_SCRIPT_SRC =
            Pattern.compile("<script[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_LINK_HREF =
            Pattern.compile("<link[^>]+href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern ES_IMPORT_FROM =
            Pattern.compile("(?:import|export)\\s+(?:[^'\"]*?\\s+from\\s+)?[\"']([^\"']+)[\"']");
    private static final Pattern CJS_REQUIRE =
            Pattern.compile("require\\(\\s*[\"']([^\"']+)[\"']\\s*\\)");
    private static final Pattern CSS_IMPORT =
            Pattern.compile("@import\\s+(?:url\\()?[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);

    private static final Pattern EXPORT_SIG =
            Pattern.compile("(?m)^\\s*export\\s+(?:default\\s+)?(?:async\\s+)?(function|class|const|let|interface|type)\\s+([A-Za-z_$][A-Za-z0-9_$]*)");
    private static final Pattern FUNC_SIG =
            Pattern.compile("(?m)^\\s*(?:async\\s+)?function\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s*\\([^)]*\\)");

    private final Map<String, Set<String>> edges;
    private final Map<String, Set<String>> reverseEdges;
    private final Map<String, ProjectFile> byPath;

    private FileDependencyGraph(Map<String, ProjectFile> byPath,
                                Map<String, Set<String>> edges,
                                Map<String, Set<String>> reverseEdges) {
        this.byPath = byPath;
        this.edges = edges;
        this.reverseEdges = reverseEdges;
    }

    public static FileDependencyGraph build(List<ProjectFile> files) {
        Map<String, ProjectFile> byPath = new LinkedHashMap<>();
        for (ProjectFile f : files) {
            byPath.put(normalizePath(f.path()), f);
        }
        Map<String, Set<String>> edges = new LinkedHashMap<>();
        Map<String, Set<String>> reverse = new LinkedHashMap<>();
        for (String path : byPath.keySet()) {
            edges.put(path, new LinkedHashSet<>());
            reverse.put(path, new LinkedHashSet<>());
        }
        for (Map.Entry<String, ProjectFile> entry : byPath.entrySet()) {
            String src = entry.getKey();
            String content = entry.getValue().content() == null ? "" : entry.getValue().content();
            for (String ref : extractRawRefs(src, content)) {
                String resolved = resolveRelative(src, ref, byPath.keySet());
                if (resolved != null && !resolved.equals(src)) {
                    edges.get(src).add(resolved);
                    reverse.get(resolved).add(src);
                }
            }
        }
        return new FileDependencyGraph(byPath, edges, reverse);
    }

    public Set<String> dependenciesOf(String path) {
        return Set.copyOf(edges.getOrDefault(normalizePath(path), Set.of()));
    }

    public Set<String> dependentsOf(String path) {
        return Set.copyOf(reverseEdges.getOrDefault(normalizePath(path), Set.of()));
    }

    /**
     * Personalized PageRank：从种子文件（用户需求命中的文件 + 入口文件）出发传播权重，
     * 让被频繁 import 的公共模块/样式文件自然浮到前面，而不是被粗暴丢弃。
     */
    public Map<String, Double> rank(Set<String> seedPaths) {
        int n = byPath.size();
        if (n == 0) {
            return Map.of();
        }
        Map<String, Double> personalization = new HashMap<>();
        double seedWeightSum = 0.0;
        for (String p : byPath.keySet()) {
            String norm = normalizePath(p);
            double w = (seedPaths != null && seedPaths.contains(norm)) ? 1.0 : 0.0;
            personalization.put(p, w);
            seedWeightSum += w;
        }
        if (seedWeightSum == 0.0) {
            for (String p : byPath.keySet()) {
                personalization.put(p, 1.0 / n);
            }
        } else {
            for (String p : byPath.keySet()) {
                personalization.put(p, personalization.get(p) / seedWeightSum);
            }
        }

        Map<String, Double> scores = new HashMap<>(personalization);
        for (int iter = 0; iter < ITERATIONS; iter++) {
            Map<String, Double> next = new HashMap<>();
            double danglingMass = 0.0;
            for (String node : byPath.keySet()) {
                next.put(node, (1.0 - DAMPING) * personalization.get(node));
                if (edges.getOrDefault(node, Set.of()).isEmpty()) {
                    danglingMass += scores.get(node);
                }
            }
            for (String src : byPath.keySet()) {
                Set<String> outs = edges.getOrDefault(src, Set.of());
                if (!outs.isEmpty()) {
                    double share = DAMPING * scores.get(src) / outs.size();
                    for (String dst : outs) {
                        next.put(dst, next.get(dst) + share);
                    }
                }
            }
            if (danglingMass > 0.0) {
                for (String node : byPath.keySet()) {
                    next.put(node, next.get(node) + DAMPING * danglingMass * personalization.get(node));
                }
            }
            scores = next;
        }
        return scores;
    }

    /** 为未全文注入的文件生成极简 Repo Map 签名骨架（类似 Aider ~1K token 摘要）。 */
    public String renderSkeletonMap(Set<String> excludedPaths, Map<String, Double> ranks) {
        List<String> candidates = new ArrayList<>();
        for (String path : byPath.keySet()) {
            if (!excludedPaths.contains(path)) {
                candidates.add(path);
            }
        }
        candidates.sort(Comparator.comparingDouble((String p) -> ranks.getOrDefault(p, 0.0)).reversed());
        StringBuilder sb = new StringBuilder();
        for (String path : candidates) {
            ProjectFile f = byPath.get(path);
            List<String> syms = extractSymbols(f.content() == null ? "" : f.content());
            sb.append("- ").append(path);
            if (!syms.isEmpty()) {
                sb.append(": ").append(String.join(", ", syms));
            }
            Set<String> deps = edges.getOrDefault(path, Set.of());
            if (!deps.isEmpty()) {
                sb.append(" [imports: ").append(String.join(", ", deps)).append("]");
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    public static List<String> extractSymbols(String content) {
        Set<String> symbols = new LinkedHashSet<>();
        Matcher exp = EXPORT_SIG.matcher(content);
        while (exp.find() && symbols.size() < 8) {
            symbols.add("export " + exp.group(1) + " " + exp.group(2));
        }
        if (symbols.isEmpty()) {
            Matcher fn = FUNC_SIG.matcher(content);
            while (fn.find() && symbols.size() < 8) {
                symbols.add("function " + fn.group(1));
            }
        }
        return List.copyOf(symbols);
    }

    public static List<String> extractRawRefs(String path, String content) {
        List<String> refs = new ArrayList<>();
        String lower = path.toLowerCase();
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            collectMatches(HTML_SCRIPT_SRC, content, refs);
            collectMatches(HTML_LINK_HREF, content, refs);
        } else if (lower.endsWith(".css")) {
            collectMatches(CSS_IMPORT, content, refs);
        } else {
            collectMatches(ES_IMPORT_FROM, content, refs);
            collectMatches(CJS_REQUIRE, content, refs);
        }
        return refs;
    }

    private static void collectMatches(Pattern pattern, String content, List<String> out) {
        Matcher m = pattern.matcher(content);
        while (m.find()) {
            String ref = m.group(1).trim();
            if (isRelativeRef(ref)) {
                out.add(ref);
            }
        }
    }

    public static boolean isRelativeRef(String ref) {
        if (ref == null || ref.isBlank()) {
            return false;
        }
        String lower = ref.toLowerCase();
        return !lower.startsWith("http://")
                && !lower.startsWith("https://")
                && !lower.startsWith("data:")
                && !lower.startsWith("blob:")
                && !lower.startsWith("//")
                && !lower.startsWith("#")
                && !lower.startsWith("mailto:");
    }

    public static String resolveRelative(String sourcePath, String rawRef, Set<String> knownPaths) {
        String cleanRef = rawRef.split("[?#]", 2)[0].trim();
        if (cleanRef.isEmpty()) {
            return null;
        }
        String dir = "";
        int slash = sourcePath.lastIndexOf('/');
        if (slash >= 0) {
            dir = sourcePath.substring(0, slash + 1);
        }
        String combined = cleanRef.startsWith("/") ? cleanRef.substring(1) : dir + cleanRef;
        String norm = normalizePath(combined);
        if (knownPaths.contains(norm)) {
            return norm;
        }
        for (String ext : List.of(".js", ".ts", ".jsx", ".tsx", ".css")) {
            if (knownPaths.contains(norm + ext)) {
                return norm + ext;
            }
        }
        return null;
    }

    public static String normalizePath(String path) {
        if (path == null) {
            return "";
        }
        String p = path.replace('\\', '/').trim();
        String[] parts = p.split("/");
        List<String> stack = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (!stack.isEmpty()) {
                    stack.remove(stack.size() - 1);
                }
            } else {
                stack.add(part);
            }
        }
        return String.join("/", stack);
    }
}
