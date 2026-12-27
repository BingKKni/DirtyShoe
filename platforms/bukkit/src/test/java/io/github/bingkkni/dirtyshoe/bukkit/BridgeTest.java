package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 用基础服接口和真实共享核心验证适配层
class BridgeTest {
    @TempDir
    Path directory;
    private final UUID id = UUID.randomUUID();
    private final Plugin plugin = mock(Plugin.class);
    private final Player player = mock(Player.class);

    // 从成品资源构造可独立修改的配置
    @BeforeEach
    void setup() throws IOException {
        for (String file : List.of("config.yml", "messages.yml")) {
            try (var input = getClass().getResourceAsStream("/" + file)) {
                Files.copy(input, directory.resolve(file));
            }
        }
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        when(player.getLocale()).thenReturn("zh_cn");
    }

    // 覆盖各代潜行模型分界
    @ParameterizedTest
    @CsvSource({"1.20.1-R0.1,true", "1.21,true", "1.21.1,true", "1.21.2,false", "1.21.11,false", "26.1,false"})
    void pivot(String version, boolean legacy) {
        assertEquals(legacy, PlatformApi.legacy(version));
    }

    // 对照客户端读取的插件容器字符串键
    @Test
    void pdc() {
        NamespacedKey key = new NamespacedKey("dirtyshoe", "id");
        PersistentDataContainer values = mock(PersistentDataContainer.class);

        ArmorItems.write(values, id.toString());
        verify(values).set(key, PersistentDataType.STRING, id.toString());
        when(values.has(key, PersistentDataType.STRING)).thenReturn(true);
        when(values.get(key, PersistentDataType.STRING)).thenReturn(id.toString().toUpperCase(), "bad");
        assertEquals(id.toString(), ArmorItems.read(values));
        assertNull(ArmorItems.read(values));
        ArmorItems.write(values, null);
        verify(values).remove(key);
    }

    // 不依赖真实游戏世界，保留核心权限、消息、握手和存档分发
    private BukkitBridge bridge() throws IOException {
        BukkitBridge bridge = spy(new BukkitBridge(plugin, Settings.read(directory)));

        doReturn(new String[2]).when(bridge).getEquippedArmorIds(id);
        doReturn(null).when(bridge).samplePlayer(id);
        doReturn("world").when(bridge).getDimensionKey(id);
        doReturn(new double[3]).when(bridge).getPlayerPos(id);
        doReturn(List.of(id)).when(bridge).getOnlinePlayers();
        bridge.core = new DirtyShoeServerCore(bridge, new WorldDirtyStorage(directory, bridge::logWarn));
        bridge.core.onPlayerJoin(id);
        return bridge;
    }

    // 验证客户端主动握手、通道下行和可视快照
    @Test
    void handshake() throws Exception {
        boolean visual = false;
        BukkitBridge bridge;
        List<byte[]> frames = new ArrayList<>();

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            // 模拟服务端在未注册时静默丢弃下行数据
            doAnswer(call -> {
                if (player.getListeningPluginChannels().contains("dirtyshoe:sync")) frames.add(call.getArgument(2));
                return null;
            }).when(player).sendPluginMessage(eq(plugin), eq("dirtyshoe:sync"), any(byte[].class));
            assertFalse(bridge.canSend(id));
            assertTrue(bridge.usesSkinMaskParts());
            assertFalse(bridge.usesTrackingEvents());
            bridge.core.onPayload(id, DirtyShoeProtocol.encode(new DirtyShoeProtocol.ClientHello(2, SkinMask.capture(new SoilState(1)))));
            assertFalse(bridge.core.isAuthenticated(id));
            assertFalse(bridge.canSend(id));
            assertTrue(frames.isEmpty());
            when(player.getListeningPluginChannels()).thenReturn(Set.of("dirtyshoe:sync"));
            bridge.resetChannel(player);
            bridge.channel(player, DirtyShoeProtocol.Const.CHANNEL_ID, true);
            assertTrue(bridge.core.isAuthenticated(id));
            for (byte[] bytes : frames) {
                if (DirtyShoeProtocol.decodeServer(bytes) instanceof DirtyShoeProtocol.RemoteVisual packet) {
                    assertEquals(id, packet.playerUuid());
                    visual = true;
                }
            }
            assertTrue(visual);
            frames.clear();
            when(player.getListeningPluginChannels()).thenReturn(Set.of());
            bridge.channel(player, DirtyShoeProtocol.Const.CHANNEL_ID, false);
            assertFalse(bridge.core.isAuthenticated(id));
            assertFalse(bridge.canSend(id));
            when(player.getListeningPluginChannels()).thenReturn(Set.of("dirtyshoe:sync"));
            bridge.channel(player, DirtyShoeProtocol.Const.CHANNEL_ID, true);
            assertTrue(bridge.core.isAuthenticated(id));
            assertEquals(3, frames.size());
            when(player.hasMetadata("NPC")).thenReturn(true);
            assertFalse(bridge.canSend(id));
        }
    }

    // 覆盖权限隔离、效果变体和参数补全
    @Test
    void commands() throws Exception {
        BukkitBridge bridge;
        Commands commands;

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            commands = new Commands(bridge);
            assertFalse(bridge.core.command(id, "reload"));
            assertFalse(bridge.core.command(id, "set", "coverage", "50%"));
            assertTrue(commands.onTabComplete(player, null, "", new String[]{""}).isEmpty());
            for (DirtyPermission permission : DirtyPermission.values()) when(player.hasPermission(permission.node)).thenReturn(true);
            assertTrue(bridge.core.command(id));
            assertTrue(bridge.core.command(id, "current"));
            assertTrue(bridge.core.command(id, "reload"));
            assertTrue(bridge.core.command(id, "set", "armorcheck", "disable"));
            assertFalse(bridge.core.playerData(id).armorCheck());
            assertTrue(bridge.core.command(id, "set", "coverage", "50%"));
            assertTrue(bridge.core.command(id, "set", "concentration", "90%"));
            assertFalse(bridge.core.command(id, "set", "coverage", "101%"));
            assertEquals(List.of("true", "false"), commands.onTabComplete(player, null, "",
                new String[]{"set", "effect", "wet", "30", "1", ""}));
            assertTrue(commands.onTabComplete(player, null, "", new String[]{"set", "effect", "wet", "30", "256", ""}).isEmpty());
            for (String clear : List.of("clear", "0", "0 1")) {
                commands.onCommand(player, null, "", "set effect wet infinity 3 true".split(" "));
                assertEquals(3, bridge.core.playerData(id).climate().wetManualLevel());
                assertTrue(bridge.core.playerData(id).climate().wetManualHideParticles());
                commands.onCommand(player, null, "", ("set effect wet " + clear).split(" "));
                assertEquals(0, bridge.core.playerData(id).climate().wetManualLevel());
            }
            assertTrue(bridge.core.command(id, "set", "effect", "dry", "60"));
            assertFalse(bridge.core.command(id, "set", "effect", "wet", "30", "256"));
        }
    }

    // 语言切换和任一文件损坏时的快照回退
    @Test
    void reload() throws Exception {
        Path config = directory.resolve("config.yml");
        Path messages = directory.resolve("messages.yml");
        String key = "dirtyshoe.command.denied";
        String input = """
            blockDefaults: {rough: 0.8, smooth: 0.6}
            blockTags: {'#example:floor': 0.4}
            blocks: {'minecraft:stone': 0.1}
            dimensions: {lobby: {wet: 0.5, dry: 0.2}}
            rain: {rainWetGain: 0.02, thunderDirtMultiplier: 3}
            storage: {sync-enabled: false, type: mysql}
            """;
        BukkitBridge bridge;
        Settings settings;
        ServerI18n previous;
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            assertEquals(ServerI18n.tr("zh_cn", key), bridge.core.translator(id).tr(key));
            Files.writeString(config, input);
            Files.writeString(messages, key + ": denied");
            Files.writeString(Files.createDirectory(directory.resolve("lang")).resolve("zh_cn.yml"), key + ": 拒绝");
            settings = Settings.read(directory);
            assertEquals("file", settings.database().type());
            assertEquals(0.1, settings.physics().blockFactor("minecraft:stone", List.of("example:floor")));
            assertEquals(0.4, settings.physics().blockFactor("minecraft:iron_block", List.of("example:floor")));
            assertEquals(0.6, settings.physics().blockFactor("minecraft:mud", List.of("dirtyshoe:smooth")));
            assertEquals(0.8, settings.physics().blockFactor("minecraft:tuff", List.of()));
            assertEquals(0.5, settings.physics().dimensionClimate("lobby").wet);
            assertEquals(3, settings.physics().rain.thunderDirtMultiplier);
            assertTrue(bridge.reloadConfig());
            assertEquals("拒绝", bridge.core.translator(id).tr(key));
            Files.writeString(config, input + "messageMode: server_only\nserverLocale: fr_fr\n");
            assertTrue(bridge.reloadConfig());
            assertEquals("denied", bridge.core.translator(id).tr(key));
            new Commands(bridge).onCommand(console, null, "", new String[]{"reload"});
            verify(console).sendMessage(ServerI18n.tr("en_us", "dirtyshoe.command.reloaded"));
            previous = bridge.getI18n();
            Files.writeString(messages, key + ": 5");
            assertFalse(bridge.reloadConfig());
            assertSame(previous, bridge.getI18n());
            Files.writeString(messages, "{}");
            for (String invalid : List.of("storage: {typo: true}", "redis: {chnnel: x}", "redis: {uri: 'http://localhost'}",
                    "redis: {uri: 'redis://localhost:99999'}", "redis: {channel: 'bad channel'}")) {
                Files.writeString(config, invalid);
                assertFalse(bridge.reloadConfig());
                assertSame(previous, bridge.getI18n());
            }
            Files.writeString(config, "armorCheck: nope");
            assertFalse(bridge.reloadConfig());
            assertEquals("fr_fr", bridge.getConfig().serverLocale);
            assertSame(previous, bridge.getI18n());
        }
    }

    // 同一玩家重新连接后丢弃旧实体迟到的注册与注销
    @Test
    void staleChannel() throws Exception {
        Player old = mock(Player.class);
        BukkitBridge bridge;
        String channel = DirtyShoeProtocol.Const.CHANNEL_ID;

        when(old.getUniqueId()).thenReturn(id);
        when(old.getListeningPluginChannels()).thenReturn(Set.of(channel));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            bridge.resetChannel(old);
            assertFalse(bridge.canSend(id));
            bridge.resetChannel(player);
            bridge.core.onMessage(id, new DirtyShoeProtocol.ClientHello(2, null));
            bridge.channel(old, channel, true);
            assertFalse(bridge.core.isAuthenticated(id));
            assertFalse(bridge.canSend(id));
            bridge.channel(player, channel, true);
            assertTrue(bridge.core.isAuthenticated(id));
            bridge.channel(old, channel, false);
            assertTrue(bridge.core.isAuthenticated(id));
            assertTrue(bridge.canSend(id));
        }
    }
}
