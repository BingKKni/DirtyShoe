package io.github.bingkkni.dirtyshoe.bukkit.event;

import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

// 已就绪玩家会话离场卸载后触发的 Bukkit 事件
public final class DirtyShoePlayerUnloadEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList(); // 事件处理器列表

    private final UUID playerId;
    private final Player player;

    // 创建玩家卸载事件，离线时玩家对象可为空
    public DirtyShoePlayerUnloadEvent(UUID playerId, Player player) {
        this.playerId = playerId;
        this.player = player;
    }

    // 获取已卸载玩家的唯一标识
    public UUID getPlayerId() {
        return playerId;
    }

    // 获取仍可解析的 Bukkit 玩家实例，已离线时返回空
    public Player getPlayer() {
        return player;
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
