package com.codecanvas.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 路由决策与成本台账的 JSONL 持久化存储（CC-M2）。
 *
 * <p>解决原内存台账“重启归零、无法离线回测路由阈值”的短板。
 * 每条记录一行 JSON，追加写且线程安全，坏行读取时跳过而不中断回测。
 */
public class RoutingLedgerStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path ledgerPath;
    private final Object lock = new Object();

    public RoutingLedgerStore(Path ledgerPath) {
        this.ledgerPath = ledgerPath;
    }

    public record LedgerEntry(
            String timestamp,
            String runId,
            String purpose,
            ModelTier tier,
            String model,
            int score,
            int promptTokens,
            int completionTokens,
            long costMilliYuan,
            long latencyMs,
            boolean passedValidation,
            int healRounds) {

        public static LedgerEntry now(
                String runId,
                LlmPurpose purpose,
                RouteDecision decision,
                int promptTokens,
                int completionTokens,
                long costMilliYuan,
                long latencyMs,
                boolean passedValidation,
                int healRounds) {
            return new LedgerEntry(
                    Instant.now().toString(),
                    runId,
                    purpose.name(),
                    decision.tier(),
                    decision.model(),
                    decision.score(),
                    promptTokens,
                    completionTokens,
                    costMilliYuan,
                    latencyMs,
                    passedValidation,
                    healRounds);
        }
    }

    public record LedgerSummary(
            int totalEntries,
            long totalCostMilliYuan,
            double passRate,
            Map<ModelTier, Integer> tierCounts) {
    }

    public Path path() {
        return ledgerPath;
    }

    public void append(LedgerEntry entry) throws IOException {
        String line = MAPPER.writeValueAsString(entry);
        synchronized (lock) {
            Path parent = ledgerPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (BufferedWriter w = Files.newBufferedWriter(
                    ledgerPath,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND)) {
                w.write(line);
                w.newLine();
            }
        }
    }

    public List<LedgerEntry> loadAll() throws IOException {
        synchronized (lock) {
            if (!Files.exists(ledgerPath)) {
                return List.of();
            }
            List<LedgerEntry> out = new ArrayList<>();
            for (String line : Files.readAllLines(ledgerPath, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                try {
                    out.add(MAPPER.readValue(trimmed, LedgerEntry.class));
                } catch (Exception ignored) {
                    // 单行损坏不阻断整份历史台账回测
                }
            }
            return List.copyOf(out);
        }
    }

    public LedgerSummary summarize() throws IOException {
        List<LedgerEntry> entries = loadAll();
        Map<ModelTier, Integer> counts = new EnumMap<>(ModelTier.class);
        for (ModelTier t : ModelTier.values()) {
            counts.put(t, 0);
        }
        long totalCost = 0;
        int passed = 0;
        for (LedgerEntry e : entries) {
            counts.put(e.tier(), counts.getOrDefault(e.tier(), 0) + 1);
            totalCost += e.costMilliYuan();
            if (e.passedValidation()) {
                passed++;
            }
        }
        double passRate = entries.isEmpty() ? 0.0 : (double) passed / entries.size();
        return new LedgerSummary(entries.size(), totalCost, passRate, Map.copyOf(counts));
    }
}
