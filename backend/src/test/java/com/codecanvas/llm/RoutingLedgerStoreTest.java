package com.codecanvas.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RoutingLedgerStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsJsonlAcrossInstancesAndSkipsCorruptLines() throws Exception {
        Path ledger = tempDir.resolve("routing-ledger.jsonl");
        RoutingLedgerStore writer = new RoutingLedgerStore(ledger);
        writer.append(RoutingLedgerStore.LedgerEntry.now(
                "run-1",
                LlmPurpose.CODE,
                new RouteDecision(ModelTier.FLAGSHIP, "qwen-max", 9, "complex"),
                1200, 800, 100, 1500, true, 0));
        writer.append(RoutingLedgerStore.LedgerEntry.now(
                "run-2",
                LlmPurpose.MODIFY,
                new RouteDecision(ModelTier.STANDARD, "qwen-plus", 5, "normal"),
                600, 300, 30, 800, true, 1));
        Files.writeString(ledger, Files.readString(ledger) + "{corrupt-json\n");

        RoutingLedgerStore reader = new RoutingLedgerStore(ledger);
        List<RoutingLedgerStore.LedgerEntry> loaded = reader.loadAll();
        assertEquals(2, loaded.size());

        RoutingLedgerStore.LedgerSummary summary = reader.summarize();
        assertEquals(2, summary.totalEntries());
        assertEquals(130L, summary.totalCostMilliYuan());
        assertEquals(1.0, summary.passRate(), 1e-6);
        assertEquals(1, summary.tierCounts().get(ModelTier.FLAGSHIP));
        assertEquals(1, summary.tierCounts().get(ModelTier.STANDARD));
    }

    @Test
    void replayEvaluatorEstimatesCostSavingsAndFiltersByDowngradeRatio() {
        List<RoutingLedgerStore.LedgerEntry> entries = List.of(
                new RoutingLedgerStore.LedgerEntry(
                        "2026-12-27T00:00:00Z", "r1", "CODE", ModelTier.FLAGSHIP, "m-f",
                        8, 1000, 500, 100, 1200, true, 0),
                new RoutingLedgerStore.LedgerEntry(
                        "2026-12-27T00:01:00Z", "r2", "MODIFY", ModelTier.STANDARD, "m-s",
                        4, 500, 300, 30, 700, true, 0),
                new RoutingLedgerStore.LedgerEntry(
                        "2026-12-27T00:02:00Z", "r3", "PRD", ModelTier.LIGHT, "m-l",
                        2, 200, 100, 10, 300, true, 0)
        );

        // Raising flagship threshold 8 -> 9 downgrades r1 (cost 100 -> 30).
        RouteReplayEvaluator.ReplayResult res = RouteReplayEvaluator.replay(entries, 9, 4);
        assertEquals(0, res.flagshipCount());
        assertEquals(2, res.standardCount());
        assertEquals(1, res.lightCount());
        assertEquals(1, res.downgradedCount());
        assertTrue(res.costDeltaMilliYuan() < 0, "Expected lower estimated cost");

        List<RouteReplayEvaluator.ReplayResult> candidates =
                RouteReplayEvaluator.findLowestCostCandidates(entries, List.of(8, 9), List.of(4, 5), 0.34);
        assertTrue(!candidates.isEmpty());
        assertEquals(9, candidates.get(0).flagshipThreshold());
    }
}
