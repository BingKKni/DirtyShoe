package io.github.bingkkni.dirtyshoe.api.modifier;

import java.util.UUID;

// 物理修饰器与动态地表规则求值时提供的只读玩家上下文
public record ModifierContext(
    UUID playerId,
    String dimensionKey,
    String worldKey,
    double x,
    double y,
    double z,
    boolean onGround,
    boolean sprinting,
    boolean swimming,
    boolean crouching,
    boolean inWater,
    boolean hasBoots,
    boolean hasLeggings,
    double baseGroundFactor
) {}
