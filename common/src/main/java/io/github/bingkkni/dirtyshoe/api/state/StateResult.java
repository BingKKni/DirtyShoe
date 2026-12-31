package io.github.bingkkni.dirtyshoe.api.state;

// 玩家实时状态查询结果及状态码
public record StateResult(int status, PlayerSnapshot snapshot) {
    // 玩家状态查询结果状态码定义
    public static final class Status {
        public static final int READY = 0; // 数据就绪且可读取完整快照
        public static final int LOADING = 1; // 会话数据仍在异步加载
        public static final int OFFLINE = 2; // 目标玩家当前不在线
        public static final int FROZEN = 3; // 会话已失去存储租约并冻结
        public static final int DEAD = 4; // 玩家处于死亡待重生状态
        public static final int CLOSED = 5; // 服务端 API 实例已关闭

        private Status() {}
    }

    // 判断当前查询结果是否携带有效的就绪快照
    public boolean isReady() {
        return status == Status.READY && snapshot != null;
    }
}
