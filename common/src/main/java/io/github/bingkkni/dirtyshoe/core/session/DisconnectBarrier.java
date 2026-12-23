package io.github.bingkkni.dirtyshoe.core.session;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

// 仅在客户端主线程运行的有界断线等待屏障，防止退服瞬间状态包未发完就被掐断连接且不阻塞集成服务端
public final class DisconnectBarrier {
    // 断线确认等待超时常量
    public static final class Const {
        public static final long TIMEOUT_NANOS = 2_000_000_000L; // 等待服务端回执的最长超时纳秒数

        private Const() {}
    }

    private final List<Runnable> closing = new ArrayList<>();
    private boolean completing;
    private boolean completed;
    private boolean acknowledged;
    private long deadline;

    // 判断当前是否存在挂起的延后断线动作
    public boolean pending() {
        return !closing.isEmpty();
    }

    // 拦截并延后原版断线回调：首次触发时强制推送状态并发送握手包作为服务端收包回执探测
    public boolean defer(Runnable close, Runnable flush, Runnable requestSnapshot) {
        boolean first;

        // 正在重放断线动作或本次连接已完成屏障时必须直接放行，避免无限递归拦截
        if (completing || completed) return false;
        first = !pending();
        closing.add(close);
        if (first) {
            acknowledged = false;
            // 计算等待回执的截止单调时间戳
            deadline = System.nanoTime() + Const.TIMEOUT_NANOS;
            flush.run();
            // 利用 TCP 顺序投递：收到对应的服务端快照回复即说明前序上传已生效
            requestSnapshot.run();
        }
        return true;
    }

    // 收到服务端回执后标记确认完成，下一 tick 立即放行原版断线流程
    public void acknowledge() {
        if (pending()) acknowledged = true;
    }

    // 每 tick 轮询屏障：收到回执、连接已断开或超时后通过调度器重放所有挂起断线动作
    public void tick(boolean connected, Consumer<Runnable> scheduler) {
        List<Runnable> actions;

        if (!pending() || (connected && !acknowledged && System.nanoTime() < deadline)) return;
        actions = List.copyOf(closing);
        closing.clear();
        completed = true;
        acknowledged = false;
        scheduler.accept(() -> {
            completing = true;
            try {
                for (Runnable close : actions) close.run();
            } finally {
                completing = false;
            }
        });
    }
}
