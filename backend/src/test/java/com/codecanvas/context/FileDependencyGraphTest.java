package com.codecanvas.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.codecanvas.project.ProjectFile;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FileDependencyGraphTest {

    @Test
    void pageRankBoostsTransitivelyImportedModuleOverUnrelatedFile() {
        List<ProjectFile> files = List.of(
                new ProjectFile("index.html", "<script type=\"module\" src=\"./app.js\"></script>"),
                new ProjectFile("app.js", "import { formatPrice } from './utils/math.js';\nexport function init() {}"),
                new ProjectFile("utils/math.js", "export function formatPrice(v) { return '$' + v; }"),
                new ProjectFile("legacy/unused.js", "export function neverUsed() { return 0; }")
        );

        FileDependencyGraph graph = FileDependencyGraph.build(files);
        assertEquals(Set.of("app.js"), graph.dependenciesOf("index.html"));
        assertEquals(Set.of("utils/math.js"), graph.dependenciesOf("app.js"));
        assertEquals(Set.of("app.js"), graph.dependentsOf("utils/math.js"));

        Map<String, Double> ranks = graph.rank(Set.of("index.html"));
        assertTrue(ranks.get("utils/math.js") > ranks.get("legacy/unused.js"),
                "Transitively imported utils/math.js must outrank unrelated legacy/unused.js");

        ContextAssembler assembler = new ContextAssembler();
        ContextAssembler.RepoMapSelection sel = assembler.selectWithRepoMap(files, "调整首页价格格式", 25);
        assertTrue(sel.files().stream().anyMatch(f -> f.path().equals("index.html")));
        assertTrue(sel.repoMapSkeleton().contains("export function"),
                "Unselected files should appear in the compact skeleton map");
    }
}
