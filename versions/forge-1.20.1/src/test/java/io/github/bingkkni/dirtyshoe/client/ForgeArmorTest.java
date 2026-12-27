package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

// 原版根标签下的插件护甲标识不能污染单边签名
final class ForgeArmorTest {
    // 读取标识时原生优先，签名时保留同一容器内的其他数据
    @Test
    void pluginIdentity() {
        String base;
        ItemStack boots;
        CompoundTag values = new CompoundTag();

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        boots = new ItemStack(Items.LEATHER_BOOTS);
        base = EquipmentTracker.canonicalSignature(boots);
        values.putString("dirtyshoe:id", "ABCDEFAB-1234-1234-1234-123456789010");
        boots.getOrCreateTag().put("PublicBukkitValues", values);
        assertEquals("abcdefab-1234-1234-1234-123456789010", EquipmentTracker.serverId(boots));
        assertEquals(base, EquipmentTracker.canonicalSignature(boots));
        boots.getOrCreateTag().putString("dirtyshoe_id", "abcdefab-1234-1234-1234-123456789011");
        assertEquals("abcdefab-1234-1234-1234-123456789011", EquipmentTracker.serverId(boots));
        assertEquals(base, EquipmentTracker.canonicalSignature(boots));
        values.putString("other:key", "retained");
        assertNotEquals(base, EquipmentTracker.canonicalSignature(boots));
    }
}
