package io.github.bingkkni.dirtyshoe.bukkit.event;

import io.github.bingkkni.dirtyshoe.api.state.PlayerSnapshot;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

// 玩家脏污数据加载就绪后触发的 Bukkit 事件
public final class DirtyShoePlayerReadyEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList(); // 事件处理器列表

    private final Player player;
    private final PlayerSnapshot snapshot;

    // 创建玩家就绪事件
    public DirtyShoePlayerReadyEvent(Player player, PlayerSnapshot snapshot) {
        this.player = player;
        this.snapshot = snapshot;
    }

    // 获取当前已就绪的 Bukkit 玩家
    public Player getPlayer() {
        return player;
    }

    // 获取就绪时刻的权威状态快照
    public PlayerSnapshot getSnapshot() {
        return snapshot;
    }

    // 返回当前事件实例对应的处理器列表
    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    // 返回 Bukkit 事件系统要求的静态处理器列表
    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
