package io.github.bingkkni.dirtyshoe;

import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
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
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

/** Runs against each target's actual Minecraft classes, not API stubs. */
class FabricAdapterTest {
    private static RegistryAccess registries;
    private static net.minecraft.core.HolderLookup.Provider componentRegistries;
    @BeforeAll static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        componentRegistries = registries;
        // 26.x defers vanilla default components until world registries are available.
        // Only the test bootstrap needs reflection to span this 1.21.11/26.x difference.
        try {
            Object initializers = BuiltInRegistries.class.getField("DATA_COMPONENT_INITIALIZERS").get(null);
            Class<?> vanilla = Class.forName("net.minecraft.data.registries.VanillaRegistries");
            java.lang.reflect.Method create;
            try { create = vanilla.getMethod("createLookup"); }
            catch (NoSuchMethodException ex) { create = vanilla.getMethod("createWorldLookup"); }
            componentRegistries = (net.minecraft.core.HolderLookup.Provider) create.invoke(null);
            var pending = (java.util.List<?>) initializers.getClass().getMethod("build", net.minecraft.core.HolderLookup.Provider.class).invoke(initializers, componentRegistries);
            var apply = Class.forName("net.minecraft.core.component.DataComponentInitializers$PendingComponents").getMethod("apply");
            for (Object entry : pending) apply.invoke(entry);
        } catch (NoSuchFieldException ignored) { /* 1.21.11 binds defaults during bootstrap. */ }
    }
    private static String signature(ItemStack stack) { return EquipmentTracker.canonicalSignature(stack, componentRegistries); }
    @Test void signatureIgnoresDurabilityIdCountAndNbtInsertionOrder() {
        var a = new ItemStack(Items.LEATHER_BOOTS);
        var b = a.copy(); b.setDamageValue(42); b.setCount(2);
        assertNotNull(signature(a)); assertEquals(signature(a), signature(b));
        CustomData.update(DataComponents.CUSTOM_DATA, b, tag -> tag.putString("dirtyshoe_id", "arbitrary-server-id"));
        assertEquals(signature(a), signature(b));
        var left = new CompoundTag(); left.putInt("z", 1); left.putString("a", "value");
        var right = new CompoundTag(); right.putString("a", "value"); right.putInt("z", 1); right.putString("dirtyshoe_id", "other");
        a.set(DataComponents.CUSTOM_DATA, CustomData.of(left)); b.set(DataComponents.CUSTOM_DATA, CustomData.of(right));
        assertEquals(signature(a), signature(b));
        assertEquals(signature(a), signature(a.copy()));
    }
    @Test void signatureIncludesItemNamesAndOtherVanillaComponents() {
        var a = new ItemStack(Items.LEATHER_BOOTS); var b = a.copy();
        b.set(DataComponents.CUSTOM_NAME, Component.literal("Unique boots"));
        assertNotEquals(signature(a), signature(b));
        assertNotEquals(signature(a), signature(new ItemStack(Items.IRON_BOOTS)));
        assertNull(signature(new ItemStack(Items.STICK)));
    }
    @Test void payloadCodecIsLosslessOnRegistryBuffer() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            byte[] bytes = new byte[]{4, 1, 0, -1, 23};
            DirtyShoePayload.CODEC.encode(buf, new DirtyShoePayload(bytes));
            var decoded = DirtyShoePayload.CODEC.decode(buf);
            assertArrayEquals(bytes, decoded.data()); assertEquals("dirtyshoe:sync", decoded.type().id().toString());
            assertEquals(0, buf.readableBytes());
        } finally { buf.release(); }
    }
    @Test void uploadAllowsClearingPieceThatWasPreviouslyUploadedDirty() {
        var tracker = new EquipmentTracker();
        tracker.serverMode();
        var piece = new EquipmentTracker.Piece("boot-clean-start", new io.github.bingkkni.dirtyshoe.core.SoilLayer());
        // Never upload an unhydrated clean piece before the server has had a chance to hydrate it.
        assertNull(tracker.upload(piece));
        // Once dirtied and uploaded, washing it back to empty in the same session must still upload the empty layer.
        piece.soil().hit(0, 0x171719, true);
        assertSame(piece.soil(), tracker.upload(piece));
        piece.soil().clear();
        assertSame(piece.soil(), tracker.upload(piece));
    }
    @Test void commonEntrypointAndServerBytecodeHaveNoClientDependencies() throws Exception {
        for (String name : new String[]{"DirtyShoeMod", "DirtyShoeServer", "DirtyShoePayload", "DirtyShoePayload$1"}) {
            try (var in = getClass().getResourceAsStream(name + ".class")) {
                assertNotNull(in);
                String bytes = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                for (String forbidden : new String[]{"net/minecraft/client/", "com/mojang/blaze3d/", "DirtyShoeClient", "DirtyShoeEngine", "DirtyTextures"})
                    assertFalse(bytes.contains(forbidden), name + " references " + forbidden);
            }
        }
    }
}
