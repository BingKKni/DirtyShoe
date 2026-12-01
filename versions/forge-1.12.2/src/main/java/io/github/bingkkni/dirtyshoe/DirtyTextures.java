package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.model.ModelBiped;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.ThreadDownloadImageData;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.renderer.entity.layers.LayerRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemArmor;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.ForgeHooksClient;
import org.lwjgl.opengl.GL11;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.*;

public final class DirtyTextures implements AutoCloseable {
    private static Field textureMapField;
    private final Map<ResourceLocation, BufferedImage> images = new HashMap<ResourceLocation, BufferedImage>();
    private final Map<String, Generated> generated = new HashMap<String, Generated>();
    private final Map<String, String> preparedEquipment = new HashMap<String, String>();
    private ResourceLocation skinSource;
    private Object sourceTexture;
    private BufferedImage skin;
    private long skinVersion = Long.MIN_VALUE;
    private static int serial;
    private DirtyTextures swapOwner;
    private final Deque<SkinSwap> swaps = new ArrayDeque<SkinSwap>();
    private static final class SkinSwap {
        final ResourceLocation id; final ITextureObject original;
        SkinSwap(ResourceLocation id, ITextureObject original) { this.id = id; this.original = original; }
    }
    private boolean remoteEntry;
    private EquipmentTracker.Piece visualBoots, visualLeggings;
    private final Map<UUID, PlayerRenderEntry> players = new HashMap<UUID, PlayerRenderEntry>();
    private static final class PlayerRenderEntry {
        final DirtyTextures textures = new DirtyTextures();
        final SoilState soil = new SoilState(0);
        DirtyShoeProtocol.RemoteVisual visual;
        PlayerRenderEntry() { textures.remoteEntry = true; }
    }
    public void removePlayer(UUID id) { PlayerRenderEntry e = players.remove(id); if (e != null) e.textures.close(); }
    public void clearPlayers() { for (PlayerRenderEntry e : players.values()) e.textures.close(); players.clear(); }
    public void prunePlayers() { for (UUID id : new ArrayList<UUID>(players.keySet())) if (!ClientPlatform.present(id)) removePlayer(id); }
    private DirtyTextures remoteFor(AbstractClientPlayer player) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        DirtyShoeProtocol.RemoteVisual visual = engine == null ? null : engine.session.remoteVisuals.get(player.getUniqueID());
        if (visual == null) { removePlayer(player.getUniqueID()); return null; }
        PlayerRenderEntry entry = players.computeIfAbsent(player.getUniqueID(), id -> new PlayerRenderEntry());
        entry.textures.swapOwner = this;
        if (entry.visual != visual) {
            entry.visual = visual;
            entry.soil.inner.copyFrom(visual.innerVisual); entry.soil.outer.copyFrom(visual.outerVisual);
            entry.soil.armorCheck = visual.armorCheck;
            entry.textures.preparedEquipment.clear();
            for (Generated g : entry.textures.generated.values()) g.version = Long.MIN_VALUE;
            entry.textures.visualBoots = visual.bootsVisual == null ? null : new EquipmentTracker.Piece(visual.bootsId, visual.bootsVisual);
            entry.textures.visualLeggings = visual.leggingsVisual == null ? null : new EquipmentTracker.Piece(visual.leggingsId, visual.leggingsVisual);
        }
        entry.textures.preparePlayer(player, entry.soil, engine.equipment);
        return entry.textures;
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

    public void beginLocalSkinSwap(EntityPlayer player) {
        if (!(player instanceof AbstractClientPlayer)) return;
        DirtyTextures target = player == Minecraft.getMinecraft().player ? this : remoteFor((AbstractClientPlayer) player);
        Generated g = target == null ? null : target.generated.get("skin");
        ResourceLocation id = ((AbstractClientPlayer) player).getLocationSkin();
        Map<ResourceLocation, ITextureObject> map = textureMap(Minecraft.getMinecraft().getTextureManager());
        if (map == null) return;
        swaps.push(new SkinSwap(id, map.get(id)));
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

    public void prepare(SoilState state, EquipmentTracker tracker) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player != null) preparePlayer(mc.player, state, tracker);
    }

    private void preparePlayer(AbstractClientPlayer player, SoilState state, EquipmentTracker tracker) {
        Minecraft mc = Minecraft.getMinecraft();
        ResourceLocation id = player.getLocationSkin();
        ITextureObject texture = mc.getTextureManager().getTexture(id);
        DirtyTextures owner = swapOwner == null ? this : swapOwner;
        for (SkinSwap swap : owner.swaps) if (id.equals(swap.id)) texture = swap.original;
        if (!id.equals(skinSource) || texture != sourceTexture || skin == null) {
            skinSource = id; sourceTexture = texture;
            skin = null;
            try {
                if (texture instanceof ThreadDownloadImageData) {
                    skin = readDownloadedSkin((ThreadDownloadImageData) texture);
                }
                if (skin == null) {
                    try (InputStream in = mc.getResourceManager().getResource(id).getInputStream()) {
                        skin = ImageIO.read(in);
                    }
                }
                if (skin != null) {
                    boolean legacy32 = skin.getHeight() * 2 == skin.getWidth();
                    for (int i = 0; i < LegPixel.COUNT; i++) {
                        LegPixel p = LegPixel.ALL.get(i);
                        if (legacy32) {
                            state.inner.original[i] = sample(skin, p.u(), p.v() + 16, 64, 32);
                            state.outer.original[i] = 0;
                        } else {
                            state.inner.original[i] = sample(skin, p.skinU(false), p.skinV(false), 64, 64);
                            state.outer.original[i] = sample(skin, p.skinU(true), p.skinV(true), 64, 64);
                        }
                    }
                    skinVersion = Long.MIN_VALUE;
                }
            } catch (Exception ex) { DirtyShoeClient.LOG.debug("Skin is not available yet: {}", id); }
        }
        EntityEquipmentSlot[] slots = new EntityEquipmentSlot[]{EntityEquipmentSlot.FEET, EntityEquipmentSlot.LEGS};
        for (EntityEquipmentSlot slot : slots) {
            ItemStack stack = player.getItemStackFromSlot(slot);
            EquipmentTracker.Piece piece = remoteEntry ? (slot == EntityEquipmentSlot.FEET ? visualBoots : visualLeggings) : tracker.equipped(stack);
            if (slot == EntityEquipmentSlot.FEET) state.boots = piece == null ? null : piece.soil(); else state.leggings = piece == null ? null : piece.soil();
            if (piece != null) prepareEquipment(player, stack, piece, slot);
        }
        if (skin != null) rebuildSkin(state);
    }

    private static BufferedImage readDownloadedSkin(ThreadDownloadImageData data) {
        try {
            for (Field f : ThreadDownloadImageData.class.getDeclaredFields()) {
                if (f.getType() == BufferedImage.class) {
                    f.setAccessible(true);
                    BufferedImage img = (BufferedImage) f.get(data);
                    if (img != null) return img;
                }
            }
            for (Field f : ThreadDownloadImageData.class.getDeclaredFields()) {
                if (f.getType() == File.class) {
                    f.setAccessible(true);
                    File file = (File) f.get(data);
                    if (file != null && file.isFile()) return ImageIO.read(file);
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void prepareEquipment(Entity entity, ItemStack stack, EquipmentTracker.Piece piece, EntityEquipmentSlot slot) {
        if (stack.isEmpty() || !(stack.getItem() instanceof ItemArmor)) return;
        ItemArmor armor = (ItemArmor) stack.getItem();
        String mat = armor.getArmorMaterial().getName();
        String domain = "minecraft";
        String path = mat;
        int colon = mat.indexOf(':');
        if (colon >= 0) { domain = mat.substring(0, colon); path = mat.substring(colon + 1); }
        String defaultTex = String.format(Locale.ROOT, "%s:textures/models/armor/%s_layer_%d.png", domain, path, slot == EntityEquipmentSlot.LEGS ? 2 : 1);
        String resolved = ForgeHooksClient.getArmorTexture(entity, stack, defaultTex, slot, null);
        int dye = armor.getArmorMaterial() == ItemArmor.ArmorMaterial.LEATHER ? armor.getColor(stack) : 0xffffff;
        String signature = resolved + "/" + dye + "/" + slot;
        if (signature.equals(preparedEquipment.get(piece.id()))) return;
        preparedEquipment.put(piece.id(), signature);
        Arrays.fill(piece.soil().original, 0);
        BufferedImage img = image(new ResourceLocation(resolved));
        if (img != null) {
            for (int i = 0; i < LegPixel.COUNT; i++) {
                LegPixel p = LegPixel.ALL.get(i);
                int pixel = sample(img, p.u(), 16 + p.v(), 64, 32);
                if ((pixel >>> 24) < 16) continue;
                int r = (pixel >> 16 & 255) * (dye >> 16 & 255) / 255;
                int g = (pixel >> 8 & 255) * (dye >> 8 & 255) / 255;
                int b = (pixel & 255) * (dye & 255) / 255;
                piece.soil().original[i] = pixel & 0xff000000 | r << 16 | g << 8 | b;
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

    private void rebuildSkin(SoilState state) {
        long version = state.inner.version * 31 + state.outer.version;
        if (skinVersion == version) return;
        int w = skin.getWidth(), h = skin.getHeight();
        Generated g = generated.get("skin");
        if (g != null && (g.width != w || g.height != h)) {
            Minecraft.getMinecraft().getTextureManager().deleteTexture(g.id);
            generated.remove("skin"); g = null;
        }
        if (g == null) g = make("skin", w, h);
        int[] dst = g.texture.getTextureData();
        skin.getRGB(0, 0, w, h, dst, 0, w);
        boolean legacy32 = h * 2 == w;
        for (int i = 0; i < LegPixel.COUNT; i++) {
            LegPixel p = LegPixel.ALL.get(i);
            if (legacy32) {
                if (p.leg() == 0) blend(dst, w, h, p.u(), p.v() + 16, 64, 32, state.inner, i);
            } else {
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

    private void renderArmorSlot(RenderPlayer renderer, AbstractClientPlayer player, EntityEquipmentSlot slot, ModelBiped model, float scale) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return;
        if (!remoteEntry && player != Minecraft.getMinecraft().player) {
            DirtyTextures remote = remoteFor(player);
            if (remote != null) remote.renderArmorSlot(renderer, player, slot, model, scale);
            return;
        }
        EquipmentTracker.Piece piece = remoteEntry ? (slot == EntityEquipmentSlot.FEET ? visualBoots : visualLeggings) : engine.equipment.equipped(player.getItemStackFromSlot(slot));
        if (piece == null) return;
        SoilLayer soil = piece.soil();
        if (soil.concentration() == 0) return;
        model.setModelAttributes(renderer.getMainModel());
        model.setVisible(false);
        for (int leg = 0; leg < 2; leg++) {
            String key = slot.getName() + "/" + leg;
            Generated g = generated.get(key);
            if (g == null) g = make(key, 64, 32);
            long version = soil.version;
            if (g.version != version || !piece.id().equals(g.owner)) {
                int[] pixels = g.texture.getTextureData();
                Arrays.fill(pixels, 0);
                for (int i = leg * LegPixel.PER_LEG; i < (leg + 1) * LegPixel.PER_LEG; i++) {
                    LegPixel p = LegPixel.ALL.get(i);
                    if (soil.exists(i) && soil.dirty(i)) {
                        pixels[(p.v() + 16) * 64 + p.u()] = (Math.round(soil.depth[i] * 255) << 24) | soil.tint[i];
                    }
                }
                g.texture.updateDynamicTexture();
                g.version = version; g.owner = piece.id();
            }
            Minecraft.getMinecraft().getTextureManager().bindTexture(g.id);
            GlStateManager.pushMatrix();
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.depthMask(false);
            GlStateManager.enablePolygonOffset();
            GlStateManager.doPolygonOffset(-1.0f, -10.0f);
            GlStateManager.color(1f, 1f, 1f, 1f);
            model.bipedRightLeg.showModel = (leg == 0);
            model.bipedLeftLeg.showModel = (leg == 1);
            if (leg == 0) model.bipedRightLeg.render(scale);
            else model.bipedLeftLeg.render(scale);
            GlStateManager.disablePolygonOffset();
            GlStateManager.depthMask(true);
            GlStateManager.disableBlend();
            GlStateManager.popMatrix();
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
            leggingsModel.setLivingAnimations(entity, limbSwing, limbSwingAmount, partialTicks);
            leggingsModel.setRotationAngles(limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch, scale, entity);
            bootsModel.setLivingAnimations(entity, limbSwing, limbSwingAmount, partialTicks);
            bootsModel.setRotationAngles(limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch, scale, entity);
            engine.textures.renderArmorSlot(renderer, entity, EntityEquipmentSlot.LEGS, leggingsModel, scale);
            engine.textures.renderArmorSlot(renderer, entity, EntityEquipmentSlot.FEET, bootsModel, scale);
        }

        @Override public boolean shouldCombineTextures() { return false; }
    }

    @Override public void close() {
        while (!swaps.isEmpty()) endLocalSkinSwap();
        clearPlayers();
        for (Generated g : generated.values()) Minecraft.getMinecraft().getTextureManager().deleteTexture(g.id);
        generated.clear(); images.clear(); preparedEquipment.clear();
        skin = null; skinSource = null; sourceTexture = null; skinVersion = Long.MIN_VALUE;
    }
}
