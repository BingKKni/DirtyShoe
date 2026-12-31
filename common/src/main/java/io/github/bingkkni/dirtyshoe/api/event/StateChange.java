package io.github.bingkkni.dirtyshoe.api.event;

import io.github.bingkkni.dirtyshoe.api.state.PlayerSnapshot;

// 玩家权威状态发生实质变化时发布的事件载荷
public record StateChange(PlayerSnapshot previous, PlayerSnapshot current, int cause) {
    // 状态变化来源分类码定义
    public static final class Cause {
        public static final int PHYSICS = 1; // 物理模拟步进引起的变化
        public static final int API = 2; // 公开 API 主动操作引起的变化
        public static final int COMMAND = 3; // 服务端指令修改引起的变化
        public static final int DEATH = 4; // 玩家死亡清理引起的变化
        public static final int RESPAWN = 5; // 玩家死亡重生引起的变化
        public static final int ARMOR = 6; // 护甲异步加载或绑定引起的变化
        public static final int CONFIG = 7; // 服务端配置重载引起的变化

        private Cause() {}
    }
}
