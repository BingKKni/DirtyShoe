package io.github.bingkkni.dirtyshoe.core.session;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 插件服或原版服单边模式下的会话级一对一护甲污渍追踪器，保证同名多件护甲绝不复制污渍
public final class PluginArmorMemory {
    // 槽位来源分类常量
    public static final class SlotKind {
        public static final int EQUIPPED_FEET = 1; // 穿戴中的靴子槽位
        public static final int EQUIPPED_LEGS = 2; // 穿戴中的护腿槽位
        public static final int PLAYER_INVENTORY = 3; // 玩家自身背包槽位
        public static final int CURSOR = 4; // 鼠标光标抓持槽位
        public static final int EXTERNAL_CONTAINER = 5; // 外部箱子等容器槽位

        private SlotKind() {}
    }

    // 掉落物过期时限、网络延迟桥接窗口与距离判定常量
    public static final class Const {
        public static final long DROP_EXPIRE_TICKS = 6000L; // 追踪地面掉落物的最长存活 tick 数
        public static final long HISTORY_BRIDGE_TICKS = 2L; // 跨 tick 桥接实体生成或拾取延迟的窗口长度
        public static final double SEARCH_RADIUS_IDLE = 5.0; // 新掉落物近距离搜索半径
        public static final double TRACK_RANGE_SQ = 96.0 * 96.0; // 保持掉落物追踪的最大距离平方
        public static final double SPAWN_RANGE_SQ = 4.0 * 4.0; // 绑定新生成掉落物的最大距离平方
        public static final double OWN_PICKUP_RANGE_SQ = 2.5 * 2.5; // 判定本人拾取的最大距离平方
        public static final double OTHER_PICKUP_RANGE_SQ = 3.0 * 3.0; // 排除他人抢先拾取的警戒距离平方

        private Const() {}
    }

    // 查询指定区块坐标当前是否处于客户端已加载状态
    @FunctionalInterface
    public interface ChunkLoadedPredicate {
        // 判断目标区块是否已加载
        boolean isLoaded(int chunkX, int chunkZ);
    }

    // 单个容器、装备或光标槽位内的护甲规范签名快照
    public record SlotEntry(String slotKey, int slotKind, String signature) {}

    // 世界中可见掉落物实体的位置与护甲签名快照
    public record WorldDropSnapshot(
        int entityId,
        String signature,
        double x,
        double y,
        double z,
        int chunkX,
        int chunkZ
    ) {}

    // 附近其他玩家三维位置，用于排除他人捡走掉落物的误归属
    public record OtherPlayerPos(double x, double y, double z) {}

    // 被追踪的单件护甲实例及其独立脏污层
    public static final class Piece {
        public final String signature;
        public final SoilLayer soil = new SoilLayer();

        // 按规范签名创建全新的干净护甲实例
        private Piece(String signature) {
            this.signature = signature;
        }
    }

    // 槽位与具体护甲实例的绑定记录
    private record Located(int slotKind, Piece piece) {}

    // 正在世界上追踪的掉落物实体状态
    private static final class Drop {
        final Piece piece;
        final long born;
        WorldDropSnapshot snapshot;

        // 绑定掉落物实体、对应护甲实例及其起始追踪 tick
        Drop(Piece piece, long born, WorldDropSnapshot snapshot) {
            this.piece = piece;
            this.born = born;
            this.snapshot = snapshot;
        }
    }

    // 短暂跨 tick 桥接记录，应对丢弃后实体晚生成或拾取包晚于销毁包到达的时序差
    private record Pending(Piece piece, long until, WorldDropSnapshot pickup) {}

    private Map<String, Located> slots = new LinkedHashMap<>();
    private Map<Integer, Drop> drops = new LinkedHashMap<>();
    private final List<Pending> history = new ArrayList<>();
    private long ticks;
    private boolean containerOpen;
    private int containerId;

    // 将二维区块坐标打包为长整型哈希键
    public static long chunkKey(int x, int z) {
        // 将横坐标移入高位，屏蔽纵坐标的符号扩展以免污染高位
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    // 计算三维欧氏距离平方，避免开方开销
    private static double distanceSq(double x, double y, double z, double a, double b, double c) {
        // 累加各轴坐标差的平方，用于比较掉落物的远近
        return (x - a) * (x - a) + (y - b) * (y - b) + (z - c) * (z - c);
    }

    // 判断当前是否存在正在追踪的地面护甲掉落物
    public boolean hasTrackedDrops() {
        return !drops.isEmpty();
    }

    // 槽位均未移动且无延迟桥接时，不可能有新的本地装备掉落
    public boolean needsDropSearch(List<SlotEntry> entries) {
        Located previous;

        if (!history.isEmpty()) return true;
        if (slots.isEmpty()) return false;
        if (entries.size() != slots.size()) return true;
        for (SlotEntry entry : entries) {
            previous = slots.get(entry.slotKey());
            if (previous == null || previous.slotKind() != entry.slotKind()
                    || !previous.piece().signature.equals(entry.signature())) return true;
        }
        return false;
    }

    // 每客户端 tick 按保守一对一规则匹配穿戴槽、背包、光标、打开容器与世界掉落物之间的护甲流转
    public void tick(
        List<SlotEntry> entries,
        boolean externalContainerOpen,
        int containerId,
        List<WorldDropSnapshot> worldDrops,
        List<OtherPlayerPos> otherPlayers,
        double selfX,
        double selfY,
        double selfZ,
        ChunkLoadedPredicate chunkLoaded
    ) {
        Drop drop;
        Located old;
        Piece piece;
        WorldDropSnapshot now;
        WorldDropSnapshot at;
        Set<Piece> used = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Piece> fromPlayer = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<String, ArrayDeque<Piece>> available = new HashMap<>();
        Map<String, ArrayDeque<Piece>> delayed = new HashMap<>();
        Map<Integer, WorldDropSnapshot> visible;
        Map<Piece, Pending> pickups = new IdentityHashMap<>();
        Map<Integer, Drop> nextDrops = new LinkedHashMap<>();
        // 按可见槽位数预留重建后的映射空间
        Map<String, Located> nextSlots = new LinkedHashMap<>(entries.size() * 2);
        List<Piece> candidates = new ArrayList<>(slots.size() + 2);

        ticks++;
        // 容器关闭或切换到另一容器时，留在旧外部容器中的护甲立即失联作废
        if (containerOpen && (!externalContainerOpen || this.containerId != containerId)) onContainerClosed();
        containerOpen = externalContainerOpen;
        this.containerId = containerId;
        if (worldDrops.isEmpty()) {
            visible = Collections.emptyMap();
        } else {
            // 按本轮可见数量建立实体索引
            visible = new LinkedHashMap<>(worldDrops.size() * 2);
            for (WorldDropSnapshot snapshot : worldDrops) visible.put(snapshot.entityId(), snapshot);
        }
        for (Located located : slots.values()) {
            candidates.add(located.piece());
            if (located.slotKind() != SlotKind.EXTERNAL_CONTAINER) fromPlayer.add(located.piece());
        }
        // 历史候选按原顺序分组，拾取记录只允许本轮参与槽位匹配
        for (Pending pending : history) {
            if (pending.until() < ticks) continue;
            if (pending.pickup() == null) {
                delayed.computeIfAbsent(pending.piece().signature, ignored -> new ArrayDeque<>()).add(pending.piece());
            } else if (chunkLoaded.isLoaded(pending.pickup().chunkX(), pending.pickup().chunkZ())
                    && ownPickup(pending.pickup(), selfX, selfY, selfZ, otherPlayers)) {
                candidates.add(pending.piece());
                pickups.put(pending.piece(), pending);
            }
        }
        // 更新已追踪掉落物：过期、区块卸载或超距作废；消失且确认近身无人竞争则视为本人拾取
        for (var entry : drops.entrySet()) {
            drop = entry.getValue();
            now = visible.get(entry.getKey());
            at = now == null ? drop.snapshot : now;
            if (ticks - drop.born >= Const.DROP_EXPIRE_TICKS
                    || !chunkLoaded.isLoaded(at.chunkX(), at.chunkZ())
                    || distanceSq(selfX, selfY, selfZ, at.x(), at.y(), at.z()) > Const.TRACK_RANGE_SQ) {
                continue;
            }
            if (now != null && now.signature().equals(drop.piece.signature)) {
                drop.snapshot = now;
                nextDrops.put(entry.getKey(), drop);
            } else if (now == null && ownPickup(at, selfX, selfY, selfZ, otherPlayers)) {
                candidates.add(drop.piece);
                pickups.put(drop.piece, new Pending(drop.piece, ticks + Const.HISTORY_BRIDGE_TICKS, at));
            }
        }
        // 第一优先级：先锁定原地未动的槽位，防止相同签名护甲互相抢占
        for (SlotEntry s : entries) {
            if (s.signature() == null || (s.slotKind() == SlotKind.EXTERNAL_CONTAINER && !externalContainerOpen)) continue;
            old = slots.get(s.slotKey());
            if (old != null && old.slotKind() == s.slotKind() && old.piece().signature.equals(s.signature())
                    && used.add(old.piece())) {
                nextSlots.put(s.slotKey(), old);
            }
        }
        // 同签名队列保持原槽位、历史拾取、新拾取的相对顺序
        for (Piece candidate : candidates) {
            if (!used.contains(candidate)) available.computeIfAbsent(candidate.signature, ignored -> new ArrayDeque<>()).add(candidate);
        }
        // 第二优先级：优先匹配背包、装备与容器内部的本地槽位移动，强于附近地面同签名掉落物
        for (SlotEntry s : entries) {
            if (s.signature() == null || nextSlots.containsKey(s.slotKey())
                    || (s.slotKind() == SlotKind.EXTERNAL_CONTAINER && !externalContainerOpen)) {
                continue;
            }
            piece = take(available, s.signature(), used);
            if (piece != null) nextSlots.put(s.slotKey(), new Located(s.slotKind(), piece));
        }
        // 第三优先级：将剩余候选件绑定到近身新出现的掉落物实体，禁止重绑已失效的旧实体 ID
        for (WorldDropSnapshot s : worldDrops) {
            if (nextDrops.containsKey(s.entityId()) || drops.containsKey(s.entityId())
                    || !chunkLoaded.isLoaded(s.chunkX(), s.chunkZ())
                    || distanceSq(selfX, selfY, selfZ, s.x(), s.y(), s.z()) > Const.SPAWN_RANGE_SQ) {
                continue;
            }
            piece = take(available, s.signature(), used);
            if (piece == null) piece = take(delayed, s.signature(), used);
            if (piece != null) nextDrops.put(s.entityId(), new Drop(piece, ticks, s));
        }
        // 仍未匹配的新槽位分配全新干净实例，杜绝单件污渍复制到多件
        for (SlotEntry s : entries) {
            if (s.signature() == null || nextSlots.containsKey(s.slotKey())
                    || (s.slotKind() == SlotKind.EXTERNAL_CONTAINER && !externalContainerOpen)) {
                continue;
            }
            nextSlots.put(s.slotKey(), new Located(s.slotKind(), new Piece(s.signature())));
        }
        // 仅对刚离开玩家身上但实体尚未同步出现的护甲保留短暂桥接窗口，绝不长期缓存历史物品
        history.removeIf(pending -> pending.until() < ticks || pending.pickup() != null || used.contains(pending.piece()));
        for (Piece candidate : candidates) {
            if (used.contains(candidate)) continue;
            if (pickups.containsKey(candidate)) history.add(pickups.get(candidate));
            else if (fromPlayer.contains(candidate)) history.add(new Pending(candidate, ticks + Const.HISTORY_BRIDGE_TICKS, null));
        }
        slots = nextSlots;
        drops = nextDrops;
    }

    // 保守判定掉落物消失是否属于本人拾取：本人处于近身范围且警戒范围内无其他玩家
    private static boolean ownPickup(WorldDropSnapshot at, double x, double y, double z, List<OtherPlayerPos> others) {
        if (distanceSq(x, y, z, at.x(), at.y(), at.z()) > Const.OWN_PICKUP_RANGE_SQ) return false;
        for (OtherPlayerPos other : others) {
            if (distanceSq(other.x(), other.y(), other.z(), at.x(), at.y(), at.z()) <= Const.OTHER_PICKUP_RANGE_SQ) {
                return false;
            }
        }
        return true;
    }

    // 按签名顺序消费候选，身份标记避免同一件装备重复匹配
    private static Piece take(Map<String, ArrayDeque<Piece>> index, String signature, Set<Piece> used) {
        ArrayDeque<Piece> queue = index.get(signature);
        Piece piece;

        if (queue == null) return null;
        while ((piece = queue.pollFirst()) != null) {
            if (used.add(piece)) return piece;
        }
        return null;
    }

    // 提供当前帧只读实体编号，供版本适配层直接定位已知掉落物
    public Set<Integer> trackedDropIds() {
        return Collections.unmodifiableSet(drops.keySet());
    }

    // 查询指定槽位键当前绑定的护甲实例
    public Piece pieceForSlot(String slotKey) {
        Located located = slots.get(slotKey);

        return located == null ? null : located.piece();
    }

    // 查询指定穿戴槽分类对应的护甲实例
    private Piece equipped(int slotKind) {
        for (Located located : slots.values()) {
            if (located.slotKind() == slotKind) return located.piece();
        }
        return null;
    }

    // 获取当前穿戴中的靴子实例
    public Piece equippedBoots() {
        return equipped(SlotKind.EQUIPPED_FEET);
    }

    // 获取当前穿戴中的护腿实例
    public Piece equippedLeggings() {
        return equipped(SlotKind.EQUIPPED_LEGS);
    }

    // 关闭外部容器时清除所有留在外部容器内的追踪记录
    public void onContainerClosed() {
        slots.values().removeIf(l -> l.slotKind() == SlotKind.EXTERNAL_CONTAINER);
        containerOpen = false;
    }

    // 切换维度时保留身上已穿戴护甲，清空其余背包、外部容器、掉落物与桥接历史
    public void onDimensionChanged() {
        slots.values().removeIf(l -> l.slotKind() != SlotKind.EQUIPPED_FEET && l.slotKind() != SlotKind.EQUIPPED_LEGS);
        drops.clear();
        history.clear();
        containerOpen = false;
    }

    // 彻底清空全部追踪记录（切服或进入服务端同步模式时调用）
    public void clearAll() {
        slots.clear();
        drops.clear();
        history.clear();
        containerOpen = false;
        ticks = 0L;
    }

    // 导出当前穿戴中的靴子与护腿独立快照用于客户端本地保存
    public DirtyShoeCodec.EquippedArmorSnapshot[] exportEquipped() {
        return new DirtyShoeCodec.EquippedArmorSnapshot[]{
            snapshot(equippedBoots()),
            snapshot(equippedLeggings())
        };
    }

    // 深拷贝单件护甲为脱离引用的快照对象
    private static DirtyShoeCodec.EquippedArmorSnapshot snapshot(Piece piece) {
        return piece == null ? null : new DirtyShoeCodec.EquippedArmorSnapshot(piece.signature, DirtyShoeCodec.copyLayer(piece.soil));
    }

    // 从本地存档恢复已穿戴的靴子与护腿脏污，仅当签名一致时生效
    public void restoreEquipped(
        DirtyShoeCodec.EquippedArmorSnapshot bootsSnap,
        DirtyShoeCodec.EquippedArmorSnapshot leggingsSnap
    ) {
        restore(equippedBoots(), bootsSnap);
        restore(equippedLeggings(), leggingsSnap);
    }

    // 将单个快照应用到穿戴护甲实例，签名不匹配时清为干净
    private static void restore(Piece piece, DirtyShoeCodec.EquippedArmorSnapshot snapshot) {
        if (piece == null) return;
        piece.soil.clear();
        if (snapshot != null && piece.signature.equals(snapshot.signature())) {
            piece.soil.copyFrom(snapshot.soil());
        }
    }
}
