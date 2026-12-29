package io.github.bingkkni.dirtyshoe.bukkit;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

// 通过主键条件更新取得租约，同一事务内读取玩家快照
final class JdbcDirtyStorage extends LeaseStorage {
    // 固定表名和占位语句
    static final class Const {
        static final String CLAIM = "UPDATE dirtyshoe_players SET lock_owner=?,lock_token=?,lock_until=? WHERE uuid=? AND (lock_owner IS NULL OR (lock_owner=? AND lock_token=?) OR lock_until<=?)"; // 抢占可用租约
        static final String INSERT = "INSERT INTO dirtyshoe_players (uuid,lock_owner,lock_token,lock_until,updated_at,version) VALUES (?,?,?,?,?,0)"; // 首次加入
        static final String READ = "SELECT version,data FROM dirtyshoe_players WHERE uuid=?"; // 主键读取
        static final String GUARD = " WHERE uuid=? AND lock_owner=? AND lock_token=? AND version=? AND lock_until>?"; // 代际检查
        static final String RELEASE = "lock_owner=NULL,lock_token=NULL,lock_until=0"; // 原子解锁
        static final String SAVE = "data=?,updated_at=?,version=version+1"; // 持久化快照

        static final int TIMEOUT = 5; // 查询与网络超时秒数
        static final int TIMEOUT_MS = TIMEOUT * 1000; // 毫秒制驱动超时
        static final int CACHE = 250; // 预编译语句缓存容量
        static final int RETRIES = 3; // 事务重试上限
        static final int BACKOFF = 15; // 初始退避毫秒数
        static final int DEADLOCK = 1213; // 事务死锁
        static final int DUPLICATE = 1062; // 唯一键冲突
        static final int CONSTRAINT = 19; // 本地库约束冲突
        static final int BUSY = 5; // 本地库正忙
        static final int LOCKED = 6; // 本地库锁冲突
        static final String UNIQUE = "23505"; // 唯一约束冲突
        static final String SERIAL = "40001"; // 序列化失败
        static final String PG_DEADLOCK = "40P01"; // 死锁回滚
        static final String CREATE_ARMOR = "INSERT INTO dirtyshoe_armor (armor_id,data,last_accessed,generation,version) VALUES (?,?,?,?,0)"; // 首次插入
        static final String UPDATE_ARMOR = "UPDATE dirtyshoe_armor SET data=?,last_accessed=?,version=version+1 WHERE armor_id=? AND generation=? AND version=?"; // 条件更新
        static final String SEED = "INSERT INTO dirtyshoe_players (uuid,lock_until,updated_at,version) VALUES (?,0,?,0)"; // 初始化空闲玩家行

        private Const() {}
    }

    private final Path directory;
    private HikariDataSource pool;

    // 保存本地库路径，异步初始化连接
    JdbcDirtyStorage(Settings.Database db, Path directory, BiConsumer<String, Throwable> warning) {
        super(db, warning);
        this.directory = directory;
    }

    // 选择各方言的二进制列类型
    static String binaryType(String type) {
        return switch (type) {
            case "mysql", "mariadb" -> "MEDIUMBLOB";
            case "postgresql" -> "BYTEA";
            default -> "BLOB";
        };
    }

    // 护甲数据允许为空，墓碑保留原主键
    static String armorDdl(String type) {
        return "CREATE TABLE IF NOT EXISTS dirtyshoe_armor (armor_id VARCHAR(64) PRIMARY KEY,data " + binaryType(type)
                + ",version BIGINT DEFAULT 0 NOT NULL,generation VARCHAR(36) NOT NULL,last_accessed BIGINT NOT NULL"
                + (type.equals("mysql") || type.equals("mariadb") ? ",INDEX ds_access(last_accessed)" : "") + ")";
    }

    // 冲突时仅锁定现有玩家行，由后续条件更新判断归属
    static String seedSql(String type) {
        return switch (type) {
            case "mysql", "mariadb" -> Const.SEED + " ON DUPLICATE KEY UPDATE uuid=uuid";
            case "postgresql" -> Const.SEED + " ON CONFLICT (uuid) DO UPDATE SET uuid=EXCLUDED.uuid";
            default -> null;
        };
    }

    // 初始化连接池和表结构
    void open() throws SQLException {
        boolean mysql = db.type().equals("mysql") || db.type().equals("mariadb");
        String path = directory.resolve("dirtyshoe").toAbsolutePath().toString();
        HikariConfig config = new HikariConfig();

        config.setDriverClassName(switch (db.type()) {
            case "sqlite" -> "org.sqlite.JDBC";
            case "h2" -> "org.h2.Driver";
            case "mysql" -> "com.mysql.cj.jdbc.Driver";
            case "mariadb" -> "org.mariadb.jdbc.Driver";
            case "postgresql" -> "org.postgresql.Driver";
            default -> throw new IllegalArgumentException(db.type());
        });
        config.setJdbcUrl(!db.url().isEmpty() ? db.url() : db.type().equals("sqlite")
            ? "jdbc:sqlite:" + path + ".db" : "jdbc:h2:file:" + path);
        if (!db.username().isEmpty()) config.setUsername(db.username());
        if (!db.password().isEmpty()) config.setPassword(db.password());
        config.setMaximumPoolSize(db.maximum());
        config.setMinimumIdle(db.idle());
        config.setConnectionTimeout(Const.TIMEOUT_MS);
        if (mysql || db.type().equals("postgresql")) {
            // 不同驱动的网络超时单位不同
            config.addDataSourceProperty("socketTimeout", String.valueOf(mysql ? Const.TIMEOUT_MS : Const.TIMEOUT));
            config.addDataSourceProperty("connectTimeout", String.valueOf(mysql ? Const.TIMEOUT_MS : Const.TIMEOUT));
        }
        if (mysql) {
            config.addDataSourceProperty("cachePrepStmts", "true");
            config.addDataSourceProperty("prepStmtCacheSize", String.valueOf(Const.CACHE));
            config.addDataSourceProperty("useServerPrepStmts", "true");
        } else if (db.type().equals("postgresql")) config.addDataSourceProperty("preparedStatementCacheQueries", String.valueOf(Const.CACHE));
        else if (db.type().equals("sqlite")) config.addDataSourceProperty("busy_timeout", String.valueOf(Const.TIMEOUT_MS));
        pool = new HikariDataSource(config);
        try {
            schema(mysql);
        } catch (SQLException conflict) {
            // 同时首次启动可能在索引存在性检查后发生竞争，重新验证完整结构
            try {
                schema(mysql);
            } catch (SQLException failure) {
                failure.addSuppressed(conflict);
                throw failure;
            }
        }
    }

    // 幂等创建主键表和过期清理索引
    private void schema(boolean mysql) throws SQLException {
        boolean required;
        String binary = binaryType(db.type());

        try (var connection = pool.getConnection(); var statement = connection.createStatement()) {
            statement.setQueryTimeout(Const.TIMEOUT);
            statement.execute("CREATE TABLE IF NOT EXISTS dirtyshoe_players (uuid VARCHAR(36) PRIMARY KEY,data " + binary
                + ",version BIGINT NOT NULL,lock_owner VARCHAR(64),lock_token VARCHAR(36),lock_until BIGINT NOT NULL,updated_at BIGINT NOT NULL)");
            try (var columns = statement.executeQuery("SELECT * FROM dirtyshoe_players WHERE 1=0")) {
                columns.findColumn("lock_token");
            } catch (SQLException missing) {
                statement.execute("ALTER TABLE dirtyshoe_players ADD COLUMN lock_token VARCHAR(36)");
            }
            statement.execute(armorDdl(db.type()));
            // 老表缺少版本列时原地补齐，兼容不支持条件加列的方言
            try (var columns = statement.executeQuery("SELECT * FROM dirtyshoe_armor WHERE 1=0")) {
                columns.findColumn("version");
            } catch (SQLException missing) {
                statement.execute("ALTER TABLE dirtyshoe_armor ADD COLUMN version BIGINT DEFAULT 0 NOT NULL");
            }
            try (var columns = statement.executeQuery("SELECT * FROM dirtyshoe_armor WHERE 1=0")) {
                columns.findColumn("generation");
            } catch (SQLException missing) {
                statement.execute("ALTER TABLE dirtyshoe_armor ADD COLUMN generation VARCHAR(36) DEFAULT '' NOT NULL");
            }
            migrateGenerations(connection);
            try (var columns = statement.executeQuery("SELECT data FROM dirtyshoe_armor WHERE 1=0")) {
                required = columns.getMetaData().isNullable(1) == ResultSetMetaData.columnNoNulls;
            }
            if (required && db.type().equals("sqlite")) {
                // 本地库不能直接移除非空约束，事务内复制原记录和版本
                connection.setAutoCommit(false);
                try {
                    statement.execute("ALTER TABLE dirtyshoe_armor RENAME TO dirtyshoe_armor_old");
                    statement.execute(armorDdl(db.type()));
                    statement.execute("INSERT INTO dirtyshoe_armor (armor_id,data,generation,version,last_accessed) SELECT armor_id,data,generation,version,last_accessed FROM dirtyshoe_armor_old");
                    statement.execute("DROP TABLE dirtyshoe_armor_old");
                    connection.commit();
                } catch (SQLException ex) {
                    connection.rollback();
                    throw ex;
                }
                connection.setAutoCommit(true);
            } else if (required) {
                statement.execute("ALTER TABLE dirtyshoe_armor " + (mysql ? "MODIFY COLUMN data MEDIUMBLOB NULL" : "ALTER COLUMN data DROP NOT NULL"));
            }
            if (!mysql) statement.execute("CREATE INDEX IF NOT EXISTS ds_access ON dirtyshoe_armor(last_accessed)");
        }
    }

    // 按批填充旧记录，启动中断或并发迁移时保留已分配的代际
    private static void migrateGenerations(Connection connection) throws SQLException {
        int count;

        try (var select = prepare(connection, "SELECT armor_id FROM dirtyshoe_armor WHERE generation='' LIMIT " + LeaseStorage.Const.BATCH);
             var update = prepare(connection, "UPDATE dirtyshoe_armor SET generation=? WHERE armor_id=? AND generation=''")) {
            do {
                count = 0;
                try (var rows = select.executeQuery()) {
                    while (rows.next()) {
                        update.setString(1, UUID.randomUUID().toString());
                        update.setString(2, rows.getString(1));
                        update.addBatch();
                        count++;
                    }
                }
                if (count > 0) update.executeBatch();
            } while (count == LeaseStorage.Const.BATCH);
        }
    }

    // 所有外部值仅通过绑定参数传递
    static PreparedStatement prepare(Connection connection, String sql, Object... values) throws SQLException {
        PreparedStatement query = connection.prepareStatement(sql);

        try {
            query.setQueryTimeout(Const.TIMEOUT);
            for (int i = 0; i < values.length; i++) {
                // JDBC 参数下标从首位开始
                if (values[i] instanceof byte[] data) query.setBytes(i + 1, data);
                else query.setObject(i + 1, values[i]);
            }
            return query;
        } catch (SQLException ex) {
            query.close();
            throw ex;
        }
    }

    // 统一识别各方言的主键竞争
    private static boolean duplicate(SQLException ex) {
        return Const.UNIQUE.equals(ex.getSQLState()) || ex.getErrorCode() == Const.DUPLICATE || ex.getErrorCode() == Const.CONSTRAINT;
    }

    // 仅重试明确未提交的事务
    interface Transaction<T> {
        // 单次执行必须自行处理回滚
        T run() throws SQLException;
    }

    // 对死锁和数据库忙执行有限退避
    static <T> T retry(Transaction<T> transaction) throws SQLException {
        int code;

        for (int i = 0; ; i++) {
            try {
                return transaction.run();
            } catch (SQLException ex) {
                code = ex.getErrorCode();
                if (i >= Const.RETRIES || !(Const.SERIAL.equals(ex.getSQLState()) || Const.PG_DEADLOCK.equals(ex.getSQLState())
                        || code == Const.DEADLOCK || code == Const.BUSY || code == Const.LOCKED)) throw ex;
                try {
                    // 逐次延长退避以错开下一轮竞争
                    Thread.sleep((long) Const.BACKOFF * (i + 1));
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
    }

    // 执行单条条件更新
    private int update(String sql, Object... values) throws SQLException {
        try (var connection = pool.getConnection(); var query = prepare(connection, sql, values)) {
            return query.executeUpdate();
        }
    }

    // 连接等待和事务重试共享最初的租期预算
    Row acquire(UUID id, long now, long until, Lease lease) throws SQLException {
        return retry(() -> claim(id, until, lease));
    }

    // 竞争已有记录时先判定是否存在，避免对活跃玩家反复插入
    private Row claim(UUID id, long until, Lease lease) throws SQLException {
        long now;
        boolean claimed;
        String key = id.toString();
        String seed = seedSql(db.type());
        Row row;
        Lease previous = (Lease) lockGeneration(id);

        try (var connection = pool.getConnection()) {
            now = System.currentTimeMillis();
            if (!safe(until)) throw new SQLException("Expired lease acquisition");
            connection.setAutoCommit(false);
            if (seed != null) {
                try (var insert = prepare(connection, seed, key, now)) {
                    insert.executeUpdate();
                }
                now = System.currentTimeMillis();
            }
            try (var claim = prepare(connection, Const.CLAIM, owner, lease.token, until, key,
                    valid(previous) ? owner : null, valid(previous) ? previous.token : null, now)) {
                claimed = claim.executeUpdate() == 1;
                try (var read = prepare(connection, Const.READ, key); var result = read.executeQuery()) {
                    row = result.next() ? new Row(result.getLong(1), result.getBytes(2)) : null;
                }
                if (row == null) {
                    try (var insert = prepare(connection, Const.INSERT, key, owner, lease.token, until, now)) {
                        insert.executeUpdate();
                        row = new Row(0, null);
                        claimed = true;
                    }
                }
                if (!safe(until)) throw new SQLException("Expired lease acquisition");
                connection.commit();
                return claimed ? row : null;
            } catch (SQLException ex) {
                connection.rollback();
                // 并发首次加入的唯一键冲突由正常退避路径处理
                if (duplicate(ex)) return null;
                throw ex;
            }
        }
    }

    // 在事务内重读截止时间，等待行锁过久时回滚
    boolean write(UUID id, long version, byte[] data, boolean release, long now) throws SQLException {
        Lease lease = (Lease) lockGeneration(id);

        if (!valid(lease)) return false;
        return retry(() -> save(id, version, data, release, lease));
    }

    // 同一连接上执行租约检查和版本更新
    private boolean save(UUID id, long version, byte[] data, boolean release, Lease lease) throws SQLException {
        long now;
        long until;
        String prefix = "UPDATE dirtyshoe_players SET ";
        String key = id.toString();

        try (var connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            try {
                if (!valid(lease)) return false;
                until = lease.until;
                if (!safe(until)) return false;
                now = System.currentTimeMillis();
                try (var query = data == null ? prepare(connection, prefix + Const.RELEASE + Const.GUARD, key, owner, lease.token, version, now)
                        : prepare(connection, prefix + Const.SAVE + (release ? "," + Const.RELEASE : "") + Const.GUARD,
                            data, now, key, owner, lease.token, version, now)) {
                    if (query.executeUpdate() != 1 || !valid(lease) || !safe(until)) return false;
                    connection.commit();
                    return true;
                }
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    // 按主键数量构建占位符
    private static String slots(Collection<?> ids) {
        return String.join(",", Collections.nCopies(ids.size(), "?"));
    }

    // 连接取得后逐条过滤过期代际，批量提交健康租约并核实结果
    Set<UUID> renew(Map<UUID, Lease> batch, long now, long until) throws SQLException {
        int index = 0;
        int compensationCount;
        int[] counts;
        Set<UUID> result = new HashSet<>();
        Set<UUID> confirmed = new HashSet<>();
        Map<UUID, Lease> active = new LinkedHashMap<>();
        Map<UUID, Lease> compensation = new LinkedHashMap<>();
        Lease lease;

        try (var connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var query = prepare(connection, "UPDATE dirtyshoe_players SET lock_until=? WHERE uuid=? AND lock_owner=? AND lock_token=? AND lock_until>?")) {
                    for (var entry : batch.entrySet()) {
                        lease = entry.getValue();
                        if (!valid(lease)) continue;
                        active.put(entry.getKey(), lease);
                        query.setLong(1, until);
                        query.setString(2, entry.getKey().toString());
                        query.setString(3, owner);
                        query.setString(4, lease.token);
                        query.setLong(5, System.currentTimeMillis());
                        query.addBatch();
                    }
                    if (active.isEmpty()) {
                        connection.commit();
                        return result;
                    }
                    counts = query.executeBatch();
                }
                // 行锁等待中到期的成员只撤销自己的续期，不影响同批健康成员
                for (var entry : active.entrySet()) {
                    if (!valid(entry.getValue())) compensation.put(entry.getKey(), entry.getValue());
                }
                compensationCount = compensation.size();
                if (compensationCount > 0) {
                    try (var query = prepare(connection, "UPDATE dirtyshoe_players SET lock_until=? WHERE uuid=? AND lock_owner=? AND lock_token=? AND lock_until=?")) {
                        for (var entry : compensation.entrySet()) {
                            lease = entry.getValue();
                            query.setLong(1, lease.until);
                            query.setString(2, entry.getKey().toString());
                            query.setString(3, owner);
                            query.setString(4, lease.token);
                            query.setLong(5, until);
                            query.addBatch();
                        }
                        query.executeBatch();
                    }
                }
                connection.commit();
                for (UUID id : active.keySet()) {
                    if (counts[index] == 1 || counts[index] == Statement.SUCCESS_NO_INFO) confirmed.add(id);
                    index++;
                }
                if (confirmed.isEmpty()) return result;
                try (var query = prepare(connection, "SELECT uuid,lock_owner,lock_token,lock_until FROM dirtyshoe_players WHERE uuid IN (" + slots(confirmed) + ")",
                        confirmed.stream().map(UUID::toString).toArray()); var rows = query.executeQuery()) {
                    while (rows.next()) {
                        lease = active.get(UUID.fromString(rows.getString(1)));
                        if (valid(lease) && owner.equals(rows.getString(2)) && lease.token.equals(rows.getString(3))
                                && rows.getLong(4) == until) result.add(lease.player);
                    }
                }
                return result;
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        }
    }

    // 开启保留期时先刷新临界记录，避免读出后被其他实例清理
    ArmorRow readArmor(String id) throws SQLException {
        long now = System.currentTimeMillis();

        if (db.days() > 0) refreshAccess(id, now);
        try (var connection = pool.getConnection();
             var query = prepare(connection, "SELECT generation,version,data FROM dirtyshoe_armor WHERE armor_id=?", id);
             var result = query.executeQuery()) {
            return result.next() ? new ArmorRow(new ArmorVersion(result.getString(1), result.getLong(2)), result.getBytes(3)) : null;
        }
    }

    // 只刷新进入清理窗口的记录
    private void refreshAccess(String id, long now) throws SQLException {
        // 读保护覆盖下一轮延迟写回
        update("UPDATE dirtyshoe_armor SET last_accessed=? WHERE armor_id=? AND last_accessed<?", now, id,
            now - TimeUnit.DAYS.toMillis(db.days()) + LeaseStorage.Const.GRACE);
    }

    // 唯一键冲突不能改写为无条件覆盖
    boolean writeArmor(String id, ArmorVersion version, byte[] data, long now, Lease lease) throws SQLException {
        return retry(() -> storeArmor(id, version, data, now, lease));
    }

    // 锁住所属玩家行后再写护甲，确保交接与写入互斥
    private boolean storeArmor(String id, ArmorVersion version, byte[] data, long now, Lease lease) throws SQLException {
        long until;

        try (var connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            try {
                if (!valid(lease)) return false;
                try (var guard = prepare(connection, "UPDATE dirtyshoe_players SET lock_until=lock_until WHERE uuid=? AND lock_owner=? AND lock_token=? AND lock_until>?",
                        lease.player.toString(), owner, lease.token, System.currentTimeMillis())) {
                    if (guard.executeUpdate() != 1) return lost(lease);
                }
                until = lease.until;
                if (!safe(until)) return lost(lease);
                try (var query = armorStatement(connection, id, version, data, now)) {
                    if (query.executeUpdate() != 1 || !valid(lease) || !safe(until)) return false;
                    connection.commit();
                    return true;
                }
            } catch (SQLException ex) {
                connection.rollback();
                if (duplicate(ex)) return false;
                throw ex;
            }
        }
    }

    // 绑定首次写入或带版本保护的护甲更新
    static PreparedStatement armorStatement(Connection connection, String id, ArmorVersion version, byte[] data, long now) throws SQLException {
        return version.version() == LeaseStorage.Const.UNKNOWN ? prepare(connection, Const.CREATE_ARMOR, id, data, now, version.generation())
                : prepare(connection, Const.UPDATE_ARMOR, data, now, id, version.generation(), version.version());
    }

    // 防止延迟访问覆盖更新的时间
    void touch(Collection<String> ids, long now) throws SQLException {
        int index = 2;
        // 主键之外还需绑定访问时间和防倒退条件
        Object[] values = new Object[ids.size() + index];

        values[0] = now;
        values[1] = now;
        for (String id : ids) values[index++] = id;
        update("UPDATE dirtyshoe_armor SET last_accessed=? WHERE last_accessed<? AND armor_id IN (" + slots(ids) + ")", values);
    }

    // 分段选择过期主键并在删除时复核访问时间
    boolean cleanup(long cutoff) throws SQLException {
        Set<String> keys = new HashSet<>();

        try (var connection = pool.getConnection();
             var query = prepare(connection, "SELECT armor_id FROM dirtyshoe_armor WHERE last_accessed<? LIMIT " + LeaseStorage.Const.BATCH, cutoff);
             var result = query.executeQuery()) {
            while (result.next()) keys.add(result.getString(1));
        }
        if (keys.isEmpty()) return false;
        try (var connection = pool.getConnection();
             var query = prepare(connection, "DELETE FROM dirtyshoe_armor WHERE armor_id=? AND last_accessed<?")) {
            for (String key : keys) {
                query.setString(1, key);
                query.setLong(2, cutoff);
                query.addBatch();
            }
            query.executeBatch();
        }
        return keys.size() == LeaseStorage.Const.BATCH;
    }

    // 释放连接池
    void disconnect() {
        if (pool != null) pool.close();
    }
}
