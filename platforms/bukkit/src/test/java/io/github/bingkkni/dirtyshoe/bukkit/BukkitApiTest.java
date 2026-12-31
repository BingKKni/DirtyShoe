package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.api.environment.WaterDecision;
import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import io.github.bingkkni.dirtyshoe.api.event.WashDecision;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierSet;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoePlayerReadyEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoePlayerUnloadEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoeStateChangeEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoeWashEvent;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics.Cell;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics.Medium;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

// 验证 Bukkit 语义维度键、主线程校验、环境缓存失效、自定义事件桥接与插件卸载清理
class BukkitApiTest {
    @TempDir
    Path directory;
    private final UUID playerId = UUID.randomUUID();
    private final Plugin plugin = mock(Plugin.class);
    private final Player player = mock(Player.class);

    // 准备独立临时配置与默认测试玩家
    @BeforeEach
    void setup() throws IOException {
        for (String file : List.of("config.yml", "messages.yml")) {
            try (var input = getClass().getResourceAsStream("/" + file)) {
                Files.copy(input, directory.resolve(file));
            }
        }
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.isOnline()).thenReturn(true);
        when(player.getLocale()).thenReturn("en_us");
    }

    // 验证语义维度键在命名空间键与旧接口回退下保持稳定
    @Test
    void semanticDimensionMapping() {
        World custom = mock(World.class);
        World nether = mock(World.class);
        World end = mock(World.class);
        World overworld = mock(World.class);

        when(custom.getKey()).thenReturn(new NamespacedKey("custom", "arena"));
        when(custom.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(nether.getEnvironment()).thenReturn(World.Environment.NETHER);
        when(end.getEnvironment()).thenReturn(World.Environment.THE_END);
        when(overworld.getEnvironment()).thenReturn(World.Environment.NORMAL);
        assertEquals("custom:arena", BukkitBridge.semanticDimension(custom));
        assertEquals("minecraft:the_nether", BukkitBridge.semanticDimension(nether));
        assertEquals("minecraft:the_end", BukkitBridge.semanticDimension(end));
        assertEquals("minecraft:overworld", BukkitBridge.semanticDimension(overworld));
    }

    // 验证 Bukkit 桥接主线程检查、环境覆写失效与水体规则生效
    @Test
    void primaryThreadAndEnvironmentOverrides() throws Exception {
        BukkitBridge bridge;
        World world = mock(World.class);
        Block block = mock(Block.class);
        Block above = mock(Block.class);
        Location location = mock(Location.class);
        Environment environment;
        Cell cell = new Cell();
        Object owner = new Object();

        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.getBlockAt(0, 10, 0)).thenReturn(block);
        when(block.getType()).thenReturn(Material.WATER);
        when(block.getBiome()).thenReturn(Biome.PLAINS);
        when(block.getRelative(0, 1, 0)).thenReturn(above);
        when(above.getType()).thenReturn(Material.AIR);
        when(location.getBlock()).thenReturn(block);
        when(location.getWorld()).thenReturn(world);
        when(location.clone()).thenReturn(location);
        when(location.subtract(0, 1.0E-5, 0)).thenReturn(location);
        when(player.getWorld()).thenReturn(world);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(player);
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true, false);
            bridge = spy(new BukkitBridge(plugin, Settings.read(directory)));
            try {
                doReturn(new String[2]).when(bridge).getEquippedArmorIds(playerId);
                doReturn(List.of(playerId)).when(bridge).getOnlinePlayers();
                bridge.core = new DirtyShoeServerCore(bridge, new WorldDirtyStorage(directory, bridge::logWarn));
                assertTrue(bridge.isPrimaryThread());
                assertFalse(bridge.isPrimaryThread());
                bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
                assertEquals("minecraft:overworld", bridge.getSemanticDimensionKey(playerId));

                environment = new Environment(bridge.getConfig(), () -> bridge.core);
                bridge.core.api().environment().registerGroundFactor(owner, "minecraft:water", 4.5);
                assertEquals(4.5, environment.ground(location), 1e-9);
                bridge.core.api().environment().registerWaterRule(owner, "dirty_pool",
                    ctx -> WaterDecision.dirty(0x44aa22));
                environment.fill(world, 0, 10, 0, cell);
                assertEquals(Medium.WATER | Medium.DIRTY_WATER, cell.fluid);
                assertEquals(0x44aa22, cell.waterColor);
            } finally {
                if (bridge.core != null) {
                    bridge.core.saveAll();
                    bridge.core.close();
                }
            }
        }
    }

    // 验证自定义 Bukkit 事件仅在有监听时触发、支持取消与卸载自动清理归属对象
    @Test
    void customEventsAndPluginDisableCleanup() throws Exception {
        BukkitBridge bridge = null;
        Plugin otherPlugin = mock(Plugin.class);
        PluginManager manager = mock(PluginManager.class);
        Listener dummy = new Listener() {};
        DirtyShoePlugin entry = mock(DirtyShoePlugin.class, CALLS_REAL_METHODS);
        Field coreField = DirtyShoePlugin.class.getDeclaredField("core");
        AtomicInteger stateEvents = new AtomicInteger();
        AtomicInteger readyEvents = new AtomicInteger();
        AtomicInteger unloadEvents = new AtomicInteger();
        WashDecision decision;

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(playerId)).thenReturn(player);
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bridge = spy(new BukkitBridge(plugin, Settings.read(directory)));
            doReturn(new String[2]).when(bridge).getEquippedArmorIds(playerId);
            doReturn(null).when(bridge).samplePlayer(playerId);
            doReturn(new double[3]).when(bridge).getPlayerPos(playerId);
            doReturn(List.of(playerId)).when(bridge).getOnlinePlayers();
            when(player.getWorld()).thenReturn(mock(World.class));
            when(player.getWorld().getUID()).thenReturn(UUID.randomUUID());
            when(player.getWorld().getEnvironment()).thenReturn(World.Environment.NORMAL);
            bridge.core = new DirtyShoeServerCore(bridge, new WorldDirtyStorage(directory, bridge::logWarn));

            // 无任何监听器时全部桥接判定均为关闭状态
            assertFalse(bridge.hasPlatformWashListeners());
            assertFalse(bridge.hasPlatformStateListeners());
            assertFalse(bridge.hasPlatformReadyListeners());
            assertFalse(bridge.hasPlatformUnloadListeners());

            DirtyShoeWashEvent.getHandlerList().register(
                new RegisteredListener(dummy, (l, e) -> {
                    DirtyShoeWashEvent wash = (DirtyShoeWashEvent) e;
                    wash.setCancelled(true);
                }, EventPriority.NORMAL, otherPlugin, false));
            DirtyShoeStateChangeEvent.getHandlerList().register(
                new RegisteredListener(dummy, (l, e) -> stateEvents.incrementAndGet(),
                    EventPriority.NORMAL, otherPlugin, false));
            DirtyShoePlayerReadyEvent.getHandlerList().register(
                new RegisteredListener(dummy, (l, e) -> readyEvents.incrementAndGet(),
                    EventPriority.NORMAL, otherPlugin, false));
            DirtyShoePlayerUnloadEvent.getHandlerList().register(
                new RegisteredListener(dummy, (l, e) -> unloadEvents.incrementAndGet(),
                    EventPriority.NORMAL, otherPlugin, false));
            doAnswer(call -> {
                Event event = call.getArgument(0);
                for (var registered : event.getHandlers().getRegisteredListeners()) {
                    registered.callEvent(event);
                }
                return null;
            }).when(manager).callEvent(any());

            assertTrue(bridge.hasPlatformWashListeners());
            assertTrue(bridge.hasPlatformStateListeners());
            assertTrue(bridge.hasPlatformReadyListeners());
            assertTrue(bridge.hasPlatformUnloadListeners());

            bridge.core.onPlayerJoin(playerId);
            assertEquals(1, readyEvents.get());
            bridge.core.api().actions().setCoverage(playerId, 0.5);
            assertEquals(1, stateEvents.get());
            decision = bridge.firePlatformWash(new WashContext(
                playerId, "minecraft:overworld", "world", WashContext.Medium.WATER_WALK,
                false, false, true, false, 0.05));
            assertTrue(decision.cancelled());
            bridge.core.onPlayerLeave(playerId);
            assertEquals(1, unloadEvents.get());

            // 模拟卸载插件触发归属回收
            coreField.setAccessible(true);
            coreField.set(entry, bridge.core);
            bridge.core.api().modifiers().register(otherPlugin, "m", ctx -> ModifierSet.walkDirt(2.0));
            entry.pluginDisable(new PluginDisableEvent(otherPlugin));
            assertEquals(0, bridge.core.api().unregisterOwner(otherPlugin));
        } finally {
            if (bridge != null && bridge.core != null) {
                bridge.core.saveAll();
                bridge.core.close();
            }
            HandlerList.unregisterAll(dummy);
        }
    }
}
