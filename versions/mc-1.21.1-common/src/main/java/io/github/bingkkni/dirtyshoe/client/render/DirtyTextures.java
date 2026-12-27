package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.bingkkni.dirtyshoe.client.ClientPlatform;
import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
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
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.FastColor;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.DyedItemColor;

// 1.21.1 皮肤与护甲动态贴图管理器，按穿戴槽位缓存材质层和像素采样结果
public final class DirtyTextures implements AutoCloseable {
    // 渲染槽位、贴图缓存键与护甲外扩系数常量
    public static final class Const {
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与渲染的护甲槽位
        public static final String[] FEET_KEYS = {"feet/0", "feet/1"}; // 左右脚靴子动态贴图缓存键
        public static final String[] LEGS_KEYS = {"legs/0", "legs/1"}; // 左右腿护腿动态贴图缓存键
        public static final int EVICTION_TICKS = 100; // 定期清理已离场玩家贴图缓存的间隔 tick 数
        public static final float ARMOR_SCALE_XZ = 1.004f; // 水平方向轻微外扩系数，防止与护甲表面共面闪烁
        public static final float ARMOR_SCALE_Y = 1.001f; // 竖直方向轻微外扩系数，防止与护甲顶底共面闪烁

        private Const() {}
    }

    // 通过 HttpTextureMixin 读取下载皮肤的原始像素
    public interface CapturedSkin {
        // 获取上传前提前深拷贝保存的 RGBA 皮肤原图，已释放时返回 null
        NativeImage dirtyshoe$getImage();
    }

    // 缓存同一件护甲在当前槽位使用的组件与采样结果
    private record PreparedArmor(ItemStack stack, SoilLayer soil, boolean standard) {}

    // 单张已注册到 TextureManager 的动态贴图及其脏污版本追踪记录
    private static final class Generated {
        final ResourceLocation id;
        final DynamicTexture texture;
        long version = Long.MIN_VALUE;
        String owner;
        SoilLayer layer;

        // 绑定动态贴图资源 ID 与纹理实例
        Generated(ResourceLocation id, DynamicTexture texture) {
            this.id = id;
            this.texture = texture;
        }
    }

    // 单个玩家对应的原皮肤缓存、护甲采样状态与已生成动态贴图集合
    private static final class PlayerRenderEntry extends SkinCache<Generated> {
        final PreparedArmor[] preparedArmor = new PreparedArmor[2];
    }

    private static boolean readingOriginalSkin;
    private final ClientPlatform platform;
    private final Map<ResourceLocation, NativeImage> images = new HashMap<>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private final Map<ResourceLocation, RenderType> armorTypes = new HashMap<>();
    private int evictTicks;

    // 通过加载器接口解析当前护甲所用的材质
    public DirtyTextures(ClientPlatform platform) {
        this.platform = platform;
    }

    // 查询原皮肤期间跳过玩家皮肤拦截，避免递归合成
    public static boolean isReadingOriginalSkin() {
        return readingOriginalSkin;
    }

    // 只在读取原版皮肤的调用栈中持有重入锁
    private static ResourceLocation originalSkinLocation(AbstractClientPlayer player) {
        boolean previous = readingOriginalSkin;

        readingOriginalSkin = true;
        try {
            return player.getSkin().texture();
        } finally {
            readingOriginalSkin = previous;
        }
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
        if (++evictTicks >= Const.EVICTION_TICKS) {
            evictTicks = 0;
            if (mc.level != null && (players.size() > 1 || (!players.isEmpty() && !players.containsKey(selfId)))) {
                present = new HashSet<>();
                for (var p : mc.level.players()) present.add(p.getUUID());
                for (UUID uuid : new ArrayList<>(players.keySet())) {
                    if (!present.contains(uuid)) removePlayer(uuid);
                }
            }
        }
        entry = players.computeIfAbsent(selfId, k -> new PlayerRenderEntry());
        prepareSkin(entry, originalSkinLocation(mc.player), state);
        if (rebuild && entry.prepareSkinUpload(state, false)) rebuildSkin(entry, state);
        for (EquipmentSlot slot : Const.ARMOR_SLOTS) {
            stack = mc.player.getItemBySlot(slot);
            piece = tracker.serverPiece(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(entry, mc.player, stack, piece.soil(), slot);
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

    // 按常规刷新节奏重建本地玩家可见的动态皮肤贴图
    public void rebuildLocalSkin(SoilState state) {
        Minecraft mc = Minecraft.getInstance();
        PlayerRenderEntry entry;

        if (mc.player == null) return;
        entry = players.get(mc.player.getUUID());
        if (entry != null && entry.prepareSkinUpload(state, false)) rebuildSkin(entry, state);
    }

    // 加载并归一化玩家皮肤底图（优先取 HttpTextureMixin 拦截的在线皮肤副本），并采样腿部内外层底色
    private void prepareSkin(PlayerRenderEntry entry, ResourceLocation id, SoilState state) {
        Object texture = Minecraft.getInstance().getTextureManager().getTexture(id, null);
        NativeImage liveCaptured = texture instanceof CapturedSkin cs ? cs.dirtyshoe$getImage()
            : texture instanceof DynamicTexture dynamic ? dynamic.getPixels() : null;
        NativeImage copy;
        LegPixel pixel;

        if (entry.beginRead(id, texture, liveCaptured,
                previous -> Minecraft.getInstance().getTextureManager().release(previous.id))) {
            try {
                if (liveCaptured != null && liveCaptured.format() == NativeImage.Format.RGBA) {
                    // 原始图像可能由纹理管理器异步释放，合成只访问独立副本
                    copy = new NativeImage(liveCaptured.getWidth(), liveCaptured.getHeight(), false);
                    copy.copyFrom(liveCaptured);
                    entry.skin = TexturePixels.normalizeSkin(copy);
                } else {
                    entry.skin = TexturePixels.normalizeSkin(readResource(id));
                }
            } catch (RuntimeException ex) {
                ClientRuntime.LOG.debug("Skin is not available yet: {}", id, ex);
            }
        }
        if (entry.skin != null) {
            if (entry.sampledSoil != state) {
                for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                    pixel = LegPixel.ALL.get(i);
                    // 将腿部逻辑坐标映射到原始皮肤内外层
                    state.inner.original[i] = TexturePixels.sampleArgb(entry.skin, pixel.skinU(false), pixel.skinV(false), 64, 64);
                    state.outer.original[i] = TexturePixels.sampleArgb(entry.skin, pixel.skinU(true), pixel.skinV(true), 64, 64);
                }
                state.inner.sampled = state.outer.sampled = true;
                entry.sampledSoil = state;
            }
        }
    }

    // 按原版材质层顺序采样护甲，多层皮革仅对可染色层应用物品颜色
    private boolean prepareEquipment(PlayerRenderEntry entry, LivingEntity entity, ItemStack stack, SoilLayer soil, EquipmentSlot slot) {
        int index = slot == EquipmentSlot.FEET ? 0 : 1;
        int dye;
        int sampled;
        int alpha;
        int base;
        boolean loaded = false;
        PreparedArmor cached = entry.preparedArmor[index];
        NativeImage image;
        LegPixel pixel;

        if (cached != null && soil.sampled && cached.soil() == soil && ItemStack.isSameItemSameComponents(cached.stack(), stack)) {
            return cached.standard();
        }
        if (!(stack.getItem() instanceof ArmorItem armor) || armor.getEquipmentSlot() != slot) return false;
        dye = stack.is(ItemTags.DYEABLE) ? FastColor.ARGB32.opaque(DyedItemColor.getOrDefault(stack, DyedItemColor.LEATHER_COLOR)) : -1;
        for (var layer : armor.getMaterial().value().layers()) {
            image = image(platform.resolveArmorTexture(entity, stack, layer, slot));
            if (image == null) continue;
            // 异形护甲不使用标准腿部 UV，跳过覆盖层以免贴错位置
            if (image.getWidth() < 64 || image.getWidth() != image.getHeight() * 2) {
                soil.sampled = false;
                Arrays.fill(soil.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
                entry.preparedArmor[index] = new PreparedArmor(stack.copy(), soil, false);
                soil.version++;
                return false;
            }
            if (!loaded) Arrays.fill(soil.original, 0);
            loaded = true;
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将腿部像素映射到护甲 UV 并按图层透明度合成原色
                sampled = TexturePixels.sampleArgb(image, pixel.armorU(), 16 + pixel.v(), 64, 32);
                alpha = FastColor.ARGB32.alpha(sampled);
                if (alpha < SoilLayer.Const.MIN_ALPHA) continue;
                if (layer.dyeable()) sampled = FastColor.ARGB32.multiply(sampled, dye);
                base = soil.original[i];
                // 多层重叠处按透明度混合，并保留最强遮罩
                soil.original[i] = base == 0 || alpha == 255 ? sampled
                    : (Math.max(base >>> 24, alpha) << 24) | SoilLayer.mix(base, sampled, alpha / 255.0f);
            }
        }
        soil.sampled = loaded;
        if (!loaded) Arrays.fill(soil.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        entry.preparedArmor[index] = new PreparedArmor(stack.copy(), soil, true);
        soil.version++;
        return true;
    }

    // 缓存静态护甲材质，包括资源包中不存在的图层
    private NativeImage image(ResourceLocation id) {
        if (!images.containsKey(id)) images.put(id, readResource(id));
        return images.get(id);
    }

    // 只接受可安全按 RGBA 采样的图像，其他格式立即释放
    private static NativeImage readResource(ResourceLocation id) {
        NativeImage image;

        try (var stream = Minecraft.getInstance().getResourceManager().open(id)) {
            image = NativeImage.read(stream);
            if (image.format() == NativeImage.Format.RGBA) return image;
            image.close();
        } catch (Exception ex) {
            ClientRuntime.LOG.debug("Texture is not available yet: {}", id);
        }
        return null;
    }

    // 按版本增量重绘动态皮肤贴图并上传显存
    private void rebuildSkin(PlayerRenderEntry entry, SoilState state) {
        long version;
        Generated g;

        // 组合皮肤内外层版本号作为脏重绘标记
        version = state.inner.version * 31L + state.outer.version;
        if (entry.skinVersion == version && entry.soilSource == state) return;
        g = entry.generated.get("skin");
        if (g != null && (g.texture.getPixels().getWidth() != entry.skin.getWidth()
                || g.texture.getPixels().getHeight() != entry.skin.getHeight())) {
            Minecraft.getInstance().getTextureManager().release(g.id);
            armorTypes.remove(g.id);
            entry.generated.remove("skin");
            g = null;
        }
        if (g == null) g = make(entry, "skin", entry.skin.getWidth(), entry.skin.getHeight());
        TexturePixels.composeSkin(entry.skin, g.texture.getPixels(), state);
        g.texture.upload();
        entry.skinVersion = version;
        entry.soilSource = state;
    }

    // 供 PlayerRendererMixin 拦截皮肤查询：仅在主线程且带污渍时返回动态贴图 ID
    public ResourceLocation skin(AbstractClientPlayer player, ResourceLocation original) {
        boolean hasDirt;
        Minecraft mc;
        DirtyShoeEngine engine;
        SoilState soil;
        RemotePlayerState remote;
        PlayerRenderEntry entry;

        // 过滤非主线程调用以及已生成的 dirtyshoe 命名空间贴图
        if (original == null || readingOriginalSkin || "dirtyshoe".equals(original.getNamespace())) return original;
        mc = Minecraft.getInstance();
        if (!mc.isSameThread()) return original;
        engine = ClientRuntime.engine();
        if (engine == null) return original;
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
        prepareSkin(entry, original, soil);
        if (entry.prepareSkinUpload(soil, player == mc.player)) rebuildSkin(entry, soil);
        return entry.skinOrOriginal(soil, original, texture -> texture.id);
    }

    // 分配透明画布并向 TextureManager 注册一张新的动态贴图
    private Generated make(PlayerRenderEntry entry, String key, int width, int height) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("dirtyshoe", SkinCache.nextPath());
        NativeImage img = new NativeImage(width, height, true);
        DynamicTexture texture;
        Generated result;

        img.fillRect(0, 0, width, height, 0);
        texture = new DynamicTexture(img);
        Minecraft.getInstance().getTextureManager().register(id, texture);
        result = new Generated(id, texture);
        entry.generated.put(key, result);
        return result;
    }

    // 供 HumanoidArmorLayerMixin 在原版护甲绘制完成后叠加半透明腿部灰尘层
    public void armor(
        LivingEntity entity,
        EquipmentSlot slot,
        HumanoidModel<?> model,
        PoseStack pose,
        MultiBufferSource buffers,
        int light
    ) {
        int alpha;
        float oldX;
        float oldY;
        float oldZ;
        String pieceId;
        String[] keys;
        Minecraft mc;
        DirtyShoeEngine engine;
        ItemStack stack;
        SoilLayer soil;
        EquipmentTracker.Piece piece;
        RemotePlayerState remote;
        PlayerRenderEntry entry;
        ModelPart part;
        Generated g;
        NativeImage pixels;
        LegPixel pixel;
        VertexConsumer consumer;

        if (!(entity instanceof AbstractClientPlayer player)) return;
        if (slot != EquipmentSlot.FEET && slot != EquipmentSlot.LEGS) return;
        stack = player.getItemBySlot(slot);
        if (!EquipmentTracker.eligible(stack) || ((ArmorItem) stack.getItem()).getEquipmentSlot() != slot) return;
        engine = ClientRuntime.engine();
        if (engine == null) return;
        mc = Minecraft.getInstance();
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.serverPiece(stack);
            if (piece == null) return;
            pieceId = piece.id();
            soil = piece.soil();
        } else {
            remote = engine.remoteVisuals.get(player.getUUID());
            if (remote == null || !remote.soil.armorCheck) return;
            soil = slot == EquipmentSlot.FEET ? remote.soil.boots : remote.soil.leggings;
            pieceId = slot == EquipmentSlot.FEET ? remote.bootsId : remote.leggingsId;
            if (soil == null || pieceId == null || !EquipmentTracker.matches(stack, pieceId)) return;
        }
        entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        if (!prepareEquipment(entry, entity, stack, soil, slot) || !soil.hasVisibleSoil()) return;
        keys = slot == EquipmentSlot.FEET ? Const.FEET_KEYS : Const.LEGS_KEYS;
        for (int leg = 0; leg < 2; leg++) {
            part = leg == 0 ? model.rightLeg : model.leftLeg;
            if (part == null || !part.visible) continue;
            g = entry.generated.get(keys[leg]);
            if (g == null) g = make(entry, keys[leg], 64, 32);
            // 仅当脏污版本、所属护甲 ID 或图层实例变动时重绘并上传护甲灰尘贴图
            if (g.version != soil.version || !pieceId.equals(g.owner) || g.layer != soil) {
                pixels = g.texture.getPixels();
                pixels.fillRect(0, 16, 16, 16, 0);
                for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                    if (soil.exists(i) && soil.dirty(i)) {
                        pixel = LegPixel.ALL.get(i);
                        // 将像素浓度映射为半透明 Alpha 并转为 NativeImage 使用的 ABGR 字节序
                        alpha = Math.max(1, Math.min(255, Math.round(soil.depth[i] * 255.0f)));
                        pixels.setPixelRGBA(pixel.armorU(), pixel.v() + 16, TexturePixels.swapRedBlue((alpha << 24) | soil.tint[i]));
                    }
                }
                g.texture.upload();
                g.version = soil.version;
                g.owner = pieceId;
                g.layer = soil;
            }
            pose.pushPose();
            // 轻微外扩骨骼缩放以防止灰尘层与护甲模型表面共面闪烁
            oldX = part.xScale;
            oldY = part.yScale;
            oldZ = part.zScale;
            // 按各轴原有缩放外扩，不覆盖其他模组的非单位姿态
            part.xScale *= Const.ARMOR_SCALE_XZ;
            part.zScale *= Const.ARMOR_SCALE_XZ;
            part.yScale *= Const.ARMOR_SCALE_Y;
            try {
                consumer = buffers.getBuffer(armorTypes.computeIfAbsent(g.id, texture -> RenderType.entityTranslucent(texture, false)));
                part.render(pose, consumer, light, OverlayTexture.NO_OVERLAY);
            } finally {
                // 即使模组模型渲染失败也要恢复共用骨骼和姿态栈
                part.xScale = oldX;
                part.yScale = oldY;
                part.zScale = oldZ;
                pose.popPose();
            }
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
        armorTypes.clear();
        for (NativeImage image : images.values()) {
            if (image != null) image.close();
        }
        images.clear();
    }
}
