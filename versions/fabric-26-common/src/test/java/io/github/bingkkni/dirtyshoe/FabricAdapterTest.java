package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.client.EquipmentTracker;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证游戏注册表、网络载荷和护甲身份的一致性
class FabricAdapterTest {
    // 服务端字节码检查清单
    private static final class Const {
        private static final String[] SERVER_CLASSES = { // 需要隔离的公共入口与服务端类
            "/io/github/bingkkni/dirtyshoe/DirtyShoeMod.class",
            "/io/github/bingkkni/dirtyshoe/server/DirtyShoeServer.class",
            "/io/github/bingkkni/dirtyshoe/network/DirtyShoePayload.class",
            "/io/github/bingkkni/dirtyshoe/network/DirtyShoePayload$1.class"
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
            assertTrue(EquipmentTracker.matches(stack, "test-piece"));
            CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString("dirtyshoe_id", "test-piece"));
            assertEquals("test-piece", DirtyShoeServer.armorId(stack));
            assertEquals("test-piece", EquipmentTracker.serverId(stack.copy()));
            assertTrue(EquipmentTracker.matches(stack, "test-piece"));
            assertFalse(EquipmentTracker.matches(stack, "unrelated"));
        }
        for (ItemStack stack : List.of(chest, ItemStack.EMPTY)) {
            assertFalse(EquipmentTracker.eligible(stack));
            assertFalse(DirtyShoeServer.eligible(stack));
        }
    }

    // 注册表缓冲区往返须保留载荷并完整消费输入
    @Test
    void payloadCodecIsLosslessOnRegistryBuffer() {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        byte[] bytes = {4, 1, 0, -1, 23};
        DirtyShoePayload decoded;

        try {
            DirtyShoePayload.CODEC.encode(buf, new DirtyShoePayload(bytes));
            decoded = DirtyShoePayload.CODEC.decode(buf);
            assertArrayEquals(bytes, decoded.data());
            assertEquals("dirtyshoe:sync", decoded.type().id().toString());
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    // 已上传的脏装备在洗净后仍需上传空层
    @Test
    void uploadAllowsClearingPieceThatWasPreviouslyUploadedDirty() {
        EquipmentTracker tracker = new EquipmentTracker();
        EquipmentTracker.Piece piece = new EquipmentTracker.Piece("boot-clean-start", new SoilLayer());

        tracker.serverMode();
        assertNull(tracker.upload(piece));
        piece.soil().hit(0, SoilLayer.Const.DEFAULT_TINT_RGB, true);
        assertSame(piece.soil(), tracker.upload(piece));
        piece.soil().clear();
        assertSame(piece.soil(), tracker.upload(piece));
    }

    // 从测试类路径检查服务端字节码隔离
    @Test
    void commonEntrypointAndServerBytecodeHaveNoClientDependencies() throws Exception {
        String bytes;

        for (String path : Const.SERVER_CLASSES) {
            try (var in = getClass().getResourceAsStream(path)) {
                assertNotNull(in, "Missing class resource " + path);
                bytes = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                for (String forbidden : Const.FORBIDDEN_REFS) {
                    assertFalse(bytes.contains(forbidden), path + " references " + forbidden);
                }
            }
        }
    }
}
