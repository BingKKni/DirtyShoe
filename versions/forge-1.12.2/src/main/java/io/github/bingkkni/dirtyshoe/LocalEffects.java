package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import java.lang.reflect.Field;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.InventoryEffectRenderer;
import net.minecraft.client.resources.I18n;
import net.minecraft.potion.PotionEffect;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

/** UI-only visual effects rendered directly on HUD & Inventory without touching player active potions. */
public final class LocalEffects {
    private static final ResourceLocation INVENTORY_BG = new ResourceLocation("textures/gui/container/inventory.png");
    private static final ResourceLocation WET_ICON = new ResourceLocation("dirtyshoe", "textures/mob_effect/wet.png");
    private static final ResourceLocation DRY_ICON = new ResourceLocation("dirtyshoe", "textures/mob_effect/dry.png");
    private static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};

    private static Field guiLeftField;
    private static Field xSizeField;
    private static boolean containerFieldsResolved;

    public static final class Entry {
        public final boolean wet;
        public final int level;
        public final double remaining;
        Entry(boolean wet, int level, double remaining) { this.wet = wet; this.level = level; this.remaining = remaining; }
    }

    public static List<Entry> active() {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return Collections.emptyList();
        Climate climate = engine.climate;
        int wetLevel = Math.max(Climate.level(climate.automaticWet), climate.wetCommand.level);
        int dryLevel = Math.max(Climate.level(climate.automaticDry), climate.dryCommand.level);
        if (wetLevel == 0 && dryLevel == 0) return Collections.emptyList();
        if (wetLevel != 0 && dryLevel == 0) return Collections.singletonList(new Entry(true, wetLevel, climate.remaining(true)));
        if (wetLevel == 0) return Collections.singletonList(new Entry(false, dryLevel, climate.remaining(false)));
        List<Entry> list = new ArrayList<Entry>(2);
        list.add(new Entry(true, wetLevel, climate.remaining(true)));
        list.add(new Entry(false, dryLevel, climate.remaining(false)));
        return list;
    }

    private static void resolveContainerFields() {
        if (containerFieldsResolved) return;
        containerFieldsResolved = true;
        for (String name : new String[] {"guiLeft", "field_147003_i"}) {
            try {
                Field f = GuiContainer.class.getDeclaredField(name);
                f.setAccessible(true);
                guiLeftField = f;
                break;
            } catch (Exception ignored) {}
        }
        for (String name : new String[] {"xSize", "field_146999_f"}) {
            try {
                Field f = GuiContainer.class.getDeclaredField(name);
                f.setAccessible(true);
                xSizeField = f;
                break;
            } catch (Exception ignored) {}
        }
    }

    public static void onInitGui(GuiScreen screen, List<GuiButton> buttonList) {
        if (!(screen instanceof GuiInventory)) return;
        GuiInventory inv = (GuiInventory) screen;
        if (inv.func_194310_f().isVisible()) return;
        if (active().isEmpty()) return;
        resolveContainerFields();
        if (guiLeftField == null || xSizeField == null) return;
        try {
            int oldLeft = inv.getGuiLeft();
            int xSize = xSizeField.getInt(inv);
            int targetLeft = 160 + (inv.width - xSize - 200) / 2;
            if (oldLeft < targetLeft && targetLeft >= 126 && targetLeft + xSize <= inv.width) {
                int delta = targetLeft - oldLeft;
                guiLeftField.setInt(inv, targetLeft);
                if (buttonList != null) {
                    for (int i = 0, n = buttonList.size(); i < n; i++) {
                        buttonList.get(i).x += delta;
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    public static void renderHud(ScaledResolution res) {
        List<Entry> entries = active();
        if (entries.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null) return;
        int beneficial = 0;
        for (PotionEffect effect : mc.player.getActivePotionEffects()) {
            if (effect.doesShowParticles() && effect.getPotion().shouldRenderHUD(effect) && effect.getPotion().isBeneficial()) {
                beneficial++;
            }
        }
        int width = res.getScaledWidth();
        GlStateManager.pushMatrix();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.color(1f, 1f, 1f, 1f);
        try {
            for (int idx = 0; idx < entries.size(); idx++) {
                Entry e = entries.get(idx);
                int slot = beneficial + idx;
                int x = width - 25 * (slot + 1);
                int y = 1;
                if (x < 0) continue;
                mc.getTextureManager().bindTexture(INVENTORY_BG);
                Gui.drawModalRectWithCustomSizedTexture(x, y, 141, 166, 24, 24, 256, 256);
                mc.getTextureManager().bindTexture(e.wet ? WET_ICON : DRY_ICON);
                Gui.drawModalRectWithCustomSizedTexture(x + 3, y + 3, 0, 0, 18, 18, 18, 18);
            }
        } finally {
            GlStateManager.color(1f, 1f, 1f, 1f);
            mc.getTextureManager().bindTexture(Gui.ICONS);
            GlStateManager.popMatrix();
        }
    }

    public static void renderInventory(GuiScreen screen) {
        if (screen instanceof GuiContainer) renderInventory((GuiContainer) screen);
    }

    public static void renderInventory(GuiContainer container) {
        if (!(container instanceof InventoryEffectRenderer)) return;
        if (container instanceof GuiInventory && ((GuiInventory) container).func_194310_f().isVisible()) return;
        List<Entry> entries = active();
        if (entries.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null) return;
        int guiLeft = container.getGuiLeft();
        int guiTop = container.getGuiTop();
        int x = guiLeft - 124;
        if (x < 2) return;

        int vanillaCount = 0;
        for (PotionEffect effect : mc.player.getActivePotionEffects()) {
            if (effect.getPotion().shouldRender(effect)) vanillaCount++;
        }
        int step = vanillaCount > 5 ? 132 / (vanillaCount - 1) : 33;
        int y = guiTop + vanillaCount * step;

        boolean wasLighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        boolean wasBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        GlStateManager.pushMatrix();
        // GuiContainerEvent.DrawForeground runs with GL_MODELVIEW translated by (guiLeft, guiTop).
        GlStateManager.translate(-guiLeft, -guiTop, 0f);
        GlStateManager.disableLighting();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.color(1f, 1f, 1f, 1f);
        try {
            for (int i = 0, n = entries.size(); i < n; i++) {
                Entry e = entries.get(i);
                mc.getTextureManager().bindTexture(INVENTORY_BG);
                Gui.drawModalRectWithCustomSizedTexture(x, y, 0, 166, 140, 32, 256, 256);
                mc.getTextureManager().bindTexture(e.wet ? WET_ICON : DRY_ICON);
                Gui.drawModalRectWithCustomSizedTexture(x + 6, y + 7, 0, 0, 18, 18, 18, 18);
                String base = I18n.format(e.wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
                String title = e.level <= 10 ? base + " " + ROMAN[e.level] : base;
                mc.fontRenderer.drawStringWithShadow(title, x + 28, y + 6, 0xffffff);
                mc.fontRenderer.drawStringWithShadow(formatDuration(e.remaining), x + 28, y + 16, 0x7f7f7f);
                GlStateManager.color(1f, 1f, 1f, 1f);
                y += step;
            }
        } finally {
            GlStateManager.color(1f, 1f, 1f, 1f);
            if (!wasBlend) GlStateManager.disableBlend();
            if (wasLighting) GlStateManager.enableLighting();
            GlStateManager.popMatrix();
        }
    }

    private static String formatDuration(double remaining) {
        if (remaining < 0) return "**:**";
        int secs = (int) Math.ceil(remaining);
        int mins = secs / 60;
        secs %= 60;
        return mins + ":" + (secs < 10 ? "0" + secs : String.valueOf(secs));
    }
}
