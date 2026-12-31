package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyStorage;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerUnregisterChannelEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

// 插件生命周期和主线程事件入口
public final class DirtyShoePlugin extends JavaPlugin implements Listener, PluginMessageListener {
    private final ArmorItems items = new ArmorItems();
    private BukkitBridge bridge;
    private DirtyShoeServerCore core;
    private LeaseStorage database;

    // 初始化资源并注册玩家、协议和指令入口
    public void onEnable() {
        Settings settings;
        DirtyStorage storage;
        Commands commands;

        database = null;
        core = null;
        saveDefaultConfig();
        if (!Files.exists(getDataFolder().toPath().resolve("messages.yml"))) saveResource("messages.yml", false);
        try {
            settings = Settings.read(getDataFolder().toPath());
        } catch (IOException | RuntimeException ex) {
            throw new IllegalStateException("Invalid DirtyShoe configuration", ex);
        }
        bridge = new BukkitBridge(this, settings);
        if (settings.database().type().equals("file")) {
            AtomicFiles.start();
            storage = new WorldDirtyStorage(Bukkit.getWorlds().get(0).getWorldFolder().toPath(), bridge::logWarn);
        } else {
            database = settings.database().type().equals("mongodb") ? new MongoDirtyStorage(settings.database(), bridge::logWarn)
                : new JdbcDirtyStorage(settings.database(), getDataFolder().toPath(), bridge::logWarn);
            database.start(settings.redis());
            storage = database;
        }
        core = new DirtyShoeServerCore(bridge, storage);
        bridge.core = core;
        Bukkit.getServicesManager().register(DirtyShoeApi.class, core.api(), this, ServicePriority.Normal);
        Bukkit.getMessenger().registerIncomingPluginChannel(this, DirtyShoeProtocol.Const.CHANNEL_ID, this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, DirtyShoeProtocol.Const.CHANNEL_ID);
        Bukkit.getPluginManager().registerEvents(this, this);

        commands = new Commands(bridge);
        getCommand("dirtyshoe").setExecutor(commands);
        getCommand("dirtyshoe").setTabCompleter(commands);
        for (Player player : Bukkit.getOnlinePlayers()) join(player);
        bridge.tracking = PlatformApi.restoreTracking(core) && PlatformApi.tracking(this, this, core);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 1, 1);
    }

    // 没有任何模组权限时移除本插件普通与命名空间根命令
    @EventHandler
    public void commandVisibility(PlayerCommandSendEvent event) {
        for (DirtyPermission permission : DirtyPermission.values()) {
            if (core.hasPermission(event.getPlayer().getUniqueId(), permission)) return;
        }
        event.getCommands().removeIf(name -> name.equalsIgnoreCase("dirtyshoe") || name.equalsIgnoreCase("dirtyshoe:dirtyshoe"));
    }

    // 每刻先剥离副本再绑定护甲
    private void tick() {
        bridge.tick++;
        items.deduplicate(core, Bukkit.getOnlinePlayers().stream().filter(BukkitBridge::real)
            .filter(player -> core.writable(player.getUniqueId())).toList(), bridge.tick);
        core.tick();
    }

    // 先停止事件、服务和任务，再同步等待当前插件实例刷盘
    public void onDisable() {
        Bukkit.getScheduler().cancelTasks(this);
        HandlerList.unregisterAll((Listener) this);
        Bukkit.getServicesManager().unregisterAll(this);
        Bukkit.getMessenger().unregisterIncomingPluginChannel(this);
        if (database != null) database.beginShutdown();
        else if (core != null) AtomicFiles.beginShutdown();
        try {
            if (core != null) {
                for (UUID id : bridge.getOnlinePlayers()) exit(id);
                core.saveAll();
            }
        } finally {
            if (core != null) core.close();
            if (database != null) database.close();
            else if (core != null) AtomicFiles.shutdown();
        }
    }

    // 卸载其他插件时自动回收其注册的 API 回调与环境规则
    @EventHandler(priority = EventPriority.MONITOR)
    public void pluginDisable(PluginDisableEvent event) {
        if (core != null) core.api().unregisterOwner(event.getPlugin());
    }

    // 背包点击包括快捷键换装
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        items.invalidate(event.getWhoClicked().getUniqueId());
    }

    // 拖动物品后重建索引
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        items.invalidate(event.getWhoClicked().getUniqueId());
    }

    // 关闭容器时重新核对光标与背包
    @EventHandler
    public void closeInventory(InventoryCloseEvent event) {
        items.invalidate(event.getPlayer().getUniqueId());
    }

    // 仅玩家拾取会改变玩家索引
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void pickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) items.invalidate(player.getUniqueId());
    }

    // 丢弃后移除旧槽位
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void drop(PlayerDropItemEvent event) {
        items.invalidate(event.getPlayer().getUniqueId());
    }

    // 接收前限制包长，异步来源复制后在主线程核实会话
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        byte[] copy;

        if (!DirtyShoeProtocol.Const.CHANNEL_ID.equals(channel) || message.length == 0
                || message.length >= DirtyShoeProtocol.Const.MAX_C2S_BYTES) return;
        if (!Bukkit.isPrimaryThread()) {
            copy = message.clone();
            Bukkit.getScheduler().runTask(this, () -> receive(player, copy));
        } else receive(player, message);
    }

    // 排除已被同标识重连替换的实体
    private void receive(Player player, byte[] message) {
        if (BukkitBridge.real(player) && Bukkit.getPlayer(player.getUniqueId()) == player) core.onPayload(player.getUniqueId(), message);
    }

    // 注册后立即重发握手与首帧
    @EventHandler
    public void register(PlayerRegisterChannelEvent event) {
        bridge.channel(event.getPlayer(), event.getChannel(), true);
    }

    // 撤销已取消的通道
    @EventHandler
    public void unregister(PlayerUnregisterChannelEvent event) {
        bridge.channel(event.getPlayer(), event.getChannel(), false);
    }

    // 补齐插件启用前已注册的通道
    private void join(Player player) {
        if (!BukkitBridge.real(player)) return;
        bridge.resetChannel(player);
        if (database != null) {
            for (String id : bridge.getEquippedArmorIds(player.getUniqueId())) core.invalidateIdleArmor(id);
        }
        core.onPlayerJoin(player.getUniqueId());
    }

    // 加入时启动加载
    @EventHandler(priority = EventPriority.MONITOR)
    public void enter(PlayerJoinEvent event) {
        join(event.getPlayer());
    }

    // 离场时切断本地引用
    @EventHandler(priority = EventPriority.MONITOR)
    public void leave(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();

        if (Bukkit.getPlayer(id) == event.getPlayer()) exit(id);
    }

    // 将穿戴护甲的落盘排在释放本次玩家租约之前
    private void exit(UUID id) {
        if (database != null && Bukkit.getPlayer(id) != null) database.prepareExit(id, bridge.getEquippedArmorIds(id));
        items.invalidate(id);
        bridge.listening.remove(id);
        bridge.reset(id);
        core.onPlayerLeave(id);
    }

    // 死亡时清除模拟状态
    @EventHandler
    public void death(PlayerDeathEvent event) {
        core.onPlayerDeath(event.getEntity().getUniqueId());
    }

    // 重生时恢复会话
    @EventHandler
    public void respawn(PlayerRespawnEvent event) {
        UUID id = event.getPlayer().getUniqueId();

        bridge.reset(id);
        core.onPlayerRespawn(id);
    }

    // 跨世界后重新对账
    @EventHandler
    public void world(PlayerChangedWorldEvent event) {
        UUID id = event.getPlayer().getUniqueId();

        bridge.reset(id);
        core.onDimensionChanged(id);
    }
}
