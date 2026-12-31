package io.github.bingkkni.dirtyshoe.api.modifier;

import io.github.bingkkni.dirtyshoe.api.Registration;
import java.util.UUID;

// 动态物理修饰器与玩家作用域修饰器注册表
public interface ModifierRegistry {
    // 注册无状态按游戏刻求值的修饰器提供者，重复注册同归属与标识会覆盖旧项
    Registration register(Object owner, String id, ModifierProvider provider);

    // 为当前在线玩家挂载显式作用域修饰器，离场、死亡、换会话或停服时自动失效
    Registration attach(Object owner, UUID playerId, String id, ModifierSet modifiers);
}
