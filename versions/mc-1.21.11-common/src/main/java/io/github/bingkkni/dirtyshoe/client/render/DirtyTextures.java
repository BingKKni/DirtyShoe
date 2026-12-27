package io.github.bingkkni.dirtyshoe.client.render;

import com.google.common.collect.MapMaker;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.serialization.JsonOps;
import io.github.bingkkni.dirtyshoe.client.ClientPlatform;
import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.EquipmentTracker;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.mixin.TextureManagerAccess;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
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
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.equipment.EquipmentAsset;
import net.minecraft.world.item.equipment.Equippable;

// 1.21.11 皮肤与护甲动态脏污贴图管理器：负责原色采样、动态贴图合成、显存复用与离场资源回收
public final class DirtyTextures implements AutoCloseable {
    // 渲染槽位、缓存回收间隔与护甲外扩防闪烁常量
    public static final class Const {
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与渲染的护甲槽位
        public static final int EVICTION_TICKS = 100; // 定期清理已离场玩家贴图缓存的间隔 tick 数
        public static final int ARMOR_SUBMIT_ORDER = 20; // 护甲灰尘叠加层提交顺序（确保晚于原版护甲本体绘制）
        public static final float ARMOR_SCALE_XZ = 1.004f; // 水平方向轻微外扩系数，防止与护甲表面共面闪烁
        public static final float ARMOR_SCALE_Y = 1.001f; // 竖直方向轻微外扩系数，防止与护甲顶底共面闪烁

        private Const() {}
    }

    // 单张已注册到 TextureManager 的动态贴图及其脏污版本追踪记录
    private static final class Generated {
        final Identifier id;
        final DynamicTexture texture;
        long version = Long.MIN_VALUE;
        String owner;
        SoilLayer layer;

        // 绑定动态贴图资源 ID 与纹理实例
        Generated(Identifier id, DynamicTexture texture) {
            this.id = id;
            this.texture = texture;
        }
    }

    // 缓存同一件护甲在当前槽位的采样签名与是否符合标准比例
    private record PreparedArmor(String signature, boolean standard) {}

    // 单个玩家对应的原皮肤缓存、护甲采样签名与已生成动态贴图集合
    private static final class PlayerRenderEntry extends SkinCache<Generated> {
        final Map<String, PreparedArmor> preparedEquipment = new HashMap<>();
    }

    private static volatile EquipmentAssetManager equipmentAssets;

    private final ClientPlatform platform;
    private final Map<Identifier, NativeImage> images = new HashMap<>();
    private final Map<Identifier, EquipmentClientInfo> assets = new HashMap<>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private final Map<HumanoidModel<?>, PoseModel[]> poseModels = new MapMaker().weakKeys().makeMap();
    private final Map<Identifier, RenderType> armorTypes = new HashMap<>();
    private int evictionTick;

    // 构造贴图管理器并绑定平台适配器
    public DirtyTextures(ClientPlatform platform) {
        this.platform = platform;
    }

    // 注入由 EquipmentLayerMixin 捕获的装备资源管理器引用
    public static void setEquipmentAssets(EquipmentAssetManager manager) {
        equipmentAssets = manager;
    }

    // 准备本地玩家的皮肤与已穿戴护甲原色采样，并定期回收已离场玩家的显存缓存
    public void prepare(SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        UUID selfId;
        Set<UUID> present;
        PlayerRenderEntry entry;
        ItemStack stack;
        EquipmentTracker.Piece piece;

        if (mc.player == null) return;
        selfId = mc.player.getUUID();
        if (mc.level != null && (++evictionTick >= Const.EVICTION_TICKS || (!players.isEmpty() && !players.containsKey(selfId)))) {
            evictionTick = 0;
            if (players.size() > 1 || (!players.isEmpty() && !players.containsKey(selfId))) {
                present = new HashSet<>();
                for (var player : mc.level.players()) present.add(player.getUUID());
                for (UUID uuid : new ArrayList<>(players.keySet())) {
                    if (!present.contains(uuid)) removePlayer(uuid);
                }
            }
        }
        entry = players.computeIfAbsent(selfId, k -> new PlayerRenderEntry());
        prepareSkin(entry, mc.player.getSkin().body().texturePath(), state, rebuild);
        for (EquipmentSlot slot : Const.ARMOR_SLOTS) {
            stack = mc.player.getItemBySlot(slot);
            piece = tracker.serverPiece(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(entry, stack, piece, slot);
        }
    }

    // 判断本地玩家是否已生成动态脏皮肤贴图
    public boolean hasLocalSkin() {
        Minecraft mc = Minecraft.getInstance();
        PlayerRenderEntry entry;

        if (mc.player == null) return false;
        entry = players.get(mc.player.getUUID());
        return entry != null && entry.generated.containsKey("skin");
    }

    // 按需重建本地玩家的动态皮肤贴图，全干净且未曾生成时直接跳过
    public void rebuildLocalSkin(SoilState state) {
        Minecraft mc = Minecraft.getInstance();
        PlayerRenderEntry entry;

        if (mc.player == null) return;
        entry = players.get(mc.player.getUUID());
        if (entry == null || entry.skin == null) return;
        if (!state.inner.hasVisibleSoil() && !state.outer.hasVisibleSoil() && !entry.generated.containsKey("skin")) return;
        rebuildSkin(entry, state);
    }

    // 加载并归一化玩家皮肤底图，对腿部内外层像素执行底色采样
    private void prepareSkin(PlayerRenderEntry entry, Identifier id, SoilState state, boolean rebuild) {
        Minecraft mc = Minecraft.getInstance();
        AbstractTexture texture = ((TextureManagerAccess) mc.getTextureManager()).dirtyshoe$byPath().get(id);
        NativeImage loaded;
        LegPixel pixel;

        if (entry.beginRead(id, texture, texture instanceof DynamicTexture dynamic ? dynamic.getPixels() : null,
                previous -> Minecraft.getInstance().getTextureManager().release(previous.id))) {
            try {
                loaded = null;
                if (texture instanceof DynamicTexture dynamic && dynamic.getPixels() != null) {
                    loaded = copyImage(dynamic.getPixels());
                } else if (texture instanceof ReloadableTexture reloadable) {
                    try (var contents = reloadable.loadContents(mc.getResourceManager())) {
                        loaded = copyImage(contents.image());
                    }
                } else {
                    try (var in = mc.getResourceManager().open(id)) {
                        loaded = NativeImage.read(in);
                    }
                }
                entry.skin = TexturePixels.normalizeSkin(loaded);
            } catch (Exception ex) {
                ClientRuntime.LOG.debug("Skin is not available yet: {}", id);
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

    // 独立深拷贝 NativeImage，像素格式不同时逐像素回退复制防止底层断言崩溃
    private static NativeImage copyImage(NativeImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        NativeImage dst = new NativeImage(w, h, true);

        if (src.format() == dst.format()) {
            dst.copyFrom(src);
        } else {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) dst.setPixel(x, y, src.getPixel(x, y));
            }
        }
        return dst;
    }

    // 读取护甲装备模型多层贴图与染色信息，校验标准 2:1 比例并按透明度混合多层底色
    private boolean prepareEquipment(PlayerRenderEntry entry, ItemStack stack, EquipmentTracker.Piece piece, EquipmentSlot slot) {
        int dye;
        int color;
        int sampled;
        int alpha;
        int r;
        int g;
        int b;
        int tinted;
        int base;
        boolean cleared = false;
        String signature;
        Identifier id;
        Equippable eq = stack.get(DataComponents.EQUIPPABLE);
        ResourceKey<EquipmentAsset> assetKey;
        EquipmentAssetManager manager;
        EquipmentClientInfo info;
        EquipmentClientInfo.LayerType type;
        PreparedArmor cached;
        NativeImage image;
        LegPixel pixel;
        SoilLayer soil = piece.soil();

        if (eq == null || eq.assetId().isEmpty()) return false;
        assetKey = eq.assetId().get();
        id = assetKey.identifier();
        dye = DyedItemColor.getOrDefault(stack, 0);
        signature = piece.id() + "/" + BuiltInRegistries.ITEM.getKey(stack.getItem()) + "/" + id + "/" + dye + "/" + slot + "/" + System.identityHashCode(soil);
        cached = entry.preparedEquipment.get(slot.getName());
        if (cached != null && cached.signature().equals(signature) && (!cached.standard() || soil.sampled)) {
            return cached.standard();
        }
        manager = equipmentAssets;
        info = manager != null ? manager.get(assetKey) : assets.computeIfAbsent(id, key -> {
            try (var reader = Minecraft.getInstance().getResourceManager().openAsReader(key.withPrefix("equipment/").withSuffix(".json"))) {
                return EquipmentClientInfo.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
            } catch (Exception ex) {
                ClientRuntime.LOG.warn("Cannot read equipment asset {}", key);
                return EquipmentAssetManager.MISSING;
            }
        });
        type = slot == EquipmentSlot.LEGS ? EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS : EquipmentClientInfo.LayerType.HUMANOID;
        for (var layer : info.getLayers(type)) {
            if (layer.usePlayerTexture()) continue;
            image = image(platform.resolveArmorTexture(stack, type, layer, layer.getTextureLocation(type)));
            if (image == null) continue;
            // 异形护甲不使用标准腿部 UV，跳过覆盖层以免贴错位置
            if (image.getWidth() < 64 || image.getWidth() != image.getHeight() * 2) {
                soil.sampled = false;
                Arrays.fill(soil.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
                entry.preparedEquipment.put(slot.getName(), new PreparedArmor(signature, false));
                soil.version++;
                return false;
            }
            color = layer.dyeable().isPresent()
                ? (dye != 0 ? dye : layer.dyeable().get().colorWhenUndyed().map(ARGB::opaque).orElse(0))
                : 0xffffffff;
            if (color == 0) continue;
            if (!cleared) {
                Arrays.fill(soil.original, 0);
                cleared = true;
            }
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将护甲纹理坐标映射到腿部像素
                sampled = TexturePixels.sample(image, pixel.armorU(), 16 + pixel.v(), 64, 32);
                alpha = sampled >>> 24;
                if (alpha < SoilLayer.Const.MIN_ALPHA) continue;
                // 将护甲纹理原色与皮革染色通道按比例相乘合成最终底色
                r = ((sampled >> 16) & 255) * ((color >> 16) & 255) / 255;
                g = ((sampled >> 8) & 255) * ((color >> 8) & 255) / 255;
                b = (sampled & 255) * (color & 255) / 255;
                tinted = (alpha << 24) | (r << 16) | (g << 8) | b;
                base = soil.original[i];
                // 多层重叠处按透明度混合，并保留最强遮罩
                soil.original[i] = base == 0 || alpha == 255
                    ? tinted
                    : (Math.max(base >>> 24, alpha) << 24) | SoilLayer.mix(base, tinted, alpha / 255.0f);
            }
        }
        soil.sampled = cleared;
        if (!cleared) Arrays.fill(soil.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        entry.preparedEquipment.put(slot.getName(), new PreparedArmor(signature, cleared));
        soil.version++;
        return cleared;
    }

    // 从资源管理器加载并缓存静态护甲贴图（缺失时缓存 null 避免反复读盘）
    private NativeImage image(Identifier id) {
        NativeImage value;
        Optional<Resource> res;

        if (images.containsKey(id)) return images.get(id);
        res = Minecraft.getInstance().getResourceManager().getResource(id);
        if (res.isEmpty()) {
            images.put(id, null);
            return null;
        }
        try (var in = res.get().open()) {
            value = NativeImage.read(in);
            images.put(id, value);
            return value;
        } catch (Exception ex) {
            images.put(id, null);
            return null;
        }
    }

    // 按内外层脏污版本号增量重绘动态皮肤并上传显存
    private void rebuildSkin(PlayerRenderEntry entry, SoilState state) {
        long version;
        Generated g;
        NativeImage target;
        LegPixel pixel;

        // 组合皮肤内外层版本号作为贴图重绘脏标记
        version = state.inner.version * 31L + state.outer.version;
        if (entry.skinVersion == version && entry.soilSource == state) return;
        g = entry.generated.get("skin");
        if (g != null && (g.texture.getPixels().getWidth() != entry.skin.getWidth()
                || g.texture.getPixels().getHeight() != entry.skin.getHeight())) {
            Minecraft.getInstance().getTextureManager().release(g.id);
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

    // 将单个逻辑像素的污渍混合写入目标皮肤贴图对应的全部高清子像素（保留原透明度）
    private static void blend(NativeImage image, int u, int v, SoilLayer layer, int i) {
        int x0;
        int x1;
        int y0;
        int y1;
        int original;

        if (!layer.dirty(i) || !layer.exists(i)) return;
        // 将逻辑 UV 像素映射到高清贴图子像素矩形
        x0 = u * image.getWidth() / 64;
        x1 = Math.min(image.getWidth(), Math.max(x0 + 1, (u + 1) * image.getWidth() / 64));
        y0 = v * image.getHeight() / 64;
        y1 = Math.min(image.getHeight(), Math.max(y0 + 1, (v + 1) * image.getHeight() / 64));
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                original = image.getPixel(x, y);
                // 只混合可见像素的颜色，保留原有透明度
                if ((original >>> 24) != 0) {
                    image.setPixel(x, y, (original & 0xff000000) | SoilLayer.mix(original, layer.tint[i], layer.depth[i]));
                }
            }
        }
    }

    // 供 AvatarRendererMixin 拦截皮肤查询：存在可见脏污时返回动态贴图 ID，干净时直接透传原皮肤
    public Identifier skin(AvatarRenderState state, Identifier original) {
        boolean hasDirt;
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = ClientRuntime.engine();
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
        DynamicTexture texture = new DynamicTexture(() -> "DirtyShoe " + key, new NativeImage(width, height, true));
        Generated result = new Generated(id, texture);

        Minecraft.getInstance().getTextureManager().register(id, texture);
        entry.generated.put(key, result);
        return result;
    }

    // 供 EquipmentLayerMixin 在原版护甲绘制后叠加半透明腿部灰尘层
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void armor(Model model, Object renderState, ItemStack stack, PoseStack pose, SubmitNodeCollector collector, int light) {
        String remoteId;
        String key;
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = ClientRuntime.engine();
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
                || !(mc.level.getEntity(state.id) instanceof AbstractClientPlayer player)
                || !EquipmentTracker.eligible(stack)) {
            return;
        }
        eq = stack.get(DataComponents.EQUIPPABLE);
        equippedStack = player.getItemBySlot(eq.slot());
        if (!EquipmentTracker.eligible(equippedStack)) return;
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.serverPiece(equippedStack);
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
        if (!prepareEquipment(entry, stack, piece, eq.slot())) return;
        soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;
        legs = poseModels.computeIfAbsent(humanoid, PoseModel::legs);
        snapshots = PoseModel.capture(model, state, legs);
        for (int leg = 0; leg < legs.length; leg++) {
            key = eq.slot().getName() + "/" + leg;
            g = entry.generated.get(key);
            if (g == null) g = make(entry, key, 64, 32);
            // 仅在脏污版本、所属护甲 ID 或图层实例变化时重绘并上传护甲灰尘贴图
            if (g.version != soil.version || !piece.id().equals(g.owner) || g.layer != soil) {
                pixels = g.texture.getPixels();
                pixels.fillRect(0, 0, 64, 32, 0);
                for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                    if (soil.exists(i) && soil.dirty(i)) {
                        pixel = LegPixel.ALL.get(i);
                        // 将像素浓度映射为半透明 Alpha 通道并写入镜像对齐后的护甲 UV
                        pixels.setPixel(pixel.armorU(), pixel.v() + 16, (Math.max(1, Math.round(soil.depth[i] * 255.0f)) << 24) | soil.tint[i]);
                    }
                }
                g.texture.upload();
                g.version = soil.version;
                g.owner = piece.id();
                g.layer = soil;
            }
            collector.order(Const.ARMOR_SUBMIT_ORDER).submitModel(
                legs[leg], snapshots[leg], pose, armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor),
                light, OverlayTexture.NO_OVERLAY, -1, null, 0, null
            );
        }
    }

    // 释放指定玩家的全部动态贴图、渲染类型缓存与原生皮肤内存
    public void removePlayer(UUID uuid) {
        PlayerRenderEntry entry = players.remove(uuid);

        if (entry == null) return;
        for (Generated g : entry.generated.values()) {
            Minecraft.getInstance().getTextureManager().release(g.id);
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
        assets.clear();
    }
}
