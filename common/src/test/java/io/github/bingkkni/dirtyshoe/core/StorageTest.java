package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.ClientServerPersistenceData;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.PlayerPersistenceData;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证真实磁盘读写失败、恢复与单线程写入顺序，限制同步等待以免回归时卡住测试
@Timeout(value = 15, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class StorageTest {
    // 存储测试等待边界
    private static final class Const {
        private static final int WAIT_SECONDS = 5; // 异步读写等待上限

        private Const() {}
    }

    @TempDir
    Path temp;

    // 每次创建独立索引，避免使用内存缓存验证落盘结果
    private WorldDirtyStorage storage() {
        return new WorldDirtyStorage(temp, (message, error) -> {});
    }

    // 创建可持久化的非空层
    private static SoilLayer dirty() {
        SoilLayer layer = new SoilLayer();

        layer.restorePixel(0, 0.25f, 0.01f, 0x123456, 1);
        return layer;
    }

    // 异步完整导出不能等待自身执行器，后续任务也必须能够执行
    @Test
    void fullArmorSaveDoesNotBlockItsOwnIoThread() throws Exception {
        WorldDirtyStorage storage = storage();
        SoilLayer layer = dirty();
        CompletableFuture<Boolean> saved = storage.saveArmorAsync(Map.of("a", layer));

        layer.clear();
        assertTrue(saved.get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(Set.of("a"), storage().loadArmor().keySet());
        assertTrue(storage.saveArmorAsync(Map.of("b", dirty())).get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(Set.of("b"), storage().loadArmor().keySet());
    }

    // 暂停写盘后排入连续离场快照和中间读取，验证快照隔离、提交顺序与同步收尾
    @Test
    void queuedPlayerSnapshotsStayOrderedThroughFlushAndFinalSave() throws Exception {
        UUID id = UUID.randomUUID();
        WorldDirtyStorage storage = storage();
        PlayerPersistenceData first = storage.loadPlayer(id, false);
        PlayerPersistenceData second = PlayerPersistenceData.empty();
        CompletableFuture<Void> release = new CompletableFuture<>();
        CompletableFuture<Boolean> firstSave;
        CompletableFuture<Boolean> secondSave;
        CompletableFuture<byte[]> between;

        AtomicFiles.runIoAsync(() -> release.orTimeout(Const.WAIT_SECONDS, TimeUnit.SECONDS).join());
        try {
            firstSave = storage.savePlayerAsync(id, first);
            between = AtomicFiles.readIfExistsAsync(storage.playerPath(id));
            secondSave = storage.savePlayerAsync(id, second);
            second.inner().copyFrom(dirty());
            assertFalse(secondSave.isDone());
        } finally {
            release.complete(null);
        }
        storage.flushPending();
        assertTrue(firstSave.get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertTrue(secondSave.get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(DirtyShoeCodec.decodePlayerData(between.get(Const.WAIT_SECONDS, TimeUnit.SECONDS)).armorCheck());
        assertFalse(storage.loadPlayer(id, false).armorCheck());
        assertTrue(storage.loadPlayer(id).inner().isEmpty());
        assertTrue(storage.savePlayer(id, first));
        assertTrue(storage().loadPlayer(id, true).armorCheck());
    }

    // 目录不是文件夹时禁止把旧档当成权威数据，目录恢复也必须先重新校验
    @Test
    void failedDirectoryListingBlocksUnverifiedShardsUntilReload() throws Exception {
        WorldDirtyStorage storage = storage();
        Path directory = temp.resolve("dirtyshoe/armor");
        Path shard = directory.resolve("shard_61.dat");
        byte[] verified = DirtyShoeCodec.encodeArmorStore(Map.of("a", dirty()));

        AtomicFiles.writeAtomic(storage.armorPath(), verified);
        Files.createFile(directory);
        storage.loadArmor();
        assertTrue(storage.isArmorUnavailable("a"));
        assertTrue(storage.isArmorUnavailable("b"));
        Files.delete(directory);
        AtomicFiles.writeAtomic(shard, verified);
        storage.markArmorDirty("a", null);
        assertFalse(storage.saveDirtyArmorAsync().get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(storage.saveDirtyArmor());
        assertArrayEquals(verified, Files.readAllBytes(shard));
        assertEquals(Set.of("a"), storage.loadArmor().keySet());
        assertFalse(storage.isArmorUnavailable("a"));
        storage.markArmorDirty("a", null);
        assertTrue(storage.saveDirtyArmor());
        assertTrue(storage().loadArmor().isEmpty());
    }

    // 损坏的新分片不能回退到旧值，健康分片仍可写入但整批应报告失败
    @Test
    void corruptedShardStaysProtectedAndPartialSaveReportsFailure() throws Exception {
        byte[] bad = {1, 2, 3};
        WorldDirtyStorage storage = storage();
        Path shard = temp.resolve("dirtyshoe/armor/shard_61.dat");

        AtomicFiles.writeAtomic(storage.armorPath(), DirtyShoeCodec.encodeArmorStore(Map.of("a", dirty())));
        AtomicFiles.writeAtomic(shard, bad);
        assertTrue(storage.loadArmor().isEmpty());
        assertTrue(storage.isArmorUnavailable("a"));
        assertFalse(storage.isArmorUnavailable("b"));
        storage.markArmorDirty("a", dirty());
        storage.markArmorDirty("b", dirty());
        assertFalse(storage.saveDirtyArmorAsync().get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(storage.saveDirtyArmor());
        assertArrayEquals(bad, Files.readAllBytes(shard));
        assertEquals(Set.of("b"), storage().loadArmor().keySet());
        AtomicFiles.writeAtomic(shard, DirtyShoeCodec.encodeArmorStore(Map.of()));
        storage.loadArmor();
        assertFalse(storage.isArmorUnavailable("a"));
    }

    // 旧档损坏时只有完整校验过的分片可以写入，不能根据路径后来出现就放行
    @Test
    void invalidLegacyStoreAllowsOnlyVerifiedShards() throws Exception {
        WorldDirtyStorage storage = storage();
        Path directory = temp.resolve("dirtyshoe/armor");
        Path unverified = directory.resolve("shard_62.dat");
        byte[] original = DirtyShoeCodec.encodeArmorStore(Map.of("b", dirty()));

        AtomicFiles.writeAtomic(storage.armorPath(), new byte[]{0});
        AtomicFiles.writeAtomic(directory.resolve("shard_61.dat"), DirtyShoeCodec.encodeArmorStore(Map.of()));
        storage.loadArmor();
        assertFalse(storage.isArmorUnavailable("a"));
        assertTrue(storage.isArmorUnavailable("b"));
        AtomicFiles.writeAtomic(unverified, original);
        storage.markArmorDirty("b", null);
        storage.markArmorDirty("a", dirty());
        assertFalse(storage.saveDirtyArmorAsync().get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertArrayEquals(original, Files.readAllBytes(unverified));
        assertEquals(Set.of("a", "b"), storage().loadArmor().keySet());
    }

    // 非空目录阻止原子替换，消除障碍后无需再次标记就能补写失败的分片
    @Test
    void failedShardWriteCanRetryWithoutLosingTheBatch() throws Exception {
        WorldDirtyStorage storage = storage();
        Path blocked = temp.resolve("dirtyshoe/armor/shard_61.dat");
        Path sentinel = blocked.resolve("keep");

        storage.loadArmor();
        storage.markArmorDirty("a", dirty());
        storage.markArmorDirty("b", dirty());
        Files.createDirectories(blocked);
        Files.createFile(sentinel);
        assertFalse(storage.saveDirtyArmorAsync().get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(Set.of("b"), storage().loadArmor().keySet());
        Files.delete(sentinel);
        Files.delete(blocked);
        assertTrue(storage.saveDirtyArmorAsync().get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(Set.of("a", "b"), storage().loadArmor().keySet());
    }

    // 无法编码的桶保留脏标记，其他桶写入成功也不能掩盖失败
    @Test
    void encodingFailureCannotBeMaskedByOtherShards() throws Exception {
        WorldDirtyStorage storage = storage();
        String invalid = "x".repeat(DirtyShoeCodec.Const.MAX_STRING_LENGTH + 1);

        storage.markArmorDirty(invalid, dirty());
        storage.markArmorDirty("a", dirty());
        storage.markArmorDirty("b", dirty());
        assertFalse(storage.saveDirtyArmorAsync().get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(storage().loadArmor().isEmpty());
        assertFalse(storage.saveDirtyArmor());
        storage.markArmorDirty(invalid, null);
        assertTrue(storage.saveDirtyArmor());
        assertEquals(Set.of("a", "b"), storage().loadArmor().keySet());
    }

    // 同哈希护甲共用分片，访问后分片与全局淘汰顺序应保持一致
    @Test
    void accessRefreshesBothShardAndGlobalLruOrder() throws Exception {
        WorldDirtyStorage storage = storage();

        storage.setArmorCapacity(3, 2);
        storage.markArmorDirty("AaAa", dirty());
        storage.markArmorDirty("BBBB", dirty());
        storage.markArmorDirty("x", dirty());
        storage.touchArmor("AaAa");
        assertEquals(List.of("BBBB"), storage.markArmorDirty("AaBB", dirty()));
        assertEquals(List.of("x"), storage.markArmorDirty("y", dirty()));
        assertTrue(storage.saveDirtyArmorAsync().get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(Set.of("AaAa", "AaBB", "y"), storage().loadArmor().keySet());
    }

    // 本地读取失败后禁止两种保存方式，保护范围仅限该服务器和玩家，修复后重读可解锁
    @Test
    void brokenClientFileIsProtectedAcrossAliasesAndCanBeRecovered() throws Exception {
        byte[] bad = {7, 8, 9};
        UUID id = UUID.randomUUID();
        ClientLocalStorage client = new ClientLocalStorage(temp, (message, error) -> {});
        ClientServerPersistenceData data = new ClientServerPersistenceData(PlayerPersistenceData.empty(), null, null);
        Path file = client.path("example.org", id);

        AtomicFiles.writeAtomic(file, bad);
        assertNull(client.load(" EXAMPLE.ORG/ ", id, true));
        assertFalse(client.save("example.org", id, data));
        assertFalse(client.saveAsync("example.org:25565", id, data).get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
        assertArrayEquals(bad, Files.readAllBytes(file));
        assertTrue(client.save("other.org", id, data));
        assertTrue(client.save("example.org", UUID.randomUUID(), data));
        AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodeClientServerData(data));
        assertNotNull(client.load("example.org", id, true));
        assertTrue(client.saveAsync("example.org", id, data).get(Const.WAIT_SECONDS, TimeUnit.SECONDS));
    }
    // 配置与重载共用的本地入口清除旧覆盖，重新载入后仍跟随全局开关
    @Test
    void localArmorApplicationClearsLegacyDisable() {
        UUID id = UUID.randomUUID();
        SoilState soil = new SoilState(1);
        Climate climate = new Climate();
        PlayerSimulation simulation = new PlayerSimulation(soil, climate, 2);
        ClientLocalStorage storage = new ClientLocalStorage(temp, (message, error) -> { throw new AssertionError(error); });
        ClientServerPersistenceData loaded;

        climate.tick(0.25, false, false, true, true, false, 0, 0, 0, true, 0, new RainSettings());
        soil.armorOverride = SoilState.ArmorOverride.DISABLE;
        soil.armorCheck = false;
        assertTrue(storage.save("test.org", id, new ClientServerPersistenceData(PlayerPersistenceData.capture(soil, climate), null, null)));
        loaded = storage.load("test.org", id, true);
        assertEquals(climate.snapshot(), loaded.player().climate());
        assertFalse(loaded.player().armorCheck());
        assertEquals(SoilState.ArmorOverride.DISABLE, loaded.player().armorOverride());
        simulation.applyLocalArmorCheck(true);
        assertTrue(storage.save("test.org", id, new ClientServerPersistenceData(PlayerPersistenceData.capture(soil, climate), null, null)));
        loaded = storage.load("test.org", id, true);
        assertTrue(loaded.player().armorCheck());
        assertEquals(SoilState.ArmorOverride.FOLLOW, loaded.player().armorOverride());
        simulation.applyLocalArmorCheck(false);
        assertFalse(soil.armorCheck);
        assertEquals(SoilState.ArmorOverride.FOLLOW, soil.armorOverride);
    }

    // 本地存档恢复雷暴中的火焰余热及其倒计时
    @Test
    void thunderCoolingSurvivesLocalStorage() {
        UUID id = UUID.randomUUID();
        Climate climate = new Climate();
        Climate restored = new Climate();
        ClientLocalStorage storage = new ClientLocalStorage(temp, (message, error) -> { throw new AssertionError(error); });

        climate.tick(2, false, false, true, false, false, 0, 0, 0, true, 0, new RainSettings());
        climate.tick(0.25, false, false, false, true, false, 1, 0, 0, true, 0, new RainSettings());
        assertTrue(storage.save("test.org", id, new ClientServerPersistenceData(
            PlayerPersistenceData.capture(new SoilState(1), climate), null, null)));
        restored.restore(storage.load("test.org", id, true).player().climate());
        assertTrue(restored.snapshot().wasThunder());
        assertEquals(climate.snapshot(), restored.snapshot());
        assertEquals(1.5, restored.remaining(false));
    }
}
