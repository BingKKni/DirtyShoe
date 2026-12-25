package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;

// 客户端装备缓存与掉落物定位，物品签名由各版本适配层提供
public abstract class EquipmentCache {
    // 已同步的非穿戴装备缓存限制
    private static final class Const {
        private static final int CACHE_LIMIT = 256; // 非活跃装备缓存清理门槛

        private Const() {}
    }

    // 装备唯一标识与独立污渍层
    public record Piece(String id, SoilLayer soil) {}

    public final PluginArmorMemory pluginMemory = new PluginArmorMemory();
    final IdentityHashMap<ItemStack, Piece> equipped = new IdentityHashMap<>();
    private final Map<String, Piece> pieces = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<String> hydratedIds = new HashSet<>();
    private final Set<String> locallyModified = new HashSet<>();
    boolean synced;
    boolean echoPending;

    // 首次进入双端模式时隔离插件服的临时身份
    public void serverMode() {
        if (!synced) {
            clear();
            synced = true;
        }
    }

    // 清空当前会话的装备追踪和待上传标记
    public void clear() {
        pluginMemory.clearAll();
        pieces.clear();
        hydratedIds.clear();
        locallyModified.clear();
        equipped.clear();
        echoPending = false;
    }

    // 装备实体与远端视觉均携带身份时必须一致，缺少标识时兼容原版装备
    public static boolean matches(ItemStack stack, String remoteId) {
        String id = EquipmentTracker.serverId(stack);

        return remoteId == null || remoteId.isBlank() || id.isBlank() || id.equals(remoteId);
    }

    // 同一标识始终复用原对象，保证渲染和物理引用同步
    final Piece piece(String id) {
        return pieces.computeIfAbsent(id, key -> new Piece(key, new SoilLayer()));
    }

    // 权威空层也要覆盖本地缓存，下一次物理推进前回显该状态
    public void hydrate(String id, SoilLayer soil) {
        if (id == null || id.isBlank() || soil == null) return;
        piece(id).soil().copyFrom(soil);
        hydratedIds.add(id);
        locallyModified.remove(id);
        echoPending = true;
        trim();
    }

    // 清理最久未访问条目，保护当前穿戴和未成功上报的修改
    final void trim() {
        Iterator<Piece> iterator;
        Piece piece;

        if (pieces.size() <= Const.CACHE_LIMIT) return;
        iterator = pieces.values().iterator();
        while (pieces.size() > Const.CACHE_LIMIT && iterator.hasNext()) {
            piece = iterator.next();
            if (equipped.containsValue(piece) || locallyModified.contains(piece.id())) continue;
            iterator.remove();
            hydratedIds.remove(piece.id());
        }
    }

    // 指令主动洗净也必须同步空层
    public void markEquippedModified() {
        for (Piece piece : equipped.values()) locallyModified.add(piece.id());
    }

    // 未收到权威数据且未在本地修改的干净装备不主动上传
    public SoilLayer upload(Piece piece) {
        if (piece == null) return null;
        if (!piece.soil().isEmpty()) locallyModified.add(piece.id());
        return hydratedIds.contains(piece.id()) || locallyModified.contains(piece.id()) ? piece.soil() : null;
    }

    // 成功发送后才解除待上传保护，保留后续洗净时发送空层的资格
    final void uploaded(String id) {
        if (locallyModified.remove(id)) hydratedIds.add(id);
    }

    // 直接定位已追踪实体，只在玩家近身范围发现新掉落物
    final List<PluginArmorMemory.WorldDropSnapshot> drops(Minecraft mc, List<PluginArmorMemory.SlotEntry> entries) {
        Set<Integer> tracked = pluginMemory.trackedDropIds();
        List<PluginArmorMemory.WorldDropSnapshot> result = new ArrayList<>();

        for (int id : tracked) {
            if (mc.level.getEntity(id) instanceof ItemEntity drop) addDrop(result, drop);
        }
        // 已知实体仍在且没有新的槽位变动时，跳过范围查询
        if (result.size() == tracked.size() && !pluginMemory.needsDropSearch(entries)) return result;
        for (ItemEntity drop : mc.level.getEntitiesOfClass(ItemEntity.class,
                mc.player.getBoundingBox().inflate(PluginArmorMemory.Const.SEARCH_RADIUS_IDLE))) {
            if (!tracked.contains(drop.getId()) && drop.distanceToSqr(mc.player) <= PluginArmorMemory.Const.SPAWN_RANGE_SQ) {
                addDrop(result, drop);
            }
        }
        return result;
    }

    // 将可识别装备的实体坐标换算为区块追踪快照
    private static void addDrop(List<PluginArmorMemory.WorldDropSnapshot> result, ItemEntity drop) {
        String signature = EquipmentTracker.canonicalSignature(drop.getItem());
        BlockPos pos;

        if (signature == null) return;
        pos = drop.blockPosition();
        // 方块坐标右移得到所在区块
        result.add(new PluginArmorMemory.WorldDropSnapshot(
            drop.getId(), signature, drop.getX(), drop.getY(), drop.getZ(), pos.getX() >> 4, pos.getZ() >> 4
        ));
    }
}
