package io.github.bingkkni.dirtyshoe.bukkit.event;

import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

// 玩家接触清洗介质结算前的 Bukkit 事件
public final class DirtyShoeWashEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList(); // 事件处理器列表

    private double multiplier = 1.0;
    private boolean cancelled;
    private final Player player;
    private final WashContext context;

    // 创建清洗前拦截事件
    public DirtyShoeWashEvent(Player player, WashContext context) {
        this.player = player;
        this.context = context;
    }

    // 获取当前受影响的 Bukkit 玩家
    public Player getPlayer() {
        return player;
    }

    // 获取只读清洗介质上下文
    public WashContext getContext() {
        return context;
    }

    // 获取当前清洗倍率
    public double getMultiplier() {
        return multiplier;
    }

    // 设置本次清洗倍率，非正数或非有限值在回传决策时视作取消
    public void setMultiplier(double multiplier) {
        this.multiplier = multiplier;
    }

    // 判断本次清洗是否已被取消
    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    // 设置本次清洗的取消标记
    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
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
