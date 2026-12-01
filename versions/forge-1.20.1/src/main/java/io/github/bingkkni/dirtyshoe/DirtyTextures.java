package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.DyeableLeatherItem;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.ForgeHooksClient;
import java.util.*;

public final class DirtyTextures implements AutoCloseable {
    private final Map<ResourceLocation, NativeImage> images = new HashMap<>();
    private static final class PlayerRenderEntry {
        final Map<String, Generated> generated = new HashMap<>();
        final Map<String, String> preparedEquipment = new HashMap<>();
        ResourceLocation skinSource;
        Object sourceTexture;
        NativeImage skin;
        long skinVersion = Long.MIN_VALUE;
        SoilState soilSource;
    }
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private int serial;
    private final Map<ResourceLocation, RenderType> armorTypes = new HashMap<>();

    private static final class Generated {
        ResourceLocation id; DynamicTexture texture; long version = Long.MIN_VALUE; String owner; SoilLayer layer;
        Generated(ResourceLocation id, DynamicTexture texture) { this.id = id; this.texture = texture; }
    }

    private static int abgrToArgb(int abgr) {
        return (abgr & 0xff00ff00) | ((abgr & 0xff) << 16) | ((abgr >> 16) & 0xff);
    }
    private static int argbToAbgr(int argb) {
        return (argb & 0xff00ff00) | ((argb & 0xff) << 16) | ((argb >> 16) & 0xff);
    }

    public void prepare(SoilState state, EquipmentTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        Set<UUID> present = new HashSet<>();
        if (mc.level != null) for (var p : mc.level.players()) present.add(p.getUUID());
        for (UUID uuid : new ArrayList<>(players.keySet())) if (!present.contains(uuid)) removePlayer(uuid);
        PlayerRenderEntry entry = players.computeIfAbsent(mc.player.getUUID(), k -> new PlayerRenderEntry());
        prepareSkin(entry, mc.player.getSkinTextureLocation(), state);
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.FEET, EquipmentSlot.LEGS}) {
            ItemStack stack = mc.player.getItemBySlot(slot);
            EquipmentTracker.Piece piece = tracker.equipped(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil(); else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(entry, mc.player, stack, piece, slot);
        }
    }

    private void prepareSkin(PlayerRenderEntry entry, ResourceLocation id, SoilState state) {
        Minecraft mc = Minecraft.getInstance();
        Object texture = mc.getTextureManager().getTexture(id);
        if (!id.equals(entry.skinSource) || texture != entry.sourceTexture || entry.skin == null) {
            entry.skinSource = id; entry.sourceTexture = texture;
            if (entry.skin != null) entry.skin.close();
            entry.skin = null;
            try {
                if (texture instanceof DynamicTexture dynamic && dynamic.getPixels() != null) {
                    NativeImage original = dynamic.getPixels();
                    entry.skin = new NativeImage(original.getWidth(), original.getHeight(), true);
                    entry.skin.copyFrom(original);
                } else {
                    var res = mc.getResourceManager().getResource(id);
                    if (res.isPresent()) {
                        try (var in = res.get().open()) { entry.skin = NativeImage.read(in); }
                    } else if (texture instanceof net.minecraft.client.renderer.texture.HttpTexture http) {
                        entry.skin = downloadSkinFromCache(http);
                    }
                }
                entry.skinVersion = Long.MIN_VALUE;
            } catch (Exception ex) { DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id); }
        }
        if (entry.skin != null) {
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                state.inner.original[i] = sampleArgb(entry.skin, p.skinU(false), p.skinV(false), 64, 64);
                state.outer.original[i] = sampleArgb(entry.skin, p.skinU(true), p.skinV(true), 64, 64);
            }
            rebuildSkin(entry, state);
        }
    }

    private static NativeImage downloadSkinFromCache(net.minecraft.client.renderer.texture.HttpTexture http) {
        try {
            var access = (io.github.bingkkni.dirtyshoe.mixin.HttpTextureAccess) http;
            java.io.File file = access.dirtyshoe$cacheFile();
            if (file != null && file.isFile()) {
                try (var in = new java.io.FileInputStream(file)) { return access.dirtyshoe$processSkin(NativeImage.read(in)); }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void prepareEquipment(PlayerRenderEntry entry, LivingEntity entity, ItemStack stack, EquipmentTracker.Piece piece, EquipmentSlot slot) {
        if (!(stack.getItem() instanceof ArmorItem armor)) return;
        String baseName = armor.getMaterial().getName();
        String domain = "minecraft";
        String path = baseName;
        int colon = baseName.indexOf(':');
        if (colon >= 0) { domain = baseName.substring(0, colon); path = baseName.substring(colon + 1); }
        String defaultTex = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d.png", domain, path, slot == EquipmentSlot.LEGS ? 2 : 1);
        String resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaultTex, slot, null);
        int dye = stack.getItem() instanceof DyeableLeatherItem dyeable ? dyeable.getColor(stack) : 0xffffff;
        String signature = resolved + "/" + dye + "/" + slot + "/" + System.identityHashCode(piece.soil());
        if (signature.equals(entry.preparedEquipment.get(piece.id()))) return;
        entry.preparedEquipment.put(piece.id(), signature);
        Arrays.fill(piece.soil().original, 0);
        NativeImage image = image(new ResourceLocation(resolved));
        if (image != null) {
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                int pixel = sampleArgb(image, p.u(), 16 + p.v(), 64, 32);
                if ((pixel >>> 24) < 16) continue;
                int r = (pixel >> 16 & 255) * (dye >> 16 & 255) / 255;
                int g = (pixel >> 8 & 255) * (dye >> 8 & 255) / 255;
                int b = (pixel & 255) * (dye & 255) / 255;
                piece.soil().original[i] = pixel & 0xff000000 | r << 16 | g << 8 | b;
            }
        }
        piece.soil().version++;
    }

    private NativeImage image(ResourceLocation id) {
        if (images.containsKey(id)) return images.get(id);
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(id);
            if (res.isEmpty()) { images.put(id, null); return null; }
            try (var in = res.get().open()) {
                NativeImage value = NativeImage.read(in);
                images.put(id, value);
                return value;
            }
        } catch (Exception ex) { images.put(id, null); return null; }
    }

    private static int sampleArgb(NativeImage image, int x, int y, int width, int height) {
        int px = x * image.getWidth() / width, py = y * image.getHeight() / height;
        if (px < 0 || py < 0 || px >= image.getWidth() || py >= image.getHeight()) return 0;
        return abgrToArgb(image.getPixelRGBA(px, py));
    }

    private void rebuildSkin(PlayerRenderEntry entry, SoilState state) {
        long version = state.inner.version * 31 + state.outer.version;
        if (entry.skinVersion == version && entry.soilSource == state) return;
        Generated g = entry.generated.get("skin");
        if (g != null && (g.texture.getPixels().getWidth() != entry.skin.getWidth() || g.texture.getPixels().getHeight() != entry.skin.getHeight())) {
            Minecraft.getInstance().getTextureManager().release(g.id); entry.generated.remove("skin"); g = null;
        }
        if (g == null) g = make(entry, "skin", entry.skin.getWidth(), entry.skin.getHeight());
        NativeImage target = g.texture.getPixels(); target.copyFrom(entry.skin);
        for (int i = 0; i < LegPixel.COUNT; i++) {
            LegPixel p = LegPixel.ALL.get(i);
            blend(target, p.skinU(false), p.skinV(false), state.inner, i);
            blend(target, p.skinU(true), p.skinV(true), state.outer, i);
        }
        g.texture.upload(); entry.skinVersion = version; entry.soilSource = state;
    }

    private void blend(NativeImage image, int u, int v, SoilLayer layer, int i) {
        if (!layer.dirty(i) || !layer.exists(i)) return;
        int x0 = u * image.getWidth() / 64, x1 = (u + 1) * image.getWidth() / 64;
        int y0 = v * image.getHeight() / 64, y1 = (v + 1) * image.getHeight() / 64;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
            int original = abgrToArgb(image.getPixelRGBA(x, y));
            if ((original >>> 24) != 0) {
                int mixed = (original & 0xff000000) | SoilLayer.mix(original, layer.tint[i], layer.depth[i]);
                image.setPixelRGBA(x, y, argbToAbgr(mixed));
            }
        }
    }

    public ResourceLocation skin(AbstractClientPlayer player, ResourceLocation original) {
        Minecraft mc = Minecraft.getInstance();
        var engine = DirtyShoeClient.engine(); if (engine == null) return original;
        SoilState soil;
        if (player == mc.player) soil = engine.soil;
        else {
            var remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null) { removePlayer(player.getUUID()); return original; }
            soil = remote.soil;
        }
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareSkin(entry, original, soil);
        Generated g = entry.generated.get("skin");
        return g == null ? original : g.id;
    }

    private Generated make(PlayerRenderEntry entry, String key, int width, int height) {
        ResourceLocation id = new ResourceLocation("dirtyshoe", "generated/" + serial++);
        DynamicTexture texture = new DynamicTexture(new NativeImage(width, height, true));
        Minecraft.getInstance().getTextureManager().register(id, texture);
        Generated result = new Generated(id, texture); entry.generated.put(key, result); return result;
    }

    public void armor(LivingEntity entity, EquipmentSlot slot, HumanoidModel<?> model, PoseStack pose, MultiBufferSource buffers, int light) {
        Minecraft mc = Minecraft.getInstance();
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (slot != EquipmentSlot.FEET && slot != EquipmentSlot.LEGS) return;
        var engine = DirtyShoeClient.engine();
        if (engine == null) return;
        EquipmentTracker.Piece piece;
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.equipped(player.getItemBySlot(slot));
        } else {
            var remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null || !remote.soil.armorCheck) return;
            SoilLayer layer = slot == EquipmentSlot.FEET ? remote.soil.boots : remote.soil.leggings;
            String id = slot == EquipmentSlot.FEET ? remote.bootsId : remote.leggingsId;
            piece = layer == null || id == null ? null : new EquipmentTracker.Piece(id, layer);
        }
        if (piece == null) return;
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareEquipment(entry, entity, entity.getItemBySlot(slot), piece, slot);
        SoilLayer soil = piece.soil();
        if (soil.concentration() == 0) return;
        for (int leg = 0; leg < 2; leg++) {
            String key = slot.getName() + "/" + leg;
            Generated g = entry.generated.get(key);
            if (g == null) g = make(entry, key, 64, 32);
            long version = soil.version;
            if (g.version != version || !piece.id().equals(g.owner) || g.layer != soil) {
                NativeImage pixels = g.texture.getPixels();
                for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) pixels.setPixelRGBA(x, y, 0);
                for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                    LegPixel p = LegPixel.ALL.get(i);
                    if (soil.exists(i) && soil.dirty(i)) {
                        int argb = (Math.round(soil.depth[i] * 255) << 24) | soil.tint[i];
                        pixels.setPixelRGBA(p.u(), p.v() + 16, argbToAbgr(argb));
                    }
                }
                g.texture.upload(); g.version = version; g.owner = piece.id(); g.layer = soil;
            }
            ModelPart part = leg == 0 ? model.rightLeg : model.leftLeg;
            pose.pushPose();
            float oldX = part.xScale, oldY = part.yScale, oldZ = part.zScale;
            part.xScale *= 1.004f; part.zScale *= 1.004f; part.yScale *= 1.001f;
            VertexConsumer consumer = buffers.getBuffer(armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor));
            part.render(pose, consumer, light, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
            part.xScale = oldX; part.yScale = oldY; part.zScale = oldZ;
            pose.popPose();
        }
    }

    public void removePlayer(UUID uuid) {
        PlayerRenderEntry entry = players.remove(uuid);
        if (entry == null) return;
        for (Generated g : entry.generated.values()) {
            Minecraft.getInstance().getTextureManager().release(g.id); armorTypes.remove(g.id);
        }
        if (entry.skin != null) entry.skin.close();
    }
    @Override public void close() {
        for (UUID uuid : new ArrayList<>(players.keySet())) removePlayer(uuid);
        armorTypes.clear();
        for (NativeImage image : images.values()) if (image != null) image.close();
        images.clear();
    }
}
