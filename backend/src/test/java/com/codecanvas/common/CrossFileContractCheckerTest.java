package com.codecanvas.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.codecanvas.project.ProjectFile;
import java.util.List;
import org.junit.jupiter.api.Test;

class CrossFileContractCheckerTest {

    @Test
    void validRelativeImportsAndExportsPass() {
        List<ProjectFile> files = List.of(
                new ProjectFile("index.html",
                        "<link rel=\"stylesheet\" href=\"./style.css\">"
                                + "<script type=\"module\" src=\"./app.js\"></script>"),
                new ProjectFile("style.css", "body { color: #111; }"),
                new ProjectFile("app.js",
                        "import { sum } from './math.js';\nconsole.log(sum(1, 2));"),
                new ProjectFile("math.js", "export function sum(a, b) { return a + b; }")
        );
        assertTrue(CrossFileContractChecker.check(files).isEmpty());
    }

    @Test
    void detectsMissingTargetFileAndMissingNamedExport() {
        List<ProjectFile> files = List.of(
                new ProjectFile("index.html",
                        "<script src=\"https://cdn.example.com/lib.js\"></script>"
                                + "<script src=\"./missing.js\"></script>"),
                new ProjectFile("app.js",
                        "import { notExported } from './math.js';"),
                new ProjectFile("math.js", "export function sum(a, b) { return a + b; }")
        );
        List<CrossFileContractChecker.ContractIssue> issues = CrossFileContractChecker.check(files);
        assertEquals(2, issues.size());
        assertTrue(issues.stream().anyMatch(i -> i.kind().equals("MISSING_TARGET_FILE")
                && i.targetRef().equals("./missing.js")));
        assertTrue(issues.stream().anyMatch(i -> i.kind().equals("MISSING_NAMED_EXPORT")
                && i.message().contains("notExported")));
    }
}
