package io.github.bingkkni.dirtyshoe.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.OptionalDouble;
import java.util.function.IntPredicate;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

// Fabric 26.x 客户端指令树构建与状态/帮助聊天栏输出器
public final class DirtyCommands {
    private static final IntPredicate ALL_PIXELS = i -> true; // 匹配全腿所有有效像素的复用谓词

    private DirtyCommands() {}

    // 构建完整的 /dirtyshoe Brigadier 指令树
    public static <S> LiteralArgumentBuilder<S> buildCommandTree() {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("dirtyshoe")
            .executes(ctx -> dispatchSimple(DirtyShoeProtocol.Action.HELP));
        LiteralArgumentBuilder<S> setNode = LiteralArgumentBuilder.literal("set");
        LiteralArgumentBuilder<S> effectNode = LiteralArgumentBuilder.literal("effect");

        root.then(LiteralArgumentBuilder.<S>literal("help").executes(ctx -> dispatchSimple(DirtyShoeProtocol.Action.HELP)));
        root.then(LiteralArgumentBuilder.<S>literal("current").executes(ctx -> dispatchSimple(DirtyShoeProtocol.Action.CURRENT)));
        root.then(LiteralArgumentBuilder.<S>literal("armorcheck")
            .then(LiteralArgumentBuilder.<S>literal("disable").executes(ctx -> dispatchArmorCheck(false)))
            .then(LiteralArgumentBuilder.<S>literal("enable").executes(ctx -> dispatchArmorCheck(true))));
        setNode.then(buildSetBranch("coverage", DirtyShoeProtocol.Action.SET_COVERAGE));
        setNode.then(buildSetBranch("concentration", DirtyShoeProtocol.Action.SET_CONCENTRATION));
        root.then(setNode);
        effectNode.then(buildEffectBranch("wet", DirtyShoeProtocol.Action.EFFECT_WET));
        effectNode.then(buildEffectBranch("dry", DirtyShoeProtocol.Action.EFFECT_DRY));
        root.then(effectNode);
        return root;
    }

    // 构建 set 子命令的百分比参数节点与自动补全
    private static <S> LiteralArgumentBuilder<S> buildSetBranch(String literalName, byte actionType) {
        return LiteralArgumentBuilder.<S>literal(literalName).then(
            RequiredArgumentBuilder.<S, String>argument("value", StringArgumentType.greedyString())
                .suggests((ctx, builder) -> {
                    for (String s : CommandInput.Const.PERCENT_SUGGESTIONS) {
                        if (s.startsWith(builder.getRemaining())) builder.suggest(s);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> executeSet(ctx, actionType))
        );
    }

    // 构建 effect 子命令的等级与时长参数节点（支持等级为 0 时省略时长快捷清除）
    private static <S> LiteralArgumentBuilder<S> buildEffectBranch(String literalName, byte actionType) {
        return LiteralArgumentBuilder.<S>literal(literalName).then(
            RequiredArgumentBuilder.<S, Integer>argument("level", IntegerArgumentType.integer(CommandInput.Const.MIN_LEVEL, CommandInput.Const.MAX_LEVEL))
                .suggests((ctx, builder) -> {
                    for (int n : CommandInput.Const.LEVEL_SUGGESTIONS) {
                        if (String.valueOf(n).startsWith(builder.getRemaining())) builder.suggest(n);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> executeEffectClear(ctx, actionType))
                .then(RequiredArgumentBuilder.<S, String>argument("seconds", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        for (String s : CommandInput.Const.DURATION_SUGGESTIONS) {
                            if (s.startsWith(builder.getRemaining())) builder.suggest(s);
                        }
                        return builder.buildFuture();
                    })
                    .executes(ctx -> executeEffect(ctx, actionType)))
        );
    }

    // 解析客户端当前语言的格式化翻译文本
    public static String tr(String key, Object... args) {
        return I18n.get(key, args);
    }

    // 获取活跃模拟引擎实例，未进入世界时抛出语法异常提示玩家
    private static DirtyShoeEngine requireEngine() throws CommandSyntaxException {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine == null) throw error(tr("dirtyshoe.command.not_in_world"));
        return engine;
    }

    // 构造带本地化提示文本的指令语法异常
    private static CommandSyntaxException error(String message) {
        return new SimpleCommandExceptionType(Component.literal(message)).create();
    }

    // 派发无参指令（help / current）到会话层
    private static int dispatchSimple(byte actionType) throws CommandSyntaxException {
        requireEngine().session.command(actionType, 0.0, 0, false);
        return 1;
    }

    // 派发护甲沾灰开关指令到会话层
    private static int dispatchArmorCheck(boolean enabled) throws CommandSyntaxException {
        requireEngine().session.command(DirtyShoeProtocol.Action.ARMOR_CHECK, 0.0, 0, enabled);
        return 1;
    }

    // 校验百分比输入并派发面积或浓度设置指令
    private static int executeSet(CommandContext<?> ctx, byte actionType) throws CommandSyntaxException {
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble parsed = CommandInput.parsePercent(StringArgumentType.getString(ctx, "value"));

        if (parsed.isEmpty()) throw error(tr("dirtyshoe.command.invalid_percent", "0%~100%"));
        engine.session.command(actionType, parsed.getAsDouble(), 0, false);
        return 1;
    }

    // 处理省略时长的 effect 指令，仅允许等级归零快捷清除
    private static int executeEffectClear(CommandContext<?> ctx, byte actionType) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();

        if (level != 0) throw error(tr("dirtyshoe.command.invalid_duration"));
        engine.session.command(actionType, 0.0, 0, false);
        return 1;
    }

    // 校验等级与持续时长并派发手动潮湿或干燥效果指令
    private static int executeEffect(CommandContext<?> ctx, byte actionType) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble duration = CommandInput.parseDuration(StringArgumentType.getString(ctx, "seconds"));

        if (duration.isEmpty()) throw error(tr("dirtyshoe.command.invalid_duration"));
        engine.session.command(actionType, duration.getAsDouble(), level, false);
        return 1;
    }

    // 向聊天栏输出当前综合沾灰倍率、护甲开关、各图层面积/浓度及手动效果状态
    public static void printCurrent(DirtyShoeEngine engine) {
        // 结合当前暴露腿部底色的平均显色系数算出最终有效沾灰倍率
        tell(tr(
            "dirtyshoe.status.multiplier",
            SurfaceRules.pct(engine.currentMultiplier * engine.soil.meanColor(ALL_PIXELS)),
            SurfaceRules.number(engine.ground),
            SurfaceRules.pct(engine.climate.wet),
            SurfaceRules.pct(engine.climate.dry)
        ));
        line(tr("dirtyshoe.status.armor", tr(engine.soil.armorCheck ? "dirtyshoe.status.enabled" : "dirtyshoe.status.disabled")));
        printLayer(tr("dirtyshoe.layer.boots"), engine.soil.boots);
        printLayer(tr("dirtyshoe.layer.leggings"), engine.soil.leggings);
        printLayer(tr("dirtyshoe.layer.outer"), engine.soil.outer);
        printLayer(tr("dirtyshoe.layer.inner"), engine.soil.inner);
        printManual(tr("effect.dirtyshoe.wet"), engine.climate.wetCommand);
        printManual(tr("effect.dirtyshoe.dry"), engine.climate.dryCommand);
    }

    // 打印单个非空有效图层的面积与平均浓度
    private static void printLayer(String name, SoilLayer layer) {
        if (layer == null || layer.count(ALL_PIXELS) == 0) return;
        line(tr("dirtyshoe.status.layer", name, SurfaceRules.pct(layer.coverage(ALL_PIXELS)), SurfaceRules.pct(layer.concentration())));
    }

    // 打印激活中的手动效果等级与剩余时间
    private static void printManual(String name, Climate.Manual manual) {
        String rem;

        if (manual.level == 0) return;
        rem = manual.remaining < 0.0
            ? tr("dirtyshoe.duration.permanent")
            : tr("dirtyshoe.duration.remaining_seconds", (long) Math.ceil(manual.remaining));
        line(tr("dirtyshoe.status.manual", name, manual.level, rem));
    }

    // 打印全部可用子命令的帮助菜单
    public static void printMenu() {
        tell(tr("dirtyshoe.menu.title"));
        line("§d/dirtyshoe current §7- " + tr("dirtyshoe.menu.current"));
        line("§d/dirtyshoe armorcheck <enable|disable> §7- " + tr("dirtyshoe.menu.armorcheck"));
        line("§d/dirtyshoe set coverage <0%~100%> §7- " + tr("dirtyshoe.menu.coverage"));
        line("§d/dirtyshoe set concentration <0%~100%> §7- " + tr("dirtyshoe.menu.concentration"));
        line("§d/dirtyshoe effect <wet|dry> <0~255> " + tr("dirtyshoe.menu.effect_arg") + " §7- " + tr("dirtyshoe.menu.effect"));
    }

    // 输出带模组前缀的聊天栏提示
    public static void tell(String message) {
        line("§6[DirtyShoe] " + message);
    }

    // 向本地玩家聊天栏发送单行富文本系统消息（26.x 使用 sendSystemMessage）
    private static void line(String message) {
        Minecraft mc = Minecraft.getInstance();

        if (mc.player != null) mc.player.sendSystemMessage(legacy(message));
    }

    // 将传统 § 颜色代码字符串解析为原版样式化 Component
    public static Component legacy(String text) {
        char c;
        ChatFormatting format;
        Style style = Style.EMPTY;
        MutableComponent result = Component.empty();
        StringBuilder chunk = new StringBuilder();

        for (int i = 0; i < text.length(); i++) {
            c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                result.append(Component.literal(chunk.toString()).setStyle(style));
                chunk.setLength(0);
                format = ChatFormatting.getByCode(text.charAt(++i));
                if (format != null) style = format == ChatFormatting.RESET ? Style.EMPTY : style.applyFormat(format);
            } else {
                chunk.append(c);
            }
        }
        return result.append(Component.literal(chunk.toString()).setStyle(style));
    }
}
