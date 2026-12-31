package io.github.bingkkni.dirtyshoe.api.environment;

import io.github.bingkkni.dirtyshoe.api.modifier.ModifierContext;

// 不进入静态方块缓存的动态地表倍率规则回调
@FunctionalInterface
public interface GroundRule {
    // 基于当前玩家上下文与基础倍率返回动态地表倍率，非有限值保留原值
    double evaluate(ModifierContext context, double baseFactor);
}
