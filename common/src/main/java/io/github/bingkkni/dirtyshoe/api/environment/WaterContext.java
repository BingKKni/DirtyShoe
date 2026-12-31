package io.github.bingkkni.dirtyshoe.api.environment;

// 单格水体分类规则求值时提供的方块与默认分类上下文
public record WaterContext(
    String dimensionKey,
    String worldKey,
    int blockX,
    int blockY,
    int blockZ,
    boolean defaultDirty,
    int defaultWaterColor
) {}
