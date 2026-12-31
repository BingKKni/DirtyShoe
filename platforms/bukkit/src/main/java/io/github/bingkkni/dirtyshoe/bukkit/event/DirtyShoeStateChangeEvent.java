package io.github.bingkkni.dirtyshoe.bukkit.event;

import io.github.bingkkni.dirtyshoe.api.event.StateChange;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

// 玩家权威脏污或气候状态实质变化后的 Bukkit 事件
public final class DirtyShoeStateChangeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList(); // 事件处理器列表

    private final Player player;
    private final StateChange change;

    // 创建状态变化事件
    public DirtyShoeStateChangeEvent(Player player, StateChange change) {
        this.player = player;
        this.change = change;
    }

    // 获取当前受影响的 Bukkit 玩家
    public Player getPlayer() {
        return player;
    }

    // 获取前后快照与变更来源
    public StateChange getChange() {
        return change;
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
