package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiContainerCreative;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.InventoryEffectRenderer;
import net.minecraft.client.resources.I18n;
import net.minecraft.potion.Potion;
import net.minecraft.potion.PotionEffect;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;
import java.lang.reflect.Field;
import java.util.*;

/** UI-only visual effects rendered directly on HUD & Inventory without touching player active potions. */
public final class LocalEffects {
    private static final ResourceLocation INVENTORY_BG = new ResourceLocation("textures/gui/container/inventory.png");
    private static final ResourceLocation WET_ICON = new ResourceLocation("dirtyshoe", "textures/mob_effect/wet.png");
    private static final ResourceLocation DRY_ICON = new ResourceLocation("dirtyshoe", "textures/mob_effect/dry.png");
    private static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
    private static Field guiLeftField, guiTopField, xSizeField, creativeSearchField;
    private static boolean fieldsChecked, creativeFieldChecked;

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
        List<Entry> list = new ArrayList<Entry>(2);
        if (wetLevel > 0) list.add(new Entry(true, wetLevel, climate.remaining(true)));
        if (dryLevel > 0) list.add(new Entry(false, dryLevel, climate.remaining(false)));
        return list;
    }

    public static void renderHud(ScaledResolution res) {
        List<Entry> entries = active();
        if (entries.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) return;
        int width = res.getScaledWidth();
        boolean wasBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        GlStateManager.pushMatrix();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.color(1f, 1f, 1f, 1f);
        try {
            for (int idx = 0; idx < entries.size(); idx++) {
                Entry e = entries.get(idx);
                int x = width - 25 * (idx + 1);
                int y = 1;
                if (x < 0) continue;
                // 1.8.9 inventory.png has no 24x24 HUD frame at (141, 166); stitch a 24x24 9-slice box from (0, 166) corners.
                mc.getTextureManager().bindTexture(INVENTORY_BG);
                Gui.drawModalRectWithCustomSizedTexture(x, y, 0, 166, 12, 12, 256, 256);
                Gui.drawModalRectWithCustomSizedTexture(x + 12, y, 128, 166, 12, 12, 256, 256);
                Gui.drawModalRectWithCustomSizedTexture(x, y + 12, 0, 186, 12, 12, 256, 256);
                Gui.drawModalRectWithCustomSizedTexture(x + 12, y + 12, 128, 186, 12, 12, 256, 256);
                mc.getTextureManager().bindTexture(e.wet ? WET_ICON : DRY_ICON);
                Gui.drawModalRectWithCustomSizedTexture(x + 3, y + 3, 0, 0, 18, 18, 18, 18);
            }
        } finally {
            GlStateManager.color(1f, 1f, 1f, 1f);
            if (!wasBlend) GlStateManager.disableBlend();
            mc.getTextureManager().bindTexture(Gui.icons);
            GlStateManager.popMatrix();
        }
    }

    private static void ensureFields() {
        if (fieldsChecked) return;
        fieldsChecked = true;
        for (String name : new String[]{"guiLeft", "field_147003_i"}) {
            try { guiLeftField = GuiContainer.class.getDeclaredField(name); guiLeftField.setAccessible(true); break; } catch (Exception ignored) {}
        }
        for (String name : new String[]{"guiTop", "field_147009_r"}) {
            try { guiTopField = GuiContainer.class.getDeclaredField(name); guiTopField.setAccessible(true); break; } catch (Exception ignored) {}
        }
        for (String name : new String[]{"xSize", "field_146999_f"}) {
            try { xSizeField = GuiContainer.class.getDeclaredField(name); xSizeField.setAccessible(true); break; } catch (Exception ignored) {}
        }
    }

    private static int[] guiPos(GuiContainer screen) {
        ensureFields();
        try {
            if (guiLeftField != null && guiTopField != null) {
                return new int[]{guiLeftField.getInt(screen), guiTopField.getInt(screen)};
            }
        } catch (Exception ignored) {}
        return new int[]{(screen.width - 176) / 2, (screen.height - 166) / 2};
    }

    private static int guiXSize(GuiContainer screen) {
        ensureFields();
        try {
            if (xSizeField != null) return xSizeField.getInt(screen);
        } catch (Exception ignored) {}
        return screen instanceof GuiContainerCreative ? 195 : 176;
    }

    public static void onInitGuiPost(GuiScreen screen, List<GuiButton> buttonList) {
        if (!(screen instanceof InventoryEffectRenderer)) return;
        if (active().isEmpty()) return;
        ensureFields();
        if (guiLeftField == null) return;
        GuiContainer container = (GuiContainer) screen;
        try {
            int oldLeft = guiLeftField.getInt(container);
            int xSize = guiXSize(container);
            int shifted = 160 + (screen.width - xSize - 200) / 2;
            if (shifted > oldLeft && shifted + xSize <= screen.width) {
                int delta = shifted - oldLeft;
                guiLeftField.setInt(container, shifted);
                if (buttonList != null) {
                    for (int i = 0, size = buttonList.size(); i < size; i++) {
                        GuiButton btn = buttonList.get(i);
                        if (btn != null) btn.xPosition += delta;
                    }
                }
                if (screen instanceof GuiContainerCreative) {
                    shiftCreativeSearchField((GuiContainerCreative) screen, delta);
                }
            }
        } catch (Exception ignored) {}
    }

    private static void shiftCreativeSearchField(GuiContainerCreative creative, int delta) {
        if (!creativeFieldChecked) {
            creativeFieldChecked = true;
            for (Field f : GuiContainerCreative.class.getDeclaredFields()) {
                if (f.getType() == GuiTextField.class) {
                    f.setAccessible(true);
                    creativeSearchField = f;
                    break;
                }
            }
        }
        if (creativeSearchField != null) {
            try {
                GuiTextField tf = (GuiTextField) creativeSearchField.get(creative);
                if (tf != null) tf.xPosition += delta;
            } catch (Exception ignored) {}
        }
    }

    public static void renderInventory(GuiScreen screen) {
        if (!(screen instanceof InventoryEffectRenderer)) return;
        List<Entry> entries = active();
        if (entries.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) return;
        int[] pos = guiPos((GuiContainer) screen);
        if (pos[0] < 32) return;
        int x = Math.max(2, pos[0] - 124);
        int vanillaCount = 0;
        for (PotionEffect pe : mc.thePlayer.getActivePotionEffects()) {
            int id = pe.getPotionID();
            if (id >= 0 && id < Potion.potionTypes.length) {
                Potion potion = Potion.potionTypes[id];
                if (potion != null && potion.shouldRender(pe)) vanillaCount++;
            }
        }
        int y;
        if (vanillaCount == 0) {
            y = pos[1];
        } else if (vanillaCount <= 5) {
            y = pos[1] + vanillaCount * 33;
        } else {
            int vanillaStep = 132 / (vanillaCount - 1);
            y = pos[1] + (vanillaCount - 1) * vanillaStep + 33;
        }
        int step = 33;
        if (entries.size() > 1 && y + 33 + 32 > screen.height - 2) {
            step = Math.max(16, Math.min(33, screen.height - 34 - y));
        }
        boolean wasBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean wasLighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        GlStateManager.pushMatrix();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.disableLighting();
        GlStateManager.color(1f, 1f, 1f, 1f);
        try {
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                mc.getTextureManager().bindTexture(INVENTORY_BG);
                Gui.drawModalRectWithCustomSizedTexture(x, y, 0, 166, 140, 32, 256, 256);
                mc.getTextureManager().bindTexture(e.wet ? WET_ICON : DRY_ICON);
                Gui.drawModalRectWithCustomSizedTexture(x + 6, y + 7, 0, 0, 18, 18, 18, 18);
                String base = I18n.format(e.wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
                String lvlText = e.level <= 10 ? ROMAN[e.level] : Integer.toString(e.level);
                String title = base + " " + lvlText;
                mc.fontRendererObj.drawStringWithShadow(title, x + 28, y + 6, 0xffffff);
                mc.fontRendererObj.drawStringWithShadow(formatDuration(e.remaining), x + 28, y + 16, 0x7f7f7f);
                y += step;
            }
        } finally {
            GlStateManager.color(1f, 1f, 1f, 1f);
            if (wasLighting) GlStateManager.enableLighting();
            if (!wasBlend) GlStateManager.disableBlend();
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
