package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.matrix.MatrixStack;
import com.mojang.blaze3d.vertex.IVertexBuilder;
import io.github.bingkkni.dirtyshoe.core.*;
import io.github.bingkkni.dirtyshoe.mixin.DownloadingTextureAccess;
import io.github.bingkkni.dirtyshoe.mixin.DownloadingTextureInvoker;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.CompletableFuture;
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

public final class DirtyTextures implements AutoCloseable {
    private static final EquipmentSlotType[] ARMOR_SLOTS = {EquipmentSlotType.FEET, EquipmentSlotType.LEGS};
    private static int serial;

    private final Map<ResourceLocation, NativeImage> images = new HashMap<ResourceLocation, NativeImage>();
    private final Map<ResourceLocation, RenderType> armorTypes = new HashMap<ResourceLocation, RenderType>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<UUID, PlayerRenderEntry>();

    private static final class PlayerRenderEntry {
        final Map<String, Generated> generated = new HashMap<String, Generated>();
        final Map<String, String> preparedEquipment = new HashMap<String, String>();
        ResourceLocation skinSource;
        Object sourceTexture;
        boolean skinPendingDownload;
        NativeImage skin;
        long skinVersion = Long.MIN_VALUE;
        SoilState soilSource;
        SoilState sampledSoil;

        final SoilState remoteSoil = new SoilState(0);
        DirtyShoeProtocol.RemoteVisual visual;
        EquipmentTracker.Piece visualBoots, visualLeggings;
    }

    private static final class Generated {
        final ResourceLocation id;
        final DynamicTexture texture;
        long version = Long.MIN_VALUE;
        String owner;
        SoilLayer layer;
        Generated(ResourceLocation id, DynamicTexture texture) { this.id = id; this.texture = texture; }
    }

    private static int abgrToArgb(int abgr) {
        return (abgr & 0xff00ff00) | ((abgr & 0xff) << 16) | ((abgr >> 16) & 0xff);
    }

    private static int argbToAbgr(int argb) {
        return (argb & 0xff00ff00) | ((argb & 0xff) << 16) | ((argb >> 16) & 0xff);
    }

    private void releaseGenerated(Generated g) {
        if (g == null) return;
        Minecraft.getInstance().getTextureManager().release(g.id);
        g.texture.close();
        armorTypes.remove(g.id);
    }

    private PlayerRenderEntry entryFor(UUID id) {
        PlayerRenderEntry entry = players.get(id);
        if (entry == null) {
            entry = new PlayerRenderEntry();
            players.put(id, entry);
        }
        return entry;
    }

    public void removePlayer(UUID id) {
        PlayerRenderEntry entry = players.remove(id);
        if (entry == null) return;
        for (Generated g : entry.generated.values()) releaseGenerated(g);
        entry.generated.clear();
        entry.preparedEquipment.clear();
        if (entry.skin != null) { entry.skin.close(); entry.skin = null; }
        entry.skinSource = null;
        entry.sourceTexture = null;
        entry.skinPendingDownload = false;
        entry.skinVersion = Long.MIN_VALUE;
        entry.soilSource = null;
        entry.sampledSoil = null;
    }

    public void clearPlayers() {
        Minecraft mc = Minecraft.getInstance();
        UUID selfId = mc.player == null ? null : mc.player.getUUID();
        for (UUID id : new ArrayList<UUID>(players.keySet())) {
            if (!id.equals(selfId)) removePlayer(id);
        }
    }

    public void prunePlayers() {
        for (UUID id : new ArrayList<UUID>(players.keySet())) {
            if (!ClientPlatform.present(id)) removePlayer(id);
        }
    }

    private static EquipmentTracker.Piece updateRemotePiece(EquipmentTracker.Piece current, String newId, SoilLayer incomingVisual) {
        if (newId == null || incomingVisual == null) return null;
        if (current != null && newId.equals(current.id())) {
            current.soil().copyVisualIfChanged(incomingVisual);
            return current;
        }
        SoilLayer layer = new SoilLayer();
        layer.copyVisualIfChanged(incomingVisual);
        return new EquipmentTracker.Piece(newId, layer);
    }

    private PlayerRenderEntry syncRemoteEntry(AbstractClientPlayerEntity player) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        DirtyShoeProtocol.RemoteVisual visual = engine == null ? null : engine.session.remoteVisuals.get(player.getUUID());
        if (visual == null) {
            removePlayer(player.getUUID());
            return null;
        }
        PlayerRenderEntry entry = entryFor(player.getUUID());
        if (entry.visual != visual) {
            entry.visual = visual;
            entry.remoteSoil.armorCheck = visual.armorCheck;
            entry.remoteSoil.inner.copyVisualIfChanged(visual.innerVisual);
            entry.remoteSoil.outer.copyVisualIfChanged(visual.outerVisual);
            entry.visualBoots = updateRemotePiece(entry.visualBoots, visual.bootsId, visual.bootsVisual);
            entry.visualLeggings = updateRemotePiece(entry.visualLeggings, visual.leggingsId, visual.leggingsVisual);
            entry.remoteSoil.boots = entry.visualBoots == null ? null : entry.visualBoots.soil();
            entry.remoteSoil.leggings = entry.visualLeggings == null ? null : entry.visualLeggings.soil();
        }
        return entry;
    }

    private static boolean readingOriginalSkin;

    public static boolean isReadingOriginalSkin() { return readingOriginalSkin; }

    public static ResourceLocation originalSkinLocation(AbstractClientPlayerEntity player) {
        boolean prev = readingOriginalSkin;
        readingOriginalSkin = true;
        try { return player.getSkinTextureLocation(); }
        finally { readingOriginalSkin = prev; }
    }

    public void prepare(SoilState state, EquipmentTracker tracker) { prepare(state, tracker, true); }
    public void prepare(SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        PlayerRenderEntry entry = entryFor(mc.player.getUUID());
        prepareSkin(entry, originalSkinLocation(mc.player), state, rebuild);
        for (EquipmentSlotType slot : ARMOR_SLOTS) {
            ItemStack stack = mc.player.getItemBySlot(slot);
            EquipmentTracker.Piece piece = tracker.equipped(stack);
            if (slot == EquipmentSlotType.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(entry, mc.player, stack, piece, slot);
        }
    }

    public boolean hasLocalSkin() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return false;
        PlayerRenderEntry entry = players.get(mc.player.getUUID());
        return entry != null && entry.generated.containsKey("skin");
    }

    public void rebuildLocalSkin(SoilState state) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        PlayerRenderEntry entry = players.get(mc.player.getUUID());
        if (entry == null || entry.skin == null) return;
        if (!state.inner.hasVisibleSoil() && !state.outer.hasVisibleSoil() && !entry.generated.containsKey("skin")) return;
        rebuildSkin(entry, state);
    }

    private void prepareSkin(PlayerRenderEntry entry, ResourceLocation id, SoilState state, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        Object texture = mc.getTextureManager().getTexture(id);
        boolean sourceChanged = !id.equals(entry.skinSource) || texture != entry.sourceTexture;
        if (sourceChanged || entry.skinPendingDownload) {
            if (sourceChanged) {
                entry.skinSource = id;
                entry.sourceTexture = texture;
                entry.sampledSoil = null;
                entry.skinPendingDownload = false;
                if (entry.skin != null) { entry.skin.close(); entry.skin = null; }
                entry.skinVersion = Long.MIN_VALUE;
            }
            try {
                if (texture instanceof DownloadingTexture) {
                    DownloadingTextureAccess access = (DownloadingTextureAccess) texture;
                    CompletableFuture<?> future = access.dirtyshoe$future();
                    if (future != null && !future.isDone()) {
                        entry.skinPendingDownload = true;
                    } else {
                        entry.skinPendingDownload = false;
                        entry.skin = readDownloadedSkin(access);
                    }
                } else if (texture instanceof DynamicTexture && ((DynamicTexture) texture).getPixels() != null) {
                    NativeImage original = ((DynamicTexture) texture).getPixels();
                    NativeImage copy = new NativeImage(original.getWidth(), original.getHeight(), true);
                    copy.copyFrom(original);
                    entry.skin = normalizeSkinAspect(copy);
                }
                if (entry.skin == null && !entry.skinPendingDownload && mc.getResourceManager().hasResource(id)) {
                    try (IResource res = mc.getResourceManager().getResource(id); InputStream in = res.getInputStream()) {
                        entry.skin = normalizeSkinAspect(NativeImage.read(in));
                    }
                }
            } catch (Exception ex) {
                entry.skinPendingDownload = false;
                DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id);
            }
        }
        if (entry.skin != null) {
            if (entry.sampledSoil != state) {
                for (int i = 0; i < LegPixel.COUNT; i++) {
                    LegPixel p = LegPixel.ALL.get(i);
                    state.inner.original[i] = sampleArgb(entry.skin, p.skinU(false), p.skinV(false), 64, 64);
                    state.outer.original[i] = sampleArgb(entry.skin, p.skinU(true), p.skinV(true), 64, 64);
                }
                entry.sampledSoil = state;
            }
            if (rebuild) rebuildSkin(entry, state);
        }
    }

    private static NativeImage readDownloadedSkin(DownloadingTextureAccess access) {
        try {
            File file = access.dirtyshoe$file();
            if (file == null || !file.isFile()) return null;
            NativeImage raw;
            try (InputStream in = new FileInputStream(file)) {
                raw = NativeImage.read(in);
            }
            if (raw == null) return null;
            if (access.dirtyshoe$isLegacySkin() && raw.getWidth() == 64 && (raw.getHeight() == 32 || raw.getHeight() == 64)) {
                return DownloadingTextureInvoker.dirtyshoe$processLegacySkin(raw);
            }
            return normalizeSkinAspect(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static NativeImage normalizeSkinAspect(NativeImage raw) {
        if (raw == null) return null;
        int w = raw.getWidth(), h = raw.getHeight();
        if (w != h * 2) return raw;
        if (w == 64 && h == 32) {
            return DownloadingTextureInvoker.dirtyshoe$processLegacySkin(raw);
        }
        NativeImage squared = new NativeImage(w, w, true);
        try {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    squared.setPixelRGBA(x, y, raw.getPixelRGBA(x, y));
                }
            }
            squared.fillRect(0, h, w, h, 0);
            if (h % 32 == 0) {
                int s = h / 32;
                squared.copyRect(4 * s, 16 * s, 16 * s, 32 * s, 4 * s, 4 * s, true, false);
                squared.copyRect(8 * s, 16 * s, 16 * s, 32 * s, 4 * s, 4 * s, true, false);
                squared.copyRect(0 * s, 20 * s, 24 * s, 32 * s, 4 * s, 12 * s, true, false);
                squared.copyRect(4 * s, 20 * s, 16 * s, 32 * s, 4 * s, 12 * s, true, false);
                squared.copyRect(8 * s, 20 * s, 8 * s, 32 * s, 4 * s, 12 * s, true, false);
                squared.copyRect(12 * s, 20 * s, 16 * s, 32 * s, 4 * s, 12 * s, true, false);
                squared.copyRect(44 * s, 16 * s, -8 * s, 32 * s, 4 * s, 4 * s, true, false);
                squared.copyRect(48 * s, 16 * s, -8 * s, 32 * s, 4 * s, 4 * s, true, false);
                squared.copyRect(40 * s, 20 * s, 0 * s, 32 * s, 4 * s, 12 * s, true, false);
                squared.copyRect(44 * s, 20 * s, -8 * s, 32 * s, 4 * s, 12 * s, true, false);
                squared.copyRect(48 * s, 20 * s, -16 * s, 32 * s, 4 * s, 12 * s, true, false);
                squared.copyRect(52 * s, 20 * s, -8 * s, 32 * s, 4 * s, 12 * s, true, false);
            }
            return squared;
        } catch (RuntimeException ex) {
            squared.close();
            throw ex;
        } finally {
            raw.close();
        }
    }

    private void prepareEquipment(PlayerRenderEntry entry, LivingEntity entity, ItemStack stack,
                                  EquipmentTracker.Piece piece, EquipmentSlotType slot) {
        if (!(stack.getItem() instanceof ArmorItem)) return;
        ArmorItem armor = (ArmorItem) stack.getItem();
        String baseName = armor.getMaterial().getName();
        String domain = "minecraft";
        String path = baseName;
        int colon = baseName.indexOf(':');
        if (colon >= 0) { domain = baseName.substring(0, colon); path = baseName.substring(colon + 1); }
        int layerIdx = slot == EquipmentSlotType.LEGS ? 2 : 1;
        String defaultTex = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d.png", domain, path, layerIdx);
        String resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaultTex, slot, null);
        boolean dyeable = armor instanceof IDyeableArmorItem;
        int dye = dyeable ? ((IDyeableArmorItem) armor).getColor(stack) : 0xffffff;
        String resolvedOverlay = null;
        if (dyeable) {
            String defaultOverlay = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d_overlay.png", domain, path, layerIdx);
            resolvedOverlay = ForgeHooksClient.getArmorTexture(entity, stack, defaultOverlay, slot, "overlay");
        }
        String signature = resolved + "/" + (resolvedOverlay == null ? "" : resolvedOverlay) + "/"
            + dye + "/" + slot + "/" + System.identityHashCode(piece.soil());
        if (signature.equals(entry.preparedEquipment.get(piece.id()))) return;
        entry.preparedEquipment.put(piece.id(), signature);

        NativeImage image = image(new ResourceLocation(resolved));
        if (image == null) {
            Arrays.fill(piece.soil().original, 0xffb6a58d);
        } else {
            Arrays.fill(piece.soil().original, 0);
            NativeImage overlayImage = resolvedOverlay == null ? null : image(new ResourceLocation(resolvedOverlay));
            int dyeR = (dye >> 16) & 255, dyeG = (dye >> 8) & 255, dyeB = dye & 255;
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                int base = sampleArgb(image, p.armorU(), 16 + p.v(), 64, 32);
                int ba = base >>> 24;
                int br = ((base >> 16) & 255) * dyeR / 255;
                int bg = ((base >> 8) & 255) * dyeG / 255;
                int bb = (base & 255) * dyeB / 255;
                if (overlayImage != null) {
                    int over = sampleArgb(overlayImage, p.armorU(), 16 + p.v(), 64, 32);
                    int oa = over >>> 24;
                    if (oa > 0) {
                        if (ba < 16) {
                            ba = oa;
                            br = (over >> 16) & 255;
                            bg = (over >> 8) & 255;
                            bb = over & 255;
                        } else {
                            int mixed = SoilLayer.mix((br << 16) | (bg << 8) | bb, over & 0xffffff, oa / 255.0f);
                            ba = Math.max(ba, oa);
                            br = (mixed >> 16) & 255;
                            bg = (mixed >> 8) & 255;
                            bb = mixed & 255;
                        }
                    }
                }
                if (ba >= 16) {
                    piece.soil().original[i] = (ba << 24) | (br << 16) | (bg << 8) | bb;
                }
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
        } catch (Exception ex) {
            images.put(id, null);
            return null;
        }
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
        if (g != null && (g.texture.getPixels().getWidth() != entry.skin.getWidth()
                || g.texture.getPixels().getHeight() != entry.skin.getHeight())) {
            releaseGenerated(g);
            entry.generated.remove("skin");
            g = null;
        }
        if (g == null) g = make(entry, "skin", entry.skin.getWidth(), entry.skin.getHeight());
        NativeImage target = g.texture.getPixels();
        target.copyFrom(entry.skin);
        for (int i = 0; i < LegPixel.COUNT; i++) {
            LegPixel p = LegPixel.ALL.get(i);
            blend(target, p.skinU(false), p.skinV(false), state.inner, i);
            blend(target, p.skinU(true), p.skinV(true), state.outer, i);
        }
        g.texture.upload();
        entry.skinVersion = version;
        entry.soilSource = state;
    }

    private static void blend(NativeImage image, int u, int v, SoilLayer layer, int i) {
        if (!layer.dirty(i) || !layer.exists(i)) return;
        int x0 = u * image.getWidth() / 64, x1 = (u + 1) * image.getWidth() / 64;
        int y0 = v * image.getHeight() / 64, y1 = (v + 1) * image.getHeight() / 64;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int original = abgrToArgb(image.getPixelRGBA(x, y));
                if ((original >>> 24) != 0) {
                    int mixed = (original & 0xff000000) | SoilLayer.mix(original, layer.tint[i], layer.depth[i]);
                    image.setPixelRGBA(x, y, argbToAbgr(mixed));
                }
            }
        }
    }

    public ResourceLocation skin(AbstractClientPlayerEntity player, ResourceLocation original) {
        if (original == null || readingOriginalSkin || "dirtyshoe".equals(original.getNamespace())) return original;
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) return original;
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return original;
        PlayerRenderEntry entry;
        SoilState soil;
        if (player == mc.player) {
            soil = engine.soil;
            boolean hasDirt = soil.inner.hasVisibleSoil() || soil.outer.hasVisibleSoil();
            entry = entryFor(player.getUUID());
            prepareSkin(entry, original, soil, hasDirt);
        } else {
            entry = syncRemoteEntry(player);
            if (entry == null) return original;
            soil = entry.remoteSoil;
            boolean hasDirt = soil.inner.hasVisibleSoil() || soil.outer.hasVisibleSoil();
            if (!hasDirt) return original;
            prepareSkin(entry, original, soil, true);
        }
        if (!soil.inner.hasVisibleSoil() && !soil.outer.hasVisibleSoil()) return original;
        Generated g = entry.generated.get("skin");
        return g == null ? original : g.id;
    }

    private static Generated make(PlayerRenderEntry entry, String key, int width, int height) {
        ResourceLocation id = new ResourceLocation("dirtyshoe", "generated/" + serial++);
        DynamicTexture texture = new DynamicTexture(new NativeImage(width, height, true));
        Minecraft.getInstance().getTextureManager().register(id, texture);
        Generated result = new Generated(id, texture);
        entry.generated.put(key, result);
        return result;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public void armor(LivingEntity entity, EquipmentSlotType slot, BipedModel<?> model,
                      MatrixStack pose, IRenderTypeBuffer buffers, int light) {
        if (slot != EquipmentSlotType.FEET && slot != EquipmentSlotType.LEGS) return;
        if (!(entity instanceof AbstractClientPlayerEntity)) return;
        ItemStack stack = entity.getItemBySlot(slot);
        if (!ArmorIdentity.eligible(stack) || ((ArmorItem) stack.getItem()).getSlot() != slot) return;

        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (mc.player == null || engine == null) return;

        AbstractClientPlayerEntity player = (AbstractClientPlayerEntity) entity;
        PlayerRenderEntry entry;
        EquipmentTracker.Piece piece;
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.equipped(stack);
            if (piece == null) return;
            entry = entryFor(player.getUUID());
        } else {
            entry = syncRemoteEntry(player);
            if (entry == null || !entry.remoteSoil.armorCheck) return;
            piece = slot == EquipmentSlotType.FEET ? entry.visualBoots : entry.visualLeggings;
            if (piece == null) return;
        }

        BipedModel<?> actual = ForgeHooksClient.getArmorModel(entity, stack, slot, (BipedModel) model);
        if (actual == null || actual.texWidth != 64 || actual.texHeight != 32) return;

        prepareEquipment(entry, entity, stack, piece, slot);
        SoilLayer soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;

        for (int leg = 0; leg < 2; leg++) {
            ModelRenderer part = leg == 0 ? actual.rightLeg : actual.leftLeg;
            if (!part.visible) continue;
            String key = slot.getName() + "/" + leg;
            Generated g = entry.generated.get(key);
            if (g == null) g = make(entry, key, 64, 32);
            long version = soil.version;
            if (g.version != version || !piece.id().equals(g.owner) || g.layer != soil) {
                NativeImage pixels = g.texture.getPixels();
                pixels.fillRect(0, 0, 64, 32, 0);
                for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                    if (soil.exists(i) && soil.dirty(i)) {
                        LegPixel p = LegPixel.ALL.get(i);
                        int argb = (Math.round(soil.depth[i] * 255) << 24) | soil.tint[i];
                        pixels.setPixelRGBA(p.armorU(), p.v() + 16, argbToAbgr(argb));
                    }
                }
                g.texture.upload();
                g.version = version;
                g.owner = piece.id();
                g.layer = soil;
            }
            pose.pushPose();
            pose.translate(part.x / 16.0f, part.y / 16.0f, part.z / 16.0f);
            pose.scale(1.004f, 1.001f, 1.004f);
            pose.translate(-part.x / 16.0f, -part.y / 16.0f, -part.z / 16.0f);
            RenderType type = armorTypes.get(g.id);
            if (type == null) {
                type = DustRenderTypes.armor(g.id);
                armorTypes.put(g.id, type);
            }
            IVertexBuilder consumer = buffers.getBuffer(type);
            part.render(pose, consumer, light, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
            pose.popPose();
        }
    }

    @Override public void close() {
        for (UUID id : new ArrayList<UUID>(players.keySet())) removePlayer(id);
        players.clear();
        armorTypes.clear();
        for (NativeImage image : images.values()) if (image != null) image.close();
        images.clear();
    }
}
