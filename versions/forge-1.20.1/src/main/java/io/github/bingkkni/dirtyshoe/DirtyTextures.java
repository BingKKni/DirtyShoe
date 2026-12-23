package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.DyeableLeatherItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.ForgeHooksClient;
import java.util.*;

public final class DirtyTextures implements AutoCloseable {
    public interface CapturedSkin {
        NativeImage dirtyshoe$getImage();
    }

    private static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS};
    private static final String[] FEET_KEYS = {"feet/0", "feet/1"};
    private static final String[] LEGS_KEYS = {"legs/0", "legs/1"};
    private static final long SKIN_UPLOAD_INTERVAL_NANOS = 100_000_000L;

    private final Map<ResourceLocation, NativeImage> images = new HashMap<>();
    private final Map<ArmorItem, String[]> defaultArmorTextures = new IdentityHashMap<>();

    private static final class PreparedArmor {
        ItemStack lastStack;
        Item lastItem;
        CompoundTag lastTagRef;
        String lastPieceId;
        SoilLayer lastSoil;
        int lastDye;
        String lastResolved;
        String lastOverlay;
        boolean standardModel = true;
    }

    private static final class PlayerRenderEntry {
        final Map<String, Generated> generated = new HashMap<>();
        final PreparedArmor[] preparedArmor = {new PreparedArmor(), new PreparedArmor()};
        ResourceLocation skinSource;
        Object sourceTexture;
        NativeImage capturedSource;
        boolean skinLookupDone;
        NativeImage skin;
        long skinVersion = Long.MIN_VALUE;
        long lastSkinUploadNanos;
        SoilState soilSource;
        SoilState sampledSoil;
    }

    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private int serial;
    private int evictTicks;
    private final Map<ResourceLocation, RenderType> armorTypes = new HashMap<>();

    private static final class Generated {
        ResourceLocation id;
        DynamicTexture texture;
        long version = Long.MIN_VALUE;
        String owner;
        SoilLayer layer;
        Generated(ResourceLocation id, DynamicTexture texture) {
            this.id = id;
            this.texture = texture;
        }
    }

    private static int abgrToArgb(int abgr) {
        return (abgr & 0xff00ff00) | ((abgr & 0xff) << 16) | ((abgr >> 16) & 0xff);
    }

    private static int argbToAbgr(int argb) {
        return (argb & 0xff00ff00) | ((argb & 0xff) << 16) | ((argb >> 16) & 0xff);
    }

    private static boolean readingOriginalSkin;

    public static boolean isReadingOriginalSkin() { return readingOriginalSkin; }

    public static ResourceLocation originalSkinLocation(AbstractClientPlayer player) {
        boolean prev = readingOriginalSkin;
        readingOriginalSkin = true;
        try { return player.getSkinTextureLocation(); }
        finally { readingOriginalSkin = prev; }
    }

    public void prepare(SoilState state, EquipmentTracker tracker) { prepare(state, tracker, true); }

    public void prepare(SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        UUID selfId = mc.player.getUUID();
        if (++evictTicks >= 100) {
            evictTicks = 0;
            if (mc.level != null && (players.size() > 1 || (!players.isEmpty() && !players.containsKey(selfId)))) {
                Set<UUID> present = new HashSet<>();
                for (var p : mc.level.players()) present.add(p.getUUID());
                for (UUID uuid : new ArrayList<>(players.keySet())) {
                    if (!present.contains(uuid)) removePlayer(uuid);
                }
            }
        }
        PlayerRenderEntry entry = players.computeIfAbsent(selfId, k -> new PlayerRenderEntry());
        prepareSkin(entry, originalSkinLocation(mc.player), state, rebuild);
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack stack = mc.player.getItemBySlot(slot);
            EquipmentTracker.Piece piece = tracker.equipped(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(entry, mc.player, stack, piece.id(), piece.soil(), slot);
        }
    }

    private void prepareSkin(PlayerRenderEntry entry, ResourceLocation id, SoilState state, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        Object texture = mc.getTextureManager().getTexture(id);
        NativeImage liveCaptured = texture instanceof CapturedSkin cs ? cs.dirtyshoe$getImage() : null;
        if (!id.equals(entry.skinSource) || texture != entry.sourceTexture || liveCaptured != entry.capturedSource || !entry.skinLookupDone) {
            entry.skinSource = id;
            entry.sourceTexture = texture;
            entry.capturedSource = liveCaptured;
            entry.skinLookupDone = true;
            entry.sampledSoil = null;
            if (entry.skin != null) {
                entry.skin.close();
                entry.skin = null;
            }
            try {
                if (liveCaptured != null && liveCaptured.format() == NativeImage.Format.RGBA) {
                    NativeImage copy = new NativeImage(liveCaptured.getWidth(), liveCaptured.getHeight(), false);
                    copy.copyFrom(liveCaptured);
                    entry.skin = normalizeSkin(copy);
                } else if (texture instanceof DynamicTexture dynamic) {
                    NativeImage original = dynamic.getPixels();
                    if (original != null && original.format() == NativeImage.Format.RGBA) {
                        NativeImage copy = new NativeImage(original.getWidth(), original.getHeight(), false);
                        copy.copyFrom(original);
                        entry.skin = normalizeSkin(copy);
                    }
                } else {
                    var res = mc.getResourceManager().getResource(id);
                    if (res.isPresent()) {
                        try (var in = res.get().open()) {
                            NativeImage loaded = NativeImage.read(in);
                            if (loaded.format() == NativeImage.Format.RGBA) {
                                entry.skin = normalizeSkin(loaded);
                            } else {
                                loaded.close();
                            }
                        }
                    }
                }
                entry.skinVersion = Long.MIN_VALUE;
            } catch (Exception ex) {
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

    private static int sc(int coord, int width) {
        return coord * width / 64;
    }

    private static void copyMirrored(NativeImage img, int sx, int sy, int dx, int dy, int bw, int bh) {
        for (int y = 0; y < bh; y++) {
            for (int x = 0; x < bw; x++) {
                img.setPixelRGBA(dx + x, dy + y, img.getPixelRGBA(sx + bw - 1 - x, sy + y));
            }
        }
    }

    private static NativeImage normalizeSkin(NativeImage src) {
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        if (w < 64 || w != h * 2) return src;
        NativeImage dst = new NativeImage(w, w, true);
        dst.fillRect(0, 0, w, w, 0);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                dst.setPixelRGBA(x, y, src.getPixelRGBA(x, y));
            }
        }
        src.close();
        boolean hasHatTransparency = false;
        int hatX0 = sc(32, w), hatX1 = sc(64, w), hatY1 = sc(32, w);
        for (int y = 0; y < hatY1 && !hasHatTransparency; y++) {
            for (int x = hatX0; x < hatX1; x++) {
                if (((dst.getPixelRGBA(x, y) >>> 24) & 255) < 128) {
                    hasHatTransparency = true;
                    break;
                }
            }
        }
        if (!hasHatTransparency) {
            for (int y = 0; y < hatY1; y++) {
                for (int x = hatX0; x < hatX1; x++) {
                    dst.setPixelRGBA(x, y, dst.getPixelRGBA(x, y) & 0x00ffffff);
                }
            }
        }
        int s4 = sc(4, w), s12 = sc(12, w);
        // Right leg (0, 16) -> Left leg (16, 48)
        copyMirrored(dst, sc(4, w), sc(16, w), sc(20, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(8, w), sc(16, w), sc(24, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(0, w), sc(20, w), sc(24, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(4, w), sc(20, w), sc(20, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(8, w), sc(20, w), sc(16, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(12, w), sc(20, w), sc(28, w), sc(52, w), s4, s12);
        // Right arm (40, 16) -> Left arm (32, 48)
        copyMirrored(dst, sc(44, w), sc(16, w), sc(36, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(48, w), sc(16, w), sc(40, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(40, w), sc(20, w), sc(40, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(44, w), sc(20, w), sc(36, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(48, w), sc(20, w), sc(32, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(52, w), sc(20, w), sc(44, w), sc(52, w), s4, s12);
        return dst;
    }

    private String[] defaultTexturesFor(ArmorItem armor) {
        String[] cached = defaultArmorTextures.get(armor);
        if (cached != null) return cached;
        String baseName = armor.getMaterial().getName();
        String domain = "minecraft";
        String path = baseName;
        int colon = baseName.indexOf(':');
        if (colon >= 0) {
            domain = baseName.substring(0, colon);
            path = baseName.substring(colon + 1);
        }
        String prefix = domain + ":textures/models/armor/" + path + "_layer_";
        cached = new String[] {
            prefix + "1.png",
            prefix + "2.png",
            prefix + "1_overlay.png",
            prefix + "2_overlay.png"
        };
        defaultArmorTextures.put(armor, cached);
        return cached;
    }

    private static ResourceLocation safeLocation(String location) {
        return location == null ? null : ResourceLocation.tryParse(location);
    }

    private boolean prepareEquipment(PlayerRenderEntry entry, LivingEntity entity, ItemStack stack,
                                     String pieceId, SoilLayer soil, EquipmentSlot slot) {
        if (!(stack.getItem() instanceof ArmorItem armor)) return false;
        int idx = slot == EquipmentSlot.FEET ? 0 : 1;
        PreparedArmor prep = entry.preparedArmor[idx];
        boolean isDyeable = armor instanceof DyeableLeatherItem;
        int dye = isDyeable ? ((DyeableLeatherItem) armor).getColor(stack) : 0xffffff;
        CompoundTag tagRef = stack.getTag();
        if (prep.lastStack == stack && prep.lastItem == armor && prep.lastTagRef == tagRef
                && pieceId.equals(prep.lastPieceId) && prep.lastSoil == soil && prep.lastDye == dye) {
            return prep.standardModel;
        }
        String[] defaults = defaultTexturesFor(armor);
        boolean legs = slot == EquipmentSlot.LEGS;
        String resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaults[legs ? 1 : 0], slot, null);
        String overlayResolved = isDyeable ? ForgeHooksClient.getArmorTexture(entity, stack, defaults[legs ? 3 : 2], slot, "overlay") : null;
        if (Objects.equals(resolved, prep.lastResolved) && Objects.equals(overlayResolved, prep.lastOverlay)
                && prep.lastDye == dye && prep.lastSoil == soil && pieceId.equals(prep.lastPieceId)) {
            prep.lastStack = stack;
            prep.lastItem = armor;
            prep.lastTagRef = tagRef;
            return prep.standardModel;
        }
        prep.lastStack = stack;
        prep.lastItem = armor;
        prep.lastTagRef = tagRef;
        prep.lastPieceId = pieceId;
        prep.lastSoil = soil;
        prep.lastDye = dye;
        prep.lastResolved = resolved;
        prep.lastOverlay = overlayResolved;

        NativeImage image = image(safeLocation(resolved));
        if (image == null) {
            Arrays.fill(soil.original, 0xffb6a58d);
            prep.standardModel = true;
            soil.version++;
            return true;
        }
        boolean standard = image.getWidth() >= 64 && image.getHeight() >= 32 && image.getWidth() == image.getHeight() * 2;
        prep.standardModel = standard;
        if (!standard) {
            Arrays.fill(soil.original, 0xffb6a58d);
            soil.version++;
            return false;
        }
        NativeImage overlay = overlayResolved == null ? null : image(safeLocation(overlayResolved));
        if (overlay != null && (overlay.getWidth() < 64 || overlay.getHeight() < 32 || overlay.getWidth() != overlay.getHeight() * 2)) {
            overlay = null;
        }
        Arrays.fill(soil.original, 0);
        int dyeR = (dye >> 16) & 255, dyeG = (dye >> 8) & 255, dyeB = dye & 255;
        for (int i = 0; i < LegPixel.COUNT; i++) {
            LegPixel p = LegPixel.ALL.get(i);
            int u = p.armorU(), v = 16 + p.v();
            int pixel = sampleArgb(image, u, v, 64, 32);
            int outArgb = 0;
            int baseA = pixel >>> 24;
            if (baseA >= 16) {
                int r = ((pixel >> 16) & 255) * dyeR / 255;
                int g = ((pixel >> 8) & 255) * dyeG / 255;
                int b = (pixel & 255) * dyeB / 255;
                outArgb = (baseA << 24) | (r << 16) | (g << 8) | b;
            }
            if (overlay != null) {
                int ov = sampleArgb(overlay, u, v, 64, 32);
                int ovA = ov >>> 24;
                if (ovA >= 16) {
                    if (outArgb == 0 || ovA == 255) {
                        outArgb = ov;
                    } else {
                        int outA = Math.max(outArgb >>> 24, ovA);
                        outArgb = (outA << 24) | SoilLayer.mix(outArgb, ov, ovA / 255.0f);
                    }
                }
            }
            soil.original[i] = outArgb;
        }
        soil.version++;
        return true;
    }

    private NativeImage image(ResourceLocation id) {
        if (id == null) return null;
        if (images.containsKey(id)) return images.get(id);
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(id);
            if (res.isEmpty()) {
                images.put(id, null);
                return null;
            }
            try (var in = res.get().open()) {
                NativeImage value = NativeImage.read(in);
                if (value.format() != NativeImage.Format.RGBA) {
                    value.close();
                    images.put(id, null);
                    return null;
                }
                images.put(id, value);
                return value;
            }
        } catch (Exception ex) {
            images.put(id, null);
            return null;
        }
    }

    private static int sampleArgb(NativeImage image, int x, int y, int width, int height) {
        if (image == null || image.format() != NativeImage.Format.RGBA) return 0;
        int iw = image.getWidth(), ih = image.getHeight();
        if (x < 0 || y < 0 || x >= width || y >= height || iw <= 0 || ih <= 0) return 0;
        int x0 = x * iw / width;
        int x1 = Math.min(iw, Math.max(x0 + 1, (x + 1) * iw / width));
        int y0 = y * ih / height;
        int y1 = Math.min(ih, Math.max(y0 + 1, (y + 1) * ih / height));
        if (x0 >= x1 || y0 >= y1) return 0;
        if (x1 == x0 + 1 && y1 == y0 + 1) {
            return abgrToArgb(image.getPixelRGBA(x0, y0));
        }
        int maxA = 0;
        long rSum = 0, gSum = 0, bSum = 0, aWeight = 0;
        for (int py = y0; py < y1; py++) {
            for (int px = x0; px < x1; px++) {
                int argb = abgrToArgb(image.getPixelRGBA(px, py));
                int a = argb >>> 24;
                if (a >= 16) {
                    if (a > maxA) maxA = a;
                    rSum += (long) ((argb >> 16) & 255) * a;
                    gSum += (long) ((argb >> 8) & 255) * a;
                    bSum += (long) (argb & 255) * a;
                    aWeight += a;
                }
            }
        }
        if (aWeight == 0) return 0;
        return (maxA << 24)
            | ((int) (rSum / aWeight) << 16)
            | ((int) (gSum / aWeight) << 8)
            | (int) (bSum / aWeight);
    }

    private void rebuildSkin(PlayerRenderEntry entry, SoilState state) {
        long version = state.inner.version * 31 + state.outer.version;
        if (entry.skinVersion == version && entry.soilSource == state) return;
        Generated g = entry.generated.get("skin");
        boolean bothClean = state.inner.isEmpty() && state.outer.isEmpty();
        if (bothClean && g == null) {
            entry.skinVersion = version;
            entry.soilSource = state;
            return;
        }
        long now = System.nanoTime();
        if (g != null && entry.soilSource == state && !bothClean
                && now - entry.lastSkinUploadNanos < SKIN_UPLOAD_INTERVAL_NANOS) {
            return;
        }
        if (g != null && (g.texture.getPixels().getWidth() != entry.skin.getWidth() || g.texture.getPixels().getHeight() != entry.skin.getHeight())) {
            Minecraft.getInstance().getTextureManager().release(g.id);
            armorTypes.remove(g.id);
            entry.generated.remove("skin");
            g = null;
        }
        if (g == null) g = make(entry, "skin", entry.skin.getWidth(), entry.skin.getHeight());
        NativeImage target = g.texture.getPixels();
        target.copyFrom(entry.skin);
        if (!bothClean) {
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                blend(target, p.skinU(false), p.skinV(false), state.inner, i);
                blend(target, p.skinU(true), p.skinV(true), state.outer, i);
            }
        }
        g.texture.upload();
        entry.skinVersion = version;
        entry.soilSource = state;
        entry.lastSkinUploadNanos = now;
    }

    private void blend(NativeImage image, int u, int v, SoilLayer layer, int i) {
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

    public ResourceLocation skin(AbstractClientPlayer player, ResourceLocation original) {
        if (original == null || readingOriginalSkin || "dirtyshoe".equals(original.getNamespace())) return original;
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) return original;
        var engine = DirtyShoeClient.engine();
        if (engine == null) return original;
        SoilState soil;
        if (player == mc.player) {
            soil = engine.soil;
        } else {
            var remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null) {
                removePlayer(player.getUUID());
                return original;
            }
            soil = remote.soil;
        }
        boolean hasDirt = soil.inner.hasVisibleSoil() || soil.outer.hasVisibleSoil();
        if (!hasDirt && player != mc.player) return original;
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareSkin(entry, original, soil, hasDirt);
        if (!soil.inner.hasVisibleSoil() && !soil.outer.hasVisibleSoil()) return original;
        Generated g = entry.generated.get("skin");
        return g == null ? original : g.id;
    }

    private Generated make(PlayerRenderEntry entry, String key, int width, int height) {
        ResourceLocation id = new ResourceLocation("dirtyshoe", "generated/" + serial++);
        NativeImage img = new NativeImage(width, height, true);
        img.fillRect(0, 0, width, height, 0);
        DynamicTexture texture = new DynamicTexture(img);
        Minecraft.getInstance().getTextureManager().register(id, texture);
        Generated result = new Generated(id, texture);
        entry.generated.put(key, result);
        return result;
    }

    public void armor(LivingEntity entity, EquipmentSlot slot, HumanoidModel<?> model, PoseStack pose, MultiBufferSource buffers, int light) {
        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (slot != EquipmentSlot.FEET && slot != EquipmentSlot.LEGS) return;
        ItemStack stack = player.getItemBySlot(slot);
        if (!EquipmentTracker.eligible(stack) || ((ArmorItem) stack.getItem()).getEquipmentSlot() != slot) return;
        var engine = DirtyShoeClient.engine();
        if (engine == null) return;
        Minecraft mc = Minecraft.getInstance();
        String pieceId;
        SoilLayer soil;
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            EquipmentTracker.Piece piece = engine.equipment.equipped(stack);
            if (piece == null) return;
            pieceId = piece.id();
            soil = piece.soil();
        } else {
            var remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null || !remote.soil.armorCheck) return;
            soil = slot == EquipmentSlot.FEET ? remote.soil.boots : remote.soil.leggings;
            pieceId = slot == EquipmentSlot.FEET ? remote.bootsId : remote.leggingsId;
            if (soil == null || pieceId == null) return;
        }
        Model actual = ForgeHooksClient.getArmorModel(entity, stack, slot, model);
        if (!(actual instanceof HumanoidModel<?> hm)) return;
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        if (!prepareEquipment(entry, entity, stack, pieceId, soil, slot)) return;
        if (!soil.hasVisibleSoil()) return;
        String[] keys = slot == EquipmentSlot.FEET ? FEET_KEYS : LEGS_KEYS;
        for (int leg = 0; leg < 2; leg++) {
            ModelPart part = leg == 0 ? hm.rightLeg : hm.leftLeg;
            if (part == null || !part.visible) continue;
            String key = keys[leg];
            Generated g = entry.generated.get(key);
            if (g == null) g = make(entry, key, 64, 32);
            long version = soil.version;
            if (g.version != version || !pieceId.equals(g.owner) || g.layer != soil) {
                NativeImage pixels = g.texture.getPixels();
                pixels.fillRect(0, 16, 16, 16, 0);
                for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                    if (soil.exists(i) && soil.dirty(i)) {
                        LegPixel p = LegPixel.ALL.get(i);
                        int alpha = Math.max(1, Math.min(255, Math.round(soil.depth[i] * 255)));
                        int argb = (alpha << 24) | soil.tint[i];
                        pixels.setPixelRGBA(p.armorU(), p.v() + 16, argbToAbgr(argb));
                    }
                }
                g.texture.upload();
                g.version = version;
                g.owner = pieceId;
                g.layer = soil;
            }
            pose.pushPose();
            float oldX = part.xScale, oldY = part.yScale, oldZ = part.zScale;
            part.xScale *= 1.004f;
            part.zScale *= 1.004f;
            part.yScale *= 1.001f;
            VertexConsumer consumer = buffers.getBuffer(armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor));
            part.render(pose, consumer, light, OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f);
            part.xScale = oldX;
            part.yScale = oldY;
            part.zScale = oldZ;
            pose.popPose();
        }
    }

    public void removePlayer(UUID uuid) {
        PlayerRenderEntry entry = players.remove(uuid);
        if (entry == null) return;
        for (Generated g : entry.generated.values()) {
            Minecraft.getInstance().getTextureManager().release(g.id);
            armorTypes.remove(g.id);
        }
        if (entry.skin != null) entry.skin.close();
    }

    @Override
    public void close() {
        for (UUID uuid : new ArrayList<>(players.keySet())) removePlayer(uuid);
        armorTypes.clear();
        for (NativeImage image : images.values()) {
            if (image != null) image.close();
        }
        images.clear();
    }
}
