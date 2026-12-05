package io.github.bingkkni.dirtyshoe;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import io.github.bingkkni.dirtyshoe.core.Climate;
import io.github.bingkkni.dirtyshoe.core.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;
import java.util.Locale;
import java.util.function.IntPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;
import net.minecraft.command.ISuggestionProvider;
import net.minecraft.util.text.IFormattableTextComponent;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.util.text.Style;
import net.minecraft.util.text.TextFormatting;

public final class DirtyCommands {
    private static final IntPredicate ALL_PIXELS = new IntPredicate() {
        @Override public boolean test(int i) { return true; }
    };
    private static final String[] PERCENT_SUGGESTIONS = {"0%", "25%", "50%", "75%", "100%"};
    private static final int[] LEVEL_SUGGESTIONS = {0, 1, 2, 3, 4, 5, 255};
    private static final String[] DURATION_SUGGESTIONS = {"30", "60", "300", "infinity"};

    private DirtyCommands() {}

    public static void registerSuggestions(CommandDispatcher<ISuggestionProvider> dispatcher) {
        if (dispatcher == null || dispatcher.getRoot().getChild("dirtyshoe") != null) return;
        LiteralArgumentBuilder<ISuggestionProvider> root = LiteralArgumentBuilder.<ISuggestionProvider>literal("dirtyshoe")
            .executes(ctx -> 1);
        root.then(LiteralArgumentBuilder.<ISuggestionProvider>literal("help").executes(ctx -> 1));
        root.then(LiteralArgumentBuilder.<ISuggestionProvider>literal("current").executes(ctx -> 1));
        root.then(LiteralArgumentBuilder.<ISuggestionProvider>literal("armorcheck")
            .then(LiteralArgumentBuilder.<ISuggestionProvider>literal("enable").executes(ctx -> 1))
            .then(LiteralArgumentBuilder.<ISuggestionProvider>literal("disable").executes(ctx -> 1)));

        LiteralArgumentBuilder<ISuggestionProvider> setNode = LiteralArgumentBuilder.literal("set");
        for (String kind : new String[]{"coverage", "concentration"}) {
            setNode.then(LiteralArgumentBuilder.<ISuggestionProvider>literal(kind)
                .then(RequiredArgumentBuilder.<ISuggestionProvider, String>argument("value", StringArgumentType.greedyString())
                    .suggests((ctx, b) -> {
                        for (String s : PERCENT_SUGGESTIONS) {
                            if (s.startsWith(b.getRemaining())) b.suggest(s);
                        }
                        return b.buildFuture();
                    })
                    .executes(ctx -> 1)));
        }
        root.then(setNode);

        LiteralArgumentBuilder<ISuggestionProvider> effectNode = LiteralArgumentBuilder.literal("effect");
        for (String kind : new String[]{"wet", "dry"}) {
            effectNode.then(LiteralArgumentBuilder.<ISuggestionProvider>literal(kind)
                .then(RequiredArgumentBuilder.<ISuggestionProvider, Integer>argument("level", IntegerArgumentType.integer(0, 255))
                    .suggests((ctx, b) -> {
                        for (int n : LEVEL_SUGGESTIONS) {
                            if (String.valueOf(n).startsWith(b.getRemaining())) b.suggest(n);
                        }
                        return b.buildFuture();
                    })
                    .then(RequiredArgumentBuilder.<ISuggestionProvider, String>argument("seconds", StringArgumentType.word())
                        .suggests((ctx, b) -> {
                            for (String s : DURATION_SUGGESTIONS) {
                                if (s.startsWith(b.getRemaining())) b.suggest(s);
                            }
                            return b.buildFuture();
                        })
                        .executes(ctx -> 1))));
        }
        root.then(effectNode);

        try {
            dispatcher.register(root);
        } catch (RuntimeException ignored) {
        }
    }

    public static boolean tryExecute(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (!trimmed.equals("/dirtyshoe") && !trimmed.startsWith("/dirtyshoe ")) return false;
        String[] args = trimmed.split("\\s+");
        try {
            if (args.length == 1) { help(); return true; }
            String sub = args[1].toLowerCase(Locale.ROOT);
            if (sub.equals("help") && args.length == 2) { help(); return true; }
            if (sub.equals("current") && args.length == 2) { current(); return true; }
            if (sub.equals("armorcheck") && args.length == 3) {
                String mode = args[2].toLowerCase(Locale.ROOT);
                if (mode.equals("enable")) { armorCheck(true); return true; }
                if (mode.equals("disable")) { armorCheck(false); return true; }
            }
            if (sub.equals("set") && args.length == 4) {
                String kind = args[2].toLowerCase(Locale.ROOT);
                if (kind.equals("coverage") || kind.equals("concentration")) {
                    set(kind, args[3]);
                    return true;
                }
            }
            if (sub.equals("effect") && args.length == 5) {
                String kind = args[2].toLowerCase(Locale.ROOT);
                if (kind.equals("wet") || kind.equals("dry")) {
                    effect(kind, args[3], args[4]);
                    return true;
                }
            }
            help();
        } catch (IllegalArgumentException ex) {
            tell("§c" + ex.getMessage());
        }
        return true;
    }

    public static String tr(String key, Object... args) { return I18n.get(key, args); }

    private static DirtyShoeEngine engine() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) throw new IllegalArgumentException(tr("dirtyshoe.command.not_in_world"));
        DirtyShoeEngine engine = DirtyShoeClient.ensureEngine();
        return engine;
    }

    private static double percent(String input) {
        String number = input.endsWith("%") ? input.substring(0, input.length() - 1) : input;
        try {
            double value = Double.parseDouble(number);
            if (!Double.isFinite(value) || value < 0 || value > 100) throw new NumberFormatException();
            return value / 100.0;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(tr("dirtyshoe.command.invalid_percent", "0%~100%"));
        }
    }

    private static void help() {
        DirtyShoeEngine e = engine();
        if (e.session.request(ACTION_HELP, 0, 0, false)) return;
        printMenu();
    }

    private static void current() {
        DirtyShoeEngine e = engine();
        if (e.session.request(ACTION_CURRENT, 0, 0, false)) return;
        printCurrent(e);
    }

    private static void set(String kind, String rawValue) {
        DirtyShoeEngine e = engine();
        double value = percent(rawValue);
        byte action = kind.equals("coverage") ? ACTION_SET_COVERAGE : ACTION_SET_CONCENTRATION;
        if (e.session.request(action, value, 0, false)) return;
        if (applySet(e, action, value)) e.session.flush();
    }

    private static void effect(String kind, String levelRaw, String duration) {
        DirtyShoeEngine e = engine();
        int level;
        try {
            level = Integer.parseInt(levelRaw);
            if (level < 0 || level > 255) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(tr("dirtyshoe.command.invalid_level"));
        }
        double seconds;
        try {
            seconds = duration.equals("infinity") ? -1 : Long.parseLong(duration);
            if (seconds != -1 && seconds < 1) throw new NumberFormatException();
            if (seconds == -1 && !duration.equals("infinity")) throw new NumberFormatException();
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(tr("dirtyshoe.command.invalid_duration"));
        }
        byte action = kind.equals("wet") ? ACTION_EFFECT_WET : ACTION_EFFECT_DRY;
        if (e.session.request(action, seconds, level, false)) return;
        applyEffect(e, action, level, seconds);
        e.session.flush();
    }

    private static void armorCheck(boolean enabled) {
        DirtyShoeEngine e = engine();
        if (e.session.request(ACTION_ARMOR_CHECK, 0, 0, enabled)) return;
        applyArmorCheck(e, enabled);
        e.session.flush();
    }

    public static boolean applySet(DirtyShoeEngine e, byte actionType, double value) {
        e.textures.prepare(e.soil, e.equipment, false);
        if (actionType == ACTION_SET_COVERAGE) {
            e.soil.setCoverage(value);
            e.textures.prepare(e.soil, e.equipment);
            tell(tr("dirtyshoe.command.set_coverage", SurfaceRules.pct(value)));
            return true;
        }
        if (!e.soil.setConcentration(value)) {
            tell(tr("dirtyshoe.command.no_stain"));
            return false;
        }
        e.textures.prepare(e.soil, e.equipment);
        tell(tr("dirtyshoe.command.set_concentration", SurfaceRules.pct(value)));
        return true;
    }

    public static void applyEffect(DirtyShoeEngine e, byte actionType, int level, double seconds) {
        boolean wet = actionType == ACTION_EFFECT_WET;
        (wet ? e.climate.wetCommand : e.climate.dryCommand).set(level, seconds);
        e.climate.refresh();
        String name = tr(wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
        if (level == 0) {
            tell(tr("dirtyshoe.command.effect_cleared", name));
        } else {
            String dur = seconds < 0
                ? tr("dirtyshoe.duration.permanent")
                : tr("dirtyshoe.duration.seconds", String.valueOf(Math.round(seconds)));
            tell(tr("dirtyshoe.command.effect_set", name, level, dur));
        }
    }

    public static void applyArmorCheck(DirtyShoeEngine e, boolean enabled) {
        e.setArmorCheck(enabled);
        boolean saved = true;
        try {
            e.rules.saveArmorCheck(DirtyShoeClient.configDir(), enabled);
        } catch (Exception ex) {
            saved = false;
            DirtyShoeClient.LOG.warn("Unable to save armorcheck setting", ex);
            tell(tr("dirtyshoe.command.save_failed"));
        }
        e.textures.prepare(e.soil, e.equipment);
        if (saved) {
            tell(tr(enabled ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled"));
        }
    }

    public static void printCurrent(DirtyShoeEngine e) {
        e.textures.prepare(e.soil, e.equipment, false);
        double effectiveMultiplier = e.currentMultiplier * e.soil.meanColor();
        tell(tr("dirtyshoe.status.multiplier", SurfaceRules.pct(effectiveMultiplier), SurfaceRules.number(e.ground), SurfaceRules.pct(e.climate.wet), SurfaceRules.pct(e.climate.dry)));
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
        line(tr("dirtyshoe.status.layer", name, SurfaceRules.pct(layer.coverage(ALL_PIXELS)), SurfaceRules.pct(layer.concentration())));
    }

    private static void manual(String name, Climate.Manual m) {
        if (m.level != 0) {
            String rem = m.remaining < 0 ? tr("dirtyshoe.duration.permanent") : tr("dirtyshoe.duration.remaining_seconds", (long) Math.ceil(m.remaining));
            line(tr("dirtyshoe.status.manual", name, m.level, rem));
        }
    }

    public static void printMenu() {
        tell(tr("dirtyshoe.menu.title"));
        if (I18n.exists("dirtyshoe.menu.help")) {
            line("§d/dirtyshoe help §7- " + tr("dirtyshoe.menu.help"));
        }
        line("§d/dirtyshoe current §7- " + tr("dirtyshoe.menu.current"));
        line("§d/dirtyshoe armorcheck <enable|disable> §7- " + tr("dirtyshoe.menu.armorcheck"));
        line("§d/dirtyshoe set coverage <0%~100%> §7- " + tr("dirtyshoe.menu.coverage"));
        line("§d/dirtyshoe set concentration <0%~100%> §7- " + tr("dirtyshoe.menu.concentration"));
        line("§d/dirtyshoe effect <wet|dry> <0~255> " + tr("dirtyshoe.menu.effect_arg") + " §7- " + tr("dirtyshoe.menu.effect"));
    }

    public static void tell(String message) { line("§6[DirtyShoe] " + message); }
    private static void line(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(legacy(message), false);
    }

    public static ITextComponent legacy(String text) {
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
