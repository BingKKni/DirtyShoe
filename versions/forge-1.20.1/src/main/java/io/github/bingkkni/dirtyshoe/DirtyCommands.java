package io.github.bingkkni.dirtyshoe;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.github.bingkkni.dirtyshoe.core.Climate;
import io.github.bingkkni.dirtyshoe.core.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import java.util.function.IntPredicate;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;
import static net.minecraft.commands.Commands.*;

public final class DirtyCommands {
    private static final IntPredicate ALL_PIXELS = i -> true;

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = literal("dirtyshoe").executes(DirtyCommands::menu);
        root.then(literal("help").executes(DirtyCommands::menu));
        root.then(literal("current").executes(DirtyCommands::current));
        root.then(literal("armorcheck")
            .then(literal("disable").executes(ctx -> armorCheck(ctx, false)))
            .then(literal("enable").executes(ctx -> armorCheck(ctx, true))));
        var set = literal("set");
        for (String kind : new String[]{"coverage", "concentration"}) {
            set.then(literal(kind).then(argument("value", StringArgumentType.greedyString()).suggests((ctx, b) -> {
                for (String s : new String[]{"0%", "25%", "50%", "75%", "100%"}) {
                    if (s.startsWith(b.getRemaining())) b.suggest(s);
                }
                return b.buildFuture();
            }).executes(ctx -> set(ctx, kind))));
        }
        root.then(set);
        var effect = literal("effect");
        for (String kind : new String[]{"wet", "dry"}) {
            effect.then(literal(kind).then(argument("level", IntegerArgumentType.integer(0, 255))
                .suggests((ctx, b) -> {
                    for (int n : new int[]{0, 1, 2, 3, 4, 5, 255}) {
                        if (String.valueOf(n).startsWith(b.getRemaining())) b.suggest(n);
                    }
                    return b.buildFuture();
                })
                .executes(ctx -> effectClearOnly(ctx, kind))
                .then(argument("seconds", StringArgumentType.word()).suggests((ctx, b) -> {
                    for (String s : new String[]{"30", "60", "300", "infinity"}) {
                        if (s.startsWith(b.getRemaining())) b.suggest(s);
                    }
                    return b.buildFuture();
                }).executes(ctx -> effect(ctx, kind)))));
        }
        root.then(effect);
        dispatcher.register(root);
    }

    public static String tr(String key, Object... args) { return I18n.get(key, args); }

    private static DirtyShoeEngine engine() throws CommandSyntaxException {
        var engine = DirtyShoeClient.engine();
        if (engine == null) throw error(tr("dirtyshoe.command.not_in_world"));
        return engine;
    }

    private static CommandSyntaxException error(String message) {
        return new SimpleCommandExceptionType(Component.literal(message)).create();
    }

    private static double percent(String input) throws CommandSyntaxException {
        String number = input.endsWith("%") ? input.substring(0, input.length() - 1) : input;
        try {
            double value = Double.parseDouble(number);
            if (!Double.isFinite(value) || value < 0 || value > 100) throw new NumberFormatException();
            return value / 100;
        } catch (NumberFormatException ex) {
            throw error(tr("dirtyshoe.command.invalid_percent", "0%~100%"));
        }
    }

    private static int set(CommandContext<CommandSourceStack> ctx, String kind) throws CommandSyntaxException {
        var e = engine();
        double value = percent(StringArgumentType.getString(ctx, "value"));
        e.session.command(kind.equals("coverage") ? ACTION_SET_COVERAGE : ACTION_SET_CONCENTRATION, value, 0, false);
        return 1;
    }

    private static int effectClearOnly(CommandContext<CommandSourceStack> ctx, String kind) throws CommandSyntaxException {
        var e = engine();
        int level = IntegerArgumentType.getInteger(ctx, "level");
        if (level != 0) throw error(tr("dirtyshoe.command.invalid_duration"));
        e.session.command(kind.equals("wet") ? ACTION_EFFECT_WET : ACTION_EFFECT_DRY, 0, 0, false);
        return 1;
    }

    private static int effect(CommandContext<CommandSourceStack> ctx, String kind) throws CommandSyntaxException {
        var e = engine();
        int level = IntegerArgumentType.getInteger(ctx, "level");
        String duration = StringArgumentType.getString(ctx, "seconds");
        double seconds;
        try {
            seconds = duration.equals("infinity") ? -1 : Long.parseLong(duration);
            if (seconds != -1 && seconds < 1) throw new NumberFormatException();
            if (seconds == -1 && !duration.equals("infinity")) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            throw error(tr("dirtyshoe.command.invalid_duration"));
        }
        e.session.command(kind.equals("wet") ? ACTION_EFFECT_WET : ACTION_EFFECT_DRY, seconds, level, false);
        return 1;
    }

    private static int armorCheck(CommandContext<CommandSourceStack> ctx, boolean enabled) throws CommandSyntaxException {
        var e = engine();
        e.session.command(ACTION_ARMOR_CHECK, 0, 0, enabled);
        return 1;
    }

    private static int current(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        var e = engine();
        e.session.command(ACTION_CURRENT, 0, 0, false);
        return 1;
    }

    private static int menu(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        var e = engine();
        e.session.command(ACTION_HELP, 0, 0, false);
        return 1;
    }

    public static void showCurrent(DirtyShoeEngine e) {
        double effectiveMultiplier = e.currentMultiplier * e.soil.meanColor();
        tell(tr("dirtyshoe.status.multiplier", pct(effectiveMultiplier), number(e.ground), pct(e.climate.wet), pct(e.climate.dry)));
        line(tr("dirtyshoe.status.armor", tr(e.soil.armorCheck ? "dirtyshoe.status.enabled" : "dirtyshoe.status.disabled")));
        layer(tr("dirtyshoe.layer.boots"), e.soil.boots);
        layer(tr("dirtyshoe.layer.leggings"), e.soil.leggings);
        layer(tr("dirtyshoe.layer.outer"), e.soil.outer);
        layer(tr("dirtyshoe.layer.inner"), e.soil.inner);
        manual(tr("effect.dirtyshoe.wet"), e.climate.wetCommand);
        manual(tr("effect.dirtyshoe.dry"), e.climate.dryCommand);
    }

    private static void layer(String name, SoilLayer layer) {
        if (layer == null || layer.count(ALL_PIXELS) == 0) return;
        line(tr("dirtyshoe.status.layer", name, pct(layer.coverage(ALL_PIXELS)), pct(layer.concentration())));
    }

    private static void manual(String name, Climate.Manual m) {
        if (m.level != 0) {
            String rem = m.remaining < 0
                ? tr("dirtyshoe.duration.permanent")
                : tr("dirtyshoe.duration.remaining_seconds", (long) Math.ceil(m.remaining));
            line(tr("dirtyshoe.status.manual", name, m.level, rem));
        }
    }

    public static void showMenu() {
        tell(tr("dirtyshoe.menu.title"));
        line("§d/dirtyshoe current §7- " + tr("dirtyshoe.menu.current"));
        line("§d/dirtyshoe armorcheck <enable|disable> §7- " + tr("dirtyshoe.menu.armorcheck"));
        line("§d/dirtyshoe set coverage <0%~100%> §7- " + tr("dirtyshoe.menu.coverage"));
        line("§d/dirtyshoe set concentration <0%~100%> §7- " + tr("dirtyshoe.menu.concentration"));
        line("§d/dirtyshoe effect <wet|dry> <0~255> " + tr("dirtyshoe.menu.effect_arg") + " §7- " + tr("dirtyshoe.menu.effect"));
    }

    public static String number(double value) { return SurfaceRules.number(value); }
    public static String pct(double value) { return SurfaceRules.pct(value); }

    private static void tell(String message) { line("§6[DirtyShoe] " + message); }
    private static void line(String message) {
        var mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(legacy(message), false);
    }

    public static Component legacy(String text) {
        MutableComponent result = Component.empty();
        Style style = Style.EMPTY;
        StringBuilder chunk = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                result.append(Component.literal(chunk.toString()).setStyle(style));
                chunk.setLength(0);
                ChatFormatting format = ChatFormatting.getByCode(text.charAt(++i));
                if (format != null) style = format == ChatFormatting.RESET ? Style.EMPTY : style.applyFormat(format);
            } else {
                chunk.append(c);
            }
        }
        return result.append(Component.literal(chunk.toString()).setStyle(style));
    }
}
