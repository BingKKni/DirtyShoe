package io.github.bingkkni.dirtyshoe.api.state;

// 单个皮肤或护甲图层的只读脏污统计快照
public record LayerSnapshot(
    int validPixels,
    int dirtyPixels,
    double coverage,
    double concentration,
    double totalDepth,
    double looseDepth,
    int averageTint
) {}
