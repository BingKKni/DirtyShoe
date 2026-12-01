package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import io.github.bingkkni.dirtyshoe.core.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import net.minecraft.client.Minecraft;
import net.minecraft.util.text.IFormattableTextComponent;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.Style;
import net.minecraft.util.text.TextFormatting;
import java.util.Locale;

public final class DirtyCommands {
    public static boolean tryExecute(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (!trimmed.equals("/dirtyshoe") && !trimmed.startsWith("/dirtyshoe ")) return false;
        String[] args = trimmed.split("\\s+");
        try {
            if (args.length == 1) { menu(); return true; }
            String sub = args[1].toLowerCase(Locale.ROOT);
            if (sub.equals("current")) { current(); return true; }
            if (sub.equals("armorcheck") && args.length >= 3) {
                String mode = args[2].toLowerCase(Locale.ROOT);
                if (mode.equals("enable")) { armorCheck(true); return true; }
                if (mode.equals("disable")) { armorCheck(false); return true; }
            }
            if (sub.equals("set") && args.length >= 4) {
                String kind = args[2].toLowerCase(Locale.ROOT);
                if (kind.equals("coverage") || kind.equals("concentration")) {
                    set(kind, args[3]);
                    return true;
                }
            }
            if (sub.equals("effect") && args.length >= 5) {
                String kind = args[2].toLowerCase(Locale.ROOT);
                if (kind.equals("wet") || kind.equals("dry")) {
                    effect(kind, args[3], args[4]);
                    return true;
                }
            }
            menu();
        } catch (IllegalArgumentException ex) {
            tell("§c" + ex.getMessage());
        }
        return true;
    }

    private static DirtyShoeEngine engine() {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) throw new IllegalArgumentException("请先进入世界。");
        return engine;
    }

    private static double percent(String input) {
        String number = input.endsWith("%") ? input.substring(0, input.length() - 1) : input;
        try {
            double value = Double.parseDouble(number);
            if (!Double.isFinite(value) || value < 0 || value > 100) throw new NumberFormatException();
            return value / 100.0;
        } catch (NumberFormatException ex) { throw new IllegalArgumentException("请输入 0%～100% 的数值。"); }
    }

    private static void set(String kind, String rawValue) {
        DirtyShoeEngine e = engine();
        double value = percent(rawValue);
        if (e.session.request(kind.equals("coverage") ? (byte) 1 : (byte) 2, value, 0, false)) return;
        if (kind.equals("coverage")) e.soil.setCoverage(value);
        else if (!e.soil.setConcentration(value)) { tell("§e当前没有污渍，请先设置面积。"); return; }
        e.textures.prepare(e.soil, e.equipment);
        e.session.flush();
        tell("§a污渍" + (kind.equals("coverage") ? "面积" : "浓度") + "已设为 §d" + SurfaceRules.pct(value) + "§a。");
    }

    private static void effect(String kind, String levelRaw, String duration) {
        DirtyShoeEngine e = engine();
        int level;
        try {
            level = Integer.parseInt(levelRaw);
            if (level < 0 || level > 255) throw new NumberFormatException();
        } catch (NumberFormatException ex) { throw new IllegalArgumentException("等级需为 0～255 的整数。"); }
        double seconds;
        try {
            seconds = duration.equals("infinity") ? -1 : Long.parseLong(duration);
            if (seconds != -1 && seconds < 1) throw new NumberFormatException();
            if (seconds == -1 && !duration.equals("infinity")) throw new NumberFormatException();
        } catch (NumberFormatException ex) { throw new IllegalArgumentException("时长需为正整数（秒）或 infinity。"); }
        if (e.session.request(kind.equals("wet") ? (byte) 3 : (byte) 4, seconds, level, false)) return;
        (kind.equals("wet") ? e.climate.wetCommand : e.climate.dryCommand).set(level, seconds);
        e.climate.refresh();
        e.session.flush();
        String name = kind.equals("wet") ? "潮湿" : "干燥";
        if (level == 0) tell("§a已清除手动" + name + "效果。");
        else tell("§a已设置 §d" + name + " " + level + "§a（" + (seconds == -1 ? "永久" : duration + " 秒") + "）。");
    }

    private static void armorCheck(boolean enabled) {
        DirtyShoeEngine e = engine();
        if (e.session.request((byte) 5, 0, 0, enabled)) return;
        try { e.rules.saveArmorCheck(enabled); }
        catch (Exception ex) {
            DirtyShoeClient.LOG.warn("Unable to save armorcheck setting", ex);
            throw new IllegalArgumentException("保存配置失败，请检查 config/dirtyshoe.json 写入权限。");
        }
        e.setArmorCheck(enabled);
        e.session.flush();
        tell(enabled ? "§a已开启护甲沾染。" : "§a已关闭护甲沾染。");
    }

    private static void current() {
        DirtyShoeEngine e = engine();
        tell("§a沾染倍率 §d" + SurfaceRules.pct(e.currentMultiplier) + "§7（地面 ×" + SurfaceRules.number(e.ground) + " | 潮湿 +" + SurfaceRules.pct(e.climate.wet) + " | 干燥 -" + SurfaceRules.pct(e.climate.dry) + "）");
        line("§7护甲沾染：" + (e.soil.armorCheck ? "§a开启" : "§e关闭"));
        layer("靴子", e.soil.boots); layer("护腿", e.soil.leggings);
        layer("皮肤外层", e.soil.outer); layer("皮肤内层", e.soil.inner);
        manual("潮湿", e.climate.wetCommand); manual("干燥", e.climate.dryCommand);
    }

    private static void layer(String name, SoilLayer layer) {
        if (layer == null || layer.count(i -> true) == 0) return;
        line("§a" + name + "：面积 §d" + SurfaceRules.pct(layer.coverage(i -> true)) + "§a，浓度 §d" + SurfaceRules.pct(layer.concentration()));
    }

    private static void manual(String name, Climate.Manual m) {
        if (m.level != 0) line("§7手动" + name + " " + m.level + "（" + (m.remaining < 0 ? "永久" : "剩余 " + (long) Math.ceil(m.remaining) + " 秒") + "）");
    }

    private static void menu() {
        tell("§a物理灰尘");
        line("§d/dirtyshoe current §7- 查看当前状态");
        line("§d/dirtyshoe armorcheck <enable|disable> §7- 开关护甲沾染");
        line("§d/dirtyshoe set coverage <0%~100%> §7- 设置污渍面积");
        line("§d/dirtyshoe set concentration <0%~100%> §7- 设置污渍浓度");
        line("§d/dirtyshoe effect <wet|dry> <0~255> <秒数|infinity> §7- 设置潮湿/干燥（0 清除）");
    }

    private static void tell(String message) { line("§6[DirtyShoe] " + message); }
    private static void line(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(legacy(message), false);
    }

    private static ITextComponent legacy(String text) {
        IFormattableTextComponent result = new StringTextComponent("");
        Style style = Style.EMPTY;
        StringBuilder chunk = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                result.append(new StringTextComponent(chunk.toString()).setStyle(style));
                chunk.setLength(0);
                TextFormatting format = TextFormatting.getByCode(text.charAt(++i));
                if (format != null) style = format == TextFormatting.RESET ? Style.EMPTY : style.applyFormat(format);
            } else chunk.append(c);
        }
        return result.append(new StringTextComponent(chunk.toString()).setStyle(style));
    }
}
