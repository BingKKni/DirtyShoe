package io.github.bingkkni.dirtyshoe.client.render;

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
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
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

    // 骨骼部位及其子部件的瞬间姿态快照，用于延迟渲染提交时还原准确动作
    private record PartSnapshot(
        PartPose singlePose,
        boolean singleVisible,
        boolean singleSkip,
        PartPose[] poses,
        boolean[] visible,
        boolean[] skip
    ) {}

    // 包装原版腿部骨骼供 SubmitNodeCollector 延迟提交渲染的轻量适配器模型
    private static final class PoseModel extends Model<PartSnapshot> {
        private final ModelPart[] parts;

        // 缓存该骨骼节点及全部子部件数组以加速快照读写
        PoseModel(ModelPart root) {
            super(root, RenderTypes::entityTranslucent);
            this.parts = allParts().toArray(ModelPart[]::new);
        }

        // 捕获当前骨骼树姿态、可见性与跳过标志快照
        PartSnapshot snapshot() {
            int n;
            PartPose[] poses;
            boolean[] visible;
            boolean[] skip;
            ModelPart p;

            if (parts.length == 1) {
                p = parts[0];
                return new PartSnapshot(p.storePose(), p.visible, p.skipDraw, null, null, null);
            }
            n = parts.length;
            poses = new PartPose[n];
            visible = new boolean[n];
            skip = new boolean[n];
            for (int i = 0; i < n; i++) {
                p = parts[i];
                poses[i] = p.storePose();
                visible[i] = p.visible;
                skip[i] = p.skipDraw;
            }
            return new PartSnapshot(null, false, false, poses, visible, skip);
        }

        // 实际绘制阶段按快照还原全部骨骼姿态与可见状态
        @Override
        public void setupAnim(PartSnapshot s) {
            ModelPart p;

            if (parts.length == 1) {
                p = parts[0];
                p.loadPose(s.singlePose());
                p.visible = s.singleVisible();
                p.skipDraw = s.singleSkip();
                return;
            }
            for (int i = 0; i < parts.length; i++) {
                p = parts[i];
                p.loadPose(s.poses()[i]);
                p.visible = s.visible()[i];
                p.skipDraw = s.skip()[i];
            }
        }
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

    // 单个玩家对应的原皮肤缓存、护甲采样签名与已生成动态贴图集合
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

    private static volatile EquipmentAssetManager equipmentAssets;

    private final ClientPlatform platform;
    private final Map<Identifier, NativeImage> images = new HashMap<>();
    private final Map<Identifier, EquipmentClientInfo> assets = new HashMap<>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private final Map<ModelPart, PoseModel> poseModels = new IdentityHashMap<>();
    private final Map<Identifier, RenderType> armorTypes = new HashMap<>();
    private int serial;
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
            piece = tracker.equipped(stack);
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

        if (!id.equals(entry.skinSource) || texture != entry.sourceTexture || (entry.skin == null && !entry.skinFailed)) {
            entry.skinSource = id;
            entry.sourceTexture = texture;
            entry.sampledSoil = null;
            entry.skinFailed = false;
            if (entry.skin != null) {
                entry.skin.close();
                entry.skin = null;
            }
            try {
                loaded = null;
                if (texture instanceof DynamicTexture dynamic && dynamic.getPixels() != null) {
                    loaded = copyImage(dynamic.getPixels());
                } else if (texture instanceof ReloadableTexture reloadable) {
                    try (var contents = reloadable.loadContents(mc.getResourceManager())) {
                        loaded = copyImage(contents.image());
                    }
                } else {
                    var res = mc.getResourceManager().getResource(id);
                    if (res.isPresent()) {
                        try (var in = res.get().open()) {
                            loaded = NativeImage.read(in);
                        }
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
                ClientRuntime.LOG.debug("Skin is not available yet: {}", id);
            }
        }
        if (entry.skin != null) {
            if (entry.sampledSoil != state) {
                for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                    pixel = LegPixel.ALL.get(i);
                    state.inner.original[i] = sample(entry.skin, pixel.skinU(false), pixel.skinV(false), 64, 64);
                    state.outer.original[i] = sample(entry.skin, pixel.skinU(true), pixel.skinV(true), 64, 64);
                }
                entry.sampledSoil = state;
            }
            if (rebuild) rebuildSkin(entry, state);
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

    // 将旧版 2:1 宽扁皮肤自动展开为标准正方形布局，镜像补全左腿与左臂 UV 区域
    private static NativeImage normalizeSkin(NativeImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        NativeImage square;

        if (w != h * 2 || h <= 0) return image;
        square = new NativeImage(w, w, true);
        square.copyFrom(image);
        image.close();
        square.fillRect(0, h, w, h, 0);
        // 镜像展开右腿贴图到左腿区域
        copyLegacyBox(square, 4, 16, 20, 48, 4, 4, w);
        copyLegacyBox(square, 8, 16, 24, 48, 4, 4, w);
        copyLegacyBox(square, 0, 20, 24, 52, 4, 12, w);
        copyLegacyBox(square, 4, 20, 20, 52, 4, 12, w);
        copyLegacyBox(square, 8, 20, 16, 52, 4, 12, w);
        copyLegacyBox(square, 12, 20, 28, 52, 4, 12, w);
        // 镜像展开右臂贴图到左臂区域
        copyLegacyBox(square, 44, 16, 36, 48, 4, 4, w);
        copyLegacyBox(square, 48, 16, 40, 48, 4, 4, w);
        copyLegacyBox(square, 40, 20, 40, 52, 4, 12, w);
        copyLegacyBox(square, 44, 20, 36, 52, 4, 12, w);
        copyLegacyBox(square, 48, 20, 32, 52, 4, 12, w);
        copyLegacyBox(square, 52, 20, 44, 52, 4, 12, w);
        return square;
    }

    // 按当前贴图分辨率缩放 UV 矩形并执行水平翻转复制
    private static void copyLegacyBox(NativeImage img, int sx, int sy, int dstX, int dstY, int bw, int bh, int w) {
        // 将逻辑 64x64 UV 坐标线性映射到实际分辨率像素区间
        int x0 = sx * w / 64;
        int x1 = (sx + bw) * w / 64;
        int y0 = sy * w / 64;
        int y1 = (sy + bh) * w / 64;
        int dx0 = dstX * w / 64;
        int dy0 = dstY * w / 64;

        if (x1 > x0 && y1 > y0) img.copyRect(x0, y0, dx0 - x0, dy0 - y0, x1 - x0, y1 - y0, true, false);
    }

    // 读取护甲装备模型多层贴图与染色信息，采样生成每格像素的有效遮罩与原色
    private void prepareEquipment(PlayerRenderEntry entry, ItemStack stack, EquipmentTracker.Piece piece, EquipmentSlot slot) {
        int dye;
        int color;
        int sampled;
        int r;
        int g;
        int b;
        boolean cleared = false;
        String signature;
        Identifier id;
        Equippable eq = stack.get(DataComponents.EQUIPPABLE);
        ResourceKey<EquipmentAsset> assetKey;
        EquipmentAssetManager manager;
        EquipmentClientInfo info;
        EquipmentClientInfo.LayerType type;
        NativeImage image;
        LegPixel pixel;

        if (eq == null || eq.assetId().isEmpty()) return;
        assetKey = eq.assetId().get();
        id = assetKey.identifier();
        dye = DyedItemColor.getOrDefault(stack, 0);
        signature = BuiltInRegistries.ITEM.getKey(stack.getItem()) + "/" + id + "/" + dye + "/" + slot + "/" + System.identityHashCode(piece.soil());
        if (signature.equals(entry.preparedEquipment.get(piece.id()))) return;
        entry.preparedEquipment.put(piece.id(), signature);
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
            color = layer.dyeable().isPresent()
                ? (dye != 0 ? dye : layer.dyeable().get().colorWhenUndyed().map(ARGB::opaque).orElse(0))
                : 0xffffffff;
            if (color == 0) continue;
            if (!cleared) {
                Arrays.fill(piece.soil().original, 0);
                cleared = true;
            }
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                pixel = LegPixel.ALL.get(i);
                sampled = sample(image, pixel.armorU(), 16 + pixel.v(), 64, 32);
                if ((sampled >>> 24) < SoilLayer.Const.MIN_ALPHA) continue;
                // 将护甲纹理原色与皮革染色通道按比例相乘合成最终底色
                r = ((sampled >> 16) & 255) * ((color >> 16) & 255) / 255;
                g = ((sampled >> 8) & 255) * ((color >> 8) & 255) / 255;
                b = (sampled & 255) * (color & 255) / 255;
                piece.soil().original[i] = (sampled & 0xff000000) | (r << 16) | (g << 8) | b;
            }
        }
        if (cleared) piece.soil().version++;
    }

    // 从资源管理器加载并缓存静态护甲贴图（缺失时缓存 null 避免反复读盘）
    private NativeImage image(Identifier id) {
        NativeImage value;

        if (images.containsKey(id)) return images.get(id);
        var res = Minecraft.getInstance().getResourceManager().getResource(id);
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

    // 对任意高清或低清贴图的指定逻辑 UV 单元格做 Alpha 加权平均采样
    private static int sample(NativeImage image, int x, int y, int width, int height) {
        int iw = image.getWidth();
        int ih = image.getHeight();
        int x0;
        int x1;
        int y0;
        int y1;
        int maxA = 0;
        int count = 0;
        int p;
        int a;
        long aSum = 0L;
        long rSum = 0L;
        long gSum = 0L;
        long bSum = 0L;

        // 将逻辑 UV 单元格映射到贴图真实像素覆盖范围
        x0 = x * iw / width;
        x1 = Math.min(iw, Math.max(x0 + 1, (x + 1) * iw / width));
        y0 = y * ih / height;
        y1 = Math.min(ih, Math.max(y0 + 1, (y + 1) * ih / height));
        if (x0 < 0 || y0 < 0 || x0 >= iw || y0 >= ih) return 0;
        if (x1 - x0 == 1 && y1 - y0 == 1) return image.getPixel(x0, y0);
        for (int py = y0; py < y1; py++) {
            for (int px = x0; px < x1; px++) {
                p = image.getPixel(px, py);
                a = p >>> 24;
                if (a >= SoilLayer.Const.MIN_ALPHA) {
                    if (a > maxA) maxA = a;
                    aSum += a;
                    // 按 Alpha 权重累加三通道颜色避免半透明边缘色差污染
                    rSum += (long) ((p >> 16) & 255) * a;
                    gSum += (long) ((p >> 8) & 255) * a;
                    bSum += (long) (p & 255) * a;
                    count++;
                }
            }
        }
        if (count == 0 || aSum == 0L) return image.getPixel(x0, y0);
        return (maxA << 24) | ((int) (rSum / aSum) << 16) | ((int) (gSum / aSum) << 8) | (int) (bSum / aSum);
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
        Generated g;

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
        hasDirt = soil.inner.hasVisibleSoil() || soil.outer.hasVisibleSoil();
        if (!hasDirt && player != mc.player) return original;
        entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareSkin(entry, original, soil, hasDirt);
        if (!soil.inner.hasVisibleSoil() && !soil.outer.hasVisibleSoil()) return original;
        g = entry.generated.get("skin");
        return g == null ? original : g.id;
    }

    // 分配并向 TextureManager 注册一张新的动态贴图
    private Generated make(PlayerRenderEntry entry, String key, int width, int height) {
        Identifier id = Identifier.fromNamespaceAndPath("dirtyshoe", "generated/" + serial++);
        DynamicTexture texture = new DynamicTexture(() -> "DirtyShoe " + key, new NativeImage(width, height, true));
        Generated result = new Generated(id, texture);

        Minecraft.getInstance().getTextureManager().register(id, texture);
        entry.generated.put(key, result);
        return result;
    }

    // 供 EquipmentLayerMixin 在原版护甲绘制后叠加半透明腿部灰尘层
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void armor(Model model, Object renderState, ItemStack stack, PoseStack pose, SubmitNodeCollector collector, int light) {
        float oldX;
        float oldY;
        float oldZ;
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
        ModelPart part;
        PoseModel overlay;

        if (!(renderState instanceof AvatarRenderState state) || mc.level == null || engine == null
                || !(model instanceof HumanoidModel humanoid)
                || !(mc.level.getEntity(state.id) instanceof AbstractClientPlayer player)
                || !EquipmentTracker.eligible(stack)) {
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
            piece = remoteLayer == null || remoteId == null ? null : new EquipmentTracker.Piece(remoteId, remoteLayer);
        }
        if (piece == null || piece.soil().isEmpty()) return;
        entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareEquipment(entry, stack, piece, eq.slot());
        soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;
        humanoid.setupAnim(state);
        for (int leg = 0; leg < 2; leg++) {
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
            part = leg == 0 ? humanoid.rightLeg : humanoid.leftLeg;
            pose.pushPose();
            // 轻微外扩骨骼缩放再捕获快照，防止叠加层与原版护甲模型共面导致 Z-fighting 闪烁
            oldX = part.xScale;
            oldY = part.yScale;
            oldZ = part.zScale;
            part.xScale *= Const.ARMOR_SCALE_XZ;
            part.zScale *= Const.ARMOR_SCALE_XZ;
            part.yScale *= Const.ARMOR_SCALE_Y;
            overlay = poseModels.computeIfAbsent(part, PoseModel::new);
            collector.order(Const.ARMOR_SUBMIT_ORDER).submitModel(
                overlay, overlay.snapshot(), pose, armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor),
                light, OverlayTexture.NO_OVERLAY, -1, null, 0, null
            );
            // 立即还原原版模型缩放，避免影响后续其他渲染层
            part.xScale = oldX;
            part.yScale = oldY;
            part.zScale = oldZ;
            pose.popPose();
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
