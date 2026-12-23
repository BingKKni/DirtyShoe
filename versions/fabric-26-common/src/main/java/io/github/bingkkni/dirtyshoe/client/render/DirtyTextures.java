package io.github.bingkkni.dirtyshoe.client.render;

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
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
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
import net.minecraft.world.item.equipment.Equippable;

// Fabric 26.x 统一皮肤与护甲动态脏污贴图管理器，通过 DustRenderTypes 屏蔽 26.1/26.2/26.3 提交接口差异
public final class DirtyTextures implements AutoCloseable {
    // 渲染槽位、缓存回收间隔与护甲外扩防闪烁常量
    public static final class Const {
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与渲染的护甲槽位
        public static final int EVICTION_TICKS = 100; // 定期清理已离场玩家贴图缓存的间隔 tick 数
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

        // 缓存骨骼节点及全部子部件数组以加速每帧快照读写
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
        boolean skinChecked;
        Identifier skinSource;
        Object sourceTexture;
        NativeImage skin;
        long skinVersion = Long.MIN_VALUE;
        SoilState soilSource;
        SoilState sampledSoil;
    }

    private static volatile EquipmentAssetManager equipmentAssets;

    private final Map<Identifier, NativeImage> images = new HashMap<>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private final Map<ModelPart, PoseModel> poseModels = new IdentityHashMap<>();
    private final Map<Identifier, RenderType> armorTypes = new HashMap<>();
    private int serial;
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
        Minecraft mc = Minecraft.getInstance();
        AbstractTexture texture = mc.getTextureManager() instanceof TextureManagerAccess access
            ? access.dirtyshoe$getLoadedTexture(id)
            : null;
        LegPixel pixel;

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

    // 依次尝试从已加载 DynamicTexture、ReloadableTexture 或资源包流安全深拷贝皮肤图像（先检查 isClosed 防止本地内存崩毁）
    private static NativeImage loadTexture(Minecraft mc, Identifier id, AbstractTexture texture) {
        NativeImage original;
        NativeImage copy;

        try {
            if (texture instanceof DynamicTexture dynamic) {
                original = dynamic.getPixels();
                if (original != null && !original.isClosed()) {
                    copy = new NativeImage(original.getWidth(), original.getHeight(), true);
                    copy.copyFrom(original);
                    return normalizeSkin(copy);
                }
            } else if (texture instanceof ReloadableTexture reloadable) {
                try (TextureContents contents = reloadable.loadContents(mc.getResourceManager())) {
                    original = contents.image();
                    if (original != null && !original.isClosed()) {
                        copy = new NativeImage(original.getWidth(), original.getHeight(), true);
                        copy.copyFrom(original);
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

    // 将旧版 2:1 宽扁皮肤展开为正方形布局并镜像补全左腿与左臂 UV
    private static NativeImage normalizeSkin(NativeImage src) {
        int w;
        int h;
        NativeImage square;

        if (src == null) return null;
        w = src.getWidth();
        h = src.getHeight();
        if (w <= 0 || h <= 0) {
            src.close();
            return null;
        }
        if (w != h * 2) return src;
        try {
            square = new NativeImage(w, w, true);
            square.fillRect(0, 0, w, w, 0);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) square.setPixel(x, y, src.getPixel(x, y));
            }
            copyLimbMirrored(src, square, w, 0, 16, 16, 48);
            copyLimbMirrored(src, square, w, 40, 16, 32, 48);
            return square;
        } finally {
            src.close();
        }
    }

    // 按标准四肢 UV 展开顺序将右肢六个面水平镜像复制到左肢目标区域
    private static void copyLimbMirrored(NativeImage src, NativeImage dst, int texSize, int srcU, int srcV, int dstU, int dstV) {
        copyRectMirroredX(src, dst, texSize, srcU + 4, srcV, dstU + 4, dstV, 4, 4);
        copyRectMirroredX(src, dst, texSize, srcU + 8, srcV, dstU + 8, dstV, 4, 4);
        copyRectMirroredX(src, dst, texSize, srcU, srcV + 4, dstU + 8, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 4, srcV + 4, dstU + 4, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 8, srcV + 4, dstU, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 12, srcV + 4, dstU + 12, dstV + 4, 4, 12);
    }

    // 按当前贴图分辨率缩放矩形 UV 并执行水平翻转逐像素拷贝
    private static void copyRectMirroredX(NativeImage src, NativeImage dst, int texSize, int su, int sv, int du, int dv, int uw, int vh) {
        // 将逻辑 64x64 坐标线性换算为实际贴图像素起点与宽高
        int sx0 = su * texSize / 64;
        int sy0 = sv * texSize / 64;
        int dx0 = du * texSize / 64;
        int dy0 = dv * texSize / 64;
        int pw = (su + uw) * texSize / 64 - sx0;
        int ph = (sv + vh) * texSize / 64 - sy0;

        for (int py = 0; py < ph; py++) {
            for (int px = 0; px < pw; px++) {
                dst.setPixel(dx0 + (pw - 1 - px), dy0 + py, src.getPixel(sx0 + px, sy0 + py));
            }
        }
    }

    // 读取护甲装备模型多层贴图与染色信息，采样生成护甲遮罩与有效原色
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
        boolean anyLoaded = false;
        String slotKey;
        String signature;
        EquipmentClientInfo.LayerType type;
        NativeImage image;
        LegPixel pixel;

        if (info == null) return;
        dye = DyedItemColor.getOrDefault(stack, 0);
        slotKey = slot.getName();
        signature = piece.id() + "/" + assetId + "/" + dye + "/" + System.identityHashCode(piece.soil());
        if (signature.equals(entry.preparedEquipment.get(slotKey))) return;
        entry.preparedEquipment.put(slotKey, signature);
        type = slot == EquipmentSlot.LEGS ? EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS : EquipmentClientInfo.LayerType.HUMANOID;
        for (var layer : info.getLayers(type)) {
            if (layer.usePlayerTexture()) continue;
            color = layer.dyeable().isPresent()
                ? (dye != 0 ? dye : layer.dyeable().get().colorWhenUndyed().map(ARGB::opaque).orElse(0))
                : 0xffffffff;
            if (color == 0) continue;
            image = image(layer.getTextureLocation(type));
            if (image == null) continue;
            if (!anyLoaded) {
                Arrays.fill(piece.soil().original, 0);
                anyLoaded = true;
            }
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                pixel = LegPixel.ALL.get(i);
                sampled = sample(image, pixel.armorU(), 16 + pixel.v(), 64, 32);
                if (ARGB.alpha(sampled) < SoilLayer.Const.MIN_ALPHA) continue;
                // 按染色通道比例调制护甲原像素颜色
                piece.soil().original[i] = ARGB.color(
                    ARGB.alpha(sampled),
                    ARGB.red(sampled) * ARGB.red(color) / 255,
                    ARGB.green(sampled) * ARGB.green(color) / 255,
                    ARGB.blue(sampled) * ARGB.blue(color) / 255
                );
            }
        }
        if (anyLoaded) piece.soil().version++;
    }

    // 加载并缓存护甲纹理原图（依次尝试资源包文件与已注册动态/可重载纹理）
    private NativeImage image(Identifier id) {
        Minecraft mc = Minecraft.getInstance();
        AbstractTexture texture;
        NativeImage orig;
        NativeImage copy;

        if (images.containsKey(id)) return images.get(id);
        try {
            var resource = mc.getResourceManager().getResource(id);
            if (resource.isPresent()) {
                try (var in = resource.get().open()) {
                    copy = NativeImage.read(in);
                    images.put(id, copy);
                    return copy;
                }
            }
            texture = mc.getTextureManager() instanceof TextureManagerAccess access
                ? access.dirtyshoe$getLoadedTexture(id)
                : null;
            if (texture instanceof DynamicTexture dynamic && dynamic.getPixels() != null && !dynamic.getPixels().isClosed()) {
                orig = dynamic.getPixels();
                copy = new NativeImage(orig.getWidth(), orig.getHeight(), true);
                copy.copyFrom(orig);
                images.put(id, copy);
                return copy;
            } else if (texture instanceof ReloadableTexture reloadable) {
                try (TextureContents contents = reloadable.loadContents(mc.getResourceManager())) {
                    orig = contents.image();
                    if (orig != null && !orig.isClosed()) {
                        copy = new NativeImage(orig.getWidth(), orig.getHeight(), true);
                        copy.copyFrom(orig);
                        images.put(id, copy);
                        return copy;
                    }
                }
            }
        } catch (Exception ignored) {}
        images.put(id, null);
        return null;
    }

    // 对任意分辨率贴图的指定逻辑 UV 单元做平均颜色采样
    private static int sample(NativeImage image, int x, int y, int width, int height) {
        int imgW = image.getWidth();
        int imgH = image.getHeight();
        int x0;
        int x1;
        int y0;
        int y1;
        int maxA = 0;
        int count = 0;
        int p;
        int a;
        long r = 0L;
        long g = 0L;
        long b = 0L;

        // 将逻辑 UV 单元格映射到贴图真实像素覆盖范围
        x0 = x * imgW / width;
        x1 = Math.min(imgW, Math.max(x0 + 1, (x + 1) * imgW / width));
        y0 = y * imgH / height;
        y1 = Math.min(imgH, Math.max(y0 + 1, (y + 1) * imgH / height));
        if (x0 < 0 || y0 < 0 || x0 >= imgW || y0 >= imgH) return 0;
        if (x1 == x0 + 1 && y1 == y0 + 1) {
            p = image.getPixel(x0, y0);
            return ARGB.alpha(p) >= SoilLayer.Const.MIN_ALPHA ? p : 0;
        }
        for (int py = y0; py < y1; py++) {
            for (int px = x0; px < x1; px++) {
                p = image.getPixel(px, py);
                a = ARGB.alpha(p);
                if (a >= SoilLayer.Const.MIN_ALPHA) {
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
        float oldX;
        float oldY;
        float oldZ;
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
        ModelPart part;
        PoseModel overlay;

        if (!(renderState instanceof AvatarRenderState state) || mc.level == null || engine == null
                || !(model instanceof HumanoidModel humanoid)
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
            piece = remoteLayer == null || remoteId == null ? null : new EquipmentTracker.Piece(remoteId, remoteLayer);
        }
        if (piece == null || piece.soil().isEmpty()) return;
        entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        prepareEquipment(entry, stack, piece, eq.slot(), eq.assetId().get().identifier(), assetInfo);
        soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;
        humanoid.setupAnim(state);
        for (int leg = 0; leg < 2; leg++) {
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
            part = leg == 0 ? humanoid.rightLeg : humanoid.leftLeg;
            pose.pushPose();
            // 轻微外扩骨骼缩放再抓取姿态快照，避免叠加层与原版护甲模型共面闪烁
            oldX = part.xScale;
            oldY = part.yScale;
            oldZ = part.zScale;
            part.xScale *= Const.ARMOR_SCALE_XZ;
            part.zScale *= Const.ARMOR_SCALE_XZ;
            part.yScale *= Const.ARMOR_SCALE_Y;
            overlay = poseModels.computeIfAbsent(part, PoseModel::new);
            DustRenderTypes.submitArmorModel(
                collector, overlay, overlay.snapshot(), pose, armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor), light
            );
            // 立即恢复原版模型缩放，避免影响后续其他渲染层
            part.xScale = oldX;
            part.yScale = oldY;
            part.zScale = oldZ;
            pose.popPose();
        }
    }

    // 释放指定玩家的全部动态贴图、渲染类型缓存与本地皮肤图像内存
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
    }
}
