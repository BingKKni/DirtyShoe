package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import io.github.bingkkni.dirtyshoe.core.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import java.util.*;

public final class DirtyCommands extends CommandBase {
    @Override public String getName() { return "dirtyshoe"; }
    @Override public String getUsage(ICommandSender sender) { return "/dirtyshoe"; }
    @Override public int getRequiredPermissionLevel() { return 0; }
    @Override public boolean checkPermission(MinecraftServer server, ICommandSender sender) { return true; }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) { menu(sender); return; }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("current")) { current(sender); return; }
        if (sub.equals("armorcheck") && args.length >= 2) {
            String mode = args[1].toLowerCase(Locale.ROOT);
            if (mode.equals("enable")) { armorCheck(sender, true); return; }
            if (mode.equals("disable")) { armorCheck(sender, false); return; }
        }
        if (sub.equals("set") && args.length >= 3) {
            String kind = args[1].toLowerCase(Locale.ROOT);
            if (kind.equals("coverage") || kind.equals("concentration")) {
                set(sender, kind, args[2]);
                return;
            }
        }
        if (sub.equals("effect") && args.length >= 4) {
            String kind = args[1].toLowerCase(Locale.ROOT);
            if (kind.equals("wet") || kind.equals("dry")) {
                effect(sender, kind, args[2], args[3]);
                return;
            }
        }
        menu(sender);
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, BlockPos targetPos) {
        if (args.length == 1) return getListOfStringsMatchingLastWord(args, "current", "armorcheck", "set", "effect");
        if (args.length == 2) {
            if ("armorcheck".equalsIgnoreCase(args[0])) return getListOfStringsMatchingLastWord(args, "enable", "disable");
            if ("set".equalsIgnoreCase(args[0])) return getListOfStringsMatchingLastWord(args, "coverage", "concentration");
            if ("effect".equalsIgnoreCase(args[0])) return getListOfStringsMatchingLastWord(args, "wet", "dry");
        }
        if (args.length == 3) {
            if ("set".equalsIgnoreCase(args[0])) return getListOfStringsMatchingLastWord(args, "0%", "25%", "50%", "75%", "100%");
            if ("effect".equalsIgnoreCase(args[0])) return getListOfStringsMatchingLastWord(args, "0", "1", "2", "3", "4", "5", "255");
        }
        if (args.length == 4 && "effect".equalsIgnoreCase(args[0])) {
            return getListOfStringsMatchingLastWord(args, "30", "60", "300", "infinity");
        }
        return Collections.emptyList();
    }

    private static DirtyShoeEngine engine() throws CommandException {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) throw new CommandException("请先进入世界。");
        return engine;
    }

    private static double percent(String input) throws CommandException {
        String number = input.endsWith("%") ? input.substring(0, input.length() - 1) : input;
        try {
            double value = Double.parseDouble(number);
            if (!Double.isFinite(value) || value < 0 || value > 100) throw new NumberFormatException();
            return value / 100.0;
        } catch (NumberFormatException ex) { throw new CommandException("请输入 0%～100% 的数值。"); }
    }

    private static void set(ICommandSender sender, String kind, String rawValue) throws CommandException {
        DirtyShoeEngine e = engine();
        double value = percent(rawValue);
        if (e.session.request(kind.equals("coverage") ? (byte) 1 : (byte) 2, value, 0, false)) return;
        if (kind.equals("coverage")) e.soil.setCoverage(value);
        else if (!e.soil.setConcentration(value)) { tell(sender, "§e当前没有污渍，请先设置面积。"); return; }
        e.textures.prepare(e.soil, e.equipment);
        e.session.flush();
        tell(sender, "§a污渍" + (kind.equals("coverage") ? "面积" : "浓度") + "已设为 §d" + SurfaceRules.pct(value) + "§a。");
    }

    private static void effect(ICommandSender sender, String kind, String levelRaw, String duration) throws CommandException {
        DirtyShoeEngine e = engine();
        int level;
        try {
            level = Integer.parseInt(levelRaw);
            if (level < 0 || level > 255) throw new NumberFormatException();
        } catch (NumberFormatException ex) { throw new CommandException("等级需为 0～255 的整数。"); }
        double seconds;
        try {
            seconds = duration.equals("infinity") ? -1 : Long.parseLong(duration);
            if (seconds != -1 && seconds < 1) throw new NumberFormatException();
            if (seconds == -1 && !duration.equals("infinity")) throw new NumberFormatException();
        } catch (NumberFormatException ex) { throw new CommandException("时长需为正整数（秒）或 infinity。"); }
        if (e.session.request(kind.equals("wet") ? (byte) 3 : (byte) 4, seconds, level, false)) return;
        (kind.equals("wet") ? e.climate.wetCommand : e.climate.dryCommand).set(level, seconds);
        e.climate.refresh();
        e.session.flush();
        String name = kind.equals("wet") ? "潮湿" : "干燥";
        if (level == 0) tell(sender, "§a已清除手动" + name + "效果。");
        else tell(sender, "§a已设置 §d" + name + " " + level + "§a（" + (seconds == -1 ? "永久" : duration + " 秒") + "）。");
    }

    private static void armorCheck(ICommandSender sender, boolean enabled) throws CommandException {
        DirtyShoeEngine e = engine();
        if (e.session.request((byte) 5, 0, 0, enabled)) return;
        try { e.rules.saveArmorCheck(DirtyShoeClient.configDir(), enabled); }
        catch (Exception ex) {
            DirtyShoeClient.LOG.warn("Unable to save armorcheck setting", ex);
            throw new CommandException("保存配置失败，请检查 config/dirtyshoe.json 写入权限。");
        }
        e.setArmorCheck(enabled);
        e.session.flush();
        tell(sender, enabled ? "§a已开启护甲沾染。" : "§a已关闭护甲沾染。");
    }

    private static void current(ICommandSender sender) throws CommandException {
        DirtyShoeEngine e = engine();
        tell(sender, "§a沾染倍率 §d" + SurfaceRules.pct(e.currentMultiplier) + "§7（地面 ×" + SurfaceRules.number(e.ground) + " | 潮湿 +" + SurfaceRules.pct(e.climate.wet) + " | 干燥 -" + SurfaceRules.pct(e.climate.dry) + "）");
        line(sender, "§7护甲沾染：" + (e.soil.armorCheck ? "§a开启" : "§e关闭"));
        layer(sender, "靴子", e.soil.boots); layer(sender, "护腿", e.soil.leggings);
        layer(sender, "皮肤外层", e.soil.outer); layer(sender, "皮肤内层", e.soil.inner);
        manual(sender, "潮湿", e.climate.wetCommand); manual(sender, "干燥", e.climate.dryCommand);
    }

    private static void layer(ICommandSender sender, String name, SoilLayer layer) {
        if (layer == null || layer.count(i -> true) == 0) return;
        line(sender, "§a" + name + "：面积 §d" + SurfaceRules.pct(layer.coverage(i -> true)) + "§a，浓度 §d" + SurfaceRules.pct(layer.concentration()));
    }

    private static void manual(ICommandSender sender, String name, Climate.Manual m) {
        if (m.level != 0) line(sender, "§7手动" + name + " " + m.level + "（" + (m.remaining < 0 ? "永久" : "剩余 " + (long) Math.ceil(m.remaining) + " 秒") + "）");
    }

    private static void menu(ICommandSender sender) {
        tell(sender, "§a物理灰尘");
        line(sender, "§d/dirtyshoe current §7- 查看当前状态");
        line(sender, "§d/dirtyshoe armorcheck <enable|disable> §7- 开关护甲沾染");
        line(sender, "§d/dirtyshoe set coverage <0%~100%> §7- 设置污渍面积");
        line(sender, "§d/dirtyshoe set concentration <0%~100%> §7- 设置污渍浓度");
        line(sender, "§d/dirtyshoe effect <wet|dry> <0~255> <秒数|infinity> §7- 设置潮湿/干燥（0 清除）");
    }

    private static void tell(ICommandSender sender, String message) { line(sender, "§6[DirtyShoe] " + message); }
    private static void line(ICommandSender sender, String message) { sender.sendMessage(new TextComponentString(message)); }
}
