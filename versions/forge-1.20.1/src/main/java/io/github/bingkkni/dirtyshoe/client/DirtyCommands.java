package io.github.bingkkni.dirtyshoe.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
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
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

// Forge 1.20.1 客户端指令树构建与聊天栏状态/帮助输出器
public final class DirtyCommands {
    private static final IntPredicate ALL_PIXELS = i -> true; // 匹配全腿所有有效像素的复用谓词

    private DirtyCommands() {}

    // 构建完整的 /dirtyshoe Brigadier 指令树
    public static LiteralArgumentBuilder<CommandSourceStack> buildCommandTree() {
        LiteralArgumentBuilder<CommandSourceStack> root = LiteralArgumentBuilder.<CommandSourceStack>literal("dirtyshoe")
            .executes(ctx -> dispatchSimple(DirtyShoeProtocol.Action.HELP));
        LiteralArgumentBuilder<CommandSourceStack> setNode = LiteralArgumentBuilder.literal("set");
        LiteralArgumentBuilder<CommandSourceStack> effectNode = LiteralArgumentBuilder.literal("effect");

        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("help").executes(ctx -> dispatchSimple(DirtyShoeProtocol.Action.HELP)));
        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("current").executes(ctx -> dispatchSimple(DirtyShoeProtocol.Action.CURRENT)));
        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("armorcheck")
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("disable").executes(ctx -> dispatchArmorCheck(false)))
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("enable").executes(ctx -> dispatchArmorCheck(true))));
        setNode.then(buildSetBranch("coverage", DirtyShoeProtocol.Action.SET_COVERAGE));
        setNode.then(buildSetBranch("concentration", DirtyShoeProtocol.Action.SET_CONCENTRATION));
        root.then(setNode);
        effectNode.then(buildEffectBranch("wet", DirtyShoeProtocol.Action.EFFECT_WET));
        effectNode.then(buildEffectBranch("dry", DirtyShoeProtocol.Action.EFFECT_DRY));
        root.then(effectNode);
        return root;
    }

    // 构建 set 子命令的百分比参数节点与补全提示
    private static LiteralArgumentBuilder<CommandSourceStack> buildSetBranch(String literalName, byte actionType) {
        return LiteralArgumentBuilder.<CommandSourceStack>literal(literalName).then(
            RequiredArgumentBuilder.<CommandSourceStack, String>argument("value", StringArgumentType.greedyString())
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
    private static LiteralArgumentBuilder<CommandSourceStack> buildEffectBranch(String literalName, byte actionType) {
        return LiteralArgumentBuilder.<CommandSourceStack>literal(literalName).then(
            RequiredArgumentBuilder.<CommandSourceStack, Integer>argument("level", IntegerArgumentType.integer(CommandInput.Const.MIN_LEVEL, CommandInput.Const.MAX_LEVEL))
                .suggests((ctx, builder) -> {
                    for (int n : CommandInput.Const.LEVEL_SUGGESTIONS) {
                        if (String.valueOf(n).startsWith(builder.getRemaining())) builder.suggest(n);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> executeEffectClear(ctx, actionType))
                .then(RequiredArgumentBuilder.<CommandSourceStack, String>argument("seconds", StringArgumentType.word())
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

    // 获取活跃模拟引擎实例，未进入世界时抛出指令异常
    private static DirtyShoeEngine requireEngine() throws CommandSyntaxException {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine == null) throw error(tr("dirtyshoe.command.not_in_world"));
        return engine;
    }

    // 构造向玩家直接显示的指令错误异常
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
    private static int executeSet(CommandContext<CommandSourceStack> ctx, byte actionType) throws CommandSyntaxException {
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble parsed = CommandInput.parsePercent(StringArgumentType.getString(ctx, "value"));

        if (parsed.isEmpty()) throw error(tr("dirtyshoe.command.invalid_percent", "0%~100%"));
        engine.session.command(actionType, parsed.getAsDouble(), 0, false);
        return 1;
    }

    // 处理省略时长参数的 effect 指令，仅允许等级归零快捷清除
    private static int executeEffectClear(CommandContext<CommandSourceStack> ctx, byte actionType) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();

        if (level != 0) throw error(tr("dirtyshoe.command.invalid_duration"));
        engine.session.command(actionType, 0.0, 0, false);
        return 1;
    }

    // 校验等级与持续时长并派发手动潮湿或干燥效果指令
    private static int executeEffect(CommandContext<CommandSourceStack> ctx, byte actionType) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble duration = CommandInput.parseDuration(StringArgumentType.getString(ctx, "seconds"));

        if (duration.isEmpty()) throw error(tr("dirtyshoe.command.invalid_duration"));
        engine.session.command(actionType, duration.getAsDouble(), level, false);
        return 1;
    }

    // 向聊天栏输出当前综合沾灰倍率、护甲开关、各图层脏污统计与手动效果倒计时
    public static void showCurrent(DirtyShoeEngine engine) {
        // 综合倍率再乘以当前暴露底色的平均显色系数得到最终有效倍率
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

    // 输出单个非空有效图层的覆盖面积与平均浓度
    private static void printLayer(String name, SoilLayer layer) {
        if (layer == null || layer.count(ALL_PIXELS) == 0) return;
        line(tr("dirtyshoe.status.layer", name, SurfaceRules.pct(layer.coverage(ALL_PIXELS)), SurfaceRules.pct(layer.concentration())));
    }

    // 输出激活中的手动效果等级与剩余时长
    private static void printManual(String name, Climate.Manual manual) {
        String rem;

        if (manual.level == 0) return;
        rem = manual.remaining < 0.0
            ? tr("dirtyshoe.duration.permanent")
            : tr("dirtyshoe.duration.remaining_seconds", (long) Math.ceil(manual.remaining));
        line(tr("dirtyshoe.status.manual", name, manual.level, rem));
    }

    // 输出全部可用子命令帮助菜单
    public static void showMenu() {
        tell(tr("dirtyshoe.menu.title"));
        line("§d/dirtyshoe current §7- " + tr("dirtyshoe.menu.current"));
        line("§d/dirtyshoe armorcheck <enable|disable> §7- " + tr("dirtyshoe.menu.armorcheck"));
        line("§d/dirtyshoe set coverage <0%~100%> §7- " + tr("dirtyshoe.menu.coverage"));
        line("§d/dirtyshoe set concentration <0%~100%> §7- " + tr("dirtyshoe.menu.concentration"));
        line("§d/dirtyshoe effect <wet|dry> <0~255> " + tr("dirtyshoe.menu.effect_arg") + " §7- " + tr("dirtyshoe.menu.effect"));
    }

    // 输出带模组前缀的聊天栏提示消息
    public static void tell(String message) {
        line("§6[DirtyShoe] " + message);
    }

    // 向本地玩家聊天栏发送单行富文本提示
    private static void line(String message) {
        Minecraft mc = Minecraft.getInstance();

        if (mc.player != null) mc.player.displayClientMessage(legacy(message), false);
    }

    // 将包含传统 § 颜色代码的文本解析为原版富文本 Component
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
