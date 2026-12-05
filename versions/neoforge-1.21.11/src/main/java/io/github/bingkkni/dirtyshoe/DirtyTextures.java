package io.github.bingkkni.dirtyshoe;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.serialization.JsonOps;
import io.github.bingkkni.dirtyshoe.core.*;
import io.github.bingkkni.dirtyshoe.mixin.TextureManagerAccess;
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
import net.minecraft.client.resources.model.EquipmentAssetManager;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.neoforged.neoforge.client.ClientHooks;
import java.util.*;

public final class DirtyTextures implements AutoCloseable {
    private static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS};
    private static volatile EquipmentAssetManager equipmentAssets;
    public static void setEquipmentAssets(EquipmentAssetManager manager) { equipmentAssets = manager; }

    private final Map<Identifier, NativeImage> images = new HashMap<>();
    private final Map<Identifier, EquipmentClientInfo> assets = new HashMap<>();
    private static final class PlayerRenderEntry {
        final Map<String, Generated> generated = new HashMap<>();
        final Map<String, String> preparedEquipment = new HashMap<>();
        Identifier skinSource;
        Object sourceTexture;
        boolean skinFailed;
        NativeImage skin;
        long skinVersion = Long.MIN_VALUE;
        SoilState soilSource;
        SoilState sampledSoil;
    }
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private int serial;
    private int evictionTick;
    private final Map<ModelPart, PoseModel> poseModels = new IdentityHashMap<>();
    private final Map<Identifier, net.minecraft.client.renderer.rendertype.RenderType> armorTypes = new HashMap<>();
    private record PartSnapshot(PartPose[] poses, boolean[] visible, boolean[] skip) {}
    private static final class PoseModel extends Model<PartSnapshot> {
        private final ModelPart[] parts;
        PoseModel(ModelPart root) {
            super(root, RenderTypes::entityTranslucent);
            this.parts = allParts().toArray(ModelPart[]::new);
        }
        PartSnapshot snapshot() {
            int n = parts.length;
            PartPose[] poses = new PartPose[n];
            boolean[] visible = new boolean[n], skip = new boolean[n];
            for (int i = 0; i < n; i++) {
                ModelPart p = parts[i];
                poses[i] = p.storePose();
                visible[i] = p.visible;
                skip[i] = p.skipDraw;
            }
            return new PartSnapshot(poses, visible, skip);
        }
        @Override public void setupAnim(PartSnapshot s) {
            for (int i = 0; i < parts.length; i++) {
                ModelPart p = parts[i];
                p.loadPose(s.poses()[i]);
                p.visible = s.visible()[i];
                p.skipDraw = s.skip()[i];
            }
        }
    }
    private static final class Generated {
        Identifier id; DynamicTexture texture; long version = Long.MIN_VALUE; String owner; SoilLayer layer;
        Generated(Identifier id, DynamicTexture texture) { this.id = id; this.texture = texture; }
    }
    public void prepare(SoilState state, EquipmentTracker tracker) { prepare(state, tracker, true); }
    public void prepare(SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        UUID selfId = mc.player.getUUID();
        if (mc.level != null && (++evictionTick >= 100 || (!players.isEmpty() && !players.containsKey(selfId)))) {
            evictionTick = 0;
            if (players.size() > 1 || (!players.isEmpty() && !players.containsKey(selfId))) {
                Set<UUID> present = new HashSet<>();
                for (var player : mc.level.players()) present.add(player.getUUID());
                for (UUID uuid : new ArrayList<>(players.keySet())) if (!present.contains(uuid)) removePlayer(uuid);
            }
        }
        PlayerRenderEntry entry = players.computeIfAbsent(selfId, k -> new PlayerRenderEntry());
        prepareSkin(entry, mc.player.getSkin().body().texturePath(), state, rebuild);
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack stack = mc.player.getItemBySlot(slot);
            EquipmentTracker.Piece piece = tracker.equipped(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil(); else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(entry, stack, piece, slot);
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
        if (entry != null && entry.skin != null) rebuildSkin(entry, state);
    }
    private void prepareSkin(PlayerRenderEntry entry, Identifier id, SoilState state, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        AbstractTexture texture = ((TextureManagerAccess) mc.getTextureManager()).dirtyshoe$byPath().get(id);
        if (!id.equals(entry.skinSource) || texture != entry.sourceTexture || (entry.skin == null && !entry.skinFailed)) {
            entry.skinSource = id; entry.sourceTexture = texture; entry.sampledSoil = null; entry.skinFailed = false;
            if (entry.skin != null) entry.skin.close();
            entry.skin = null;
            try {
                NativeImage loaded = null;
                if (texture instanceof DynamicTexture dynamic && dynamic.getPixels() != null) {
                    loaded = copyImage(dynamic.getPixels());
                } else if (texture instanceof ReloadableTexture reloadable) {
                    try (var contents = reloadable.loadContents(mc.getResourceManager())) {
                        loaded = copyImage(contents.image());
                    }
                } else {
                    var res = mc.getResourceManager().getResource(id);
                    if (res.isPresent()) {
                        try (var in = res.get().open()) { loaded = NativeImage.read(in); }
                    }
                }
                if (loaded != null) {
                    entry.skin = normalizeSkin(loaded);
                    entry.skinVersion = Long.MIN_VALUE;
                } else {
                    entry.skinFailed = true;
                }
            } catch (Exception ex) {
                entry.skinFailed = true;
                DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id);
            }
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
    private static NativeImage copyImage(NativeImage src) {
        int w = src.getWidth(), h = src.getHeight();
        NativeImage dst = new NativeImage(w, h, true);
        if (src.format() == dst.format()) {
            dst.copyFrom(src);
        } else {
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) dst.setPixel(x, y, src.getPixel(x, y));
        }
        return dst;
    }
    private static NativeImage normalizeSkin(NativeImage image) {
        int w = image.getWidth(), h = image.getHeight();
        if (w != h * 2 || h <= 0) return image;
        NativeImage square = new NativeImage(w, w, true);
        square.copyFrom(image);
        image.close();
        square.fillRect(0, h, w, h, 0);
        copyLegacyBox(square, 4, 16, 20, 48, 4, 4, w);
        copyLegacyBox(square, 8, 16, 24, 48, 4, 4, w);
        copyLegacyBox(square, 0, 20, 24, 52, 4, 12, w);
        copyLegacyBox(square, 4, 20, 20, 52, 4, 12, w);
        copyLegacyBox(square, 8, 20, 16, 52, 4, 12, w);
        copyLegacyBox(square, 12, 20, 28, 52, 4, 12, w);
        copyLegacyBox(square, 44, 16, 36, 48, 4, 4, w);
        copyLegacyBox(square, 48, 16, 40, 48, 4, 4, w);
        copyLegacyBox(square, 40, 20, 40, 52, 4, 12, w);
        copyLegacyBox(square, 44, 20, 36, 52, 4, 12, w);
        copyLegacyBox(square, 48, 20, 32, 52, 4, 12, w);
        copyLegacyBox(square, 52, 20, 44, 52, 4, 12, w);
        return square;
    }
    private static void copyLegacyBox(NativeImage img, int sx, int sy, int dstX, int dstY, int bw, int bh, int w) {
        int x0 = sx * w / 64, x1 = (sx + bw) * w / 64;
        int y0 = sy * w / 64, y1 = (sy + bh) * w / 64;
        int dx0 = dstX * w / 64, dy0 = dstY * w / 64;
        int spanX = x1 - x0, spanY = y1 - y0;
        if (spanX > 0 && spanY > 0) img.copyRect(x0, y0, dx0 - x0, dy0 - y0, spanX, spanY, true, false);
    }
    private void prepareEquipment(PlayerRenderEntry entry, ItemStack stack, EquipmentTracker.Piece piece, EquipmentSlot slot) {
        var eq = stack.get(DataComponents.EQUIPPABLE);
        if (eq == null || eq.assetId().isEmpty()) return;
        ResourceKey<EquipmentAsset> assetKey = eq.assetId().get();
        Identifier id = assetKey.identifier();
        int dye = DyedItemColor.getOrDefault(stack, 0);
        String signature = BuiltInRegistries.ITEM.getKey(stack.getItem()) + "/" + id + "/" + dye + "/" + slot + "/" + System.identityHashCode(piece.soil());
        if (signature.equals(entry.preparedEquipment.get(piece.id()))) return;
        entry.preparedEquipment.put(piece.id(), signature);
        EquipmentAssetManager manager = equipmentAssets;
        EquipmentClientInfo info = manager != null ? manager.get(assetKey) : assets.computeIfAbsent(id, key -> {
            try (var reader = Minecraft.getInstance().getResourceManager().openAsReader(key.withPrefix("equipment/").withSuffix(".json"))) {
                return EquipmentClientInfo.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
            } catch (Exception ex) { DirtyShoeClient.LOG.warn("Cannot read equipment asset {}", key); return EquipmentAssetManager.MISSING; }
        });
        var type = slot == EquipmentSlot.LEGS ? EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS : EquipmentClientInfo.LayerType.HUMANOID;
        boolean cleared = false;
        for (var layer : info.getLayers(type)) {
            Identifier texId = ClientHooks.getArmorTexture(stack, type, layer, layer.getTextureLocation(type));
            NativeImage image = image(texId);
            if (image == null) continue;
            int color = layer.dyeable().isPresent()
                ? (dye != 0 ? dye : layer.dyeable().get().colorWhenUndyed().map(ARGB::opaque).orElse(0))
                : 0xffffffff;
            if (color == 0) continue;
            if (!cleared) {
                Arrays.fill(piece.soil().original, 0);
                cleared = true;
            }
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                int pixel = sample(image, p.armorU(), 16 + p.v(), 64, 32);
                if ((pixel >>> 24) < 16) continue;
                int r = (pixel >> 16 & 255) * (color >> 16 & 255) / 255;
                int g = (pixel >> 8 & 255) * (color >> 8 & 255) / 255;
                int b = (pixel & 255) * (color & 255) / 255;
                piece.soil().original[i] = pixel & 0xff000000 | r << 16 | g << 8 | b;
            }
        }
        if (cleared) piece.soil().version++;
    }
    private NativeImage image(Identifier id) {
        if (images.containsKey(id)) return images.get(id);
        var res = Minecraft.getInstance().getResourceManager().getResource(id);
        if (res.isEmpty()) { images.put(id, null); return null; }
        try (var in = res.get().open()) {
            NativeImage value = NativeImage.read(in); images.put(id, value); return value;
        } catch (Exception ex) { images.put(id, null); return null; }
    }
    private static int sample(NativeImage image, int x, int y, int width, int height) {
        int iw = image.getWidth(), ih = image.getHeight();
        int x0 = x * iw / width, x1 = Math.max(x0 + 1, (x + 1) * iw / width);
        int y0 = y * ih / height, y1 = Math.max(y0 + 1, (y + 1) * ih / height);
        if (x0 < 0 || y0 < 0 || x0 >= iw || y0 >= ih) return 0;
        x1 = Math.min(iw, x1);
        y1 = Math.min(ih, y1);
        if (x1 - x0 == 1 && y1 - y0 == 1) return image.getPixel(x0, y0);
        long aSum = 0, rSum = 0, gSum = 0, bSum = 0;
        int maxA = 0, count = 0;
        for (int py = y0; py < y1; py++) {
            for (int px = x0; px < x1; px++) {
                int p = image.getPixel(px, py);
                int a = p >>> 24;
                if (a >= 16) {
                    if (a > maxA) maxA = a;
                    aSum += a;
                    rSum += (long) (p >> 16 & 255) * a;
                    gSum += (long) (p >> 8 & 255) * a;
                    bSum += (long) (p & 255) * a;
                    count++;
                }
            }
        }
        if (count == 0 || aSum == 0) return image.getPixel(x0, y0);
        int r = (int) (rSum / aSum), g = (int) (gSum / aSum), b = (int) (bSum / aSum);
        return maxA << 24 | r << 16 | g << 8 | b;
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
            int original = image.getPixel(x, y);
            if ((original >>> 24) != 0) image.setPixel(x, y, original & 0xff000000 | SoilLayer.mix(original, layer.tint[i], layer.depth[i]));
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
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareSkin(entry, original, soil, true);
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
    public void armor(Model model, Object renderState, ItemStack stack, PoseStack pose, SubmitNodeCollector collector, int light) {
        Minecraft mc = Minecraft.getInstance();
        if (!(renderState instanceof AvatarRenderState state) || mc.level == null || !(model instanceof HumanoidModel humanoid)
                || !(mc.level.getEntity(state.id) instanceof net.minecraft.client.player.AbstractClientPlayer player)) return;
        if (!EquipmentTracker.eligible(stack)) return;
        var eq = stack.get(DataComponents.EQUIPPABLE);
        var engine = DirtyShoeClient.engine();
        if (engine == null) return;
        EquipmentTracker.Piece piece;
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.equipped(player.getItemBySlot(eq.slot()));
        } else {
            ItemStack equippedStack = player.getItemBySlot(eq.slot());
            if (!EquipmentTracker.eligible(equippedStack)) return;
            var remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null || !remote.soil.armorCheck) return;
            SoilLayer layer = eq.slot() == EquipmentSlot.FEET ? remote.soil.boots : remote.soil.leggings;
            String id = eq.slot() == EquipmentSlot.FEET ? remote.bootsId : remote.leggingsId;
            piece = layer == null || id == null ? null : new EquipmentTracker.Piece(id, layer);
        }
        if (piece == null) return;
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareEquipment(entry, stack, piece, eq.slot());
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
                        pixels.setPixel(p.armorU(), p.v() + 16, Math.max(1, Math.round(soil.depth[i] * 255)) << 24 | soil.tint[i]);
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
    @Override public void close() {
        for (UUID uuid : new ArrayList<>(players.keySet())) removePlayer(uuid);
        poseModels.clear(); armorTypes.clear();
        for (NativeImage image : images.values()) if (image != null) image.close();
        images.clear(); assets.clear();
    }
}
