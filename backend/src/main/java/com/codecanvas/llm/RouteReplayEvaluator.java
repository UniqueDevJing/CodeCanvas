package com.codecanvas.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 路由阈值离线回测器（CC-M2）。
 *
 * <p>零模型调用回放历史 {@link RoutingLedgerStore.LedgerEntry} 台账，评估候选
 * {@code (flagshipThreshold, standardThreshold)} 组合下的档位分布、升降级率与估算成本变化。
 */
public final class RouteReplayEvaluator {

    private static final Map<ModelTier, Double> DEFAULT_WEIGHT = Map.of(
            ModelTier.LIGHT, 1.0,
            ModelTier.STANDARD, 3.0,
            ModelTier.FLAGSHIP, 10.0);

    private RouteReplayEvaluator() {
    }

    public record ReplayResult(
            int flagshipThreshold,
            int standardThreshold,
            int flagshipCount,
            int standardCount,
            int lightCount,
            int upgradedCount,
            int downgradedCount,
            double downgradeRatio,
            long originalCostMilliYuan,
            long estimatedCostMilliYuan,
            long costDeltaMilliYuan) {
    }

    public static ReplayResult replay(
            List<RoutingLedgerStore.LedgerEntry> entries,
            int flagshipThreshold,
            int standardThreshold) {
        return replay(entries, flagshipThreshold, standardThreshold, DEFAULT_WEIGHT);
    }

    public static ReplayResult replay(
            List<RoutingLedgerStore.LedgerEntry> entries,
            int flagshipThreshold,
            int standardThreshold,
            Map<ModelTier, Double> tierWeights) {
        int fCnt = 0;
        int sCnt = 0;
        int lCnt = 0;
        int upgraded = 0;
        int downgraded = 0;
        long origCost = 0;
        double estCost = 0.0;

        for (RoutingLedgerStore.LedgerEntry e : entries) {
            ModelTier predicted = classify(e.score(), flagshipThreshold, standardThreshold);
            switch (predicted) {
                case FLAGSHIP -> fCnt++;
                case STANDARD -> sCnt++;
                case LIGHT -> lCnt++;
            }
            int diff = tierRank(predicted) - tierRank(e.tier());
            if (diff > 0) {
                upgraded++;
            } else if (diff < 0) {
                downgraded++;
            }
            origCost += e.costMilliYuan();
            double origW = Math.max(0.01, tierWeights.getOrDefault(e.tier(), 1.0));
            double predW = tierWeights.getOrDefault(predicted, 1.0);
            estCost += e.costMilliYuan() * (predW / origW);
        }

        long roundedEst = Math.round(estCost);
        double downgradeRatio = entries.isEmpty() ? 0.0 : (double) downgraded / entries.size();
        return new ReplayResult(
                flagshipThreshold,
                standardThreshold,
                fCnt,
                sCnt,
                lCnt,
                upgraded,
                downgraded,
                downgradeRatio,
                origCost,
                roundedEst,
                roundedEst - origCost);
    }

    /** 按最大允许降级比例筛选候选阈值，并按估算成本从低到高排序。 */
    public static List<ReplayResult> findLowestCostCandidates(
            List<RoutingLedgerStore.LedgerEntry> entries,
            List<Integer> flagshipThresholds,
            List<Integer> standardThresholds,
            double maxDowngradeRatio) {
        List<ReplayResult> results = new ArrayList<>();
        for (int f : flagshipThresholds) {
            for (int s : standardThresholds) {
                if (s >= f) {
                    continue;
                }
                ReplayResult r = replay(entries, f, s);
                if (r.downgradeRatio() <= maxDowngradeRatio) {
                    results.add(r);
                }
            }
        }
        results.sort((a, b) -> Long.compare(a.estimatedCostMilliYuan(), b.estimatedCostMilliYuan()));
        return results;
    }

    private static ModelTier classify(int score, int flagshipThreshold, int standardThreshold) {
        if (score >= flagshipThreshold) {
            return ModelTier.FLAGSHIP;
        }
        if (score >= standardThreshold) {
            return ModelTier.STANDARD;
        }
        return ModelTier.LIGHT;
    }

    private static int tierRank(ModelTier tier) {
        return switch (tier) {
            case LIGHT -> 0;
            case STANDARD -> 1;
            case FLAGSHIP -> 2;
        };
    }
}
