package io.github.bingkkni.dirtyshoe.api;

import io.github.bingkkni.dirtyshoe.api.action.SoilActions;
import io.github.bingkkni.dirtyshoe.api.environment.EnvironmentRegistry;
import io.github.bingkkni.dirtyshoe.api.event.DirtyShoeEvents;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierRegistry;
import io.github.bingkkni.dirtyshoe.api.state.StateResult;
import java.util.UUID;

// DirtyShoe 服务端权威公开 API 入口
public interface DirtyShoeApi {
    // API 版本标识常量
    final class Const {
        public static final int API_VERSION = 1; // 公开服务端 API 主版本号

        private Const() {}
    }

    // 返回当前公开 API 版本号
    int apiVersion();

    // 判断当前服务端 API 实例是否仍处于可用状态
    boolean isOpen();

    // 查询指定玩家当前的权威状态快照，不要求客户端已装端握手
    StateResult state(UUID playerId);

    // 获取主动状态修改操作入口
    SoilActions actions();

    // 获取物理修饰器与作用域气候注册表
    ModifierRegistry modifiers();

    // 获取清洗拦截与状态生命周期事件注册表
    DirtyShoeEvents events();

    // 获取静态方块倍率与动态环境规则注册表
    EnvironmentRegistry environment();

    // 按归属对象一次性注销全部修饰器、事件监听器与环境规则
    int unregisterOwner(Object owner);
}
