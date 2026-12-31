package io.github.bingkkni.dirtyshoe.api.state;

import java.util.UUID;

// 单个在线玩家的不可变权威脏污与气候快照
public record PlayerSnapshot(
    UUID playerId,
    long revision,
    long gameTick,
    String dimensionKey,
    String worldKey,
    boolean authenticated,
    boolean armorCheck,
    boolean hasBoots,
    boolean hasLeggings,
    boolean bootsAvailable,
    boolean leggingsAvailable,
    LayerSnapshot inner,
    LayerSnapshot outer,
    LayerSnapshot boots,
    LayerSnapshot leggings,
    double exposedCoverage,
    double exposedConcentration,
    double bodyCoverage,
    double groundFactor,
    double currentMultiplier,
    ClimateSnapshot climate
) {}
