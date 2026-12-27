package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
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
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.DyeableLeatherItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.client.ForgeHooksClient;

// Forge 1.20.1 皮肤与护甲动态脏污贴图管理器：处理 ABGR 字节序转换、皮肤递归锁、旧版皮肤归一化及模组护甲兼容
public final class DirtyTextures implements AutoCloseable {
    // 渲染槽位、贴图缓存键、上传节流间隔与护甲外扩系数常量
    public static final class Const {
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与渲染的护甲槽位
        public static final String[] FEET_KEYS = {"feet/0", "feet/1"}; // 左右脚靴子动态贴图缓存键
        public static final String[] LEGS_KEYS = {"legs/0", "legs/1"}; // 左右腿护腿动态贴图缓存键
        public static final long SKIN_UPLOAD_INTERVAL_NANOS = 100_000_000L; // 本地皮肤显存重传最小节流间隔纳秒
        public static final int EVICTION_TICKS = 100; // 定期清理已离场玩家贴图缓存的间隔 tick 数
        public static final float ARMOR_SCALE_XZ = 1.004f; // 水平方向轻微外扩系数，防止与护甲表面共面闪烁
        public static final float ARMOR_SCALE_Y = 1.001f; // 竖直方向轻微外扩系数，防止与护甲顶底共面闪烁

        private Const() {}
    }

    // 由 HttpTextureMixin 实现在在线下载皮肤纹理上的图像读取接口
    public interface CapturedSkin {
        // 获取上传前提前深拷贝保存的 RGBA 皮肤原图，已释放时返回 null
        NativeImage dirtyshoe$getImage();
    }

    // 单槽位护甲原色采样复用状态，避免未换装时每 tick 重复查询 Forge 贴图钩子与遍历像素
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
        final PreparedArmor[] preparedArmor = {new PreparedArmor(), new PreparedArmor()};
        long lastSkinUploadNanos;
    }

    // 重入锁标志：防止 prepareSkin 调用 player.getSkinTextureLocation() 时再次触发 AbstractClientPlayerMixin 形成无限递归
    private static boolean readingOriginalSkin;

    private final Map<ResourceLocation, NativeImage> images = new HashMap<>();
    private final Map<ArmorItem, String[]> defaultArmorTextures = new IdentityHashMap<>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<>();
    private final Map<ResourceLocation, RenderType> armorTypes = new HashMap<>();
    private int evictTicks;
    private long skinGeneration;

    // 返回本地玩家皮肤遮罩重采样的递增版本号，供权威模式按需上报 SkinUpdate
    public long skinGeneration() {
        return skinGeneration;
    }

    // 供 AbstractClientPlayerMixin 查询当前是否处于读取原始皮肤路径的重入保护期
    public static boolean isReadingOriginalSkin() {
        return readingOriginalSkin;
    }

    // 在重入锁保护下安全获取玩家未被脏污替换前的原始皮肤路径
    public static ResourceLocation originalSkinLocation(AbstractClientPlayer player) {
        boolean prev = readingOriginalSkin;

        readingOriginalSkin = true;
        try {
            return player.getSkinTextureLocation();
        } finally {
            readingOriginalSkin = prev;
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
            piece = tracker.equipped(stack);
            if (slot == EquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(entry, mc.player, stack, piece.id(), piece.soil(), slot);
        }
    }

    // 加载并归一化玩家皮肤底图（优先取 HttpTextureMixin 拦截的在线皮肤副本），并采样腿部内外层底色
    private void prepareSkin(PlayerRenderEntry entry, ResourceLocation id, SoilState state) {
        Minecraft mc = Minecraft.getInstance();
        // 只查询已加载纹理，下载未完成时不能注册缺图占位符
        Object texture = mc.getTextureManager().getTexture(id, null);
        NativeImage liveCaptured = texture instanceof CapturedSkin cs ? cs.dirtyshoe$getImage()
            : texture instanceof DynamicTexture dynamic ? dynamic.getPixels() : null;
        NativeImage copy;
        NativeImage loaded;
        LegPixel pixel;

        if (entry.beginRead(id, texture, liveCaptured,
                previous -> Minecraft.getInstance().getTextureManager().release(previous.id))) {
            try {
                if (liveCaptured != null && liveCaptured.format() == NativeImage.Format.RGBA) {
                    // 合成图只持有独立副本，防止下载纹理释放原图
                    copy = new NativeImage(liveCaptured.getWidth(), liveCaptured.getHeight(), false);
                    copy.copyFrom(liveCaptured);
                    entry.skin = TexturePixels.normalizeSkin(copy);
                } else {
                    try (var in = mc.getResourceManager().open(id)) {
                        loaded = NativeImage.read(in);
                        if (loaded.format() == NativeImage.Format.RGBA) entry.skin = TexturePixels.normalizeSkin(loaded);
                        else loaded.close();
                    }
                }
            } catch (Exception ex) {
                DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id);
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
                if (DirtyShoeClient.engine() != null && state == DirtyShoeClient.engine().soil) {
                    skinGeneration++;
                }
            }
        }
    }

    // 根据 ArmorMaterial 名称拼装并缓存四条默认护甲纹理路径（主体/护腿及皮革叠层）
    private String[] defaultTexturesFor(ArmorItem armor) {
        int colon;
        String baseName;
        String domain;
        String path;
        String prefix;
        String[] cached = defaultArmorTextures.get(armor);

        if (cached != null) return cached;
        baseName = armor.getMaterial().getName();
        colon = baseName.indexOf(':');
        domain = colon >= 0 ? baseName.substring(0, colon) : "minecraft";
        path = colon >= 0 ? baseName.substring(colon + 1) : baseName;
        prefix = domain + ":textures/models/armor/" + path + "_layer_";
        cached = new String[]{prefix + "1.png", prefix + "2.png", prefix + "1_overlay.png", prefix + "2_overlay.png"};
        defaultArmorTextures.put(armor, cached);
        return cached;
    }

    // 安全解析可空的资源路径字符串
    private static ResourceLocation safeLocation(String location) {
        return location == null ? null : ResourceLocation.tryParse(location);
    }

    // 经由 ForgeHooksClient 解析护甲贴图与染色叠层并采样有效像素；非标准 2:1 护甲贴图安全跳过防 UV 错位
    private boolean prepareEquipment(
        PlayerRenderEntry entry,
        LivingEntity entity,
        ItemStack stack,
        String pieceId,
        SoilLayer soil,
        EquipmentSlot slot
    ) {
        int dye;
        int dyeR;
        int dyeG;
        int dyeB;
        int u;
        int v;
        int pixel;
        int outArgb;
        int baseA;
        int ov;
        int ovA;
        boolean isDyeable;
        boolean legs;
        boolean standard;
        String resolved;
        String overlayResolved;
        String[] defaults;
        CompoundTag tagRef;
        PreparedArmor prep;
        NativeImage image;
        NativeImage overlay;
        LegPixel p;

        if (!(stack.getItem() instanceof ArmorItem armor)) return false;
        prep = entry.preparedArmor[slot == EquipmentSlot.FEET ? 0 : 1];
        isDyeable = armor instanceof DyeableLeatherItem;
        dye = isDyeable ? ((DyeableLeatherItem) armor).getColor(stack) : 0xffffff;
        tagRef = stack.getTag();
        if (prep.lastStack == stack && prep.lastItem == armor && prep.lastTagRef == tagRef
                && pieceId.equals(prep.lastPieceId) && prep.lastSoil == soil && prep.lastDye == dye) {
            return prep.standardModel;
        }
        defaults = defaultTexturesFor(armor);
        legs = slot == EquipmentSlot.LEGS;
        resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaults[legs ? 1 : 0], slot, null);
        overlayResolved = isDyeable ? ForgeHooksClient.getArmorTexture(entity, stack, defaults[legs ? 3 : 2], slot, "overlay") : null;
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

        image = image(safeLocation(resolved));
        if (image == null) {
            soil.sampled = false;
            Arrays.fill(soil.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
            prep.standardModel = true;
            soil.version++;
            return true;
        }
        // 仅支持标准 2:1 人形护甲贴图比例，自定义异形 UV 模组护甲返回 false 跳过叠加层绘制
        standard = image.getWidth() >= 64 && image.getHeight() >= 32 && image.getWidth() == image.getHeight() * 2;
        prep.standardModel = standard;
        if (!standard) {
            Arrays.fill(soil.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
            soil.version++;
            return false;
        }
        overlay = overlayResolved == null ? null : image(safeLocation(overlayResolved));
        if (overlay != null && (overlay.getWidth() < 64 || overlay.getHeight() < 32 || overlay.getWidth() != overlay.getHeight() * 2)) {
            overlay = null;
        }
        Arrays.fill(soil.original, 0);
        // 拆解护甲染色 RGB 三通道供后续逐像素调制
        dyeR = (dye >> 16) & 255;
        dyeG = (dye >> 8) & 255;
        dyeB = dye & 255;
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            p = LegPixel.ALL.get(i);
            u = p.armorU();
            v = 16 + p.v();
            pixel = TexturePixels.sampleArgb(image, u, v, 64, 32);
            outArgb = 0;
            // 保留护甲原图的透明遮罩
            baseA = pixel >>> 24;
            if (baseA >= SoilLayer.Const.MIN_ALPHA) {
                // 按染色三通道比例调制底图原色
                outArgb = (baseA << 24)
                    | ((((pixel >> 16) & 255) * dyeR / 255) << 16)
                    | ((((pixel >> 8) & 255) * dyeG / 255) << 8)
                    | ((pixel & 255) * dyeB / 255);
            }
            if (overlay != null) {
                ov = TexturePixels.sampleArgb(overlay, u, v, 64, 32);
                // 单独提取叠层透明度
                ovA = ov >>> 24;
                if (ovA >= SoilLayer.Const.MIN_ALPHA) {
                    // 按 Alpha 混合皮革无染色叠加层（扣带、铆钉等细节）
                    outArgb = (outArgb == 0 || ovA == 255)
                        ? ov
                        : (Math.max(outArgb >>> 24, ovA) << 24) | SoilLayer.mix(outArgb, ov, ovA / 255.0f);
                }
            }
            soil.original[i] = outArgb;
        }
        soil.sampled = true;
        soil.version++;
        return true;
    }

    // 加载并缓存 RGBA 格式静态贴图（非 RGBA 格式直接关闭防读取越界）
    private NativeImage image(ResourceLocation id) {
        NativeImage value;

        if (id == null) return null;
        if (images.containsKey(id)) return images.get(id);
        try (var in = Minecraft.getInstance().getResourceManager().open(id)) {
            value = NativeImage.read(in);
            if (value.format() != NativeImage.Format.RGBA) {
                value.close();
                images.put(id, null);
                return null;
            }
            images.put(id, value);
            return value;
        } catch (Exception ex) {
            images.put(id, null);
            return null;
        }
    }

    // 仅对同一皮肤的连续沾灰限制显存上传频率
    private void rebuildSkin(PlayerRenderEntry entry, SoilState state) {
        long version;
        long now;
        Generated g;

        // 组合皮肤内外层版本号作为脏重绘标记
        version = state.inner.version * 31L + state.outer.version;
        if (entry.skinVersion == version && entry.soilSource == state) return;
        g = entry.generated.get("skin");
        now = System.nanoTime();
        // 换皮或洗净会清除来源标记，首次沾灰不受上传间隔限制
        if (g != null && entry.soilSource == state
                && now - entry.lastSkinUploadNanos < Const.SKIN_UPLOAD_INTERVAL_NANOS) {
            return;
        }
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
        entry.lastSkinUploadNanos = now;
    }

    // 供 PlayerRendererMixin 与 AbstractClientPlayerMixin 拦截皮肤查询：仅在主线程且带污渍时返回动态贴图 ID
    public ResourceLocation skin(AbstractClientPlayer player, ResourceLocation original) {
        boolean hasDirt;
        Minecraft mc;
        DirtyShoeEngine engine;
        SoilState soil;
        RemotePlayerState remote;
        PlayerRenderEntry entry;

        // 过滤重入调用、非主线程调用以及已生成的 dirtyshoe 命名空间贴图
        if (original == null || readingOriginalSkin || "dirtyshoe".equals(original.getNamespace())) return original;
        mc = Minecraft.getInstance();
        if (!mc.isSameThread()) return original;
        engine = DirtyShoeClient.engine();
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
        if (entry.prepareSkinUpload(soil, false)) rebuildSkin(entry, soil);
        return entry.skinOrOriginal(soil, original, texture -> texture.id);
    }

    // 分配透明画布并向 TextureManager 注册一张新的动态贴图
    private Generated make(PlayerRenderEntry entry, String key, int width, int height) {
        ResourceLocation id = new ResourceLocation("dirtyshoe", SkinCache.nextPath());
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
        Model actual;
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
        engine = DirtyShoeClient.engine();
        if (engine == null) return;
        mc = Minecraft.getInstance();
        if (player == mc.player) {
            if (!engine.soil.armorCheck) return;
            piece = engine.equipment.equipped(stack);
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
        // 通过 Forge 钩子获取模组实际使用的护甲模型，非标准 HumanoidModel 直接跳过以防崩毁或错位
        actual = ForgeHooksClient.getArmorModel(entity, stack, slot, model);
        if (!(actual instanceof HumanoidModel<?> hm)) return;
        entry = players.computeIfAbsent(player.getUUID(), k -> new PlayerRenderEntry());
        if (!prepareEquipment(entry, entity, stack, pieceId, soil, slot) || !soil.hasVisibleSoil()) return;
        keys = slot == EquipmentSlot.FEET ? Const.FEET_KEYS : Const.LEGS_KEYS;
        for (int leg = 0; leg < 2; leg++) {
            part = leg == 0 ? hm.rightLeg : hm.leftLeg;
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
            try {
                // 在原有姿态缩放基础上轻微外扩
                part.xScale *= Const.ARMOR_SCALE_XZ;
                part.zScale *= Const.ARMOR_SCALE_XZ;
                part.yScale *= Const.ARMOR_SCALE_Y;
                consumer = buffers.getBuffer(armorTypes.computeIfAbsent(g.id, DustRenderTypes::armor));
                part.render(pose, consumer, light, OverlayTexture.NO_OVERLAY, 1.0f, 1.0f, 1.0f, 1.0f);
            } finally {
                // 模型或缓冲区抛错时也必须还原原版姿态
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
        LocalEffects.invalidateResourceCache();
        for (UUID uuid : new ArrayList<>(players.keySet())) removePlayer(uuid);
        armorTypes.clear();
        for (NativeImage image : images.values()) {
            if (image != null) image.close();
        }
        images.clear();
    }
}
