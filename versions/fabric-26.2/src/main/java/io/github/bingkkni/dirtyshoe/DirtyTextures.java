package io.github.bingkkni.dirtyshoe;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.ReloadableTexture;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.resources.model.EquipmentAssetManager;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.DyedItemColor;
import java.util.*;

public final class DirtyTextures implements AutoCloseable {
    private static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS};
    private static volatile EquipmentAssetManager equipmentAssets;

    public static void setEquipmentAssets(EquipmentAssetManager assets) {
        equipmentAssets = assets;
    }

    private final Map<Identifier, NativeImage> images = new HashMap<>();

    private static final class PlayerRenderEntry {
        final Map<String, Generated> generated = new HashMap<>();
        final Map<String, String> preparedEquipment = new HashMap<>();
        boolean skinChecked;
        Identifier skinSource;
        Object sourceTexture;
        NativeImage skin;
        long skinVersion = Long.MIN_VALUE;
        SoilState soilSource;
        SoilState sampledSoil;
    }

    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private int serial;
    private int evictionTicks;
    private final Map<ModelPart, PoseModel> poseModels = new IdentityHashMap<>();
    private final Map<Identifier, net.minecraft.client.renderer.rendertype.RenderType> armorTypes = new HashMap<>();

    private record PartSnapshot(PartPose singlePose, boolean singleVisible, boolean singleSkip,
                                PartPose[] poses, boolean[] visible, boolean[] skip) {}

    private static final class PoseModel extends Model<PartSnapshot> {
        private final ModelPart[] parts;

        PoseModel(ModelPart root) {
            super(root, RenderTypes::entityTranslucent);
            this.parts = allParts().toArray(ModelPart[]::new);
        }

        PartSnapshot snapshot() {
            if (parts.length == 1) {
                ModelPart p = parts[0];
                return new PartSnapshot(p.storePose(), p.visible, p.skipDraw, null, null, null);
            }
            int n = parts.length;
            PartPose[] poses = new PartPose[n];
            boolean[] visible = new boolean[n], skip = new boolean[n];
            for (int i = 0; i < n; i++) {
                ModelPart p = parts[i];
                poses[i] = p.storePose();
                visible[i] = p.visible;
                skip[i] = p.skipDraw;
            }
            return new PartSnapshot(null, false, false, poses, visible, skip);
        }

        @Override
        public void setupAnim(PartSnapshot s) {
            if (parts.length == 1) {
                ModelPart p = parts[0];
                p.loadPose(s.singlePose());
                p.visible = s.singleVisible();
                p.skipDraw = s.singleSkip();
                return;
            }
            for (int i = 0; i < parts.length; i++) {
                ModelPart p = parts[i];
                p.loadPose(s.poses()[i]);
                p.visible = s.visible()[i];
                p.skipDraw = s.skip()[i];
            }
        }
    }

    private static final class Generated {
        Identifier id;
        DynamicTexture texture;
        long version = Long.MIN_VALUE;
        String owner;
        SoilLayer layer;
        Generated(Identifier id, DynamicTexture texture) { this.id = id; this.texture = texture; }
    }

    public void prepare(SoilState state, EquipmentTracker tracker) { prepare(state, tracker, true); }

    public void prepare(SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        UUID selfId = mc.player.getUUID();
        if (mc.level != null && (players.size() > 1 || (!players.isEmpty() && !players.containsKey(selfId)))
                && (++evictionTicks >= 100 || !players.containsKey(selfId))) {
            evictionTicks = 0;
            Set<UUID> present = new HashSet<>();
            for (var player : mc.level.players()) present.add(player.getUUID());
            for (UUID uuid : new ArrayList<>(players.keySet())) if (!present.contains(uuid)) removePlayer(uuid);
        }
        PlayerRenderEntry entry = players.computeIfAbsent(selfId, k -> new PlayerRenderEntry());
        prepareSkin(entry, mc.player.getSkin().body().texturePath(), state, rebuild);
        EquipmentAssetManager assetMgr = equipmentAssets;
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack stack = mc.player.getItemBySlot(slot);
            EquipmentTracker.Piece piece = tracker.equipped(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null && assetMgr != null) {
                var eq = stack.get(DataComponents.EQUIPPABLE);
                if (eq != null && eq.assetId().isPresent()) {
                    prepareEquipment(entry, stack, piece, slot, eq.assetId().get().identifier(), assetMgr.get(eq.assetId().get()));
                }
            }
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

    private void prepareSkin(PlayerRenderEntry entry, Identifier id, SoilState state, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        AbstractTexture texture = mc.getTextureManager() instanceof TextureManagerAccess access
            ? access.dirtyshoe$getLoadedTexture(id)
            : null;
        if (!entry.skinChecked || !Objects.equals(id, entry.skinSource) || texture != entry.sourceTexture) {
            entry.skinChecked = true;
            entry.skinSource = id;
            entry.sourceTexture = texture;
            entry.sampledSoil = null;
            if (entry.skin != null) {
                entry.skin.close();
                entry.skin = null;
            }
            entry.skin = loadTexture(mc, id, texture);
            entry.skinVersion = Long.MIN_VALUE;
        }
        if (entry.skin != null) {
            if (entry.sampledSoil != state) {
                for (int i = 0; i < LegPixel.COUNT; i++) {
                    LegPixel p = LegPixel.ALL.get(i);
                    state.inner.original[i] = sample(entry.skin, p.skinU(false), p.skinV(false), 64, 64);
                    state.outer.original[i] = sample(entry.skin, p.skinU(true), p.skinV(true), 64, 64);
                }
                entry.sampledSoil = state;
            }
            if (rebuild) rebuildSkin(entry, state);
        }
    }

    private static NativeImage loadTexture(Minecraft mc, Identifier id, AbstractTexture texture) {
        try {
            if (texture instanceof DynamicTexture dynamic) {
                NativeImage original = dynamic.getPixels();
                if (original != null && !original.isClosed()) {
                    NativeImage copy = new NativeImage(original.getWidth(), original.getHeight(), true);
                    copy.copyFrom(original);
                    return normalizeSkin(copy);
                }
            } else if (texture instanceof ReloadableTexture reloadable) {
                try (TextureContents contents = reloadable.loadContents(mc.getResourceManager())) {
                    NativeImage loaded = contents.image();
                    if (loaded != null && !loaded.isClosed()) {
                        NativeImage copy = new NativeImage(loaded.getWidth(), loaded.getHeight(), true);
                        copy.copyFrom(loaded);
                        return normalizeSkin(copy);
                    }
                } catch (Exception ignored) {}
            }
            if (id != null) {
                var resource = mc.getResourceManager().getResource(id);
                if (resource.isPresent()) {
                    try (var in = resource.get().open()) {
                        return normalizeSkin(NativeImage.read(in));
                    }
                }
            }
        } catch (Exception ex) {
            DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id);
        }
        return null;
    }

    private static NativeImage normalizeSkin(NativeImage src) {
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        if (w <= 0 || h <= 0) {
            src.close();
            return null;
        }
        if (w != h * 2) return src;
        try {
            NativeImage square = new NativeImage(w, w, true);
            square.fillRect(0, 0, w, w, 0);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    square.setPixel(x, y, src.getPixel(x, y));
                }
            }
            copyLimbMirrored(src, square, w, 0, 16, 16, 48);
            copyLimbMirrored(src, square, w, 40, 16, 32, 48);
            return square;
        } finally {
            src.close();
        }
    }

    private static void copyLimbMirrored(NativeImage src, NativeImage dst, int texSize, int srcU, int srcV, int dstU, int dstV) {
        copyRectMirroredX(src, dst, texSize, srcU + 4, srcV, dstU + 4, dstV, 4, 4);
        copyRectMirroredX(src, dst, texSize, srcU + 8, srcV, dstU + 8, dstV, 4, 4);
        copyRectMirroredX(src, dst, texSize, srcU, srcV + 4, dstU + 8, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 4, srcV + 4, dstU + 4, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 8, srcV + 4, dstU, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 12, srcV + 4, dstU + 12, dstV + 4, 4, 12);
    }

    private static void copyRectMirroredX(NativeImage src, NativeImage dst, int texSize, int su, int sv, int du, int dv, int uw, int vh) {
        int sx0 = su * texSize / 64, sy0 = sv * texSize / 64;
        int dx0 = du * texSize / 64, dy0 = dv * texSize / 64;
        int pw = (su + uw) * texSize / 64 - sx0, ph = (sv + vh) * texSize / 64 - sy0;
        for (int py = 0; py < ph; py++) {
            for (int px = 0; px < pw; px++) {
                dst.setPixel(dx0 + (pw - 1 - px), dy0 + py, src.getPixel(sx0 + px, sy0 + py));
            }
        }
    }

    private void prepareEquipment(PlayerRenderEntry entry, ItemStack stack, EquipmentTracker.Piece piece,
                                  EquipmentSlot slot, Identifier assetId, EquipmentClientInfo info) {
        if (info == null) return;
        int dye = DyedItemColor.getOrDefault(stack, 0);
        String slotKey = slot.getName();
        String signature = piece.id() + "/" + assetId + "/" + dye + "/" + System.identityHashCode(piece.soil());
        if (signature.equals(entry.preparedEquipment.get(slotKey))) return;
        entry.preparedEquipment.put(slotKey, signature);
        var type = slot == EquipmentSlot.LEGS ? EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS : EquipmentClientInfo.LayerType.HUMANOID;
        boolean anyLoaded = false;
        for (var layer : info.getLayers(type)) {
            if (layer.usePlayerTexture()) continue;
            int color = layer.dyeable().isPresent()
                ? (dye != 0 ? dye : layer.dyeable().get().colorWhenUndyed().map(ARGB::opaque).orElse(0))
                : 0xFFFFFFFF;
            if (color == 0) continue;
            NativeImage image = image(layer.getTextureLocation(type));
            if (image == null) continue;
            if (!anyLoaded) {
                Arrays.fill(piece.soil().original, 0);
                anyLoaded = true;
            }
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                int pixel = sample(image, p.armorU(), 16 + p.v(), 64, 32);
                if (ARGB.alpha(pixel) < 16) continue;
                int r = ARGB.red(pixel) * ARGB.red(color) / 255;
                int g = ARGB.green(pixel) * ARGB.green(color) / 255;
                int b = ARGB.blue(pixel) * ARGB.blue(color) / 255;
                piece.soil().original[i] = ARGB.color(ARGB.alpha(pixel), r, g, b);
            }
        }
        if (anyLoaded) piece.soil().version++;
    }

    private NativeImage image(Identifier id) {
        if (images.containsKey(id)) return images.get(id);
        Minecraft mc = Minecraft.getInstance();
        try {
            var resource = mc.getResourceManager().getResource(id);
            if (resource.isPresent()) {
                try (var in = resource.get().open()) {
                    NativeImage value = NativeImage.read(in);
                    images.put(id, value);
                    return value;
                }
            }
            AbstractTexture texture = mc.getTextureManager() instanceof TextureManagerAccess access
                ? access.dirtyshoe$getLoadedTexture(id)
                : null;
            if (texture instanceof DynamicTexture dynamic && dynamic.getPixels() != null && !dynamic.getPixels().isClosed()) {
                NativeImage orig = dynamic.getPixels();
                NativeImage copy = new NativeImage(orig.getWidth(), orig.getHeight(), true);
                copy.copyFrom(orig);
                images.put(id, copy);
                return copy;
            } else if (texture instanceof ReloadableTexture reloadable) {
                try (TextureContents contents = reloadable.loadContents(mc.getResourceManager())) {
                    NativeImage loaded = contents.image();
                    if (loaded != null && !loaded.isClosed()) {
                        NativeImage copy = new NativeImage(loaded.getWidth(), loaded.getHeight(), true);
                        copy.copyFrom(loaded);
                        images.put(id, copy);
                        return copy;
                    }
                }
            }
        } catch (Exception ignored) {}
        images.put(id, null);
        return null;
    }

    private static int sample(NativeImage image, int x, int y, int width, int height) {
        int imgW = image.getWidth(), imgH = image.getHeight();
        int x0 = x * imgW / width, x1 = Math.min(imgW, Math.max(x0 + 1, (x + 1) * imgW / width));
        int y0 = y * imgH / height, y1 = Math.min(imgH, Math.max(y0 + 1, (y + 1) * imgH / height));
        if (x0 < 0 || y0 < 0 || x0 >= imgW || y0 >= imgH) return 0;
        if (x1 == x0 + 1 && y1 == y0 + 1) {
            int p = image.getPixel(x0, y0);
            return ARGB.alpha(p) >= 16 ? p : 0;
        }
        long r = 0, g = 0, b = 0;
        int maxA = 0, count = 0;
        for (int py = y0; py < y1; py++) {
            for (int px = x0; px < x1; px++) {
                int p = image.getPixel(px, py);
                int a = ARGB.alpha(p);
                if (a >= 16) {
                    if (a > maxA) maxA = a;
                    r += ARGB.red(p);
                    g += ARGB.green(p);
                    b += ARGB.blue(p);
                    count++;
                }
            }
        }
        return count == 0 ? 0 : ARGB.color(maxA, (int) (r / count), (int) (g / count), (int) (b / count));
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
        int imgW = image.getWidth(), imgH = image.getHeight();
        int x0 = u * imgW / 64, x1 = Math.min(imgW, Math.max(x0 + 1, (u + 1) * imgW / 64));
        int y0 = v * imgH / 64, y1 = Math.min(imgH, Math.max(y0 + 1, (v + 1) * imgH / 64));
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
            int original = image.getPixel(x, y);
            int a = ARGB.alpha(original);
            if (a != 0) image.setPixel(x, y, a << 24 | SoilLayer.mix(original, layer.tint[i], layer.depth[i]));
        }
    }

    public Identifier skin(AvatarRenderState state, Identifier original) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !(mc.level.getEntity(state.id) instanceof net.minecraft.client.player.AbstractClientPlayer player)) return original;
        var engine = DirtyShoeClient.engine(); if (engine == null) return original;
        SoilState soil;
        if (player == mc.player) soil = engine.soil;
        else {
            var remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null) { removePlayer(player.getUUID()); return original; }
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
        Identifier id = Identifier.fromNamespaceAndPath("dirtyshoe", "generated/" + serial++);
        DynamicTexture texture = new DynamicTexture(() -> "DirtyShoe " + key, new NativeImage(width, height, true));
        Minecraft.getInstance().getTextureManager().register(id, texture);
        Generated result = new Generated(id, texture); entry.generated.put(key, result); return result;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public void armor(EquipmentClientInfo assetInfo, Model model, Object renderState, ItemStack stack, PoseStack pose, SubmitNodeCollector collector, int light) {
        Minecraft mc = Minecraft.getInstance();
        if (!(renderState instanceof AvatarRenderState state) || mc.level == null || !(model instanceof HumanoidModel humanoid)) return;
        if (!EquipmentTracker.eligible(stack)) return;
        var eq = stack.get(DataComponents.EQUIPPABLE);
        if (!(mc.level.getEntity(state.id) instanceof net.minecraft.client.player.AbstractClientPlayer player)) return;
        ItemStack equippedStack = player.getItemBySlot(eq.slot());
        if (!EquipmentTracker.eligible(equippedStack)) return;
        var engine = DirtyShoeClient.engine();
        if (engine == null) return;
        EquipmentTracker.Piece piece;
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.equipped(equippedStack);
        } else {
            var remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null || !remote.soil.armorCheck) return;
            SoilLayer layer = eq.slot() == EquipmentSlot.FEET ? remote.soil.boots : remote.soil.leggings;
            String id = eq.slot() == EquipmentSlot.FEET ? remote.bootsId : remote.leggingsId;
            piece = layer == null || id == null ? null : new EquipmentTracker.Piece(id, layer);
        }
        if (piece == null || piece.soil().isEmpty()) return;
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareEquipment(entry, stack, piece, eq.slot(), eq.assetId().get().identifier(), assetInfo);
        SoilLayer soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;
        humanoid.setupAnim(state);
        for (int leg = 0; leg < 2; leg++) {
            String key = eq.slot().getName() + "/" + leg;
            Generated g = entry.generated.get(key);
            if (g == null) g = make(entry, key, 64, 32);
            long version = soil.version;
            if (g.version != version || !piece.id().equals(g.owner) || g.layer != soil) {
                NativeImage pixels = g.texture.getPixels();
                pixels.fillRect(0, 0, 64, 32, 0);
                for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                    if (soil.exists(i) && soil.dirty(i)) {
                        LegPixel p = LegPixel.ALL.get(i);
                        int alpha = Math.max(1, Math.round(soil.depth[i] * 255));
                        pixels.setPixel(p.armorU(), p.v() + 16, alpha << 24 | soil.tint[i]);
                    }
                }
                g.texture.upload(); g.version = version; g.owner = piece.id(); g.layer = soil;
            }
            var part = leg == 0 ? humanoid.rightLeg : humanoid.leftLeg;
            pose.pushPose();
            // A tiny outward expansion prevents coplanar flicker, while retaining the actual armor pose.
            float oldX = part.xScale, oldY = part.yScale, oldZ = part.zScale;
            part.xScale *= 1.004f; part.zScale *= 1.004f; part.yScale *= 1.001f;
            PoseModel overlay = poseModels.computeIfAbsent(part, PoseModel::new);
            collector.order(20).submitModel(overlay, overlay.snapshot(), pose, armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor), light, OverlayTexture.NO_OVERLAY, -1, null, 0, null);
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

    public void clear() {
        close();
    }

    @Override
    public void close() {
        LocalEffects.invalidateStyleCache();
        for (UUID uuid : new ArrayList<>(players.keySet())) removePlayer(uuid);
        poseModels.clear(); armorTypes.clear();
        for (NativeImage image : images.values()) if (image != null) image.close();
        images.clear();
    }
}
