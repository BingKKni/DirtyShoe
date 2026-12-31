package io.github.bingkkni.dirtyshoe.api.modifier;

// 每游戏刻按玩家无状态求值的物理修饰器回调
@FunctionalInterface
public interface ModifierProvider {
    // 根据玩家上下文返回本游戏刻生效的修饰集合，返回空视作无修饰
    ModifierSet evaluate(ModifierContext context);
}
