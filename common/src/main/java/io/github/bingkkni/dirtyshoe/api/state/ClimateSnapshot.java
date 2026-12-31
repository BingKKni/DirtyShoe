package io.github.bingkkni.dirtyshoe.api.state;

// 玩家当前自动、手动与临时气候的只读快照
public record ClimateSnapshot(
    double automaticWet,
    double automaticDry,
    int manualWetLevel,
    double manualWetRemaining,
    int manualDryLevel,
    double manualDryRemaining,
    double scopedWet,
    double scopedDry,
    double effectiveWet,
    double effectiveDry,
    int effectiveWetLevel,
    int effectiveDryLevel,
    boolean moist
) {}
