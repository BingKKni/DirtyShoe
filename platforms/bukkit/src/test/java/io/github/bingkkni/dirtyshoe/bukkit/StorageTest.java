package io.github.bingkkni.dirtyshoe.bukkit;

import com.mongodb.MongoException;
import com.mongodb.TransactionOptions;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.result.UpdateResult;
import com.zaxxer.hikari.HikariDataSource;
import de.bwaldvogel.mongo.MongoServer;
import de.bwaldvogel.mongo.backend.memory.MemoryBackend;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.PlayerPersistenceData;
import io.github.bingkkni.dirtyshoe.bukkit.LeaseStorage.ArmorVersion;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 对真实驱动运行同一套租约和快照契约
@Timeout(60)
class StorageTest {
    @TempDir
    Path directory;

    // 全健康续租仅提交主批处理，不准备或执行空补偿语句
    @Test
    void healthyJdbcRenewalExecutesOnlyOneBatch() throws Exception {
        long now;
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Field field = JdbcDirtyStorage.class.getDeclaredField("pool");
        AtomicInteger batches = new AtomicInteger();
        AtomicInteger compensations = new AtomicInteger();
        HikariDataSource original;
        HikariDataSource instrumented;

        try (var storage = (JdbcDirtyStorage) server("h2", "", "healthy", 10000, 0)) {
            storage.loadPlayer(first);
            storage.loadPlayer(second);
            original = pool(storage);
            instrumented = mock(HikariDataSource.class, delegatesTo(original));
            doAnswer(poolCall -> {
                Connection connection = original.getConnection();
                Connection tracked = mock(Connection.class, delegatesTo(connection));

                doAnswer(connectionCall -> {
                    String sql = connectionCall.getArgument(0);
                    PreparedStatement statement = connection.prepareStatement(sql);
                    PreparedStatement trackedStatement = mock(PreparedStatement.class, delegatesTo(statement));

                    if (sql.endsWith("AND lock_until=?")) compensations.incrementAndGet();
                    doAnswer(batchCall -> {
                        batches.incrementAndGet();
                        return statement.executeBatch();
                    }).when(trackedStatement).executeBatch();
                    return trackedStatement;
                }).when(tracked).prepareStatement(any(String.class));
                return tracked;
            }).when(instrumented).getConnection();
            field.setAccessible(true);
            field.set(storage, instrumented);
            try {
                now = System.currentTimeMillis();
                assertEquals(2, storage.renew(List.of(first, second), now, now + 20000));
            } finally {
                field.set(storage, original);
            }
            assertEquals(1, batches.get());
            assertEquals(0, compensations.get());
        }
    }

    // 每个实例独立连接同一数据库
    private LeaseStorage server(String type, String url, String name, int lease, int wait) {
        Settings.Database db = new Settings.Database(type, name, url, "", "", 1, 0, lease, wait, 0);
        LeaseStorage storage = type.equals("mongodb") ? new MongoDirtyStorage(db, (message, error) -> {})
            : new JdbcDirtyStorage(db, directory, (message, error) -> {});

        storage.start(new Settings.Redis(false, "", ""));
        return storage;
    }

    // 用接触次数记录单调递增的进度
    private static PlayerPersistenceData progress(long contacts) {
        Climate climate = new Climate();
        PlayerPersistenceData empty = PlayerPersistenceData.empty();

        climate.tick(0.25, false, false, true, true, false, 0, 0, 0, true, 0, new RainSettings());
        return new PlayerPersistenceData(empty.inner(), empty.outer(), climate.snapshot(), true, SoilState.ArmorOverride.FOLLOW, contacts, 0, 0, 0);
    }

    // 验证真实嵌入式数据库的首次初始化和跨连接交接
    @ParameterizedTest
    @ValueSource(strings = {"sqlite", "h2"})
    void embedded(String type) throws Exception {
        contract(type, "");
    }

    // 使用内存服务执行真实驱动的条件更新与二进制往返
    @Test
    void mongo() throws Exception {
        MongoServer server = new MongoServer(new MemoryBackend());
        InetSocketAddress address = server.bind();

        try {
            contract("mongodb", "mongodb://127.0.0.1:" + address.getPort() + "/dirtyshoe");
        } finally {
            server.shutdownNow();
        }
    }

    // 使用有效租约覆盖墓碑，注入损坏的护甲数据
    private static void keyForCorruption(LeaseStorage storage, UUID id, String key) throws Exception {
        long now = System.currentTimeMillis();
        ArmorVersion version = storage.readArmor(key).stamp();

        assertTrue(storage.writeArmor(key, version, new byte[]{1}, now, (LeaseStorage.Lease) storage.lockGeneration(id)));
    }

    // 验证跨实例读写、抢锁与交接
    private void contract(String type, String url) throws Exception {
        ArmorVersion initial;
        UUID id = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        SoilLayer layer = new SoilLayer();
        CompletableFuture<PlayerPersistenceData> handoff;

        try (var first = server(type, url, "a", 10000, 1500); var next = server(type, url, "b", 10000, 1500)) {
            assertFalse(first.loadPlayer(id, false).armorCheck());
            assertTrue(first.loadPlayer(second).armorCheck());
            assertTrue(first.savePlayer(id, progress(1)));
            first.renewLocks(List.of(id, second));
            first.flushPending();
            assertEquals(2, first.renew(List.of(id, second), System.currentTimeMillis(), System.currentTimeMillis() + 20000));
            assertFalse(next.write(id, 1, new byte[]{1}, true, System.currentTimeMillis()));
            handoff = next.loadPlayerAsync(id, true);
            Thread.sleep(50);
            if (handoff.isCompletedExceptionally()) handoff.join();
            assertFalse(handoff.isDone());
            assertTrue(first.savePlayerAsync(id, progress(2), true).join());
            UnlockBus.receive("unlock:" + id, next::wake);
            assertEquals(2, handoff.get(5, TimeUnit.SECONDS).contacts());
            assertEquals(progress(2).climate(), handoff.join().climate());
            assertFalse(first.savePlayer(id, progress(0)));
            assertFalse(next.write(id, 0, new byte[]{1}, true, System.currentTimeMillis()));
            assertTrue(next.savePlayerAsync(id, progress(3), true).join());
            assertEquals(3, first.loadPlayer(id).contacts());
            assertTrue(first.supportsLazyArmorLoad());
            assertTrue(first.loadArmor().isEmpty());
            assertNull(first.loadArmorAsync(key).join());
            layer.restorePixel(0, 0.3f, 0, 123, 1);
            first.markArmorDirty(id, key, layer);
            assertTrue(first.saveDirtyArmor());
            initial = first.readArmor(key).stamp();
            assertEquals(0, initial.version());
            assertEquals(0.3f, next.loadArmorAsync(key).join().depth[0], 0.001);
            layer.restorePixel(0, 0.7f, 0, 456, 2);
            first.markArmorDirty(id, key, layer);
            assertTrue(first.saveDirtyArmor());
            assertEquals(456, next.loadArmorAsync(key).join().tint[0]);
            first.markArmorDirty(id, key, null);
            assertTrue(first.saveDirtyArmor());
            assertNull(next.loadArmorAsync(key).join());
            assertEquals(initial.next().next(), first.readArmor(key).stamp());
            keyForCorruption(first, id, key);
            assertThrows(CompletionException.class, () -> next.loadArmorAsync(key).join());
            first.cleanup(System.currentTimeMillis() + 1);
            assertNull(next.loadArmorAsync(key).join());
            first.releasePlayerLockAsync(second);
            first.flushPending();
            assertFalse(first.ownsPlayerLock(second));
        }
        try (var expired = server(type, url, "expired", 300, 1000); var takeover = server(type, url, "new", 5000, 0)) {
            expired.loadPlayer(second);
            assertThrows(CompletionException.class, () -> takeover.loadPlayer(second));
            Thread.sleep(350);
            takeover.loadPlayer(second);
            assertFalse(expired.savePlayer(second, progress(9)));
            assertTrue(takeover.savePlayer(second, progress(10)));
        }
    }

    // 高频离场和同服立即重登时，护甲变更必须先于玩家租约交接
    @Test
    void rapidReconnect() {
        UUID player = UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        SoilLayer layer = new SoilLayer();
        CompletableFuture<Boolean> write;
        CompletableFuture<PlayerPersistenceData> read;

        try (var storage = server("h2", "", "local", 10000, 1500)) {
            storage.loadPlayer(player);
            for (int i = 1; i <= 20; i++) {
                layer.restorePixel(0, 0.4f, 0, i, 1);
                storage.markArmorDirty(player, key, layer);
                storage.prepareExit(player, new String[]{key, null});
                write = storage.savePlayerAsync(player, progress(i), true);
                read = storage.loadPlayerAsync(player, false);
                assertTrue(write.join());
                assertEquals(i, read.join().contacts());
                assertEquals(i, storage.loadArmorAsync(key).join().tint[0]);
            }
        }
    }

    // 校验各远程方言的参数顺序与二进制绑定
    @ParameterizedTest
    @ValueSource(strings = {"mysql", "mariadb", "postgresql"})
    void dialect(String type) throws Exception {
        boolean postgres = type.equals("postgresql");
        String ddl = JdbcDirtyStorage.armorDdl(type);
        String seed = JdbcDirtyStorage.seedSql(type);
        String generation = UUID.randomUUID().toString();
        String cas = JdbcDirtyStorage.Const.UPDATE_ARMOR;
        UUID first = UUID.randomUUID();
        Connection connection = mock(Connection.class);
        PreparedStatement insert = mock(PreparedStatement.class);
        PreparedStatement create = mock(PreparedStatement.class);
        PreparedStatement update = mock(PreparedStatement.class);
        byte[] bytes = {1, 2};

        assertTrue(ddl.contains("generation VARCHAR(36) NOT NULL"));
        assertTrue(ddl.contains(postgres ? "data BYTEA,version" : "data MEDIUMBLOB,version"));
        assertEquals(!postgres, ddl.contains("INDEX ds_access(last_accessed)"));
        assertTrue(seed.endsWith(postgres ? "ON CONFLICT (uuid) DO UPDATE SET uuid=EXCLUDED.uuid" : "ON DUPLICATE KEY UPDATE uuid=uuid"));
        assertEquals(2, seed.chars().filter(ch -> ch == '?').count());
        when(connection.prepareStatement(seed)).thenReturn(insert);
        JdbcDirtyStorage.prepare(connection, seed, first.toString(), 99L);
        verify(insert).setObject(1, first.toString());
        verify(insert).setObject(2, 99L);
        assertEquals("UPDATE dirtyshoe_armor SET data=?,last_accessed=?,version=version+1 WHERE armor_id=? AND generation=? AND version=?", cas);
        when(connection.prepareStatement(JdbcDirtyStorage.Const.CREATE_ARMOR)).thenReturn(create);
        JdbcDirtyStorage.armorStatement(connection, "item", new ArmorVersion(generation, LeaseStorage.Const.UNKNOWN), bytes, 99L);
        verify(create).setObject(1, "item");
        verify(create).setBytes(2, bytes);
        verify(create).setObject(3, 99L);
        verify(create).setObject(4, generation);
        when(connection.prepareStatement(cas)).thenReturn(update);
        JdbcDirtyStorage.armorStatement(connection, "item", new ArmorVersion(generation, 7L), bytes, 99L);
        verify(update).setBytes(1, bytes);
        verify(update).setObject(2, 99L);
        verify(update).setObject(3, "item");
        verify(update).setObject(4, generation);
        verify(update).setObject(5, 7L);
        assertTrue(JdbcDirtyStorage.Const.GUARD.contains("lock_owner=? AND lock_token=?"));
        assertTrue(JdbcDirtyStorage.Const.CLAIM.contains("lock_token=?"));
    }

    // 各子服同时迁移玩家，先发起加载再释放旧租约
    @Test
    void cluster() throws Exception {
        int count = 64;
        int rounds = 6;
        List<LeaseStorage> servers = new ArrayList<>();
        List<UUID> players = new ArrayList<>();
        List<CompletableFuture<PlayerPersistenceData>> loads = new ArrayList<>();
        List<CompletableFuture<Boolean>> saves = new ArrayList<>();
        String url = "jdbc:h2:mem:" + UUID.randomUUID();

        try {
            for (int i = 0; i < count; i++) {
                servers.add(server("h2", url, "node-" + i, 30000, 10000));
                players.add(UUID.randomUUID());
                servers.get(i).loadPlayer(players.get(i));
            }
            for (int round = 0; round < rounds; round++) {
                loads.clear();
                saves.clear();
                // 轮转目标服，所有读取只携带当前玩家主键
                for (int i = 0; i < count; i++) loads.add(servers.get((i + round + 1) % count).loadPlayerAsync(players.get(i), true));
                // 写入当前轮次以暴露任何旧数据覆盖
                for (int i = 0; i < count; i++) saves.add(servers.get((i + round) % count).savePlayerAsync(players.get(i), progress(round + 1), true));
                for (var save : saves) assertTrue(save.get(10, TimeUnit.SECONDS));
                for (var load : loads) assertEquals(round + 1, load.get(10, TimeUnit.SECONDS).contacts());
            }
        } finally {
            servers.forEach(LeaseStorage::close);
        }
    }
    // 按测试颜色生成可区分的护甲快照
    private static SoilLayer tint(int color) {
        SoilLayer layer = new SoilLayer();

        layer.restorePixel(0, 0.5f, 0, color, 1);
        return layer;
    }

    // 直接占住唯一连接以复现连接池饥饿
    private static HikariDataSource pool(LeaseStorage storage) throws Exception {
        Field field = JdbcDirtyStorage.class.getDeclaredField("pool");

        field.setAccessible(true);
        return (HikariDataSource) field.get(storage);
    }

    // 同名实例不能重入，旧持有者失锁后禁止提交和释放
    @Test
    void overlapAndStaleArmor() throws Exception {
        UUID id = UUID.randomUUID();
        String key = UUID.randomUUID().toString();

        try (var a = server("h2", "", "same", 600, 0); var b = server("h2", "", "same", 10000, 0)) {
            a.loadPlayer(id);
            assertThrows(CompletionException.class, () -> b.loadPlayer(id));
            a.markArmorDirty(id, key, tint(100));
            assertTrue(a.saveDirtyArmor());
            a.markArmorDirty(id, key, tint(111));
            Thread.sleep(650);
            b.loadPlayer(id);
            assertEquals(100, b.loadArmorAsync(key).join().tint[0]);
            b.markArmorDirty(id, key, tint(222));
            assertTrue(b.saveDirtyArmor());
            assertFalse(a.saveDirtyArmor());
            assertEquals(List.of(key), a.markArmorDirty(key, null));
            assertEquals(List.of(key), a.markArmorDirty(key, tint(999)));
            assertFalse(a.pendingArmorWrite(key));
            assertFalse(a.writeArmor(key, a.readArmor(key).stamp(), new byte[]{1}, 1, null));
            assertFalse(a.writeArmor(key, a.readArmor(key).stamp(), null, 1, null));
            assertFalse(a.write(id, 0, null, true, System.currentTimeMillis()));
            a.releasePlayerLockAsync(id);
            a.flushPending();
            assertTrue(b.savePlayer(id, progress(2)));
            assertEquals(222, b.loadArmorAsync(key).join().tint[0]);
        }
    }

    // 已有玩家表自动补齐租约令牌，存量行仍能正常获取和提交
    @Test
    void legacyPlayerTableMigratesLeaseToken() throws Exception {
        UUID id = UUID.randomUUID();
        String url = "jdbc:h2:file:" + directory.resolve("dirtyshoe").toAbsolutePath();

        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE dirtyshoe_players (uuid VARCHAR(36) PRIMARY KEY,data BLOB,version BIGINT NOT NULL,lock_owner VARCHAR(64),lock_until BIGINT NOT NULL,updated_at BIGINT NOT NULL)");
            try (var insert = JdbcDirtyStorage.prepare(connection, "INSERT INTO dirtyshoe_players (uuid,version,lock_until,updated_at) VALUES (?,0,0,0)", id.toString())) {
                insert.executeUpdate();
            }
        }
        try (var storage = server("h2", "", "same", 10000, 0)) {
            storage.loadPlayer(id);
            try (var connection = pool(storage).getConnection();
                 var query = JdbcDirtyStorage.prepare(connection, "SELECT lock_owner,lock_token FROM dirtyshoe_players WHERE uuid=?", id.toString());
                 var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("same", rows.getString(1));
                assertEquals(((LeaseStorage.Lease) storage.lockGeneration(id)).token, rows.getString(2));
            }
            assertTrue(storage.savePlayer(id, progress(12)));
        }
    }

    // 同名实例交接后，阻塞于连接池的旧写入和旧释放均不能碰新锁
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void blockedOldJdbcLeaseCannotWriteOrUnlock(boolean release) throws Exception {
        UUID id = UUID.randomUUID();
        CompletableFuture<Boolean> pending;
        LeaseStorage.Lease next;
        byte[] data = DirtyShoeCodec.encodePlayerData(progress(99));

        try (var a = server("h2", "", "same", 1000, 0); var b = server("h2", "", "same", 10000, 0)) {
            a.loadPlayer(id);
            assertTrue(a.savePlayer(id, progress(7)));
            try (var blocked = pool(a).getConnection()) {
                pending = CompletableFuture.supplyAsync(() -> {
                    try {
                        return a.write(id, 1, release ? null : data, release, System.currentTimeMillis());
                    } catch (SQLException error) {
                        throw new CompletionException(error);
                    } catch (Exception error) {
                        throw new CompletionException(error);
                    }
                });
                for (int attempt = 0; attempt < 200 && pool(a).getHikariPoolMXBean().getThreadsAwaitingConnection() == 0; attempt++) Thread.sleep(5);
                assertEquals(1, pool(a).getHikariPoolMXBean().getThreadsAwaitingConnection());
                Thread.sleep(1100);
                assertEquals(7, b.loadPlayer(id).contacts());
                next = (LeaseStorage.Lease) b.lockGeneration(id);
            }
            assertFalse(pending.join());
            try (var connection = pool(b).getConnection();
                 var query = JdbcDirtyStorage.prepare(connection, "SELECT lock_owner,lock_token,data FROM dirtyshoe_players WHERE uuid=?", id.toString());
                 var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("same", rows.getString(1));
                assertEquals(next.token, rows.getString(2));
                assertEquals(7, DirtyShoeCodec.decodePlayerData(rows.getBytes(3)).contacts());
            }
            assertTrue(b.savePlayer(id, progress(22)));
            assertTrue(b.ownsPlayerLock(id));
        }
    }

    // 数据库执行前暂停旧 Mongo 操作，恢复后必须由令牌条件拒绝
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SuppressWarnings("unchecked")
    void blockedOldMongoLeaseCannotWriteOrUnlock(boolean release) throws Exception {
        MongoServer mongo = new MongoServer(new MemoryBackend());
        String url = "mongodb://127.0.0.1:" + mongo.bind().getPort() + "/dirtyshoe";
        UUID id = UUID.randomUUID();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        CompletableFuture<Boolean> pending;
        Field field = MongoDirtyStorage.class.getDeclaredField("players");
        MongoCollection<Document> original;
        MongoCollection<Document> paused;
        byte[] data = DirtyShoeCodec.encodePlayerData(progress(99));

        field.setAccessible(true);
        try (var a = (MongoDirtyStorage) server("mongodb", url, "same", 1000, 0);
             var b = server("mongodb", url, "same", 10000, 0)) {
            a.loadPlayer(id);
            assertTrue(a.savePlayer(id, progress(7)));
            original = (MongoCollection<Document>) field.get(a);
            paused = mock(MongoCollection.class, delegatesTo(original));
            doReturn(paused).when(paused).withTimeout(anyLong(), eq(TimeUnit.MILLISECONDS));
            doAnswer(invocation -> {
                entered.countDown();
                assertTrue(resume.await(10, TimeUnit.SECONDS));
                return original.updateOne(invocation.getArgument(0, Bson.class), invocation.getArgument(1, Bson.class));
            }).when(paused).updateOne(any(Bson.class), any(Bson.class));
            a.loadPlayer(id);
            field.set(a, paused);
            pending = CompletableFuture.supplyAsync(() -> a.write(id, 1, release ? null : data, release, System.currentTimeMillis()));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                Thread.sleep(1100);
                assertEquals(7, b.loadPlayer(id).contacts());
            } finally {
                resume.countDown();
            }
            assertFalse(pending.join());
            assertTrue(b.savePlayer(id, progress(22)));
            assertTrue(b.ownsPlayerLock(id));
            field.set(a, original);
        } finally {
            resume.countDown();
            mongo.shutdownNow();
        }
    }

    // 配置入口先清理服务器标识两侧空白，空标识交由存储生成
    @Test
    void yamlServerIdentityStripsWhitespace() throws Exception {
        Settings settings;

        Files.writeString(directory.resolve("messages.yml"), "{}\n");
        for (String value : List.of("", "   ", " node-a ")) {
            Files.writeString(directory.resolve("config.yml"), "storage:\n  type: h2\n  server-id: '" + value + "'\n");
            settings = Settings.read(directory);
            assertEquals(value.strip(), settings.database().owner());
        }
    }

    // 无记录并发插入后不得覆盖获胜者，重新读取后按新版本继续
    @Test
    void competingInsert() {
        UUID left = UUID.randomUUID();
        UUID right = UUID.randomUUID();
        String key = UUID.randomUUID().toString();

        try (var a = server("h2", "", "a", 5000, 0); var b = server("h2", "", "b", 5000, 0)) {
            a.loadPlayer(left);
            b.loadPlayer(right);
            assertNull(a.loadArmorAsync(key).join());
            assertNull(b.loadArmorAsync(key).join());
            b.markArmorDirty(right, key, tint(222));
            a.markArmorDirty(left, key, tint(111));
            assertTrue(b.saveDirtyArmor());
            assertFalse(a.saveDirtyArmor());
            assertTrue(a.drainArmorConflicts().contains(key));
            assertEquals(222, a.loadArmorAsync(key).join().tint[0]);
            a.markArmorDirty(left, key, tint(333));
            assertTrue(a.saveDirtyArmor());
            b.markArmorDirty(right, key, null);
            assertFalse(b.saveDirtyArmor());
            assertEquals(333, b.loadArmorAsync(key).join().tint[0]);
        }
    }

    // 获取连接前已耗尽租期时拒绝加载和落盘
    @Test
    void lateConnection() throws Exception {
        UUID id = UUID.randomUUID();
        CompletableFuture<Boolean> save;
        CompletableFuture<PlayerPersistenceData> load;

        try (var storage = server("h2", "", "a", 350, 0)) {
            storage.loadPlayer(id);
            try (var blocked = pool(storage).getConnection()) {
                save = storage.savePlayerAsync(id, progress(99));
                Thread.sleep(450);
            }
            assertFalse(save.join());
            assertFalse(storage.ownsPlayerLock(id));
            try (var blocked = pool(storage).getConnection()) {
                load = storage.loadPlayerAsync(id, true);
                Thread.sleep(450);
            }
            assertThrows(CompletionException.class, load::join);
            assertFalse(storage.ownsPlayerLock(id));
            assertEquals(0, storage.loadPlayer(id).contacts());
        }
    }

    // 脱下后离场且普通队列饱和，全部收尾任务仍能在关闭前完成
    @Test
    void saturatedHandoffAndShutdown() throws Exception {
        UUID player = UUID.randomUUID();
        UUID clean = UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        Field field = LeaseStorage.class.getDeclaredField("workers");
        CountDownLatch gate = new CountDownLatch(1);
        CompletableFuture<Boolean> save;
        CompletableFuture<Void> close;
        ThreadPoolExecutor executor;
        LeaseStorage a = server("h2", "", "a", 30000, 0);

        try (var b = server("h2", "", "b", 30000, 0)) {
            a.loadPlayer(player);
            a.loadPlayer(clean);
            field.setAccessible(true);
            executor = (ThreadPoolExecutor) field.get(a);
            executor.execute(() -> {
                try {
                    gate.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            for (int i = 0; i < LeaseStorage.Const.CAPACITY; i++) a.loadArmorAsync("queued" + i);
            assertTrue(a.loadArmorAsync("overflow").isCompletedExceptionally());
            a.markArmorDirty(player, key, tint(222));
            a.prepareExit(player, new String[2]);
            save = a.savePlayerAsync(player, progress(42), true);
            a.releasePlayerLockAsync(clean);
            close = CompletableFuture.runAsync(a::close);
            try {
                Thread.sleep(50);
                assertFalse(close.isDone());
            } finally {
                gate.countDown();
            }
            close.get(30, TimeUnit.SECONDS);
            assertTrue(executor.isTerminated());
            assertTrue(pool(a).isClosed());
            assertTrue(save.join());
            assertEquals(42, b.loadPlayer(player).contacts());
            assertEquals(222, b.loadArmorAsync(key).join().tint[0]);
            b.loadPlayer(clean);
        }
    }

    // 临界读取必须在其他实例执行过期清理前保护当前记录
    @Test
    void readBeforeCleanup() throws Exception {
        // 按保留期限回推护甲记录的过期边界
        long cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
        UUID right = UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        Settings.Database db = new Settings.Database("h2", "a", "", "", "", 1, 0, 10000, 0, 1);

        try (var a = new JdbcDirtyStorage(db, directory, (message, error) -> {});
             var b = server("h2", "", "b", 10000, 0)) {
            a.start(new Settings.Redis(false, "", ""));
            b.loadPlayer(right);
            b.markArmorDirty(right, key, tint(222));
            assertTrue(b.saveDirtyArmor());
            try (var connection = pool(b).getConnection();
                 var statement = JdbcDirtyStorage.prepare(connection, "UPDATE dirtyshoe_armor SET last_accessed=?", cutoff - 1)) {
                statement.executeUpdate();
            }
            assertEquals(222, a.loadArmorAsync(key).join().tint[0]);
            b.cleanup(cutoff);
            assertEquals(222, b.loadArmorAsync(key).join().tint[0]);
        }
    }

    // 旧表迁移与首次建索引失败后冷却重连
    @Test
    void retryInitialization() throws Exception {
        UUID id = UUID.randomUUID();
        String url = "jdbc:h2:mem:" + UUID.randomUUID();

        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE dirtyshoe_armor (armor_id VARCHAR(64) PRIMARY KEY,data BLOB NOT NULL)");
            try (var storage = server("h2", url, "a", 10000, 0)) {
                assertThrows(CompletionException.class, () -> storage.loadPlayer(UUID.randomUUID()));
                assertTrue(pool(storage).isClosed());
                statement.execute("ALTER TABLE dirtyshoe_armor ADD COLUMN last_accessed BIGINT DEFAULT 0 NOT NULL");
                Thread.sleep(LeaseStorage.Const.RETRY_MS + 50);
                storage.loadPlayer(id);
                assertFalse(pool(storage).isClosed());
                storage.markArmorDirty(id, "migrated", tint(123));
                assertTrue(storage.saveDirtyArmor());
                assertEquals(123, storage.loadArmorAsync("migrated").join().tint[0]);
            }
        }
    }

    // 跨批续期部分未命中时只冻结被接管的主键
    @Test
    void partialRenewal() throws Exception {
        List<UUID> keys = new ArrayList<>();
        UUID lost = UUID.randomUUID();

        try (var storage = server("h2", "", "a", 30000, 0)) {
            keys.add(lost);
            for (int i = 0; i < LeaseStorage.Const.BATCH; i++) keys.add(UUID.randomUUID());
            for (UUID id : keys) storage.loadPlayer(id);
            try (var connection = pool(storage).getConnection();
                 var query = JdbcDirtyStorage.prepare(connection, "UPDATE dirtyshoe_players SET lock_owner=? WHERE uuid=?", "other", lost.toString())) {
                assertEquals(1, query.executeUpdate());
            }
            storage.renewLocks(keys);
            storage.flushPending();
            assertFalse(storage.ownsPlayerLock(lost));
            assertTrue(keys.stream().skip(1).allMatch(storage::ownsPlayerLock));
        }
    }

    // 批量续租异常时立即废弃本地租约
    @Test
    void failedRenewal() throws Exception {
        UUID id = UUID.randomUUID();

        try (var storage = server("h2", "", "a", 30000, 0)) {
            storage.loadPlayer(id);
            try (var connection = pool(storage).getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP TABLE dirtyshoe_players");
            }
            storage.renewLocks(List.of(id));
            storage.flushPending();
            assertFalse(storage.ownsPlayerLock(id));
        }
    }

    // 插件停用后确认写盘线程结束，同加载器再次启用仍可保存
    @Test
    void fileReload() throws InterruptedException {
        UUID player = UUID.randomUUID();
        WorldDirtyStorage files = new WorldDirtyStorage(directory, (message, error) -> {});
        Thread worker;

        for (int i = 1; i <= 2; i++) {
            AtomicFiles.start();
            worker = AtomicFiles.runIoAsync(Thread::currentThread).join();
            files.savePlayerAsync(player, progress(i));
            AtomicFiles.beginShutdown();
            files.flushPending();
            AtomicFiles.shutdown();
            worker.join(1000);
            assertFalse(worker.isAlive());
            assertEquals(i, files.loadPlayer(player).contacts());
        }
    }

    // 仅事务回滚和忙状态允许重试，永久错误直接上报
    @Test
    void transactionRetry() throws Exception {
        AtomicInteger attempts = new AtomicInteger();

        for (SQLException error : List.of(new SQLException("serialization", "40001"), new SQLException("deadlock", "40P01"),
                new SQLException("deadlock", "", 1213), new SQLException("busy", "", 5))) {
            attempts.set(0);
            assertTrue(JdbcDirtyStorage.retry(() -> {
                if (attempts.incrementAndGet() == 1) throw error;
                return true;
            }));
            assertEquals(2, attempts.get());
        }
        attempts.set(0);
        assertThrows(SQLException.class, () -> JdbcDirtyStorage.retry(() -> {
            attempts.incrementAndGet();
            throw new SQLException("invalid", "42000");
        }));
        assertEquals(1, attempts.get());
    }

    // 租期内数据行被外部接管，护甲保护语句必须同步撤销本地所有权
    @Test
    void armorGuardDetectsTakeover() throws Exception {
        UUID id = UUID.randomUUID();
        String key = UUID.randomUUID().toString();

        try (var storage = server("h2", "", "a", 10000, 0)) {
            storage.loadPlayer(id);
            storage.markArmorDirty(id, key, tint(111));
            try (var connection = pool(storage).getConnection();
                 var query = JdbcDirtyStorage.prepare(connection, "UPDATE dirtyshoe_players SET lock_owner=? WHERE uuid=?", "other", id.toString())) {
                assertEquals(1, query.executeUpdate());
            }
            assertFalse(storage.saveDirtyArmor());
            assertFalse(storage.ownsPlayerLock(id));
            assertNull(storage.loadArmorAsync(key).join());
        }
    }

    // 短租约下使用真实驱动发送事务，发生写冲突时必须中止且保留上次提交
    @Test
    void replicaTransaction() {
        ReplicaBackend backend = new ReplicaBackend();
        MongoServer mongo = new MongoServer(backend);
        String url = "mongodb://127.0.0.1:" + mongo.bind().getPort() + "/dirtyshoe?replicaSet=rs";
        String key = UUID.randomUUID().toString();
        UUID id = UUID.randomUUID();

        try (var storage = server("mongodb", url, "a", 3000, 0)) {
            storage.loadPlayer(id);
            storage.markArmorDirty(id, key, tint(100));
            assertTrue(storage.saveDirtyArmorAsync().join());
            storage.markArmorDirty(id, key, tint(400));
            assertTrue(storage.saveDirtyArmorAsync().join());
            backend.conflict = true;
            storage.markArmorDirty(id, key, tint(999));
            assertFalse(storage.saveDirtyArmorAsync().join());
            assertFalse(storage.ownsPlayerLock(id));
            assertEquals(400, storage.loadArmorAsync(key).join().tint[0]);
            assertEquals(List.of("update dirtyshoe_players", "insert dirtyshoe_armor", "commitTransaction",
                    "update dirtyshoe_players", "update dirtyshoe_armor", "commitTransaction",
                    "update dirtyshoe_players", "update dirtyshoe_armor", "abortTransaction"), backend.commands);
        } finally {
            mongo.shutdownNow();
        }
    }

    // 代际只在物理新建时分配，版本按写入次数推进
    @Test
    void armorGenerations() {
        ArmorVersion first = ArmorVersion.create().next();

        assertEquals(4, UUID.fromString(first.generation()).version());
        assertEquals(0, first.version());
        assertEquals(new ArmorVersion(first.generation(), 1), first.next());
        assertNotEquals(first.generation(), ArmorVersion.create().generation());
    }

    // 两个独立实例使用相反的时钟偏移，同主键同版本仍须拒绝旧代际的写入和删除
    @ParameterizedTest
    @ValueSource(strings = {"h2", "sqlite", "mongodb"})
    void recreatedArmor(String type) throws Exception {
        long now = System.currentTimeMillis();
        // 模拟原实例时钟超前，重建实例时钟落后
        long ahead = now + TimeUnit.DAYS.toMillis(1);
        long behind = now - TimeUnit.DAYS.toMillis(1);
        MongoServer mongo = type.equals("mongodb") ? new MongoServer(new MemoryBackend()) : null;
        String url = mongo == null ? "" : "mongodb://127.0.0.1:" + mongo.bind().getPort() + "/dirtyshoe";
        String key = UUID.randomUUID().toString();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        LeaseStorage.Lease original;
        LeaseStorage.Lease replacement;
        ArmorVersion initial;
        ArmorVersion rebuilt;

        try (var a = server(type, url, "a", 30000, 0); var b = server(type, url, "b", 30000, 0)) {
            a.loadPlayer(first);
            b.loadPlayer(second);
            original = (LeaseStorage.Lease) a.lockGeneration(first);
            replacement = (LeaseStorage.Lease) b.lockGeneration(second);
            assertTrue(a.writeArmor(key, ArmorVersion.create(), DirtyShoeCodec.encodeArmorStore(Map.of(key, tint(100))), ahead, original));
            assertEquals(100, a.loadArmorAsync(key).join().tint[0]);
            initial = a.readArmor(key).stamp();
            assertEquals(0, initial.version());
            a.markArmorDirty(first, key, tint(999));
            assertEquals(100, b.loadArmorAsync(key).join().tint[0]);
            b.markArmorDirty(second, key, null);
            assertTrue(b.saveDirtyArmor());
            assertEquals(initial.next(), b.readArmor(key).stamp());
            // 让清理截止时间越过两端的访问时间
            b.cleanup(ahead + 1);
            assertNull(b.readArmor(key));
            assertTrue(b.writeArmor(key, ArmorVersion.create(), DirtyShoeCodec.encodeArmorStore(Map.of(key, tint(400))), behind, replacement));
            rebuilt = b.readArmor(key).stamp();
            assertEquals(initial.version(), rebuilt.version());
            assertNotEquals(initial.generation(), rebuilt.generation());
            assertFalse(a.writeArmor(key, initial, null, ahead, original));
            assertFalse(a.saveDirtyArmorAsync().join());
            assertEquals(rebuilt, b.readArmor(key).stamp());
            assertTrue(a.drainArmorConflicts().contains(key));
            assertEquals(400, b.loadArmorAsync(key).join().tint[0]);
        } finally {
            if (mongo != null) mongo.shutdownNow();
        }
    }

    // 注入护甲写入故障后离场正常返回失败，保留租约和重试机会
    @Test
    void failedArmorExit() throws Exception {
        UUID id = UUID.randomUUID();
        String key = UUID.randomUUID().toString();

        try (var a = server("h2", "", "a", 30000, 0); var b = server("h2", "", "b", 30000, 0)) {
            a.loadPlayer(id);
            a.markArmorDirty(id, key, tint(400));
            try (var connection = pool(a).getConnection(); var statement = connection.createStatement()) {
                statement.execute("ALTER TABLE dirtyshoe_armor ADD CONSTRAINT fail_write CHECK (data IS NULL)");
            }
            assertFalse(a.savePlayerAsync(id, progress(1), true).join());
            assertTrue(a.ownsPlayerLock(id));
            assertThrows(CompletionException.class, () -> b.loadPlayer(id));
            try (var connection = pool(a).getConnection(); var statement = connection.createStatement()) {
                statement.execute("ALTER TABLE dirtyshoe_armor DROP CONSTRAINT fail_write");
            }
            assertTrue(a.savePlayerAsync(id, progress(2), true).join());
            assertEquals(400, b.loadArmorAsync(key).join().tint[0]);
        }
    }

    // 两名持锁玩家争用同一护甲，覆盖墓碑重建与首次插入冲突
    @ParameterizedTest
    @ValueSource(strings = {"h2", "mongodb"})
    void armorHandoff(String type) throws Exception {
        ArmorVersion initial;
        MongoServer mongo = type.equals("mongodb") ? new MongoServer(new MemoryBackend()) : null;
        String url = mongo == null ? "" : "mongodb://127.0.0.1:" + mongo.bind().getPort() + "/dirtyshoe";
        String key = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        try (var a = server(type, url, "a", 30000, 0); var b = server(type, url, "b", 30000, 0)) {
            a.loadPlayer(first);
            b.loadPlayer(second);
            b.markArmorDirty(second, key, tint(100));
            assertTrue(b.saveDirtyArmor());
            assertEquals(100, a.loadArmorAsync(key).join().tint[0]);
            initial = a.readArmor(key).stamp();
            assertEquals(0, initial.version());
            a.markArmorDirty(first, key, tint(200));
            b.markArmorDirty(second, key, null);
            assertTrue(b.saveDirtyArmor());
            assertNull(b.loadArmorAsync(key).join());
            assertEquals(initial.next(), b.readArmor(key).stamp());
            b.markArmorDirty(second, key, tint(400));
            assertTrue(b.saveDirtyArmor());
            assertEquals(initial.next().next(), b.readArmor(key).stamp());
            assertFalse(a.saveDirtyArmor());
            assertFalse(a.savePlayerAsync(first, progress(1), true).join());
            assertTrue(a.drainArmorConflicts().contains(key));
            assertEquals(400, a.loadArmorAsync(key).join().tint[0]);
            assertNull(a.loadArmorAsync(other).join());
            b.markArmorDirty(second, other, tint(500));
            assertTrue(b.saveDirtyArmor());
            a.markArmorDirty(first, key, tint(401));
            a.markArmorDirty(first, other, tint(999));
            assertFalse(a.savePlayerAsync(first, progress(2), true).join());
            assertTrue(a.ownsPlayerLock(first));
            assertThrows(CompletionException.class, () -> b.loadPlayer(first));
            assertEquals(500, b.loadArmorAsync(other).join().tint[0]);
            assertEquals(401, b.loadArmorAsync(key).join().tint[0]);
            a.releasePlayerLockAsync(first);
            a.flushPending();
            assertTrue(a.ownsPlayerLock(first));
            a.drainArmorConflicts();
            assertEquals(500, a.loadArmorAsync(other).join().tint[0]);
            assertTrue(a.savePlayerAsync(first, progress(3), true).join());
            assertEquals(3, b.loadPlayer(first).contacts());
        } finally {
            if (mongo != null) mongo.shutdownNow();
        }
    }

    // 注入行锁等待，旧租约到期后不得写入新的截止时间
    @Test
    void blockedRenewal() throws Exception {
        long original;
        UUID id = UUID.randomUUID();
        CompletableFuture<Integer> renewal;

        try (var a = server("h2", "", "a", 800, 0); var b = server("h2", "", "b", 10000, 0)) {
            a.loadPlayer(id);
            original = a.localDeadline(id);
            b.flushPending();
            try (var connection = pool(b).getConnection();
                    var lock = JdbcDirtyStorage.prepare(connection, "UPDATE dirtyshoe_players SET updated_at=0 WHERE uuid=?", id.toString())) {
                connection.setAutoCommit(false);
                assertEquals(1, lock.executeUpdate());
                renewal = CompletableFuture.supplyAsync(() -> {
                    try {
                        return a.renew(List.of(id), System.currentTimeMillis(), original + 10000);
                    } catch (Exception ex) {
                        throw new CompletionException(ex);
                    }
                });
                Thread.sleep(100);
                assertFalse(renewal.isDone());
                // 等到原始数据库租期结束再允许续租线程取得行锁
                Thread.sleep(Math.max(1, original - System.currentTimeMillis() + 50));
                connection.commit();
            }
            assertEquals(0, renewal.join());
            b.loadPlayer(id);
            assertTrue(b.ownsPlayerLock(id));
        }
    }

    // 主线程回调滞后时检查过期和同进程重新抢锁两条路径
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void staleHandshake(boolean replace) throws Exception {
        UUID id = UUID.randomUUID();
        DirtyShoeServerCore.ServerBridge bridge = mock(DirtyShoeServerCore.ServerBridge.class, CALLS_REAL_METHODS);
        DirtyShoeServerCore core;

        when(bridge.isRealPlayer(id)).thenReturn(true);
        when(bridge.getOnlinePlayers()).thenReturn(List.of(id));
        try (var storage = server("h2", "", "a", 500, 0)) {
            core = new DirtyShoeServerCore(bridge, storage);
            core.onPlayerJoin(id);
            core.onMessage(id, new DirtyShoeProtocol.ClientHello(2, null));
            storage.flushPending();
            if (replace) storage.loadPlayer(id);
            else Thread.sleep(550);
            core.tick();
            assertFalse(core.isAuthenticated(id));
            assertEquals(0, core.sessionCount());
            verify(bridge, never()).sendToPlayer(eq(id), any(byte[].class));
            verify(bridge, never()).getEquippedArmorIds(id);
            if (replace) assertTrue(storage.ownsPlayerLock(id));
        }
    }

    // 强制超时后被移出队列的读取必须结束
    @Test
    void forcedShutdown() throws Exception {
        Field workers = LeaseStorage.class.getDeclaredField("workers");
        Field deadline = LeaseStorage.class.getDeclaredField("shutdownDeadline");
        LeaseStorage storage = server("h2", "", "a", 10000, 0);
        CountDownLatch started = new CountDownLatch(1);
        ThreadPoolExecutor executor;
        CompletableFuture<SoilLayer> queued;

        storage.flushPending();
        workers.setAccessible(true);
        deadline.setAccessible(true);
        executor = (ThreadPoolExecutor) workers.get(storage);
        executor.execute(() -> {
            started.countDown();
            try {
                Thread.sleep(10000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));
        queued = storage.loadArmorAsync("queued");
        deadline.setLong(storage, System.nanoTime());
        assertThrows(CompletionException.class, storage::close);
        assertTrue(queued.isCompletedExceptionally());
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
        for (int i = 0; i < 100 && !pool(storage).isClosed(); i++) Thread.sleep(10);
        assertTrue(pool(storage).isClosed());
    }

    // 替换驱动边界以注入副本集事务冲突
    private static void inject(MongoDirtyStorage storage, String name, Object value) throws Exception {
        Field field = MongoDirtyStorage.class.getDeclaredField(name);

        field.setAccessible(true);
        field.set(storage, value);
    }

    // 玩家被接管时触碰失败或事务提交冲突均不得成功交接
    @SuppressWarnings("unchecked")
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void transactionConflict(boolean takeover) throws Exception {
        UUID id = UUID.randomUUID();
        MongoServer mongo = new MongoServer(new MemoryBackend());
        String key = UUID.randomUUID().toString();
        String url = "mongodb://127.0.0.1:" + mongo.bind().getPort() + "/dirtyshoe";
        MongoClient client = mock(MongoClient.class);
        ClientSession session = mock(ClientSession.class);
        MongoCollection<Document> players = mock(MongoCollection.class);
        MongoCollection<Document> armor = mock(MongoCollection.class);
        Field field = MongoDirtyStorage.class.getDeclaredField("client");
        var order = inOrder(session, players, armor);

        try (var storage = (MongoDirtyStorage) server("mongodb", url, "a", 30000, 0)) {
            storage.loadPlayer(id);
            field.setAccessible(true);
            ((MongoClient) field.get(storage)).close();
            inject(storage, "transactions", true);
            inject(storage, "client", client);
            inject(storage, "players", players);
            inject(storage, "armor", armor);
            when(client.startSession()).thenReturn(session);
            when(session.hasActiveTransaction()).thenReturn(true);
            when(players.updateOne(eq(session), any(Bson.class), any(Bson.class)))
                    .thenReturn(UpdateResult.acknowledged(takeover ? 0 : 1, 0L, null));
            if (!takeover) doThrow(new MongoException(112, "write conflict")).when(session).commitTransaction();
            storage.markArmorDirty(id, key, tint(999));
            assertFalse(storage.savePlayerAsync(id, progress(1), true).join());
            assertFalse(storage.ownsPlayerLock(id));
            order.verify(session).startTransaction(any(TransactionOptions.class));
            order.verify(players).updateOne(eq(session), any(Bson.class), any(Bson.class));
            if (takeover) {
                verify(armor, never()).insertOne(eq(session), any(Document.class));
                verify(session, never()).commitTransaction();
            } else {
                order.verify(armor).insertOne(eq(session), any(Document.class));
                order.verify(session).commitTransaction();
            }
            verify(players, never()).withTimeout(anyLong(), eq(TimeUnit.MILLISECONDS));
            verify(armor, never()).withTimeout(anyLong(), eq(TimeUnit.MILLISECONDS));
            order.verify(session).abortTransaction();
        } finally {
            mongo.shutdownNow();
        }
    }

    // 卸载中断后同一类加载器再次启用必须恢复写盘
    @Test
    void restartStoppedFiles() throws Exception {
        Field field = AtomicFiles.class.getDeclaredField("executor");
        ExecutorService previous;

        field.setAccessible(true);
        previous = (ExecutorService) field.get(null);
        AtomicFiles.beginShutdown();
        previous.shutdownNow();
        assertTrue(previous.awaitTermination(2, TimeUnit.SECONDS));
        AtomicFiles.start();
        assertEquals(42, AtomicFiles.runIoAsync(() -> 42).join());
        AtomicFiles.beginShutdown();
        AtomicFiles.shutdown();
    }

    // 启动时逐条分配旧文档代际，重启后仍保留墓碑和原版本
    @Test
    void migrateMongoArmor() throws Exception {
        MongoServer mongo = new MongoServer(new MemoryBackend());
        String url = "mongodb://127.0.0.1:" + mongo.bind().getPort() + "/dirtyshoe";
        MongoCollection<Document> armor;
        ArmorVersion migrated;

        try (var client = MongoClients.create(url)) {
            armor = client.getDatabase("dirtyshoe").getCollection("dirtyshoe_armor");
            armor.insertMany(List.of(new Document("_id", "first").append("version", 7L), new Document("_id", "second")));
            try (var storage = server("mongodb", url, "a", 30000, 0)) {
                storage.loadPlayer(UUID.randomUUID());
                migrated = storage.readArmor("first").stamp();
                assertEquals(7, migrated.version());
                assertNotEquals(migrated.generation(), storage.readArmor("second").stamp().generation());
                assertEquals(0, storage.readArmor("second").stamp().version());
            }
            try (var storage = server("mongodb", url, "b", 30000, 0)) {
                storage.loadPlayer(UUID.randomUUID());
                assertEquals(migrated, storage.readArmor("first").stamp());
                assertNull(storage.readArmor("first").data());
            }
        } finally {
            mongo.shutdownNow();
        }
    }

    // 升级旧表时保留原版本，并允许首次删除写入空数据
    @ParameterizedTest
    @ValueSource(strings = {"sqlite", "h2"})
    void migrateArmor(String type) throws Exception {
        String url = type.equals("sqlite") ? "jdbc:sqlite:" + directory.resolve("previous.db") : "jdbc:h2:mem:" + UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        UUID player = UUID.randomUUID();

        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE dirtyshoe_armor (armor_id VARCHAR(64) PRIMARY KEY,data BLOB NOT NULL,version BIGINT NOT NULL,last_accessed BIGINT NOT NULL)");
            try (var row = JdbcDirtyStorage.prepare(connection, "INSERT INTO dirtyshoe_armor VALUES (?,?,?,?)",
                    key, DirtyShoeCodec.encodeArmorStore(Map.of(key, tint(100))), 7L, System.currentTimeMillis())) {
                row.executeUpdate();
            }
            try (var storage = server(type, url, "a", 10000, 0)) {
                storage.loadPlayer(player);
                assertEquals(100, storage.loadArmorAsync(key).join().tint[0]);
                storage.markArmorDirty(player, key, null);
                assertTrue(storage.saveDirtyArmor());
                assertNull(storage.loadArmorAsync(key).join());
                assertEquals(8, storage.readArmor(key).stamp().version());
            }
        }
    }
    // 配置标识直接用于持有者，空白标识独立生成合法 UUID
    @Test
    void configuredOwnerAndGeneratedOwner() {
        try (var configured = server("h2", "", "lobby-a", 10000, 0);
             var empty = server("h2", "", "", 10000, 0);
             var blank = server("h2", "", "  ", 10000, 0)) {
            assertEquals("lobby-a", configured.owner);
            assertEquals(empty.owner, UUID.fromString(empty.owner).toString());
            assertEquals(blank.owner, UUID.fromString(blank.owner).toString());
            assertNotEquals(empty.owner, blank.owner);
        }
    }


    // 单连接池等待期间仅旧玩家自然过期，健康玩家续租与保存均不受牵连
    @ParameterizedTest
    @ValueSource(strings = {"h2", "sqlite"})
    void expiredMemberDoesNotRollbackHealthyRenewal(String type) throws Exception {
        long expiredAt;
        long healthyUntil;
        UUID expired = UUID.randomUUID();
        UUID healthy = UUID.randomUUID();

        try (var storage = server(type, "", "a", 3000, 0)) {
            storage.loadPlayer(expired);
            expiredAt = storage.localDeadline(expired);
            Thread.sleep(1400);
            storage.loadPlayer(healthy);
            healthyUntil = storage.localDeadline(healthy);
            // 明确拉开登录与续租的采样时刻，避免截止时间恰好相同
            Thread.sleep(50);
            try (var blocked = pool(storage).getConnection()) {
                storage.renewLocks(List.of(expired, healthy));
                for (int attempt = 0; attempt < 200 && pool(storage).getHikariPoolMXBean().getThreadsAwaitingConnection() == 0; attempt++) Thread.sleep(5);
                assertEquals(1, pool(storage).getHikariPoolMXBean().getThreadsAwaitingConnection());
                // 使用真实截止时刻制造部分成员自然过期
                Thread.sleep(Math.max(1, expiredAt - System.currentTimeMillis() + 50));
                assertFalse(storage.ownsPlayerLock(expired));
                assertTrue(storage.ownsPlayerLock(healthy));
            }
            storage.flushPending();
            assertFalse(storage.ownsPlayerLock(expired));
            assertTrue(storage.ownsPlayerLock(healthy));
            assertTrue(storage.localDeadline(healthy) > healthyUntil);
            assertTrue(storage.savePlayer(healthy, progress(12)));
            assertFalse(storage.savePlayer(expired, progress(99)));
        }
    }

    // 同名新实例不能凭缺失令牌匹配尚未到期的旧文档
    @Test
    void mongoMissingTokenCannotReenterUnexpiredOwner() throws Exception {
        long until = System.currentTimeMillis() + 30000;
        MongoServer mongo = new MongoServer(new MemoryBackend());
        String url = "mongodb://127.0.0.1:" + mongo.bind().getPort() + "/dirtyshoe";
        UUID id = UUID.randomUUID();
        Document row;

        try (var client = MongoClients.create(url); var storage = server("mongodb", url, "same", 3000, 0)) {
            client.getDatabase("dirtyshoe").getCollection("dirtyshoe_players").insertOne(new Document("_id", id.toString())
                .append("lock_owner", "same").append("lock_until", until).append("version", 0L).append("updated_at", 0L));
            assertThrows(CompletionException.class, () -> storage.loadPlayer(id));
            assertFalse(storage.ownsPlayerLock(id));
            row = client.getDatabase("dirtyshoe").getCollection("dirtyshoe_players").find(new Document("_id", id.toString())).first();
            assertEquals(until, row.getLong("lock_until"));
            assertFalse(row.containsKey("lock_token"));
        } finally {
            mongo.shutdownNow();
        }
    }

    // 连接返回前全批租约自然到期时直接提交，不执行空续租批处理
    @Test
    void expiredJdbcBatchExecutesNoBatch() throws Exception {
        long now;
        long deadline;
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        Field field = JdbcDirtyStorage.class.getDeclaredField("pool");
        AtomicInteger batches = new AtomicInteger();
        AtomicInteger commits = new AtomicInteger();
        HikariDataSource original;
        HikariDataSource instrumented;

        try (var storage = (JdbcDirtyStorage) server("h2", "", "expired_batch", 1000, 0)) {
            storage.loadPlayer(first);
            storage.loadPlayer(second);
            deadline = Math.max(storage.localDeadline(first), storage.localDeadline(second));
            original = pool(storage);
            instrumented = mock(HikariDataSource.class, delegatesTo(original));
            doAnswer(poolCall -> {
                Connection connection;
                Connection tracked;

                // 在取连接边界等待真实租期耗尽，过滤发生在连接返回之后
                Thread.sleep(Math.max(1, deadline - System.currentTimeMillis() + 50));
                connection = original.getConnection();
                tracked = mock(Connection.class, delegatesTo(connection));
                doAnswer(connectionCall -> {
                    String sql = connectionCall.getArgument(0);
                    PreparedStatement statement = connection.prepareStatement(sql);
                    PreparedStatement trackedStatement = mock(PreparedStatement.class, delegatesTo(statement));

                    doAnswer(batchCall -> {
                        batches.incrementAndGet();
                        return statement.executeBatch();
                    }).when(trackedStatement).executeBatch();
                    return trackedStatement;
                }).when(tracked).prepareStatement(any(String.class));
                doAnswer(commitCall -> {
                    commits.incrementAndGet();
                    connection.commit();
                    return null;
                }).when(tracked).commit();
                return tracked;
            }).when(instrumented).getConnection();
            field.setAccessible(true);
            field.set(storage, instrumented);
            try {
                now = System.currentTimeMillis();
                assertEquals(0, storage.renew(List.of(first, second), now, now + 20000));
            } finally {
                field.set(storage, original);
            }
            assertEquals(0, batches.get());
            assertEquals(1, commits.get());
        }
    }
}
