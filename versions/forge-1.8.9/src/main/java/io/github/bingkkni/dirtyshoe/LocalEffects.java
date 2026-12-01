package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.InventoryEffectRenderer;
import net.minecraft.client.resources.I18n;
import net.minecraft.potion.PotionEffect;
import net.minecraft.util.ResourceLocation;
import java.lang.reflect.Field;
import java.util.*;

/** UI-only visual effects rendered directly on HUD & Inventory without touching player active potions. */
public final class LocalEffects {
    private static final ResourceLocation INVENTORY_BG = new ResourceLocation("textures/gui/container/inventory.png");
    private static final ResourceLocation WET_ICON = new ResourceLocation("dirtyshoe", "textures/mob_effect/wet.png");
    private static final ResourceLocation DRY_ICON = new ResourceLocation("dirtyshoe", "textures/mob_effect/dry.png");
    private static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
    private static Field guiLeftField, guiTopField;
    private static boolean fieldsChecked;

    public static final class Entry {
        public final boolean wet;
        public final int level;
        public final double remaining;
        Entry(boolean wet, int level, double remaining) { this.wet = wet; this.level = level; this.remaining = remaining; }
    }

    public static List<Entry> active() {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return Collections.emptyList();
        List<Entry> list = new ArrayList<Entry>(2);
        add(list, engine.climate, true);
        add(list, engine.climate, false);
        return list;
    }

    private static void add(List<Entry> list, Climate climate, boolean wet) {
        int level = Math.max(Climate.level(wet ? climate.automaticWet : climate.automaticDry), wet ? climate.wetCommand.level : climate.dryCommand.level);
        if (level == 0) return;
        list.add(new Entry(wet, level, climate.remaining(wet)));
    }

    public static void renderHud(ScaledResolution res) {
        List<Entry> entries = active();
        if (entries.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) return;
        int width = res.getScaledWidth();
        GlStateManager.pushMatrix();
        GlStateManager.enableBlend();
        GlStateManager.color(1f, 1f, 1f, 1f);
        for (int idx = 0; idx < entries.size(); idx++) {
            Entry e = entries.get(idx);
            int x = width - 25 * (idx + 1);
            int y = 1;
            if (x < 0) continue;
            mc.getTextureManager().bindTexture(INVENTORY_BG);
            Gui.drawModalRectWithCustomSizedTexture(x, y, 141, 166, 24, 24, 256, 256);
            mc.getTextureManager().bindTexture(e.wet ? WET_ICON : DRY_ICON);
            Gui.drawModalRectWithCustomSizedTexture(x + 3, y + 3, 0, 0, 18, 18, 18, 18);
        }
        GlStateManager.popMatrix();
    }

    private static int[] guiPos(GuiContainer screen) {
        if (!fieldsChecked) {
            fieldsChecked = true;
            for (String name : new String[]{"guiLeft", "field_147003_i"}) {
                try { guiLeftField = GuiContainer.class.getDeclaredField(name); guiLeftField.setAccessible(true); break; } catch (Exception ignored) {}
            }
            for (String name : new String[]{"guiTop", "field_147009_r"}) {
                try { guiTopField = GuiContainer.class.getDeclaredField(name); guiTopField.setAccessible(true); break; } catch (Exception ignored) {}
            }
        }
        try {
            if (guiLeftField != null && guiTopField != null) {
                return new int[]{guiLeftField.getInt(screen), guiTopField.getInt(screen)};
            }
        } catch (Exception ignored) {}
        return new int[]{(screen.width - 176) / 2, (screen.height - 166) / 2};
    }

    public static void renderInventory(GuiScreen screen) {
        if (!(screen instanceof InventoryEffectRenderer)) return;
        List<Entry> entries = active();
        if (entries.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) return;
        int[] pos = guiPos((GuiContainer) screen);
        int x = pos[0] - 124;
        if (x < 2) return;
        Collection<PotionEffect> vanilla = mc.thePlayer.getActivePotionEffects();
        int step = 33;
        if (vanilla.size() + entries.size() > 5) step = 132 / Math.max(1, vanilla.size() + entries.size() - 1);
        int y = pos[1] + vanilla.size() * step;
        GlStateManager.pushMatrix();
        GlStateManager.enableBlend();
        GlStateManager.disableLighting();
        GlStateManager.color(1f, 1f, 1f, 1f);
        for (Entry e : entries) {
            mc.getTextureManager().bindTexture(INVENTORY_BG);
            Gui.drawModalRectWithCustomSizedTexture(x, y, 0, 166, 140, 32, 256, 256);
            mc.getTextureManager().bindTexture(e.wet ? WET_ICON : DRY_ICON);
            Gui.drawModalRectWithCustomSizedTexture(x + 6, y + 7, 0, 0, 18, 18, 18, 18);
            String title = I18n.format(e.wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry") + " " + (e.level <= 10 ? ROMAN[e.level] : e.level);
            mc.fontRendererObj.drawStringWithShadow(title, x + 28, y + 6, 0xffffff);
            mc.fontRendererObj.drawStringWithShadow(formatDuration(e.remaining), x + 28, y + 16, 0x7f7f7f);
            y += step;
        }
        GlStateManager.popMatrix();
    }

    private static String formatDuration(double remaining) {
        if (remaining < 0) return "**:**";
        int secs = (int) Math.ceil(remaining);
        int mins = secs / 60;
        secs %= 60;
        return mins + ":" + (secs < 10 ? "0" + secs : String.valueOf(secs));
    }
}
