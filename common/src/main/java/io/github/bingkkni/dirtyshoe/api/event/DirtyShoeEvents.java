package io.github.bingkkni.dirtyshoe.api.event;

import io.github.bingkkni.dirtyshoe.api.Registration;
import java.util.UUID;
import java.util.function.Consumer;

// 清洗策略钩子与玩家状态生命周期事件注册表
public interface DirtyShoeEvents {
    // 注册清洗结算前的拦截或倍率钩子
    Registration beforeWash(Object owner, WashHook hook);

    // 注册玩家权威状态变化监听器，无监听器时不生成对比快照
    Registration onStateChanged(Object owner, Consumer<StateChange> listener);

    // 注册玩家数据加载就绪监听器
    Registration onPlayerReady(Object owner, Consumer<UUID> listener);

    // 注册玩家已就绪会话离场卸载监听器
    Registration onPlayerUnload(Object owner, Consumer<UUID> listener);
}
