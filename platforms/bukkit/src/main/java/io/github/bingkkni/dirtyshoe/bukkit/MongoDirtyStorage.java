package io.github.bingkkni.dirtyshoe.bukkit;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoException;
import com.mongodb.TransactionOptions;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.ReturnDocument;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.Binary;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;
import static com.mongodb.client.model.Filters.gt;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.lt;
import static com.mongodb.client.model.Filters.lte;
import static com.mongodb.client.model.Filters.or;
import static com.mongodb.client.model.Updates.combine;
import static com.mongodb.client.model.Updates.inc;
import static com.mongodb.client.model.Updates.max;
import static com.mongodb.client.model.Updates.set;
import static com.mongodb.client.model.Updates.setOnInsert;

// 以字符串主键和二进制字段保存核心快照
final class MongoDirtyStorage extends LeaseStorage {
    // 驱动等待边界和错误码
    private static final class Const {
        static final int TIMEOUT = 5; // 驱动请求超时秒数
        static final int WRITE_CONFLICT = 112; // 事务写冲突
        static final int DUPLICATE = 11000; // 唯一键冲突

        private Const() {}
    }

    private boolean transactions;
    private MongoClient client;
    private MongoCollection<Document> players;
    private MongoCollection<Document> armor;

    // 复用共享租约队列
    MongoDirtyStorage(Settings.Database db, BiConsumer<String, Throwable> warning) {
        super(db, warning);
    }

    // 使用连接串中的认证信息和数据库名
    void open() {
        ConnectionString uri = new ConnectionString(db.url());
        MongoClientSettings settings = MongoClientSettings.builder().applyConnectionString(uri)
            .timeout(Const.TIMEOUT, TimeUnit.SECONDS)
            .applyToSocketSettings(socket -> socket.connectTimeout(Const.TIMEOUT, TimeUnit.SECONDS).readTimeout(Const.TIMEOUT, TimeUnit.SECONDS))
            .applyToConnectionPoolSettings(pool -> pool.minSize(db.idle()).maxSize(db.maximum()))
            .applyToClusterSettings(cluster -> cluster.serverSelectionTimeout(Const.TIMEOUT, TimeUnit.SECONDS)).build();
        MongoDatabase database;
        Document topology;

        client = MongoClients.create(settings);
        database = client.getDatabase(uri.getDatabase() == null ? "dirtyshoe" : uri.getDatabase());
        topology = database.runCommand(new Document("isMaster", 1));
        transactions = topology.containsKey("setName") || "isdbgrid".equals(topology.getString("msg"));
        if (!transactions) warning.accept("Standalone MongoDB: lease checks and armor CAS cannot be atomic across collections", null);
        players = database.getCollection("dirtyshoe_players");
        armor = database.getCollection("dirtyshoe_armor");
        armor.createIndex(Indexes.ascending("last_accessed"));
        // 仅补齐缺失代际的旧文档，避免并发启动覆盖其他实例的迁移结果
        for (Document row : armor.find(eq("generation", null)).projection(new Document("_id", 1))) {
            armor.updateOne(and(eq("_id", row.get("_id")), eq("generation", null)), set("generation", UUID.randomUUID().toString()));
        }
    }

    // 单次请求的等待预算不得超过本次租约剩余有效期
    private MongoCollection<Document> bounded(MongoCollection<Document> collection, long until) {
        return collection.withTimeout(timeoutMillis(until), TimeUnit.MILLISECONDS);
    }

    // 事务和独立命令共用租约预算上限
    private long timeoutMillis(long until) {
        // 限制连接等待与网络往返共用的超时
        long remaining = Math.min(TimeUnit.SECONDS.toMillis(Const.TIMEOUT), budget(until));

        if (remaining <= 0) throw new IllegalStateException("Lease expired");
        return remaining;
    }

    // 不匹配的现有主键触发唯一键冲突，等价于竞争失败
    Row acquire(UUID id, long now, long until, Lease lease) {
        Lease previous = (Lease) lockGeneration(id);
        Bson competition = valid(previous)
            ? or(eq("lock_owner", null), lte("lock_until", now), and(eq("lock_owner", owner), eq("lock_token", previous.token)))
            : or(eq("lock_owner", null), lte("lock_until", now));
        Bson filter = and(eq("_id", id.toString()), competition);
        Bson update = combine(set("lock_owner", owner), set("lock_token", lease.token), set("lock_until", until), setOnInsert("version", 0L), setOnInsert("updated_at", now));
        Document row;
        Binary bytes;

        try {
            row = bounded(players, until).findOneAndUpdate(filter, update, new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
            if (row == null) return null;
            bytes = row.get("data", Binary.class);
            return new Row(row.getLong("version"), bytes == null ? null : bytes.getData());
        } catch (MongoException ex) {
            if (ex.getCode() == Const.DUPLICATE) return null;
            throw ex;
        }
    }

    // 版本、有效期与所属服在同一次更新中校验
    boolean write(UUID id, long version, byte[] data, boolean release, long now) {
        long until;
        Lease lease = (Lease) lockGeneration(id);
        Bson filter = and(eq("_id", id.toString()), eq("lock_owner", owner), eq("lock_token", lease == null ? null : lease.token), eq("version", version), gt("lock_until", System.currentTimeMillis()));
        Bson unlock = combine(set("lock_owner", null), set("lock_token", null), set("lock_until", 0L));
        Bson update = unlock;

        until = lease == null ? 0L : lease.until;
        if (data != null) {
            update = combine(set("data", new Binary(data)), set("updated_at", now), inc("version", 1L));
            if (release) update = combine(update, unlock);
        }
        return valid(lease) && safe(until) && bounded(players, until).updateOne(filter, update).getMatchedCount() == 1 && valid(lease) && safe(until);
    }

    // 每个竞争条件绑定调用方捕获的原始代际
    Set<UUID> renew(Map<UUID, Lease> batch, long now, long until) {
        Set<UUID> result = new HashSet<>();
        List<Bson> guards = new ArrayList<>();
        Lease lease;

        for (var entry : batch.entrySet()) {
            lease = entry.getValue();
            if (valid(lease)) guards.add(and(eq("_id", entry.getKey().toString()), eq("lock_owner", owner),
                    eq("lock_token", lease.token), gt("lock_until", System.currentTimeMillis())));
        }
        if (guards.isEmpty()) return result;
        bounded(players, until).updateMany(or(guards), set("lock_until", until));
        for (Document row : players.find(and(in("_id", batch.keySet().stream().map(UUID::toString).toList()),
                eq("lock_owner", owner), eq("lock_until", until)))) {
            lease = batch.get(UUID.fromString(row.getString("_id")));
            if (valid(lease) && lease.token.equals(row.getString("lock_token"))) result.add(lease.player);
        }
        return result;
    }

    // 临近过期的主键在读取前原子刷新
    ArmorRow readArmor(String id) {
        long now = System.currentTimeMillis();
        Document row;

        if (db.days() > 0) {
            // 预留下一轮批量刷新所需的时间
            armor.updateOne(and(eq("_id", id), lt("last_accessed", now - TimeUnit.DAYS.toMillis(db.days()) + LeaseStorage.Const.GRACE)),
                max("last_accessed", now));
        }
        row = armor.find(eq("_id", id)).first();
        // 旧文档按主键延迟补列，避免每次启动扫描全库
        if (row != null && !row.containsKey("version")) {
            armor.updateOne(and(eq("_id", id), exists("version", false)), set("version", 0L));
            row = armor.find(eq("_id", id)).first();
        }
        return row == null ? null : new ArmorRow(new ArmorVersion(row.getString("generation"), row.getLong("version")),
                row.get("data") == null ? null : row.get("data", Binary.class).getData());
    }

    // 复核持有者后按已知版本提交，首次插入竞争失败时拒绝旧快照
    boolean writeArmor(String id, ArmorVersion version, byte[] data, long now, Lease lease) {
        if (!valid(lease)) return false;
        try {
            // 单节点只能在写入前后复核，无法隔离两次操作之间的接管
            if (!transactions) return storeArmor(null, id, version, data, now, lease);
            try (ClientSession session = client.startSession()) {
                // 驱动在事务开始时固定超时，后续操作必须使用原始集合
                session.startTransaction(TransactionOptions.builder().timeout(timeoutMillis(lease.until), TimeUnit.MILLISECONDS).build());
                try {
                    if (!storeArmor(session, id, version, data, now, lease) || !valid(lease)) return false;
                    session.commitTransaction();
                    return true;
                } finally {
                    if (session.hasActiveTransaction()) session.abortTransaction();
                }
            }
        } catch (MongoException ex) {
            if (ex.getCode() == Const.DUPLICATE) return false;
            if (ex.getCode() == Const.WRITE_CONFLICT || ex.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)) return lost(lease);
            throw ex;
        }
    }

    // 触碰玩家文档使接管与护甲提交发生写冲突，同毫秒也必须产生真实写入
    private boolean guard(ClientSession session, Lease lease) {
        long now = System.currentTimeMillis();
        Bson filter = and(eq("_id", lease.player.toString()), eq("lock_owner", owner), eq("lock_token", lease.token), gt("lock_until", now));
        Bson update = combine(set("updated_at", now), inc("armor_guard", 1L));
        MongoCollection<Document> source;

        if (!valid(lease)) return false;
        source = session == null ? bounded(players, lease.until) : players;
        if ((session == null ? source.updateOne(filter, update) : source.updateOne(session, filter, update)).getMatchedCount() != 1) {
            return lost(lease);
        }
        return valid(lease);
    }

    // 仅按已读取的版本写入，删除也使用相同的版本递增路径
    private boolean storeArmor(ClientSession session, String id, ArmorVersion version, byte[] data, long now, Lease lease) {
        Binary bytes = data == null ? null : new Binary(data);
        Document row;
        Bson filter;
        Bson update;
        MongoCollection<Document> target;

        if (!guard(session, lease)) return false;
        target = session == null ? bounded(armor, lease.until) : armor;
        if (version.version() == LeaseStorage.Const.UNKNOWN) {
            row = new Document("_id", id).append("data", bytes).append("last_accessed", now)
                    .append("generation", version.generation()).append("version", 0L);
            if (session == null) target.insertOne(row);
            else target.insertOne(session, row);
        } else {
            filter = and(eq("_id", id), eq("generation", version.generation()), eq("version", version.version()));
            update = combine(set("data", bytes), max("last_accessed", now), inc("version", 1L));
            if ((session == null ? target.updateOne(filter, update) : target.updateOne(session, filter, update)).getMatchedCount() != 1) return false;
        }
        return session != null || guard(null, lease);
    }

    // 保留最近访问时间
    void touch(Collection<String> ids, long now) {
        armor.updateMany(in("_id", ids), max("last_accessed", now));
    }

    // 删除过期记录
    boolean cleanup(long cutoff) {
        Set<String> ids = new HashSet<>();

        for (Document row : armor.find(lt("last_accessed", cutoff)).limit(LeaseStorage.Const.BATCH).projection(new Document("_id", 1))) {
            ids.add(row.getString("_id"));
        }
        if (!ids.isEmpty()) armor.deleteMany(and(in("_id", ids), lt("last_accessed", cutoff)));
        return ids.size() == LeaseStorage.Const.BATCH;
    }

    // 释放驱动连接
    void disconnect() {
        if (client != null) client.close();
    }
}
