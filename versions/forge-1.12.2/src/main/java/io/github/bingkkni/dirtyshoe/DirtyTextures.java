package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.*;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.model.ModelBiped;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.ImageBufferDownload;
import net.minecraft.client.renderer.ThreadDownloadImageData;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.renderer.entity.layers.LayerRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemArmor;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.ForgeHooksClient;
import org.lwjgl.opengl.GL11;

public final class DirtyTextures implements AutoCloseable {
    private static Field textureMapField;
    private static Field tdidImageField;
    private static Field tdidCacheFileField;
    private static boolean tdidFieldsResolved;
    private static final Map<ResourceLocation, BufferedImage> ARMOR_IMAGES = new HashMap<ResourceLocation, BufferedImage>();
    private static final EntityEquipmentSlot[] ARMOR_SLOTS = {EntityEquipmentSlot.FEET, EntityEquipmentSlot.LEGS};
    private static int serial;

    private final Map<String, Generated> generated = new HashMap<String, Generated>();
    private final Map<String, String> preparedEquipment = new HashMap<String, String>();
    private ResourceLocation skinSource;
    private Object sourceTexture;
    private int[] baseSkinPixels;
    private int skinWidth, skinHeight;
    private boolean usingFallbackSkin;
    private long skinVersion = Long.MIN_VALUE;
    private DirtyTextures swapOwner;
    private final Deque<SkinSwap> swaps = new ArrayDeque<SkinSwap>();
    private boolean remoteEntry;
    private boolean remoteArmorCheck = true;
    private EquipmentTracker.Piece visualBoots, visualLeggings;
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<UUID, PlayerRenderEntry>();

    private static final class SkinSwap {
        final ResourceLocation id;
        final ITextureObject original;
        SkinSwap(ResourceLocation id, ITextureObject original) { this.id = id; this.original = original; }
    }

    private static final class PlayerRenderEntry {
        final DirtyTextures textures = new DirtyTextures();
        final SoilState soil = new SoilState(0);
        DirtyShoeProtocol.RemoteVisual visual;
        PlayerRenderEntry() { textures.remoteEntry = true; }
    }

    private static final class Generated {
        final ResourceLocation id;
        final DynamicTexture texture;
        final int width, height;
        long version = Long.MIN_VALUE;
        String owner;
        boolean hasPixels;
        Generated(ResourceLocation id, DynamicTexture texture, int width, int height) {
            this.id = id; this.texture = texture; this.width = width; this.height = height;
        }
    }

    public void removePlayer(UUID id) {
        PlayerRenderEntry e = players.remove(id);
        if (e != null) e.textures.close();
    }

    public void clearPlayers() {
        for (PlayerRenderEntry e : players.values()) e.textures.close();
        players.clear();
    }

    public void prunePlayers() {
        for (UUID id : new ArrayList<UUID>(players.keySet())) {
            if (!ClientPlatform.present(id)) removePlayer(id);
        }
    }

    public void drainSwaps() {
        while (!swaps.isEmpty()) endLocalSkinSwap();
    }

    private static EquipmentTracker.Piece updateRemotePiece(EquipmentTracker.Piece current, String id, SoilLayer incoming) {
        if (id == null || incoming == null) return null;
        if (current != null && id.equals(current.id())) {
            current.soil().copyVisualIfChanged(incoming);
            return current;
        }
        SoilLayer copy = new SoilLayer();
        copy.copyVisualIfChanged(incoming);
        return new EquipmentTracker.Piece(id, copy);
    }

    private DirtyTextures remoteFor(AbstractClientPlayer player) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        DirtyShoeProtocol.RemoteVisual visual = engine == null ? null : engine.session.remoteVisuals.get(player.getUniqueID());
        if (visual == null) { removePlayer(player.getUniqueID()); return null; }
        PlayerRenderEntry entry = players.get(player.getUniqueID());
        if (entry == null) {
            entry = new PlayerRenderEntry();
            players.put(player.getUniqueID(), entry);
        }
        entry.textures.swapOwner = this;
        if (entry.visual != visual) {
            entry.visual = visual;
            entry.soil.inner.copyVisualIfChanged(visual.innerVisual);
            entry.soil.outer.copyVisualIfChanged(visual.outerVisual);
            entry.soil.armorCheck = visual.armorCheck;
            entry.textures.remoteArmorCheck = visual.armorCheck;
            entry.textures.visualBoots = updateRemotePiece(entry.textures.visualBoots, visual.bootsId, visual.bootsVisual);
            entry.textures.visualLeggings = updateRemotePiece(entry.textures.visualLeggings, visual.leggingsId, visual.leggingsVisual);
        }
        entry.textures.preparePlayer(player, entry.soil, engine.equipment, true);
        return entry.textures;
    }

    @SuppressWarnings("unchecked")
    private static Map<ResourceLocation, ITextureObject> textureMap(TextureManager tm) {
        try {
            if (textureMapField == null) {
                for (Field f : TextureManager.class.getDeclaredFields()) {
                    if (Map.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        textureMapField = f;
                        break;
                    }
                }
            }
            if (textureMapField != null) return (Map<ResourceLocation, ITextureObject>) textureMapField.get(tm);
        } catch (Exception ignored) {}
        return null;
    }

    private static void resolveTdidFields() {
        if (tdidFieldsResolved) return;
        tdidFieldsResolved = true;
        try {
            for (Field f : ThreadDownloadImageData.class.getDeclaredFields()) {
                if (tdidImageField == null && f.getType() == BufferedImage.class) {
                    f.setAccessible(true);
                    tdidImageField = f;
                } else if (tdidCacheFileField == null && f.getType() == File.class) {
                    f.setAccessible(true);
                    tdidCacheFileField = f;
                }
            }
        } catch (Exception ignored) {}
    }

    private static boolean hasDownloadedImageReady(ThreadDownloadImageData data) {
        resolveTdidFields();
        try {
            if (tdidImageField != null && tdidImageField.get(data) != null) return true;
            if (tdidCacheFileField != null) {
                File file = (File) tdidCacheFileField.get(data);
                if (file != null && file.isFile()) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private static BufferedImage readDownloadedSkin(ThreadDownloadImageData data) {
        resolveTdidFields();
        try {
            if (tdidImageField != null) {
                BufferedImage img = (BufferedImage) tdidImageField.get(data);
                if (img != null) return img;
            }
            if (tdidCacheFileField != null) {
                File file = (File) tdidCacheFileField.get(data);
                if (file != null && file.isFile()) return ImageIO.read(file);
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static boolean isDynamicSkinLocation(ResourceLocation id) {
        String s = id.toString();
        int colon = s.indexOf(':');
        String path = colon >= 0 ? s.substring(colon + 1) : s;
        return path.startsWith("skins/");
    }

    private static BufferedImage normalizeSkin(BufferedImage raw) {
        if (raw == null) return null;
        int w = raw.getWidth(), h = raw.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (w == 64 && h == 32) {
            BufferedImage parsed = new ImageBufferDownload().parseUserSkin(raw);
            if (parsed != null) return parsed;
        }
        if (w == h * 2) {
            return convertLegacyHdSkin(raw, w, h);
        }
        return raw;
    }

    private static BufferedImage convertLegacyHdSkin(BufferedImage src, int w, int h) {
        BufferedImage dst = new BufferedImage(w, w, BufferedImage.TYPE_INT_ARGB);
        int[] top = new int[w * h];
        src.getRGB(0, 0, w, h, top, 0, w);
        boolean opaqueHat = true;
        int hx0 = 32 * w / 64, hx1 = w, hy0 = 0, hy1 = 16 * h / 32;
        outer:
        for (int y = hy0; y < hy1; y++) {
            for (int x = hx0; x < hx1; x++) {
                if (((top[y * w + x] >>> 24) & 255) < 128) {
                    opaqueHat = false;
                    break outer;
                }
            }
        }
        if (opaqueHat) {
            for (int y = hy0; y < hy1; y++) {
                for (int x = hx0; x < hx1; x++) {
                    top[y * w + x] &= 0x00ffffff;
                }
            }
        }
        int[] full = new int[w * w];
        System.arraycopy(top, 0, full, 0, top.length);
        // Mirror right leg -> left leg (64x64 UV layout)
        copyMirrored(full, w, 4, 16, 20, 48, 4, 4);
        copyMirrored(full, w, 8, 16, 24, 48, 4, 4);
        copyMirrored(full, w, 0, 20, 24, 52, 4, 12);
        copyMirrored(full, w, 4, 20, 20, 52, 4, 12);
        copyMirrored(full, w, 8, 20, 16, 52, 4, 12);
        copyMirrored(full, w, 12, 20, 28, 52, 4, 12);
        // Mirror right arm -> left arm (64x64 UV layout)
        copyMirrored(full, w, 44, 16, 36, 48, 4, 4);
        copyMirrored(full, w, 48, 16, 40, 48, 4, 4);
        copyMirrored(full, w, 40, 20, 40, 52, 4, 12);
        copyMirrored(full, w, 44, 20, 36, 52, 4, 12);
        copyMirrored(full, w, 48, 20, 32, 52, 4, 12);
        copyMirrored(full, w, 52, 20, 44, 52, 4, 12);
        dst.setRGB(0, 0, w, w, full, 0, w);
        return dst;
    }

    private static void copyMirrored(int[] pixels, int size, int sx, int sy, int dx, int dy, int bw, int bh) {
        int x0 = sx * size / 64, x1 = (sx + bw) * size / 64;
        int y0 = sy * size / 64, y1 = (sy + bh) * size / 64;
        int dstX0 = dx * size / 64;
        int dstY0 = dy * size / 64;
        int rw = x1 - x0, rh = y1 - y0;
        for (int ry = 0; ry < rh; ry++) {
            int srcRow = (y0 + ry) * size;
            int dstRow = (dstY0 + ry) * size;
            for (int rx = 0; rx < rw; rx++) {
                pixels[dstRow + dstX0 + (rw - 1 - rx)] = pixels[srcRow + x0 + rx];
            }
        }
    }

    public void beginLocalSkinSwap(EntityPlayer player) {
        if (!(player instanceof AbstractClientPlayer)) return;
        DirtyTextures target = player == Minecraft.getMinecraft().player ? this : remoteFor((AbstractClientPlayer) player);
        Generated g = target == null ? null : target.generated.get("skin");
        ResourceLocation id = ((AbstractClientPlayer) player).getLocationSkin();
        Map<ResourceLocation, ITextureObject> map = textureMap(Minecraft.getMinecraft().getTextureManager());
        if (map == null) return;
        if (swaps.size() >= 8) {
            drainSwaps();
        }
        ITextureObject original = map.get(id);
        for (SkinSwap existing : swaps) {
            if (id.equals(existing.id)) {
                original = existing.original;
                break;
            }
        }
        swaps.push(new SkinSwap(id, original));
        if (g != null) map.put(id, g.texture);
    }

    public void endLocalSkinSwap() {
        if (swaps.isEmpty()) return;
        SkinSwap swap = swaps.pop();
        Map<ResourceLocation, ITextureObject> map = textureMap(Minecraft.getMinecraft().getTextureManager());
        if (map != null) {
            if (swap.original != null) map.put(swap.id, swap.original);
            else map.remove(swap.id);
        }
    }

    public void prepare(SoilState state, EquipmentTracker tracker) { prepare(state, tracker, true); }
    public void prepare(SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player != null) preparePlayer(mc.player, state, tracker, rebuild);
    }
    public boolean hasLocalSkin() { return generated.containsKey("skin"); }
    public void rebuildLocalSkin(SoilState state) { if (baseSkinPixels != null) rebuildSkin(state); }

    private void preparePlayer(AbstractClientPlayer player, SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getMinecraft();
        ResourceLocation id = player.getLocationSkin();
        ITextureObject texture = mc.getTextureManager().getTexture(id);
        DirtyTextures owner = swapOwner == null ? this : swapOwner;
        for (SkinSwap swap : owner.swaps) {
            if (id.equals(swap.id)) { texture = swap.original; break; }
        }
        boolean upgradeReady = usingFallbackSkin
            && texture instanceof ThreadDownloadImageData
            && hasDownloadedImageReady((ThreadDownloadImageData) texture);
        if (!id.equals(skinSource) || texture != sourceTexture || baseSkinPixels == null || upgradeReady) {
            skinSource = id;
            sourceTexture = texture;
            BufferedImage loaded = null;
            boolean fallback = false;
            try {
                if (texture instanceof ThreadDownloadImageData) {
                    loaded = readDownloadedSkin((ThreadDownloadImageData) texture);
                }
                if (loaded == null && !isDynamicSkinLocation(id)) {
                    try (InputStream in = mc.getResourceManager().getResource(id).getInputStream()) {
                        loaded = ImageIO.read(in);
                    } catch (Exception ignored) {}
                }
                if (loaded == null) {
                    fallback = true;
                    ResourceLocation def = DefaultPlayerSkin.getDefaultSkin(player.getUniqueID());
                    try (InputStream in = mc.getResourceManager().getResource(def).getInputStream()) {
                        loaded = ImageIO.read(in);
                    }
                }
                loaded = normalizeSkin(loaded);
                if (loaded != null) {
                    skinWidth = loaded.getWidth();
                    skinHeight = loaded.getHeight();
                    baseSkinPixels = new int[skinWidth * skinHeight];
                    loaded.getRGB(0, 0, skinWidth, skinHeight, baseSkinPixels, 0, skinWidth);
                    usingFallbackSkin = fallback;
                    for (int i = 0; i < LegPixel.COUNT; i++) {
                        LegPixel p = LegPixel.ALL.get(i);
                        state.inner.original[i] = samplePixels(baseSkinPixels, skinWidth, skinHeight, p.skinU(false), p.skinV(false), 64, 64);
                        state.outer.original[i] = samplePixels(baseSkinPixels, skinWidth, skinHeight, p.skinU(true), p.skinV(true), 64, 64);
                    }
                    skinVersion = Long.MIN_VALUE;
                }
            } catch (Exception ex) {
                DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id);
            }
        }
        for (EntityEquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack stack = player.getItemStackFromSlot(slot);
            EquipmentTracker.Piece piece = remoteEntry ? (slot == EntityEquipmentSlot.FEET ? visualBoots : visualLeggings) : tracker.equipped(stack);
            if (slot == EntityEquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(player, stack, piece, slot);
        }
        if (rebuild && baseSkinPixels != null) rebuildSkin(state);
    }

    private void prepareEquipment(Entity entity, ItemStack stack, EquipmentTracker.Piece piece, EntityEquipmentSlot slot) {
        if (stack.isEmpty() || !(stack.getItem() instanceof ItemArmor)) return;
        ItemArmor armor = (ItemArmor) stack.getItem();
        String mat = armor.getArmorMaterial().getName();
        String domain = "minecraft";
        String path = mat;
        int colon = mat.indexOf(':');
        if (colon >= 0) { domain = mat.substring(0, colon); path = mat.substring(colon + 1); }
        int layerNum = slot == EntityEquipmentSlot.LEGS ? 2 : 1;
        String defaultTex = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d.png", domain, path, Integer.valueOf(layerNum));
        String resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaultTex, slot, null);
        boolean hasOverlay = armor.hasOverlay(stack);
        int rawDye = hasOverlay || armor.getArmorMaterial() == ItemArmor.ArmorMaterial.LEATHER ? armor.getColor(stack) : 0xffffff;
        int dye = rawDye < 0 ? 0xffffff : (rawDye & 0xffffff);
        String overlayResolved = null;
        if (hasOverlay) {
            String defaultOverlay = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d_overlay.png", domain, path, Integer.valueOf(layerNum));
            overlayResolved = ForgeHooksClient.getArmorTexture(entity, stack, defaultOverlay, slot, "overlay");
        }
        String signature = resolved + "/" + (overlayResolved == null ? "" : overlayResolved) + "/" + dye + "/" + slot;
        if (signature.equals(preparedEquipment.get(piece.id()))) return;
        preparedEquipment.put(piece.id(), signature);
        Arrays.fill(piece.soil().original, 0);
        BufferedImage img = image(new ResourceLocation(resolved));
        BufferedImage overlayImg = overlayResolved == null ? null : image(new ResourceLocation(overlayResolved));
        if (img != null || overlayImg != null) {
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                int u = p.armorU(), v = 16 + p.v();
                int basePixel = img == null ? 0 : sampleImage(img, u, v, 64, 32);
                int baseAlpha = basePixel >>> 24;
                int outArgb = 0;
                if (baseAlpha >= 16) {
                    int r = (basePixel >> 16 & 255) * (dye >> 16 & 255) / 255;
                    int g = (basePixel >> 8 & 255) * (dye >> 8 & 255) / 255;
                    int b = (basePixel & 255) * (dye & 255) / 255;
                    outArgb = (baseAlpha << 24) | (r << 16) | (g << 8) | b;
                }
                if (overlayImg != null) {
                    int ovPixel = sampleImage(overlayImg, u, v, 64, 32);
                    int ovAlpha = ovPixel >>> 24;
                    if (ovAlpha >= 16) {
                        if (outArgb == 0) {
                            outArgb = ovPixel;
                        } else {
                            int alpha = Math.max(baseAlpha, ovAlpha);
                            int mixed = SoilLayer.mix(outArgb, ovPixel, ovAlpha / 255.0f);
                            outArgb = (alpha << 24) | (mixed & 0xffffff);
                        }
                    }
                }
                if ((outArgb >>> 24) >= 16) {
                    piece.soil().original[i] = outArgb;
                }
            }
        }
        piece.soil().version++;
    }

    private static BufferedImage image(ResourceLocation id) {
        if (ARMOR_IMAGES.containsKey(id)) return ARMOR_IMAGES.get(id);
        try (InputStream in = Minecraft.getMinecraft().getResourceManager().getResource(id).getInputStream()) {
            BufferedImage value = ImageIO.read(in);
            ARMOR_IMAGES.put(id, value);
            return value;
        } catch (Exception ex) {
            ARMOR_IMAGES.put(id, null);
            return null;
        }
    }

    private static int samplePixels(int[] pixels, int imgW, int imgH, int x, int y, int width, int height) {
        int px = x * imgW / width, py = y * imgH / height;
        if (px < 0 || py < 0 || px >= imgW || py >= imgH) return 0;
        return pixels[py * imgW + px];
    }

    private static int sampleImage(BufferedImage image, int x, int y, int width, int height) {
        int px = x * image.getWidth() / width, py = y * image.getHeight() / height;
        if (px < 0 || py < 0 || px >= image.getWidth() || py >= image.getHeight()) return 0;
        return image.getRGB(px, py);
    }

    private static void deleteGenerated(Generated g) {
        if (g == null) return;
        TextureManager tm = Minecraft.getMinecraft().getTextureManager();
        tm.deleteTexture(g.id);
        Map<ResourceLocation, ITextureObject> map = textureMap(tm);
        if (map != null) map.remove(g.id);
    }

    private void rebuildSkin(SoilState state) {
        long version = state.inner.version * 31 + state.outer.version;
        if (skinVersion == version || baseSkinPixels == null) return;
        int w = skinWidth, h = skinHeight;
        Generated g = generated.get("skin");
        if (g != null && (g.width != w || g.height != h)) {
            deleteGenerated(g);
            generated.remove("skin");
            g = null;
        }
        if (g == null) g = make("skin", w, h);
        int[] dst = g.texture.getTextureData();
        System.arraycopy(baseSkinPixels, 0, dst, 0, baseSkinPixels.length);
        if (!state.inner.isEmpty() || !state.outer.isEmpty()) {
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                blend(dst, w, h, p.skinU(false), p.skinV(false), 64, 64, state.inner, i);
                blend(dst, w, h, p.skinU(true), p.skinV(true), 64, 64, state.outer, i);
            }
        }
        g.texture.updateDynamicTexture();
        skinVersion = version;
    }

    private void blend(int[] dst, int w, int h, int u, int v, int tw, int th, SoilLayer layer, int i) {
        if (!layer.dirty(i) || !layer.exists(i)) return;
        int x0 = u * w / tw, x1 = (u + 1) * w / tw;
        int y0 = v * h / th, y1 = (v + 1) * h / th;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int idx = y * w + x;
                int original = dst[idx];
                if ((original >>> 24) != 0) {
                    dst[idx] = (original & 0xff000000) | SoilLayer.mix(original, layer.tint[i], layer.depth[i]);
                }
            }
        }
    }

    private Generated make(String key, int width, int height) {
        ResourceLocation id = new ResourceLocation("dirtyshoe", "generated/" + serial++);
        DynamicTexture texture = new DynamicTexture(width, height);
        Minecraft.getMinecraft().getTextureManager().loadTexture(id, texture);
        Generated result = new Generated(id, texture, width, height);
        generated.put(key, result);
        return result;
    }

    private void renderArmorSlot(RenderPlayer renderer, AbstractClientPlayer player, EntityEquipmentSlot slot, ModelBiped model, float scale) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return;
        if (!remoteEntry && player != Minecraft.getMinecraft().player) {
            DirtyTextures remote = remoteFor(player);
            if (remote != null) remote.renderArmorSlot(renderer, player, slot, model, scale);
            return;
        }
        if (!(remoteEntry ? remoteArmorCheck : engine.soil.armorCheck)) return;
        ItemStack equippedStack = player.getItemStackFromSlot(slot);
        if (!ArmorIdentity.eligible(equippedStack)) return;
        EquipmentTracker.Piece piece = remoteEntry
            ? (slot == EntityEquipmentSlot.FEET ? visualBoots : visualLeggings)
            : engine.equipment.equipped(equippedStack);
        if (piece == null) return;
        SoilLayer soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;

        model.setVisible(false);
        boolean wasBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.0039F);
        GlStateManager.depthMask(false);
        GlStateManager.enablePolygonOffset();
        GlStateManager.doPolygonOffset(-1.0f, -10.0f);
        GlStateManager.color(1f, 1f, 1f, 1f);
        try {
            for (int leg = 0; leg < 2; leg++) {
                String key = slot.getName() + "/" + leg;
                Generated g = generated.get(key);
                if (g == null) g = make(key, 64, 32);
                long version = soil.version;
                if (g.version != version || !piece.id().equals(g.owner)) {
                    int[] pixels = g.texture.getTextureData();
                    Arrays.fill(pixels, 0);
                    boolean anyLegDirty = false;
                    for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                        LegPixel p = LegPixel.ALL.get(i);
                        if (soil.exists(i) && soil.dirty(i)) {
                            int alpha = Math.max(1, Math.min(255, Math.round(soil.depth[i] * 255f)));
                            pixels[(p.v() + 16) * 64 + p.armorU()] = (alpha << 24) | (soil.tint[i] & 0xffffff);
                            anyLegDirty = true;
                        }
                    }
                    g.texture.updateDynamicTexture();
                    g.version = version;
                    g.owner = piece.id();
                    g.hasPixels = anyLegDirty;
                }
                if (!g.hasPixels) continue;
                Minecraft.getMinecraft().getTextureManager().bindTexture(g.id);
                GlStateManager.pushMatrix();
                if (model.isChild) {
                    GlStateManager.scale(0.5F, 0.5F, 0.5F);
                    GlStateManager.translate(0.0F, 24.0F * scale, 0.0F);
                } else if (player.isSneaking()) {
                    GlStateManager.translate(0.0F, 0.2F, 0.0F);
                }
                model.bipedRightLeg.showModel = (leg == 0);
                model.bipedLeftLeg.showModel = (leg == 1);
                if (leg == 0) model.bipedRightLeg.render(scale);
                else model.bipedLeftLeg.render(scale);
                GlStateManager.popMatrix();
            }
        } finally {
            GlStateManager.disablePolygonOffset();
            GlStateManager.doPolygonOffset(0.0f, 0.0f);
            GlStateManager.depthMask(true);
            GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1F);
            if (wasBlend) GlStateManager.enableBlend();
            else GlStateManager.disableBlend();
        }
    }

    public static final class ArmorLayer implements LayerRenderer<AbstractClientPlayer> {
        private final RenderPlayer renderer;
        private final ModelBiped leggingsModel = new ModelBiped(0.5f);
        private final ModelBiped bootsModel = new ModelBiped(1.0f);

        public ArmorLayer(RenderPlayer renderer) { this.renderer = renderer; }

        @Override
        public void doRenderLayer(AbstractClientPlayer entity, float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale) {
            DirtyShoeEngine engine = DirtyShoeClient.engine();
            if (engine == null) return;
            leggingsModel.setModelAttributes(renderer.getMainModel());
            leggingsModel.setLivingAnimations(entity, limbSwing, limbSwingAmount, partialTicks);
            leggingsModel.setRotationAngles(limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch, scale, entity);
            bootsModel.setModelAttributes(renderer.getMainModel());
            bootsModel.setLivingAnimations(entity, limbSwing, limbSwingAmount, partialTicks);
            bootsModel.setRotationAngles(limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch, scale, entity);
            engine.textures.renderArmorSlot(renderer, entity, EntityEquipmentSlot.LEGS, leggingsModel, scale);
            engine.textures.renderArmorSlot(renderer, entity, EntityEquipmentSlot.FEET, bootsModel, scale);
        }

        @Override public boolean shouldCombineTextures() { return false; }
    }

    @Override
    public void close() {
        drainSwaps();
        clearPlayers();
        for (Generated g : generated.values()) deleteGenerated(g);
        generated.clear();
        preparedEquipment.clear();
        if (!remoteEntry) ARMOR_IMAGES.clear();
        baseSkinPixels = null;
        skinWidth = skinHeight = 0;
        usingFallbackSkin = false;
        skinSource = null;
        sourceTexture = null;
        skinVersion = Long.MIN_VALUE;
    }
}
