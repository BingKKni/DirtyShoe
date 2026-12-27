package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.client.EquipmentTracker;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import io.github.bingkkni.dirtyshoe.server.GroundFactors;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证 1.21 与 26.x 共有的注册表、裸字节网络载荷、护甲身份与服务端字节码隔离
class FabricAdapterTest {
    // 服务端字节码检查清单
    private static final class Const {
        private static final String[] SERVER_CLASSES = { // 必须存在的公共入口与服务端类
            "/io/github/bingkkni/dirtyshoe/DirtyShoeMod.class",
            "/io/github/bingkkni/dirtyshoe/server/DirtyShoeServer.class",
            "/io/github/bingkkni/dirtyshoe/network/DirtyShoePayload.class",
            "/io/github/bingkkni/dirtyshoe/network/DirtyShoePayload$1.class"
        };
        private static final String[] OPTIONAL_SERVER_CLASSES = { // 按实现拆分可选存在的嵌套类
            "/io/github/bingkkni/dirtyshoe/network/DirtyShoePayload$2.class",
            "/io/github/bingkkni/dirtyshoe/server/DirtyShoeServer$MotionState.class"
        };
        private static final String[] FORBIDDEN_REFS = { // 服务端禁止引用的客户端符号
            "net/minecraft/client/",
            "com/mojang/blaze3d/",
            "DirtyShoeClient",
            "ClientRuntime",
            "DirtyShoeEngine",
            "DirtyTextures"
        };

        private Const() {}
    }

    private static RegistryAccess registries;
    private static HolderLookup.Provider componentRegistries;

    // 初始化各版本的原版注册表与默认物品组件
    @BeforeAll
    static void bootstrap() throws Exception {
        Object initializers;
        List<?> pending;
        Class<?> vanilla;
        Method create;
        Method apply;

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        componentRegistries = registries;
        try {
            initializers = BuiltInRegistries.class.getField("DATA_COMPONENT_INITIALIZERS").get(null);
            vanilla = Class.forName("net.minecraft.data.registries.VanillaRegistries");
            try {
                create = vanilla.getMethod("createLookup");
            } catch (NoSuchMethodException ex) {
                create = vanilla.getMethod("createWorldLookup");
            }
            componentRegistries = (HolderLookup.Provider) create.invoke(null);
            pending = (List<?>) initializers.getClass().getMethod("build", HolderLookup.Provider.class).invoke(initializers, componentRegistries);
            apply = Class.forName("net.minecraft.core.component.DataComponentInitializers$PendingComponents").getMethod("apply");
            for (Object entry : pending) apply.invoke(entry);
        } catch (NoSuchFieldException ignored) {}
    }

    // 用当前注册表编码规范装备签名
    private static String signature(ItemStack stack) {
        return EquipmentTracker.canonicalSignature(stack, componentRegistries);
    }

    // 耐久、数量、身份标签与键插入顺序不能改变签名
    @Test
    void signatureIgnoresDurabilityIdCountAndNbtInsertionOrder() {
        ItemStack a = new ItemStack(Items.LEATHER_BOOTS);
        ItemStack b = a.copy();
        CompoundTag left = new CompoundTag();
        CompoundTag right = new CompoundTag();

        b.setDamageValue(42);
        b.setCount(2);
        assertNotNull(signature(a));
        assertEquals(signature(a), signature(b));
        CustomData.update(DataComponents.CUSTOM_DATA, b, tag -> tag.putString("dirtyshoe_id", "arbitrary-server-id"));
        assertEquals(signature(a), signature(b));
        left.putInt("z", 1);
        left.putString("a", "value");
        right.putString("a", "value");
        right.putInt("z", 1);
        right.putString("dirtyshoe_id", "other");
        a.set(DataComponents.CUSTOM_DATA, CustomData.of(left));
        b.set(DataComponents.CUSTOM_DATA, CustomData.of(right));
        assertEquals(signature(a), signature(b));
        assertEquals(signature(a), signature(a.copy()));
    }

    // 真实注册表使用完整方块名，重载后重新应用默认材质规则
    @Test
    void groundFactorsRefresh() {
        DirtyShoeConfig config = new DirtyShoeConfig();
        GroundFactors factors = new GroundFactors(config);

        config.blocks.put("minecraft:sand", 0.0);
        config.blockDefaults.sand = 2.5;
        assertEquals(0.0, factors.factor(Blocks.SAND.defaultBlockState()));
        config.blocks.clear();
        factors.clear();
        assertEquals(2.5, factors.factor(Blocks.SAND.defaultBlockState()));
    }

    // 插件标识只用于身份绑定，其他插件字段仍然参与指纹
    @Test
    void bukkitArmorIdentityAndSignature() {
        ItemStack boots = new ItemStack(Items.LEATHER_BOOTS);
        String base = signature(boots);
        CompoundTag root = new CompoundTag();
        CompoundTag values = new CompoundTag();

        values.putString("dirtyshoe:id", "ABCDEFAB-1234-1234-1234-123456789010");
        root.put("PublicBukkitValues", values);
        boots.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        assertEquals("abcdefab-1234-1234-1234-123456789010", EquipmentTracker.serverId(boots));
        assertEquals(base, signature(boots));
        root.putString("dirtyshoe_id", "abcdefab-1234-1234-1234-123456789011");
        boots.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        assertEquals("abcdefab-1234-1234-1234-123456789011", EquipmentTracker.serverId(boots));
        assertEquals(base, signature(boots));
        root.putString("dirtyshoe_id", "");
        values.putString("other:key", "retained");
        boots.set(DataComponents.CUSTOM_DATA, CustomData.of(root));
        assertEquals("abcdefab-1234-1234-1234-123456789010", EquipmentTracker.serverId(boots));
        assertNotEquals(base, signature(boots));
        values.remove("dirtyshoe:id");
        assertEquals("abcdefab-1234-1234-1234-123456789010", EquipmentTracker.serverId(boots));
    }

    // 装备类型与自定义名称参与签名匹配
    @Test
    void signatureIncludesItemNamesAndOtherVanillaComponents() {
        ItemStack a = new ItemStack(Items.LEATHER_BOOTS);
        ItemStack b = a.copy();

        b.set(DataComponents.CUSTOM_NAME, Component.literal("Unique boots"));
        assertNotEquals(signature(a), signature(b));
        assertNotEquals(signature(a), signature(new ItemStack(Items.IRON_BOOTS)));
        assertNull(signature(new ItemStack(Items.STICK)));
    }

    // 双端只能追踪脚腿护甲，且必须从自定义组件读取同一标识
    @Test
    void armorEligibilityAndIdentityAgreeOnBothSides() {
        ItemStack boots = new ItemStack(Items.LEATHER_BOOTS);
        ItemStack leggings = new ItemStack(Items.IRON_LEGGINGS);
        ItemStack chest = new ItemStack(Items.IRON_CHESTPLATE);

        for (ItemStack stack : List.of(boots, leggings)) {
            assertTrue(EquipmentTracker.eligible(stack));
            assertTrue(DirtyShoeServer.eligible(stack));
            assertEquals("", DirtyShoeServer.armorId(stack));
            assertTrue(EquipmentTracker.matches(stack, "abcdefab-1234-1234-1234-123456789012"));
            CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString("dirtyshoe_id", "abcdefab-1234-1234-1234-123456789012"));
            assertEquals("abcdefab-1234-1234-1234-123456789012", DirtyShoeServer.armorId(stack));
            assertEquals("abcdefab-1234-1234-1234-123456789012", EquipmentTracker.serverId(stack.copy()));
            assertTrue(EquipmentTracker.matches(stack, "abcdefab-1234-1234-1234-123456789012"));
            assertFalse(EquipmentTracker.matches(stack, "abcdefab-1234-1234-1234-123456789013"));
        }
        for (ItemStack stack : List.of(chest, ItemStack.EMPTY)) {
            assertFalse(EquipmentTracker.eligible(stack));
            assertFalse(DirtyShoeServer.eligible(stack));
        }
    }

    // 注册表缓冲区往返须保持裸字节无长度前缀并完整消费输入
    @Test
    void payloadCodecIsLosslessRawBytesOnRegistryBuffer() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        byte[] bytes = {4, 1, 0, -1, 23};
        byte[] wire;
        DirtyShoePayload decoded;

        try {
            DirtyShoePayload.CODEC.encode(buf, new DirtyShoePayload(bytes));
            assertEquals(bytes.length, buf.readableBytes());
            wire = new byte[buf.readableBytes()];
            buf.getBytes(buf.readerIndex(), wire);
            assertArrayEquals(bytes, wire);
            decoded = DirtyShoePayload.CODEC.decode(buf);
            assertArrayEquals(bytes, decoded.data());
            assertEquals("dirtyshoe:sync", decoded.type().id().toString());
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    // 上行编解码器须按裸字节往返并拦截过短或触达上限的负载
    @Test
    void c2sCodecEnforcesLengthLimitAndRawBytes() {
        byte[] valid = {DirtyShoeProtocol.Opcode.CLIENT_HELLO, 0, 0, 0, 0, 2, 0};
        byte[] tooShort = {DirtyShoeProtocol.Opcode.CLIENT_HELLO};
        byte[] oversized = new byte[DirtyShoeProtocol.Const.MAX_C2S_BYTES];
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        DirtyShoePayload decoded;

        try {
            DirtyShoePayload.C2S_CODEC.encode(buf, new DirtyShoePayload(valid));
            assertEquals(valid.length, buf.readableBytes());
            decoded = DirtyShoePayload.C2S_CODEC.decode(buf);
            assertArrayEquals(valid, decoded.data());
            assertEquals(0, buf.readableBytes());

            buf.clear();
            buf.writeBytes(tooShort);
            assertThrows(RuntimeException.class, () -> DirtyShoePayload.C2S_CODEC.decode(buf));
            assertThrows(RuntimeException.class, () -> DirtyShoePayload.C2S_CODEC.encode(buf, new DirtyShoePayload(tooShort)));

            buf.clear();
            buf.writeBytes(oversized);
            assertThrows(RuntimeException.class, () -> DirtyShoePayload.C2S_CODEC.decode(buf));
            assertThrows(RuntimeException.class, () -> DirtyShoePayload.C2S_CODEC.encode(buf, new DirtyShoePayload(oversized)));
        } finally {
            buf.release();
        }
    }

    // 权威模式下护甲视觉缓存应正常切换模式并接受脏污写入与清空
    @Test
    void applyRemoteArmorSupportsServerModeUpdatesAndClearing() {
        EquipmentTracker tracker = new EquipmentTracker();
        SoilLayer dirty = new SoilLayer();

        assertFalse(tracker.isServerMode());
        tracker.serverMode();
        assertTrue(tracker.isServerMode());
        dirty.hit(0, SoilLayer.Const.DEFAULT_TINT_RGB, true);
        tracker.applyRemoteArmor(null, dirty);
        tracker.applyRemoteArmor(" ", dirty);
        tracker.applyRemoteArmor("abcdefab-1234-1234-1234-123456789014", dirty);
        tracker.applyRemoteArmor("abcdefab-1234-1234-1234-123456789014", null);
        tracker.clear();
        assertFalse(tracker.isServerMode());
    }

    // 从测试类路径扫描单类字节码确认无客户端引用
    private void assertNoClientRefs(String path, boolean required) throws Exception {
        String bytes;

        try (var in = getClass().getResourceAsStream(path)) {
            if (in == null) {
                if (required) assertNotNull(null, "Missing class resource " + path);
                return;
            }
            bytes = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            for (String forbidden : Const.FORBIDDEN_REFS) {
                assertFalse(bytes.contains(forbidden), path + " references " + forbidden);
            }
        }
    }

    // 从测试类路径检查服务端字节码隔离
    @Test
    void commonEntrypointAndServerBytecodeHaveNoClientDependencies() throws Exception {
        for (String path : Const.SERVER_CLASSES) assertNoClientRefs(path, true);
        for (String path : Const.OPTIONAL_SERVER_CLASSES) assertNoClientRefs(path, false);
    }
}
