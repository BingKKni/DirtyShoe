package io.github.bingkkni.dirtyshoe;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.github.bingkkni.dirtyshoe.core.Climate;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;
import io.github.bingkkni.dirtyshoe.core.SoilLayer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import java.util.Locale;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.*;

public final class DirtyCommands {
    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> {
            var root = literal("dirtyshoe").executes(DirtyCommands::menu);
            root.then(literal("current").executes(DirtyCommands::current));
            root.then(literal("armorcheck")
                .then(literal("disable").executes(ctx -> armorCheck(ctx, false)))
                .then(literal("enable").executes(ctx -> armorCheck(ctx, true))));
            var set = literal("set");
            for (String kind : new String[]{"coverage", "concentration"}) {
                set.then(literal(kind).then(argument("value", StringArgumentType.greedyString()).suggests((ctx, b) -> {
                    for (String s : new String[]{"0%", "25%", "50%", "75%", "100%"}) if (s.startsWith(b.getRemaining())) b.suggest(s);
                    return b.buildFuture();
                }).executes(ctx -> set(ctx, kind))));
            }
            root.then(set);
            var effect = literal("effect");
            for (String kind : new String[]{"wet", "dry"}) {
                effect.then(literal(kind).then(argument("level", IntegerArgumentType.integer(0, 255))
                    .suggests((ctx, b) -> { for (int n : new int[]{0, 1, 2, 3, 4, 5, 255}) if (String.valueOf(n).startsWith(b.getRemaining())) b.suggest(n); return b.buildFuture(); })
                    .then(argument("seconds", StringArgumentType.word()).suggests((ctx, b) -> {
                        for (String s : new String[]{"30", "60", "300", "infinity"}) if (s.startsWith(b.getRemaining())) b.suggest(s);
                        return b.buildFuture();
                    }).executes(ctx -> effect(ctx, kind)))));
            }
            root.then(effect); dispatcher.register(root);
        });
    }
    private static DirtyShoeEngine engine() throws CommandSyntaxException {
        var engine = DirtyShoeClient.engine();
        if (engine == null) throw error("请先进入世界。");
        return engine;
    }
    private static CommandSyntaxException error(String message) { return new SimpleCommandExceptionType(Component.literal(message)).create(); }
    private static double percent(String input) throws CommandSyntaxException {
        String number = input.endsWith("%") ? input.substring(0, input.length() - 1) : input;
        try {
            double value = Double.parseDouble(number);
            if (!Double.isFinite(value) || value < 0 || value > 100) throw new NumberFormatException();
            return value / 100;
        } catch (NumberFormatException ex) { throw error("请输入 0%～100% 的数值。"); }
    }
    private static int set(CommandContext<FabricClientCommandSource> ctx, String kind) throws CommandSyntaxException {
        var e = engine(); double value = percent(StringArgumentType.getString(ctx, "value"));
        e.session.command(kind.equals("coverage") ? ACTION_SET_COVERAGE : ACTION_SET_CONCENTRATION, value, 0, false);
        return 1;
    }
    private static int effect(CommandContext<FabricClientCommandSource> ctx, String kind) throws CommandSyntaxException {
        var e = engine(); int level = IntegerArgumentType.getInteger(ctx, "level");
        String duration = StringArgumentType.getString(ctx, "seconds"); double seconds;
        try { seconds = duration.equals("infinity") ? -1 : Long.parseLong(duration); if (seconds != -1 && seconds < 1) throw new NumberFormatException(); if (seconds == -1 && !duration.equals("infinity")) throw new NumberFormatException(); }
        catch (NumberFormatException ex) { throw error("时长需为正整数（秒）或 infinity。"); }
        e.session.command(kind.equals("wet") ? ACTION_EFFECT_WET : ACTION_EFFECT_DRY, seconds, level, false);
        return 1;
    }
    private static int armorCheck(CommandContext<FabricClientCommandSource> ctx, boolean enabled) throws CommandSyntaxException {
        var e = engine();
        e.session.command(ACTION_ARMOR_CHECK, 0, 0, enabled);
        return 1;
    }
    private static int current(CommandContext<FabricClientCommandSource> ctx) throws CommandSyntaxException {
        var e = engine();
        tell(ctx, "§a沾染倍率 §d" + pct(e.currentMultiplier) + "§7（地面 ×" + number(e.ground) + " | 潮湿 +" + pct(e.climate.wet) + " | 干燥 -" + pct(e.climate.dry) + "）");
        line(ctx, "§7护甲沾染：" + (e.soil.armorCheck ? "§a开启" : "§e关闭"));
        layer(ctx, "靴子", e.soil.boots); layer(ctx, "护腿", e.soil.leggings);
        layer(ctx, "皮肤外层", e.soil.outer); layer(ctx, "皮肤内层", e.soil.inner);
        manual(ctx, "潮湿", e.climate.wetCommand); manual(ctx, "干燥", e.climate.dryCommand);
        return 1;
    }
    private static void layer(CommandContext<FabricClientCommandSource> ctx, String name, SoilLayer layer) {
        if (layer == null || layer.count(i -> true) == 0) return;
        line(ctx, "§a" + name + "：面积 §d" + pct(layer.coverage(i -> true)) + "§a，浓度 §d" + pct(layer.concentration()));
    }
    private static void manual(CommandContext<FabricClientCommandSource> ctx, String name, Climate.Manual m) {
        if (m.level != 0) line(ctx, "§7手动" + name + " " + m.level + "（" + (m.remaining < 0 ? "永久" : "剩余 " + (long) Math.ceil(m.remaining) + " 秒") + "）");
    }
    private static int menu(CommandContext<FabricClientCommandSource> ctx) {
        tell(ctx, "§a物理灰尘");
        line(ctx, "§d/dirtyshoe current §7- 查看当前状态");
        line(ctx, "§d/dirtyshoe armorcheck <enable|disable> §7- 开关护甲沾染");
        line(ctx, "§d/dirtyshoe set coverage <0%~100%> §7- 设置污渍面积");
        line(ctx, "§d/dirtyshoe set concentration <0%~100%> §7- 设置污渍浓度");
        line(ctx, "§d/dirtyshoe effect <wet|dry> <0~255> <秒数|infinity> §7- 设置潮湿/干燥（0 清除）");
        return 1;
    }
    public static String number(double value) { return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "").replaceAll("\\.$", ""); }
    public static String pct(double value) { return number(value * 100) + "%"; }
    private static void tell(CommandContext<FabricClientCommandSource> ctx, String message) { line(ctx, "§6[DirtyShoe] " + message); }
    private static void line(CommandContext<FabricClientCommandSource> ctx, String message) { ctx.getSource().sendFeedback(legacy(message)); }
    public static Component legacy(String text) {
        MutableComponent result = Component.empty(); Style style = Style.EMPTY; StringBuilder chunk = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                result.append(Component.literal(chunk.toString()).setStyle(style)); chunk.setLength(0);
                ChatFormatting format = ChatFormatting.getByCode(text.charAt(++i));
                if (format != null) style = format == ChatFormatting.RESET ? Style.EMPTY : style.applyFormat(format);
            } else chunk.append(c);
        }
        return result.append(Component.literal(chunk.toString()).setStyle(style));
    }
}
