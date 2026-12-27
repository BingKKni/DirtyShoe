package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import net.minecraft.nbt.CompoundTag;

// 原生护甲标识和插件持久化数据的客户端兼容读取
final class ArmorTags {
    // 物品身份键
    private static final class Const {
        private static final String ID = "dirtyshoe_id"; // 模组顶层标识
        private static final String PDC = "PublicBukkitValues"; // 插件持久化容器
        private static final String PLUGIN_ID = "dirtyshoe:id"; // 插件护甲标识

        private Const() {}
    }

    private ArmorTags() {}

    // 原生非空标识优先，缺失时仅接受插件字符串
    static String read(CompoundTag tag) {
        String id = EquipmentTracker.stringValue(tag, Const.ID);

        if (id.isEmpty() && tag.get(Const.PDC) instanceof CompoundTag values) {
            id = EquipmentTracker.stringValue(values, Const.PLUGIN_ID);
        }
        id = DirtyShoeCodec.normalizeArmorId(id);
        return id == null ? "" : id;
    }

    // 只修改参与签名的副本，保留其他插件数据
    static void strip(CompoundTag tag) {
        tag.remove(Const.ID);
        if (tag.get(Const.PDC) instanceof CompoundTag values && values.get(Const.PLUGIN_ID) != null) {
            values.remove(Const.PLUGIN_ID);
            if (values.isEmpty()) tag.remove(Const.PDC);
        }
    }
}
