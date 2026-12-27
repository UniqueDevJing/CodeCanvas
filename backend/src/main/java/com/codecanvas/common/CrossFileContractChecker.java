package com.codecanvas.common;

import com.codecanvas.context.FileDependencyGraph;
import com.codecanvas.project.ProjectFile;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨文件静态契约校验器（CC-M1）。
 *
 * <p>在预览内联或进入 Playwright 之前确定性拦截两类最高频的多文件生成故障：
 * <ol>
 *   <li><b>断链引用</b>：HTML {@code <script src>} / {@code <link href>} 或 ES {@code import} 指向不存在的文件；</li>
 *   <li><b>具名导出失配</b>：{@code import { Foo } from './mod.js'} 中 {@code Foo} 未在目标文件导出。</li>
 * </ol>
 */
public final class CrossFileContractChecker {

    private static final Pattern NAMED_IMPORT =
            Pattern.compile("import\\s*\\{([^}]+)}\\s*from\\s*[\"']([^\"']+)[\"']");
    private static final Pattern EXPORT_DECL =
            Pattern.compile("export\\s+(?:async\\s+)?(?:function|class|const|let|var|interface|type)\\s+([A-Za-z_$][A-Za-z0-9_$]*)");
    private static final Pattern EXPORT_BLOCK =
            Pattern.compile("export\\s*\\{([^}]+)}");

    private CrossFileContractChecker() {
    }

    public record ContractIssue(String sourcePath, String targetRef, String kind, String message) {
    }

    public static List<ContractIssue> check(List<ProjectFile> files) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        Map<String, ProjectFile> byPath = new LinkedHashMap<>();
        for (ProjectFile f : files) {
            byPath.put(FileDependencyGraph.normalizePath(f.path()), f);
        }
        Set<String> knownPaths = byPath.keySet();
        List<ContractIssue> issues = new ArrayList<>();

        for (Map.Entry<String, ProjectFile> entry : byPath.entrySet()) {
            String src = entry.getKey();
            String content = entry.getValue().content() == null ? "" : entry.getValue().content();

            // 1) 相对引用存在性检查
            for (String ref : FileDependencyGraph.extractRawRefs(src, content)) {
                if (!ref.startsWith(".") && !ref.startsWith("/") && !ref.contains(".")) {
                    // 跳过裸包名 import（如 "react" / "lucide-react"）
                    continue;
                }
                String resolved = FileDependencyGraph.resolveRelative(src, ref, knownPaths);
                if (resolved == null) {
                    issues.add(new ContractIssue(
                            src,
                            ref,
                            "MISSING_TARGET_FILE",
                            src + " 引用了不存在的文件: " + ref));
                }
            }

            // 2) ES 具名 import 与目标文件 export 对账
            String lower = src.toLowerCase();
            if (lower.endsWith(".js") || lower.endsWith(".ts")
                    || lower.endsWith(".jsx") || lower.endsWith(".tsx")) {
                Matcher imp = NAMED_IMPORT.matcher(content);
                while (imp.find()) {
                    String symbolsRaw = imp.group(1);
                    String ref = imp.group(2).trim();
                    if (!FileDependencyGraph.isRelativeRef(ref)
                            || (!ref.startsWith(".") && !ref.startsWith("/"))) {
                        continue;
                    }
                    String targetPath = FileDependencyGraph.resolveRelative(src, ref, knownPaths);
                    if (targetPath == null) {
                        continue; // 已在断链检查里报错
                    }
                    Set<String> exports = collectExports(byPath.get(targetPath).content());
                    for (String part : symbolsRaw.split(",")) {
                        String sym = part.trim();
                        if (sym.isEmpty()) {
                            continue;
                        }
                        if (sym.contains(" as ")) {
                            sym = sym.split("\\s+as\\s+", 2)[0].trim();
                        }
                        if (!exports.contains(sym)) {
                            issues.add(new ContractIssue(
                                    src,
                                    ref,
                                    "MISSING_NAMED_EXPORT",
                                    src + " 从 " + ref + " 导入了未导出的符号: " + sym));
                        }
                    }
                }
            }
        }
        return issues;
    }

    public static Set<String> collectExports(String content) {
        Set<String> exports = new LinkedHashSet<>();
        if (content == null || content.isBlank()) {
            return exports;
        }
        Matcher decl = EXPORT_DECL.matcher(content);
        while (decl.find()) {
            exports.add(decl.group(1));
        }
        Matcher blk = EXPORT_BLOCK.matcher(content);
        while (blk.find()) {
            for (String part : blk.group(1).split(",")) {
                String sym = part.trim();
                if (sym.isEmpty()) {
                    continue;
                }
                if (sym.contains(" as ")) {
                    sym = sym.split("\\s+as\\s+", 2)[1].trim();
                }
                exports.add(sym);
            }
        }
        return exports;
    }
}
