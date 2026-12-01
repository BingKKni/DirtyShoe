package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.matrix.MatrixStack;
import com.mojang.blaze3d.vertex.IVertexBuilder;
import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.AbstractClientPlayerEntity;
import net.minecraft.client.renderer.IRenderTypeBuffer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.model.BipedModel;
import net.minecraft.client.renderer.model.ModelRenderer;
import net.minecraft.client.renderer.texture.DownloadingTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.NativeImage;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.entity.LivingEntity;
import net.minecraft.inventory.EquipmentSlotType;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.IDyeableArmorItem;
import net.minecraft.item.ItemStack;
import net.minecraft.resources.IResource;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.ForgeHooksClient;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.*;

public final class DirtyTextures implements AutoCloseable {
    private final Map<ResourceLocation, NativeImage> images = new HashMap<ResourceLocation, NativeImage>();
    private final Map<String, Generated> generated = new HashMap<String, Generated>();
    private final Map<String, String> preparedEquipment = new HashMap<String, String>();
    private ResourceLocation skinSource;
    private Object sourceTexture;
    private NativeImage skin;
    private long skinVersion = Long.MIN_VALUE;
    private static int serial;
    private boolean remoteEntry;
    private EquipmentTracker.Piece visualBoots, visualLeggings;
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<UUID, PlayerRenderEntry>();
    private static final class PlayerRenderEntry {
        final DirtyTextures textures = new DirtyTextures();
        final SoilState soil = new SoilState(0);
        DirtyShoeProtocol.RemoteVisual visual;
        PlayerRenderEntry() { textures.remoteEntry = true; }
    }
    public void removePlayer(UUID id) { PlayerRenderEntry e = players.remove(id); if (e != null) e.textures.close(); }
    public void clearPlayers() { for (PlayerRenderEntry e : players.values()) e.textures.close(); players.clear(); }
    public void prunePlayers() { for (UUID id : new ArrayList<UUID>(players.keySet())) if (!ClientPlatform.present(id)) removePlayer(id); }
    private DirtyTextures remoteFor(AbstractClientPlayerEntity player) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        DirtyShoeProtocol.RemoteVisual visual = engine == null ? null : engine.session.remoteVisuals.get(player.getUUID());
        if (visual == null) { removePlayer(player.getUUID()); return null; }
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), id -> new PlayerRenderEntry());
        if (entry.visual != visual) {
            entry.visual = visual;
            entry.soil.inner.copyFrom(visual.innerVisual); entry.soil.outer.copyFrom(visual.outerVisual);
            entry.soil.armorCheck = visual.armorCheck;
            entry.textures.preparedEquipment.clear();
            for (Generated g : entry.textures.generated.values()) g.version = Long.MIN_VALUE;
            entry.textures.visualBoots = visual.bootsVisual == null ? null : new EquipmentTracker.Piece(visual.bootsId, visual.bootsVisual);
            entry.textures.visualLeggings = visual.leggingsVisual == null ? null : new EquipmentTracker.Piece(visual.leggingsId, visual.leggingsVisual);
        }
        entry.textures.preparePlayer(player, entry.soil, engine.equipment);
        return entry.textures;
    }
    private final Map<ResourceLocation, RenderType> armorTypes = new HashMap<ResourceLocation, RenderType>();

    private static final class Generated {
        final ResourceLocation id;
        final DynamicTexture texture;
        long version = Long.MIN_VALUE;
        String owner;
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
        if (mc.player != null) preparePlayer(mc.player, state, tracker);
    }

    private void preparePlayer(AbstractClientPlayerEntity player, SoilState state, EquipmentTracker tracker) {
        Minecraft mc = Minecraft.getInstance();
        ResourceLocation id = player.getSkinTextureLocation();
        Object texture = mc.getTextureManager().getTexture(id);
        if (!id.equals(skinSource) || texture != sourceTexture || skin == null) {
            skinSource = id; sourceTexture = texture;
            if (skin != null) skin.close();
            skin = null;
            try {
                if (texture instanceof DynamicTexture && ((DynamicTexture) texture).getPixels() != null) {
                    NativeImage original = ((DynamicTexture) texture).getPixels();
                    skin = new NativeImage(original.getWidth(), original.getHeight(), true);
                    skin.copyFrom(original);
                } else if (texture instanceof DownloadingTexture) {
                    skin = readCachedSkin((DownloadingTexture) texture);
                }
                if (skin == null && mc.getResourceManager().hasResource(id)) {
                    try (IResource res = mc.getResourceManager().getResource(id); InputStream in = res.getInputStream()) {
                        skin = NativeImage.read(in);
                    }
                }
                if (skin != null) {
                    for (int i = 0; i < LegPixel.COUNT; i++) {
                        LegPixel p = LegPixel.ALL.get(i);
                        state.inner.original[i] = sampleArgb(skin, p.skinU(false), p.skinV(false), 64, 64);
                        state.outer.original[i] = sampleArgb(skin, p.skinU(true), p.skinV(true), 64, 64);
                    }
                    skinVersion = Long.MIN_VALUE;
                }
            } catch (Exception ex) { DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id); }
        }
        EquipmentSlotType[] slots = new EquipmentSlotType[]{EquipmentSlotType.FEET, EquipmentSlotType.LEGS};
        for (EquipmentSlotType slot : slots) {
            ItemStack stack = player.getItemBySlot(slot);
            EquipmentTracker.Piece piece = remoteEntry ? (slot == EquipmentSlotType.FEET ? visualBoots : visualLeggings) : tracker.equipped(stack);
            if (slot == EquipmentSlotType.FEET) state.boots = piece == null ? null : piece.soil(); else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(player, stack, piece, slot);
        }
        if (skin != null) rebuildSkin(state);
    }

    private static NativeImage readCachedSkin(DownloadingTexture http) {
        try {
            for (Field f : DownloadingTexture.class.getDeclaredFields()) {
                if (f.getType() == File.class) {
                    f.setAccessible(true);
                    File file = (File) f.get(http);
                    if (file != null && file.isFile()) {
                        try (InputStream in = new FileInputStream(file)) { return NativeImage.read(in); }
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void prepareEquipment(LivingEntity entity, ItemStack stack, EquipmentTracker.Piece piece, EquipmentSlotType slot) {
        if (!(stack.getItem() instanceof ArmorItem)) return;
        ArmorItem armor = (ArmorItem) stack.getItem();
        String baseName = armor.getMaterial().getName();
        String domain = "minecraft";
        String path = baseName;
        int colon = baseName.indexOf(':');
        if (colon >= 0) { domain = baseName.substring(0, colon); path = baseName.substring(colon + 1); }
        String defaultTex = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d.png", domain, path, slot == EquipmentSlotType.LEGS ? 2 : 1);
        String resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaultTex, slot, null);
        int dye = stack.getItem() instanceof IDyeableArmorItem ? ((IDyeableArmorItem) stack.getItem()).getColor(stack) : 0xffffff;
        String signature = resolved + "/" + dye + "/" + slot;
        if (signature.equals(preparedEquipment.get(piece.id()))) return;
        preparedEquipment.put(piece.id(), signature);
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
        try (IResource res = Minecraft.getInstance().getResourceManager().getResource(id); InputStream in = res.getInputStream()) {
            NativeImage value = NativeImage.read(in);
            images.put(id, value);
            return value;
        } catch (Exception ex) { images.put(id, null); return null; }
    }

    private static int sampleArgb(NativeImage image, int x, int y, int width, int height) {
        int px = x * image.getWidth() / width, py = y * image.getHeight() / height;
        if (px < 0 || py < 0 || px >= image.getWidth() || py >= image.getHeight()) return 0;
        return abgrToArgb(image.getPixelRGBA(px, py));
    }

    private void rebuildSkin(SoilState state) {
        long version = state.inner.version * 31 + state.outer.version;
        if (skinVersion == version) return;
        Generated g = generated.get("skin");
        if (g != null && (g.texture.getPixels().getWidth() != skin.getWidth() || g.texture.getPixels().getHeight() != skin.getHeight())) {
            Minecraft.getInstance().getTextureManager().release(g.id); generated.remove("skin"); g = null;
        }
        if (g == null) g = make("skin", skin.getWidth(), skin.getHeight());
        NativeImage target = g.texture.getPixels(); target.copyFrom(skin);
        for (int i = 0; i < LegPixel.COUNT; i++) {
            LegPixel p = LegPixel.ALL.get(i);
            blend(target, p.skinU(false), p.skinV(false), state.inner, i);
            blend(target, p.skinU(true), p.skinV(true), state.outer, i);
        }
        g.texture.upload(); skinVersion = version;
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

    public ResourceLocation skin(AbstractClientPlayerEntity player, ResourceLocation original) {
        Minecraft mc = Minecraft.getInstance();
        if (!remoteEntry && player != mc.player) {
            DirtyTextures remote = remoteFor(player);
            Generated g = remote == null ? null : remote.generated.get("skin");
            return g == null ? original : g.id;
        }
        Generated g = generated.get("skin");
        return g == null ? original : g.id;
    }

    private Generated make(String key, int width, int height) {
        ResourceLocation id = new ResourceLocation("dirtyshoe", "generated/" + serial++);
        DynamicTexture texture = new DynamicTexture(new NativeImage(width, height, true));
        Minecraft.getInstance().getTextureManager().register(id, texture);
        Generated result = new Generated(id, texture); generated.put(key, result); return result;
    }

    public void armor(LivingEntity entity, EquipmentSlotType slot, BipedModel<?> model, MatrixStack pose, IRenderTypeBuffer buffers, int light) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !(entity instanceof AbstractClientPlayerEntity)) return;
        if (!remoteEntry && entity != mc.player) {
            DirtyTextures remote = remoteFor((AbstractClientPlayerEntity) entity);
            if (remote != null) remote.armor(entity, slot, model, pose, buffers, light);
            return;
        }
        if (slot != EquipmentSlotType.FEET && slot != EquipmentSlotType.LEGS) return;
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return;
        EquipmentTracker.Piece piece = remoteEntry ? (slot == EquipmentSlotType.FEET ? visualBoots : visualLeggings) : engine.equipment.equipped(entity.getItemBySlot(slot));
        if (piece == null) return;
        SoilLayer soil = piece.soil();
        if (soil.concentration() == 0) return;
        for (int leg = 0; leg < 2; leg++) {
            String key = slot.getName() + "/" + leg;
            Generated g = generated.get(key);
            if (g == null) g = make(key, 64, 32);
            long version = soil.version;
            if (g.version != version || !piece.id().equals(g.owner)) {
                NativeImage pixels = g.texture.getPixels();
                for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) pixels.setPixelRGBA(x, y, 0);
                for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                    LegPixel p = LegPixel.ALL.get(i);
                    if (soil.exists(i) && soil.dirty(i)) {
                        int argb = (Math.round(soil.depth[i] * 255) << 24) | soil.tint[i];
                        pixels.setPixelRGBA(p.u(), p.v() + 16, argbToAbgr(argb));
                    }
                }
                g.texture.upload(); g.version = version; g.owner = piece.id();
            }
            ModelRenderer part = leg == 0 ? model.rightLeg : model.leftLeg;
            pose.pushPose();
            pose.translate(part.x / 16.0f, part.y / 16.0f, part.z / 16.0f);
            pose.scale(1.004f, 1.001f, 1.004f);
            pose.translate(-part.x / 16.0f, -part.y / 16.0f, -part.z / 16.0f);
            IVertexBuilder consumer = buffers.getBuffer(armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor));
            part.render(pose, consumer, light, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
            pose.popPose();
        }
    }

    @Override public void close() {
        clearPlayers();
        for (Generated g : generated.values()) Minecraft.getInstance().getTextureManager().release(g.id);
        generated.clear(); armorTypes.clear();
        for (NativeImage image : images.values()) if (image != null) image.close();
        images.clear(); preparedEquipment.clear();
        if (skin != null) { skin.close(); skin = null; }
        skinSource = null; sourceTexture = null; skinVersion = Long.MIN_VALUE;
    }
}
