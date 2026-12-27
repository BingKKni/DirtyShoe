package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory;
import java.util.ArrayList;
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

// 客户端装备缓存与单边模式掉落物定位，权威模式下仅按服务端视觉包渲染
public abstract class EquipmentCache {
    // 非活跃装备缓存容量常量
    private static final class Const {
        private static final int CACHE_LIMIT = 256; // 非活跃装备缓存淘汰上限

        private Const() {}
    }

    // 装备唯一标识与独立脏污层
    public record Piece(String id, SoilLayer soil) {}

    public final PluginArmorMemory pluginMemory = new PluginArmorMemory();
    final IdentityHashMap<ItemStack, Piece> equipped = new IdentityHashMap<>();
    private final Map<String, Piece> pieces = new LinkedHashMap<>(16, 0.75f, true);
    private Piece boots;
    private Piece leggings;
    boolean synced;

    // 首次进入服务端权威模式时清除单边模式的临时追踪记录
    public void serverMode() {
        if (!synced) {
            clear();
            synced = true;
        }
    }

    // 判断当前是否处于服务端权威渲染模式
    public boolean isServerMode() {
        return synced;
    }

    // 清空当前会话的装备追踪与视觉缓存
    public void clear() {
        pluginMemory.clearAll();
        pieces.clear();
        equipped.clear();
        boots = null;
        leggings = null;
        synced = false;
    }

    // 装备实体与远端视觉均携带身份时必须一致，缺少标识时兼容原版装备
    public static boolean matches(ItemStack stack, String remoteId) {
        String id = EquipmentTracker.serverId(stack);

        return remoteId == null || remoteId.isBlank() || id.isBlank() || id.equals(DirtyShoeCodec.normalizeArmorId(remoteId));
    }

    // 同一标识始终复用原对象，供渲染层按 ID 读取脏污层
    final Piece piece(String id) {
        Piece result;

        id = DirtyShoeCodec.normalizeArmorId(id);
        if (id == null) return null;
        result = pieces.computeIfAbsent(id, key -> new Piece(key, new SoilLayer()));

        trim();
        return result;
    }

    // 按服务端权威视觉包刷新缓存中的单件护甲脏污层
    public void applyRemoteArmor(String id, SoilLayer visual) {
        Piece current = piece(id);

        if (current != null) current.soil().copyVisualIfChanged(visual);
    }

    // 更换或卸下装备时先清除旧件的可视污渍，避免本地槽位包晚到时仍显示旧图
    final void applySelfArmor(SoilState soil, DirtyShoeProtocol.RemoteVisual visual) {
        boots = updateSlot(boots, visual.bootsId(), visual.bootsVisual());
        leggings = updateSlot(leggings, visual.leggingsId(), visual.leggingsVisual());
        soil.boots = boots == null ? null : boots.soil();
        soil.leggings = leggings == null ? null : leggings.soil();
    }

    // 空标识不创建缓存条目，同一护甲沿用已采样的底图
    private Piece updateSlot(Piece previous, String id, SoilLayer visual) {
        Piece current = piece(id);

        if (previous != null && previous != current) previous.soil().copyVisualIfChanged(null);
        if (current == null) return null;
        current.soil().copyVisualIfChanged(visual);
        return current;
    }

    // 淘汰最久未访问的非穿戴护甲缓存条目
    final void trim() {
        Iterator<Piece> iterator;
        Piece piece;

        if (pieces.size() <= Const.CACHE_LIMIT) return;
        iterator = pieces.values().iterator();
        while (pieces.size() > Const.CACHE_LIMIT && iterator.hasNext()) {
            piece = iterator.next();
            if (equipped.containsValue(piece)) continue;
            iterator.remove();
        }
    }

    // 单边模式下直接定位已追踪实体，仅在近身范围发现新掉落物
    final List<PluginArmorMemory.WorldDropSnapshot> drops(Minecraft mc, List<PluginArmorMemory.SlotEntry> entries) {
        Set<Integer> tracked = pluginMemory.trackedDropIds();
        List<PluginArmorMemory.WorldDropSnapshot> result = new ArrayList<>();

        for (int id : tracked) {
            if (mc.level.getEntity(id) instanceof ItemEntity drop) addDrop(result, drop);
        }
        // 已知实体仍在且没有新的槽位变动时跳过范围查询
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
        // 方块坐标右移换算为所在区块坐标
        result.add(new PluginArmorMemory.WorldDropSnapshot(
            drop.getId(), signature, drop.getX(), drop.getY(), drop.getZ(), pos.getX() >> 4, pos.getZ() >> 4
        ));
    }
}
