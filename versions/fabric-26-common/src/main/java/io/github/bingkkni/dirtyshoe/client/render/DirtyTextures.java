package io.github.bingkkni.dirtyshoe.client.render;

import com.google.common.collect.MapMaker;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.EquipmentTracker;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.EquipmentAssetManager;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.equipment.Equippable;

// Fabric 26.x 统一皮肤与护甲动态脏污贴图管理器，通过版本适配层隔离纹理管理和模型提交接口差异
public final class DirtyTextures implements AutoCloseable {
    // 渲染槽位、缓存回收间隔与护甲外扩防闪烁常量
    public static final class Const {
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与渲染的护甲槽位
        public static final int EVICTION_TICKS = 100; // 定期清理已离场玩家贴图缓存的间隔 tick 数
        public static final float ARMOR_SCALE_XZ = 1.004f; // 水平方向轻微外扩系数，防止与护甲表面共面闪烁
        public static final float ARMOR_SCALE_Y = 1.001f; // 竖直方向轻微外扩系数，防止与护甲顶底共面闪烁

        private Const() {}
    }

    // 纹理查询前检查原版注册表，避免为未下载或已释放的皮肤创建占位符
    public interface RegisteredTextures {
        // 查询当前注册项的身份，不持有纹理管理器内部类型
        Object dirtyshoe$registeredTexture(Identifier id);
    }

    // 单张已注册到 TextureManager 的动态贴图及其脏污版本追踪记录
    private static final class Generated {
        final Identifier id;
        final DustTexture texture;
        long version = Long.MIN_VALUE;
        String owner;
        SoilLayer layer;

        // 绑定动态贴图资源 ID 与纹理实例
        Generated(Identifier id, DustTexture texture) {
            this.id = id;
            this.texture = texture;
        }
    }

    // 单个玩家对应的原皮肤缓存、护甲采样签名与已生成动态贴图集合
    private static final class PlayerRenderEntry extends SkinCache<Generated> {
        final Map<String, String> preparedEquipment = new HashMap<>();
    }

    private static volatile EquipmentAssetManager equipmentAssets;

    private final Map<Identifier, NativeImage> images = new HashMap<>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private final Map<HumanoidModel<?>, PoseModel[]> poseModels = new MapMaker().weakKeys().makeMap();
    private final Map<Identifier, RenderType> armorTypes = new HashMap<>();
    private int evictionTicks;

    // 注入由 EquipmentLayerMixin 捕获的装备资产管理器引用
    public static void setEquipmentAssets(EquipmentAssetManager assets) {
        equipmentAssets = assets;
    }

    // 准备本地玩家的皮肤与已穿戴护甲原色采样，并定期回收已离场玩家的显存缓存
    public void prepare(SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        UUID selfId;
        Set<UUID> present;
        PlayerRenderEntry entry;
        EquipmentAssetManager assetMgr;
        ItemStack stack;
        EquipmentTracker.Piece piece;
        Equippable eq;

        if (mc.player == null) return;
        selfId = mc.player.getUUID();
        if (mc.level != null && (players.size() > 1 || (!players.isEmpty() && !players.containsKey(selfId)))
                && (++evictionTicks >= Const.EVICTION_TICKS || !players.containsKey(selfId))) {
            evictionTicks = 0;
            present = new HashSet<>();
            for (var player : mc.level.players()) present.add(player.getUUID());
            for (UUID uuid : new ArrayList<>(players.keySet())) {
                if (!present.contains(uuid)) removePlayer(uuid);
            }
        }
        entry = players.computeIfAbsent(selfId, k -> new PlayerRenderEntry());
        prepareSkin(entry, mc.player.getSkin().body().texturePath(), state, rebuild);
        assetMgr = equipmentAssets;
        for (EquipmentSlot slot : Const.ARMOR_SLOTS) {
            stack = mc.player.getItemBySlot(slot);
            piece = tracker.equipped(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null && assetMgr != null) {
                eq = stack.get(DataComponents.EQUIPPABLE);
                if (eq != null && eq.assetId().isPresent()) {
                    prepareEquipment(entry, stack, piece, slot, eq.assetId().get().identifier(), assetMgr.get(eq.assetId().get()));
                }
            }
        }
    }

    // 判断本地玩家是否已生成过动态脏皮肤贴图
    public boolean hasLocalSkin() {
        Minecraft mc = Minecraft.getInstance();
        PlayerRenderEntry entry;

        if (mc.player == null) return false;
        entry = players.get(mc.player.getUUID());
        return entry != null && entry.generated.containsKey("skin");
    }

    // 按需重建本地玩家的动态皮肤贴图，全干净且从未生成过时直接跳过
    public void rebuildLocalSkin(SoilState state) {
        Minecraft mc = Minecraft.getInstance();
        PlayerRenderEntry entry;

        if (mc.player == null) return;
        entry = players.get(mc.player.getUUID());
        if (entry == null || entry.skin == null) return;
        if (!state.inner.hasVisibleSoil() && !state.outer.hasVisibleSoil() && !entry.generated.containsKey("skin")) return;
        rebuildSkin(entry, state);
    }

    // 加载并归一化玩家皮肤底图，对腿部内外层逻辑像素采样原色
    private void prepareSkin(PlayerRenderEntry entry, Identifier id, SoilState state, boolean rebuild) {
        var texture = DustTexture.source(id);
        LegPixel pixel;

        if (entry.beginRead(id, texture, DustTexture.identity(texture),
                previous -> previous.texture.close())) {
            try {
                entry.skin = TexturePixels.normalizeSkin(DustTexture.read(id, texture));
            } catch (RuntimeException ex) {
                DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id, ex);
            }
        }
        if (entry.skin != null) {
            if (entry.sampledSoil != state) {
                for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                    pixel = LegPixel.ALL.get(i);
                    // 将腿部逻辑坐标映射到原始皮肤内外层
                    state.inner.original[i] = TexturePixels.sample(entry.skin, pixel.skinU(false), pixel.skinV(false), 64, 64);
                    state.outer.original[i] = TexturePixels.sample(entry.skin, pixel.skinU(true), pixel.skinV(true), 64, 64);
                }
                state.inner.sampled = state.outer.sampled = true;
                entry.sampledSoil = state;
            }
            if (rebuild && (state.inner.hasVisibleSoil() || state.outer.hasVisibleSoil())) rebuildSkin(entry, state);
        }
    }

    // 从资源包读取静态护甲或默认皮肤，下载中的资源可能暂时不存在
    static NativeImage readResource(Identifier id) {
        if (id == null) return null;
        try (var stream = Minecraft.getInstance().getResourceManager().open(id)) {
            return NativeImage.read(stream);
        } catch (Exception ex) {
            DirtyShoeClient.LOG.debug("Texture is not available yet: {}", id);
            return null;
        }
    }

    // 读取护甲装备模型多层贴图与染色信息，校验 2:1 比例并按 Alpha 混合生成护甲遮罩与有效原色
    private void prepareEquipment(
        PlayerRenderEntry entry,
        ItemStack stack,
        EquipmentTracker.Piece piece,
        EquipmentSlot slot,
        Identifier assetId,
        EquipmentClientInfo info
    ) {
        int dye;
        int color;
        int sampled;
        int srcA;
        int srcR;
        int srcG;
        int srcB;
        int dst;
        int dstA;
        int outA;
        int outR;
        int outG;
        int outB;
        float alpha;
        boolean anyLoaded = false;
        boolean nonStandard = false;
        String slotKey;
        String signature;
        EquipmentClientInfo.LayerType type;
        NativeImage image;
        LegPixel pixel;

        if (info == null) return;
        dye = DyedItemColor.getOrDefault(stack, 0);
        slotKey = slot.getName();
        signature = piece.id() + "/" + assetId + "/" + dye + "/" + System.identityHashCode(piece.soil());
        if (piece.soil().sampled && signature.equals(entry.preparedEquipment.get(slotKey))) return;
        type = slot == EquipmentSlot.LEGS ? EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS : EquipmentClientInfo.LayerType.HUMANOID;
        for (var layer : info.getLayers(type)) {
            if (layer.usePlayerTexture()) continue;
            color = layer.dyeable().isPresent()
                ? (dye != 0 ? dye : layer.dyeable().get().colorWhenUndyed().map(ARGB::opaque).orElse(0))
                : 0xffffffff;
            if (color == 0) continue;
            image = image(layer.getTextureLocation(type));
            if (image == null) continue;
            // 非标准 2:1 护甲贴图跳过覆盖层绘制，防止异形模组护甲 UV 错位
            if (image.getWidth() < 64 || image.getWidth() != image.getHeight() * 2) {
                nonStandard = true;
                continue;
            }
            if (!anyLoaded) {
                Arrays.fill(piece.soil().original, 0);
                anyLoaded = true;
            }
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将护甲纹理坐标映射到腿部像素
                sampled = TexturePixels.sample(image, pixel.armorU(), 16 + pixel.v(), 64, 32);
                srcA = ARGB.alpha(sampled);
                if (srcA < SoilLayer.Const.MIN_ALPHA) continue;
                // 按染色通道比例调制当前层像素颜色
                srcR = ARGB.red(sampled) * ARGB.red(color) / 255;
                srcG = ARGB.green(sampled) * ARGB.green(color) / 255;
                srcB = ARGB.blue(sampled) * ARGB.blue(color) / 255;
                dst = piece.soil().original[i];
                dstA = ARGB.alpha(dst);
                if (dstA < SoilLayer.Const.MIN_ALPHA || srcA >= 255) {
                    piece.soil().original[i] = ARGB.color(Math.max(dstA, srcA), srcR, srcG, srcB);
                } else {
                    // 按源层透明度比例混合重叠护甲颜色并保留最大不透明度
                    alpha = srcA / 255.0f;
                    outA = Math.max(dstA, srcA);
                    outR = Math.round(ARGB.red(dst) * (1.0f - alpha) + srcR * alpha);
                    outG = Math.round(ARGB.green(dst) * (1.0f - alpha) + srcG * alpha);
                    outB = Math.round(ARGB.blue(dst) * (1.0f - alpha) + srcB * alpha);
                    piece.soil().original[i] = ARGB.color(outA, outR, outG, outB);
                }
            }
        }
        if (anyLoaded) {
            piece.soil().sampled = true;
            piece.soil().version++;
            entry.preparedEquipment.put(slotKey, signature);
        } else if (nonStandard) {
            // 全层均为非标准比例时清空有效遮罩，使渲染阶段安全跳过该护甲覆盖层
            Arrays.fill(piece.soil().original, 0);
            piece.soil().sampled = true;
            piece.soil().version++;
            entry.preparedEquipment.put(slotKey, signature);
        }
    }

    // 缓存护甲原图与未命中结果，资源重载时统一失效
    private NativeImage image(Identifier id) {
        NativeImage loaded;

        if (images.containsKey(id)) return images.get(id);
        loaded = readResource(id);
        if (loaded == null && DustTexture.source(id) != null) loaded = DustTexture.read(id, DustTexture.source(id));
        images.put(id, loaded);
        return loaded;
    }

    // 按内外层脏污版本号增量合成动态皮肤并上传显存
    private void rebuildSkin(PlayerRenderEntry entry, SoilState state) {
        long version;
        Generated g;
        NativeImage target;
        LegPixel pixel;

        // 组合皮肤内外层版本号作为重绘脏标记
        version = state.inner.version * 31L + state.outer.version;
        if (entry.skinVersion == version && entry.soilSource == state) return;
        g = entry.generated.get("skin");
        if (g != null && (g.texture.getPixels().getWidth() != entry.skin.getWidth()
                || g.texture.getPixels().getHeight() != entry.skin.getHeight())) {
            g.texture.close();
            entry.generated.remove("skin");
            g = null;
        }
        if (g == null) g = make(entry, "skin", entry.skin.getWidth(), entry.skin.getHeight());
        target = g.texture.getPixels();
        target.copyFrom(entry.skin);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            pixel = LegPixel.ALL.get(i);
            blend(target, pixel.skinU(false), pixel.skinV(false), state.inner, i);
            blend(target, pixel.skinU(true), pixel.skinV(true), state.outer, i);
        }
        g.texture.upload();
        entry.skinVersion = version;
        entry.soilSource = state;
    }

    // 将单个逻辑像素的污渍混合写入目标皮肤贴图对应的全部子像素并保留原始透明度
    private static void blend(NativeImage image, int u, int v, SoilLayer layer, int i) {
        int imgW;
        int imgH;
        int x0;
        int x1;
        int y0;
        int y1;
        int original;
        int a;

        if (!layer.dirty(i) || !layer.exists(i)) return;
        imgW = image.getWidth();
        imgH = image.getHeight();
        // 将逻辑 UV 单元格换算为贴图子像素矩形
        x0 = u * imgW / 64;
        x1 = Math.min(imgW, Math.max(x0 + 1, (u + 1) * imgW / 64));
        y0 = v * imgH / 64;
        y1 = Math.min(imgH, Math.max(y0 + 1, (v + 1) * imgH / 64));
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                original = image.getPixel(x, y);
                a = ARGB.alpha(original);
                // 色彩混合仅影响可见像素，沿用底图透明度
                if (a != 0) image.setPixel(x, y, (a << 24) | SoilLayer.mix(original, layer.tint[i], layer.depth[i]));
            }
        }
    }

    // 供 AvatarRendererMixin 拦截皮肤查询：存在可见脏污时返回动态贴图 ID，否则透传原皮肤
    public Identifier skin(AvatarRenderState state, Identifier original) {
        boolean hasDirt;
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        SoilState soil;
        RemotePlayerState remote;
        PlayerRenderEntry entry;

        if (!mc.isSameThread() || original == null || "dirtyshoe".equals(original.getNamespace())) return original;
        if (mc.level == null || engine == null || !(mc.level.getEntity(state.id) instanceof AbstractClientPlayer player)) {
            return original;
        }
        if (player == mc.player) {
            soil = engine.soil;
        } else {
            remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null) {
                removePlayer(player.getUUID());
                return original;
            }
            soil = remote.soil;
        }
        hasDirt = !soil.inner.isEmpty() || !soil.outer.isEmpty();
        // 未曾合成的干净远端玩家无需读图，已有缓存仍需检查是否换源
        if (!hasDirt && player != mc.player && !players.containsKey(player.getUUID())) return original;
        entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareSkin(entry, original, soil, hasDirt);
        return entry.skinOrOriginal(soil, original, texture -> texture.id);
    }

    // 分配并向 TextureManager 注册一张新的动态贴图
    private Generated make(PlayerRenderEntry entry, String key, int width, int height) {
        Identifier id = Identifier.fromNamespaceAndPath("dirtyshoe", SkinCache.nextPath());
        Generated result = new Generated(id, new DustTexture(id, width, height));

        entry.generated.put(key, result);
        return result;
    }

    // 供 EquipmentLayerMixin 在原版护甲层绘制完成后叠加半透明灰尘层，提交调用委托给各子版本 DustRenderTypes 适配
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void armor(
        EquipmentClientInfo assetInfo,
        Model model,
        Object renderState,
        ItemStack stack,
        PoseStack pose,
        SubmitNodeCollector collector,
        int light
    ) {
        String remoteId;
        String key;
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        Equippable eq;
        ItemStack equippedStack;
        EquipmentTracker.Piece piece;
        RemotePlayerState remote;
        SoilLayer remoteLayer;
        SoilLayer soil;
        PlayerRenderEntry entry;
        Generated g;
        NativeImage pixels;
        LegPixel pixel;
        PoseModel[] legs;
        PoseModel.PartSnapshot[] snapshots;

        if (!mc.isSameThread() || !(renderState instanceof AvatarRenderState state) || mc.level == null || engine == null
                || !(model instanceof HumanoidModel<?> humanoid)
                || !EquipmentTracker.eligible(stack)
                || !(mc.level.getEntity(state.id) instanceof AbstractClientPlayer player)) {
            return;
        }
        eq = stack.get(DataComponents.EQUIPPABLE);
        equippedStack = player.getItemBySlot(eq.slot());
        if (!EquipmentTracker.eligible(equippedStack)) return;
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.equipped(equippedStack);
        } else {
            remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null || !remote.soil.armorCheck) return;
            remoteLayer = eq.slot() == EquipmentSlot.FEET ? remote.soil.boots : remote.soil.leggings;
            remoteId = eq.slot() == EquipmentSlot.FEET ? remote.bootsId : remote.leggingsId;
            if (!EquipmentTracker.matches(equippedStack, remoteId) || !EquipmentTracker.matches(stack, remoteId)) return;
            piece = remoteLayer == null || remoteId == null ? null : new EquipmentTracker.Piece(remoteId, remoteLayer);
        }
        if (piece == null || piece.soil().isEmpty()) return;
        entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareEquipment(entry, stack, piece, eq.slot(), eq.assetId().get().identifier(), assetInfo);
        soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;
        legs = poseModels.computeIfAbsent(humanoid, PoseModel::legs);
        snapshots = PoseModel.capture(model, state, legs);
        for (int leg = 0; leg < legs.length; leg++) {
            key = eq.slot().getName() + "/" + leg;
            g = entry.generated.get(key);
            if (g == null) g = make(entry, key, 64, 32);
            // 仅当脏污版本、所属护甲 ID 或图层实例变化时重绘并上传动态护甲灰尘贴图
            if (g.version != soil.version || !piece.id().equals(g.owner) || g.layer != soil) {
                pixels = g.texture.getPixels();
                pixels.fillRect(0, 0, 64, 32, 0);
                for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                    if (soil.exists(i) && soil.dirty(i)) {
                        pixel = LegPixel.ALL.get(i);
                        // 将像素浓度映射为半透明 Alpha 并写入镜像对齐后的护甲 UV
                        pixels.setPixel(pixel.armorU(), pixel.v() + 16, (Math.max(1, Math.round(soil.depth[i] * 255.0f)) << 24) | soil.tint[i]);
                    }
                }
                g.texture.upload();
                g.version = soil.version;
                g.owner = piece.id();
                g.layer = soil;
            }
            DustRenderTypes.submitArmorModel(
                collector, legs[leg], snapshots[leg], pose, armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor), light
            );
        }
    }

    // 释放指定玩家的全部动态贴图、渲染类型缓存与本地皮肤图像内存
    public void removePlayer(UUID uuid) {
        PlayerRenderEntry entry = players.remove(uuid);

        if (entry == null) return;
        for (Generated g : entry.generated.values()) {
            g.texture.close();
            armorTypes.remove(g.id);
        }
        if (entry.skin != null) entry.skin.close();
    }

    // 释放全部动态与静态贴图显存/本地内存并重置材质风格缓存
    @Override
    public void close() {
        LocalEffects.invalidateStyleCache();
        for (UUID uuid : new ArrayList<>(players.keySet())) removePlayer(uuid);
        poseModels.clear();
        armorTypes.clear();
        for (NativeImage image : images.values()) {
            if (image != null) image.close();
        }
        images.clear();
    }
}
