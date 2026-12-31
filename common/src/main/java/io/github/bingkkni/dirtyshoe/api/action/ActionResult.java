package io.github.bingkkni.dirtyshoe.api.action;

// 主动污渍与气候修改操作的执行结果
public record ActionResult(int status, boolean changed, long revision) {
    // 主动操作返回状态码定义
    public static final class Status {
        public static final int APPLIED = 0; // 修改已生效并产生状态变化
        public static final int UNCHANGED = 1; // 操作合法但当前状态已满足目标
        public static final int INVALID_ARGUMENT = 2; // 传入参数为空或超出允许范围
        public static final int NO_STAIN = 3; // 目标没有任何可调整的既有污渍
        public static final int LOADING = 4; // 玩家数据仍在异步加载中
        public static final int OFFLINE = 5; // 目标玩家当前不在线
        public static final int FROZEN = 6; // 玩家会话已失去租约并冻结
        public static final int DEAD = 7; // 玩家处于死亡状态不可修改
        public static final int ARMOR_UNAVAILABLE = 8; // 目标护甲正在加载或不可用
        public static final int REENTRANT = 9; // 禁止在前置物理钩子中重入修改状态
        public static final int CLOSED = 10; // 服务端 API 实例已关闭

        private Status() {}
    }

    // 判断操作是否成功完成（含幂等无变化）
    public boolean isSuccess() {
        return status == Status.APPLIED || status == Status.UNCHANGED;
    }
}
