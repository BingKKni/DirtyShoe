package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import java.util.*;
import java.util.function.IntPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.resources.I18n;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;

public final class DirtyCommands extends CommandBase {
    private static final IntPredicate ALL_PIXELS = i -> true;

    @Override public String getName() { return "dirtyshoe"; }
    @Override public String getUsage(ICommandSender sender) { return "/dirtyshoe"; }
    @Override public int getRequiredPermissionLevel() { return 0; }
    @Override public boolean checkPermission(MinecraftServer server, ICommandSender sender) { return true; }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) { help(sender); return; }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("help")) { help(sender); return; }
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
        help(sender);
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, BlockPos targetPos) {
        if (args.length == 1) return getListOfStringsMatchingLastWord(args, "help", "current", "armorcheck", "set", "effect");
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

    public static String tr(String key, Object... args) { return I18n.format(key, args); }

    private static DirtyShoeEngine engine() throws CommandException {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) throw new CommandException("dirtyshoe.command.not_in_world");
        return engine;
    }

    private static double percent(String input) throws CommandException {
        String number = input.endsWith("%") ? input.substring(0, input.length() - 1) : input;
        try {
            double value = Double.parseDouble(number);
            if (!Double.isFinite(value) || value < 0 || value > 100) throw new NumberFormatException();
            return value / 100.0;
        } catch (NumberFormatException ex) {
            throw new CommandException("dirtyshoe.command.invalid_percent", "0%~100%");
        }
    }

    private static void help(ICommandSender sender) throws CommandException {
        DirtyShoeEngine e = engine();
        if (e.session.request(DirtyShoeProtocol.ACTION_HELP, 0, 0, false)) return;
        printMenu(sender);
    }

    private static void set(ICommandSender sender, String kind, String rawValue) throws CommandException {
        DirtyShoeEngine e = engine();
        double value = percent(rawValue);
        byte action = kind.equals("coverage") ? DirtyShoeProtocol.ACTION_SET_COVERAGE : DirtyShoeProtocol.ACTION_SET_CONCENTRATION;
        if (e.session.request(action, value, 0, false)) return;
        if (kind.equals("coverage")) e.soil.setCoverage(value);
        else if (!e.soil.setConcentration(value)) { tell(sender, tr("dirtyshoe.command.no_stain")); return; }
        e.textures.prepare(e.soil, e.equipment);
        e.session.flush();
        tell(sender, tr(kind.equals("coverage") ? "dirtyshoe.command.set_coverage" : "dirtyshoe.command.set_concentration", SurfaceRules.pct(value)));
    }

    private static void effect(ICommandSender sender, String kind, String levelRaw, String duration) throws CommandException {
        DirtyShoeEngine e = engine();
        int level;
        try {
            level = Integer.parseInt(levelRaw);
            if (level < 0 || level > 255) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            throw new CommandException("dirtyshoe.command.invalid_level");
        }
        double seconds;
        try {
            seconds = duration.equals("infinity") ? -1 : Long.parseLong(duration);
            if (seconds != -1 && seconds < 1) throw new NumberFormatException();
            if (seconds == -1 && !duration.equals("infinity")) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            throw new CommandException("dirtyshoe.command.invalid_duration");
        }
        boolean wet = kind.equals("wet");
        if (e.session.request(wet ? DirtyShoeProtocol.ACTION_EFFECT_WET : DirtyShoeProtocol.ACTION_EFFECT_DRY, seconds, level, false)) return;
        (wet ? e.climate.wetCommand : e.climate.dryCommand).set(level, seconds);
        e.climate.refresh();
        e.session.flush();
        tell(sender, formatEffectMessage(wet, level, seconds));
    }

    public static String formatEffectMessage(boolean wet, int level, double seconds) {
        String name = tr(wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
        if (level == 0) return tr("dirtyshoe.command.effect_cleared", name);
        String dur = seconds < 0
            ? tr("dirtyshoe.duration.permanent")
            : tr("dirtyshoe.duration.seconds", Long.toString(Math.round(seconds)));
        return tr("dirtyshoe.command.effect_set", name, Integer.valueOf(level), dur);
    }

    private static void armorCheck(ICommandSender sender, boolean enabled) throws CommandException {
        DirtyShoeEngine e = engine();
        if (e.session.request(DirtyShoeProtocol.ACTION_ARMOR_CHECK, 0, 0, enabled)) return;
        try {
            e.rules.saveArmorCheck(DirtyShoeClient.configDir(), enabled);
        } catch (Exception ex) {
            DirtyShoeClient.LOG.warn("Unable to save armorcheck setting", ex);
            throw new CommandException("dirtyshoe.command.save_failed");
        }
        e.setArmorCheck(enabled);
        e.session.flush();
        tell(sender, tr(enabled ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled"));
    }

    private static void current(ICommandSender sender) throws CommandException {
        DirtyShoeEngine e = engine();
        if (e.session.request(DirtyShoeProtocol.ACTION_CURRENT, 0, 0, false)) return;
        printCurrent(sender, e);
    }

    public static void printCurrent(DirtyShoeEngine e) {
        EntityPlayerSP player = Minecraft.getMinecraft().player;
        if (player != null && e != null) printCurrent(player, e);
    }

    public static void printCurrent(ICommandSender sender, DirtyShoeEngine e) {
        double effectiveMultiplier = e.currentMultiplier * e.soil.meanColor();
        tell(sender, tr("dirtyshoe.status.multiplier", SurfaceRules.pct(effectiveMultiplier), SurfaceRules.number(e.ground), SurfaceRules.pct(e.climate.wet), SurfaceRules.pct(e.climate.dry)));
        line(sender, tr("dirtyshoe.status.armor", tr(e.soil.armorCheck ? "dirtyshoe.status.enabled" : "dirtyshoe.status.disabled")));
        layer(sender, tr("dirtyshoe.layer.boots"), e.soil.boots);
        layer(sender, tr("dirtyshoe.layer.leggings"), e.soil.leggings);
        layer(sender, tr("dirtyshoe.layer.outer"), e.soil.outer);
        layer(sender, tr("dirtyshoe.layer.inner"), e.soil.inner);
        manual(sender, tr("effect.dirtyshoe.wet"), e.climate.wetCommand);
        manual(sender, tr("effect.dirtyshoe.dry"), e.climate.dryCommand);
    }

    private static void layer(ICommandSender sender, String name, SoilLayer layer) {
        if (layer == null || layer.count(ALL_PIXELS) == 0) return;
        line(sender, tr("dirtyshoe.status.layer", name, SurfaceRules.pct(layer.coverage(ALL_PIXELS)), SurfaceRules.pct(layer.concentration())));
    }

    private static void manual(ICommandSender sender, String name, Climate.Manual m) {
        if (m.level != 0) {
            String rem = m.remaining < 0 ? tr("dirtyshoe.duration.permanent") : tr("dirtyshoe.duration.remaining_seconds", Long.valueOf((long) Math.ceil(m.remaining)));
            line(sender, tr("dirtyshoe.status.manual", name, Integer.valueOf(m.level), rem));
        }
    }

    public static void printMenu() {
        EntityPlayerSP player = Minecraft.getMinecraft().player;
        if (player != null) printMenu(player);
    }

    public static void printMenu(ICommandSender sender) {
        tell(sender, tr("dirtyshoe.menu.title"));
        line(sender, "§d/dirtyshoe current §7- " + tr("dirtyshoe.menu.current"));
        line(sender, "§d/dirtyshoe armorcheck <enable|disable> §7- " + tr("dirtyshoe.menu.armorcheck"));
        line(sender, "§d/dirtyshoe set coverage <0%~100%> §7- " + tr("dirtyshoe.menu.coverage"));
        line(sender, "§d/dirtyshoe set concentration <0%~100%> §7- " + tr("dirtyshoe.menu.concentration"));
        line(sender, "§d/dirtyshoe effect <wet|dry> <0~255> " + tr("dirtyshoe.menu.effect_arg") + " §7- " + tr("dirtyshoe.menu.effect"));
    }

    private static void tell(ICommandSender sender, String message) { line(sender, "§6[DirtyShoe] " + message); }
    private static void line(ICommandSender sender, String message) { sender.sendMessage(new TextComponentString(message)); }
}
