package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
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
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemArmor;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.ForgeHooksClient;
import org.lwjgl.opengl.GL11;
import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.*;

public final class DirtyTextures implements AutoCloseable {
    private static Field textureMapField;
    private static Field tdidBufferedImageField;
    private static Field tdidCacheFileField;
    private static boolean tdidFieldsResolved;
    private static int serial;

    private final Map<ResourceLocation, BufferedImage> images;
    private final Map<String, Generated> generated = new HashMap<String, Generated>();
    private final Map<String, String> preparedEquipment = new HashMap<String, String>();
    private final DirtyTextures swapOwner;
    private final boolean remoteEntry;
    private final Deque<SkinSwap> swaps = new ArrayDeque<SkinSwap>();
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<UUID, PlayerRenderEntry>();

    private ResourceLocation skinSource;
    private Object sourceTexture;
    private boolean cacheFileAttempted;
    private boolean resourceLookupAttempted;
    private BufferedImage skin;
    private int skinWidth, skinHeight;
    private int[] cleanSkinPixels;
    private long skinVersion = Long.MIN_VALUE;
    private EquipmentTracker.Piece visualBoots, visualLeggings;
    private ItemArmor lastBootsItem, lastLegsItem;
    private net.minecraft.nbt.NBTTagCompound lastBootsTag, lastLegsTag;
    private String lastBootsPieceId, lastLegsPieceId;
    private int lastBootsColor = Integer.MIN_VALUE, lastLegsColor = Integer.MIN_VALUE;

    public DirtyTextures() {
        this.images = new HashMap<ResourceLocation, BufferedImage>();
        this.swapOwner = this;
        this.remoteEntry = false;
    }

    private DirtyTextures(DirtyTextures root) {
        this.images = root.images;
        this.swapOwner = root;
        this.remoteEntry = true;
    }

    private static final class SkinSwap {
        final ResourceLocation id;
        final ITextureObject original;
        SkinSwap(ResourceLocation id, ITextureObject original) { this.id = id; this.original = original; }
    }

    private static final class PlayerRenderEntry {
        final DirtyTextures textures;
        final SoilState soil = new SoilState(0);
        DirtyShoeProtocol.RemoteVisual visual;
        PlayerRenderEntry(DirtyTextures root) { this.textures = new DirtyTextures(root); }
    }

    public void removePlayer(UUID id) { PlayerRenderEntry e = players.remove(id); if (e != null) e.textures.close(); }
    public void clearPlayers() { for (PlayerRenderEntry e : players.values()) e.textures.close(); players.clear(); }
    public void prunePlayers() { for (UUID id : new ArrayList<UUID>(players.keySet())) if (!ClientPlatform.present(id)) removePlayer(id); }

    private DirtyTextures remoteFor(AbstractClientPlayer player) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        DirtyShoeProtocol.RemoteVisual visual = engine == null ? null : engine.session.remoteVisuals.get(player.getUniqueID());
        if (visual == null) { removePlayer(player.getUniqueID()); return null; }
        PlayerRenderEntry entry = players.get(player.getUniqueID());
        if (entry == null) {
            entry = new PlayerRenderEntry(this);
            players.put(player.getUniqueID(), entry);
        }
        if (entry.visual != visual) {
            entry.visual = visual;
            entry.soil.inner.copyVisualIfChanged(visual.innerVisual);
            entry.soil.outer.copyVisualIfChanged(visual.outerVisual);
            entry.soil.armorCheck = visual.armorCheck;
            entry.textures.visualBoots = updateRemoteArmorPiece(entry.textures, entry.textures.visualBoots, visual.bootsId, visual.bootsVisual);
            entry.textures.visualLeggings = updateRemoteArmorPiece(entry.textures, entry.textures.visualLeggings, visual.leggingsId, visual.leggingsVisual);
        }
        entry.textures.preparePlayer(player, entry.soil, engine.equipment, true);
        return entry.textures;
    }

    private static EquipmentTracker.Piece updateRemoteArmorPiece(DirtyTextures tex, EquipmentTracker.Piece current, String id, SoilLayer incoming) {
        if (id == null || incoming == null) return null;
        if (current != null && id.equals(current.id())) {
            current.soil().copyVisualIfChanged(incoming);
            return current;
        }
        tex.preparedEquipment.remove(id);
        tex.lastBootsPieceId = null;
        tex.lastLegsPieceId = null;
        SoilLayer layer = new SoilLayer();
        layer.copyVisualIfChanged(incoming);
        return new EquipmentTracker.Piece(id, layer);
    }

    private static final class Generated {
        final ResourceLocation id;
        final DynamicTexture texture;
        final int width, height;
        long version = Long.MIN_VALUE;
        String owner;
        Generated(ResourceLocation id, DynamicTexture texture, int width, int height) {
            this.id = id; this.texture = texture; this.width = width; this.height = height;
        }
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

    private static void destroyTexture(ResourceLocation id) {
        TextureManager tm = Minecraft.getMinecraft().getTextureManager();
        tm.deleteTexture(id);
        Map<ResourceLocation, ITextureObject> map = textureMap(tm);
        if (map != null) map.remove(id);
    }

    public void drainSkinSwaps() {
        while (!swaps.isEmpty()) endLocalSkinSwap();
    }

    public void beginLocalSkinSwap(EntityPlayer player) {
        drainSkinSwaps();
        if (!(player instanceof AbstractClientPlayer)) return;
        DirtyTextures target = player == Minecraft.getMinecraft().thePlayer ? this : remoteFor((AbstractClientPlayer) player);
        Generated g = target == null ? null : target.generated.get("skin");
        if (g == null) return;
        ResourceLocation id = ((AbstractClientPlayer) player).getLocationSkin();
        Map<ResourceLocation, ITextureObject> map = textureMap(Minecraft.getMinecraft().getTextureManager());
        if (map == null) return;
        swaps.push(new SkinSwap(id, map.get(id)));
        map.put(id, g.texture);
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
        if (mc.thePlayer != null) preparePlayer(mc.thePlayer, state, tracker, rebuild);
    }
    public boolean hasLocalSkin() { return generated.containsKey("skin"); }
    public void rebuildLocalSkin(SoilState state) { if (cleanSkinPixels != null) rebuildSkin(state); }

    private void preparePlayer(AbstractClientPlayer player, SoilState state, EquipmentTracker tracker, boolean rebuild) {
        Minecraft mc = Minecraft.getMinecraft();
        ResourceLocation id = player.getLocationSkin();
        ITextureObject texture = mc.getTextureManager().getTexture(id);
        for (SkinSwap swap : swapOwner.swaps) if (id.equals(swap.id)) texture = swap.original;
        if (!Objects.equals(id, skinSource) || texture != sourceTexture) {
            skinSource = id;
            sourceTexture = texture;
            cacheFileAttempted = false;
            resourceLookupAttempted = false;
            skin = null;
            cleanSkinPixels = null;
            skinWidth = 0;
            skinHeight = 0;
        }
        if (skin == null && id != null) {
            BufferedImage loaded = null;
            if (texture instanceof ThreadDownloadImageData) {
                ThreadDownloadImageData tdid = (ThreadDownloadImageData) texture;
                loaded = readDownloadedBufferedImage(tdid);
                if (loaded == null && !cacheFileAttempted) {
                    cacheFileAttempted = true;
                    loaded = readDownloadedCacheFile(tdid);
                }
            }
            if (loaded == null && !resourceLookupAttempted) {
                resourceLookupAttempted = true;
                if (!id.getResourcePath().startsWith("skins/")) {
                    try (InputStream in = mc.getResourceManager().getResource(id).getInputStream()) {
                        loaded = ImageIO.read(in);
                    } catch (Exception ex) {
                        DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id);
                    }
                }
            }
            if (loaded != null) {
                skin = normalizeSkin(loaded);
                skinWidth = skin.getWidth();
                skinHeight = skin.getHeight();
                cleanSkinPixels = new int[skinWidth * skinHeight];
                skin.getRGB(0, 0, skinWidth, skinHeight, cleanSkinPixels, 0, skinWidth);
                for (int i = 0; i < LegPixel.COUNT; i++) {
                    LegPixel p = LegPixel.ALL.get(i);
                    state.inner.original[i] = samplePixels(cleanSkinPixels, skinWidth, skinHeight, p.skinU(false), p.skinV(false), 64, 64);
                    state.outer.original[i] = samplePixels(cleanSkinPixels, skinWidth, skinHeight, p.skinU(true), p.skinV(true), 64, 64);
                }
                skinVersion = Long.MIN_VALUE;
            }
        }
        // getCurrentArmor: 0 = boots, 1 = leggings
        for (int armorIdx = 0; armorIdx <= 1; armorIdx++) {
            ItemStack stack = player.getCurrentArmor(armorIdx);
            EquipmentTracker.Piece piece = remoteEntry
                ? (ArmorIdentity.eligible(stack) ? (armorIdx == 0 ? visualBoots : visualLeggings) : null)
                : tracker.equipped(stack);
            if (armorIdx == 0) state.boots = piece == null ? null : piece.soil();
            else state.leggings = piece == null ? null : piece.soil();
            if (piece != null && ArmorIdentity.eligible(stack)) prepareEquipment(player, stack, piece, armorIdx == 1);
        }
        if (rebuild && cleanSkinPixels != null) rebuildSkin(state);
    }

    private static void resolveTdidFields() {
        if (tdidFieldsResolved) return;
        tdidFieldsResolved = true;
        for (Field f : ThreadDownloadImageData.class.getDeclaredFields()) {
            if (tdidBufferedImageField == null && f.getType() == BufferedImage.class) {
                f.setAccessible(true);
                tdidBufferedImageField = f;
            } else if (tdidCacheFileField == null && f.getType() == File.class) {
                f.setAccessible(true);
                tdidCacheFileField = f;
            }
        }
    }

    private static BufferedImage readDownloadedBufferedImage(ThreadDownloadImageData data) {
        resolveTdidFields();
        if (tdidBufferedImageField == null) return null;
        try { return (BufferedImage) tdidBufferedImageField.get(data); }
        catch (Exception ignored) { return null; }
    }

    private static BufferedImage readDownloadedCacheFile(ThreadDownloadImageData data) {
        resolveTdidFields();
        if (tdidCacheFileField == null) return null;
        try {
            File file = (File) tdidCacheFileField.get(data);
            if (file != null && file.isFile()) return ImageIO.read(file);
        } catch (Exception ignored) {}
        return null;
    }

    private static BufferedImage normalizeSkin(BufferedImage raw) {
        int w = raw.getWidth(), h = raw.getHeight();
        if (w == 64 && h == 32) {
            BufferedImage parsed = new ImageBufferDownload().parseUserSkin(raw);
            if (parsed != null) return parsed;
        }
        if (w > 0 && w == h * 2) {
            BufferedImage out = new BufferedImage(w, w, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            try {
                g.setComposite(AlphaComposite.Src);
                g.drawImage(raw, 0, 0, null);
                copyFlip(g, raw, w, 4, 16, 8, 20, 20, 48, 24, 52);
                copyFlip(g, raw, w, 8, 16, 12, 20, 24, 48, 28, 52);
                copyFlip(g, raw, w, 8, 20, 12, 32, 16, 52, 20, 64);
                copyFlip(g, raw, w, 4, 20, 8, 32, 20, 52, 24, 64);
                copyFlip(g, raw, w, 0, 20, 4, 32, 24, 52, 28, 64);
                copyFlip(g, raw, w, 12, 20, 16, 32, 28, 52, 32, 64);
                copyFlip(g, raw, w, 44, 16, 48, 20, 36, 48, 40, 52);
                copyFlip(g, raw, w, 48, 16, 52, 20, 40, 48, 44, 52);
                copyFlip(g, raw, w, 48, 20, 52, 32, 32, 52, 36, 64);
                copyFlip(g, raw, w, 44, 20, 48, 32, 36, 52, 40, 64);
                copyFlip(g, raw, w, 40, 20, 44, 32, 40, 52, 44, 64);
                copyFlip(g, raw, w, 52, 20, 56, 32, 44, 52, 48, 64);
            } finally {
                g.dispose();
            }
            int[] px = new int[w * w];
            out.getRGB(0, 0, w, w, px, 0, w);
            setAreaTransparentIfOpaque(px, w, w / 2, 0, w, w / 4);
            setAreaOpaque(px, w, 0, 0, w / 2, w / 4);
            setAreaOpaque(px, w, 0, w / 4, w, w / 2);
            setAreaOpaque(px, w, w / 4, 3 * w / 4, 3 * w / 4, w);
            out.setRGB(0, 0, w, w, px, 0, w);
            return out;
        }
        return raw;
    }

    private static void copyFlip(Graphics2D g, BufferedImage src, int w,
            int sx1, int sy1, int sx2, int sy2, int dx1, int dy1, int dx2, int dy2) {
        g.drawImage(src,
            dx2 * w / 64, dy1 * w / 64, dx1 * w / 64, dy2 * w / 64,
            sx1 * w / 64, sy1 * w / 64, sx2 * w / 64, sy2 * w / 64, null);
    }

    private static void setAreaTransparentIfOpaque(int[] px, int w, int x0, int y0, int x1, int y1) {
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if (((px[y * w + x] >>> 24) & 255) < 128) return;
            }
        }
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                px[y * w + x] &= 0x00ffffff;
            }
        }
    }

    private static void setAreaOpaque(int[] px, int w, int x0, int y0, int x1, int y1) {
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                px[y * w + x] |= 0xff000000;
            }
        }
    }

    private void prepareEquipment(Entity entity, ItemStack stack, EquipmentTracker.Piece piece, boolean leggings) {
        if (stack == null || !(stack.getItem() instanceof ItemArmor)) return;
        ItemArmor armor = (ItemArmor) stack.getItem();
        int color = armor.getColor(stack);
        net.minecraft.nbt.NBTTagCompound tag = stack.getTagCompound();
        if (leggings) {
            if (armor == lastLegsItem && tag == lastLegsTag && piece.id().equals(lastLegsPieceId)
                    && color == lastLegsColor && preparedEquipment.containsKey(piece.id())) {
                return;
            }
        } else {
            if (armor == lastBootsItem && tag == lastBootsTag && piece.id().equals(lastBootsPieceId)
                    && color == lastBootsColor && preparedEquipment.containsKey(piece.id())) {
                return;
            }
        }
        int slot = leggings ? 2 : 1;
        String mat = armor.getArmorMaterial().getName();
        String domain = "minecraft";
        String path = mat;
        int colon = mat.indexOf(':');
        if (colon >= 0) { domain = mat.substring(0, colon); path = mat.substring(colon + 1); }
        String defaultTex = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d.png", domain, path, slot);
        String resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaultTex, slot, null);
        String resolvedOverlay = null;
        if (color != -1) {
            String defaultOverlay = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d_overlay.png", domain, path, slot);
            resolvedOverlay = ForgeHooksClient.getArmorTexture(entity, stack, defaultOverlay, slot, "overlay");
        }
        String signature = resolved + "/" + color + "/" + (resolvedOverlay == null ? "" : resolvedOverlay) + "/" + (leggings ? "legs" : "feet");
        if (leggings) {
            lastLegsItem = armor; lastLegsTag = tag; lastLegsPieceId = piece.id(); lastLegsColor = color;
        } else {
            lastBootsItem = armor; lastBootsTag = tag; lastBootsPieceId = piece.id(); lastBootsColor = color;
        }
        if (signature.equals(preparedEquipment.get(piece.id()))) return;
        preparedEquipment.put(piece.id(), signature);
        Arrays.fill(piece.soil().original, 0);
        BufferedImage img = image(new ResourceLocation(resolved));
        BufferedImage overlayImg = resolvedOverlay == null ? null : image(new ResourceLocation(resolvedOverlay));
        int dye = color != -1 ? (color & 0xffffff) : 0xffffff;
        if (img != null || overlayImg != null) {
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                int outPixel = 0;
                if (img != null) {
                    int pixel = sample(img, p.armorU(), 16 + p.v(), 64, 32);
                    if ((pixel >>> 24) >= 16) {
                        int r = (pixel >> 16 & 255) * (dye >> 16 & 255) / 255;
                        int g = (pixel >> 8 & 255) * (dye >> 8 & 255) / 255;
                        int b = (pixel & 255) * (dye & 255) / 255;
                        outPixel = (pixel & 0xff000000) | (r << 16) | (g << 8) | b;
                    }
                }
                if (overlayImg != null) {
                    int ov = sample(overlayImg, p.armorU(), 16 + p.v(), 64, 32);
                    int ovA = ov >>> 24;
                    if (ovA > 0) {
                        if ((outPixel >>> 24) < 16) {
                            if (ovA >= 16) outPixel = ov;
                        } else {
                            float f = ovA / 255f;
                            int a = Math.max(outPixel >>> 24, ovA);
                            outPixel = (a << 24) | SoilLayer.mix(outPixel, ov, f);
                        }
                    }
                }
                piece.soil().original[i] = outPixel;
            }
        }
        piece.soil().version++;
    }

    private BufferedImage image(ResourceLocation id) {
        if (images.containsKey(id)) return images.get(id);
        try (InputStream in = Minecraft.getMinecraft().getResourceManager().getResource(id).getInputStream()) {
            BufferedImage value = ImageIO.read(in);
            images.put(id, value);
            return value;
        } catch (Exception ex) { images.put(id, null); return null; }
    }

    private static int sample(BufferedImage image, int x, int y, int width, int height) {
        int px = x * image.getWidth() / width, py = y * image.getHeight() / height;
        if (px < 0 || py < 0 || px >= image.getWidth() || py >= image.getHeight()) return 0;
        return image.getRGB(px, py);
    }

    private static int samplePixels(int[] pixels, int imgW, int imgH, int x, int y, int width, int height) {
        int px = x * imgW / width, py = y * imgH / height;
        if (px < 0 || py < 0 || px >= imgW || py >= imgH) return 0;
        return pixels[py * imgW + px];
    }

    private void rebuildSkin(SoilState state) {
        if (cleanSkinPixels == null) return;
        long version = state.inner.version * 31 + state.outer.version;
        if (skinVersion == version) return;
        int w = skinWidth, h = skinHeight;
        Generated g = generated.get("skin");
        if (g != null && (g.width != w || g.height != h)) {
            destroyTexture(g.id);
            generated.remove("skin");
            g = null;
        }
        if (g == null) g = make("skin", w, h);
        int[] dst = g.texture.getTextureData();
        System.arraycopy(cleanSkinPixels, 0, dst, 0, cleanSkinPixels.length);
        for (int i = 0; i < LegPixel.COUNT; i++) {
            LegPixel p = LegPixel.ALL.get(i);
            blend(dst, w, h, p.skinU(false), p.skinV(false), 64, 64, state.inner, i);
            blend(dst, w, h, p.skinU(true), p.skinV(true), 64, 64, state.outer, i);
        }
        g.texture.updateDynamicTexture();
        skinVersion = version;
    }

    private void blend(int[] dst, int w, int h, int u, int v, int tw, int th, SoilLayer layer, int i) {
        if (!layer.dirty(i) || !layer.exists(i)) return;
        int x0 = u * w / tw, x1 = (u + 1) * w / tw;
        int y0 = v * h / th, y1 = (v + 1) * h / th;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
            int idx = y * w + x;
            int original = dst[idx];
            if ((original >>> 24) != 0) dst[idx] = (original & 0xff000000) | SoilLayer.mix(original, layer.tint[i], layer.depth[i]);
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

    private void renderArmorSlot(RenderPlayer renderer, AbstractClientPlayer player, int armorIdx, String slotName,
            ModelBiped model, float limbSwing, float limbSwingAmount, float partialTicks,
            float ageInTicks, float netHeadYaw, float headPitch, float scale) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return;
        ItemStack stack = player.getCurrentArmor(armorIdx);
        if (!ArmorIdentity.eligible(stack)) return;
        if (!remoteEntry && player != Minecraft.getMinecraft().thePlayer) {
            DirtyShoeProtocol.RemoteVisual visual = engine.session.remoteVisuals.get(player.getUniqueID());
            if (visual == null) { removePlayer(player.getUniqueID()); return; }
            if (!visual.armorCheck) return;
            DirtyTextures remote = remoteFor(player);
            if (remote != null) {
                remote.renderArmorSlot(renderer, player, armorIdx, slotName, model,
                    limbSwing, limbSwingAmount, partialTicks, ageInTicks, netHeadYaw, headPitch, scale);
            }
            return;
        }
        if (!remoteEntry && !engine.soil.armorCheck) return;
        EquipmentTracker.Piece piece = remoteEntry ? (armorIdx == 0 ? visualBoots : visualLeggings) : engine.equipment.equipped(stack);
        if (piece == null) return;
        SoilLayer soil = piece.soil();
        if (!soil.hasVisibleSoil()) return;

        model.setModelAttributes(renderer.getMainModel());
        model.setLivingAnimations(player, limbSwing, limbSwingAmount, partialTicks);
        model.setInvisible(false);

        for (int leg = 0; leg < 2; leg++) {
            String key = slotName + "/" + leg;
            Generated g = generated.get(key);
            if (g == null) g = make(key, 64, 32);
            long version = soil.version;
            if (g.version != version || !piece.id().equals(g.owner)) {
                int[] pixels = g.texture.getTextureData();
                Arrays.fill(pixels, 0);
                for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                    LegPixel p = LegPixel.ALL.get(i);
                    if (soil.exists(i) && soil.dirty(i)) {
                        int alpha = Math.max(1, Math.min(255, Math.round(soil.depth[i] * 255)));
                        pixels[(p.v() + 16) * 64 + p.armorU()] = (alpha << 24) | soil.tint[i];
                    }
                }
                g.texture.updateDynamicTexture();
                g.version = version;
                g.owner = piece.id();
            }
            Minecraft.getMinecraft().getTextureManager().bindTexture(g.id);
            GlStateManager.pushMatrix();
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.alphaFunc(GL11.GL_GREATER, 0.003f);
            GlStateManager.depthMask(false);
            GlStateManager.enablePolygonOffset();
            GlStateManager.doPolygonOffset(-1.0f, -10.0f);
            GlStateManager.color(1f, 1f, 1f, 1f);
            try {
                model.bipedRightLeg.showModel = (leg == 0);
                model.bipedLeftLeg.showModel = (leg == 1);
                model.render(player, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch, scale);
            } finally {
                GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1f);
                GlStateManager.disablePolygonOffset();
                GlStateManager.depthMask(true);
                GlStateManager.disableBlend();
                GlStateManager.popMatrix();
            }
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
            engine.textures.renderArmorSlot(renderer, entity, 1, "legs", leggingsModel,
                limbSwing, limbSwingAmount, partialTicks, ageInTicks, netHeadYaw, headPitch, scale);
            engine.textures.renderArmorSlot(renderer, entity, 0, "feet", bootsModel,
                limbSwing, limbSwingAmount, partialTicks, ageInTicks, netHeadYaw, headPitch, scale);
        }

        @Override public boolean shouldCombineTextures() { return false; }
    }

    @Override public void close() {
        drainSkinSwaps();
        clearPlayers();
        for (Generated g : generated.values()) destroyTexture(g.id);
        generated.clear();
        if (!remoteEntry) images.clear();
        preparedEquipment.clear();
        skin = null;
        cleanSkinPixels = null;
        skinWidth = 0;
        skinHeight = 0;
        skinSource = null;
        sourceTexture = null;
        cacheFileAttempted = false;
        resourceLookupAttempted = false;
        skinVersion = Long.MIN_VALUE;
        lastBootsItem = lastLegsItem = null;
        lastBootsTag = lastLegsTag = null;
        lastBootsPieceId = lastLegsPieceId = null;
        lastBootsColor = lastLegsColor = Integer.MIN_VALUE;
    }
}
