package io.github.bingkkni.dirtyshoe.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import java.util.OptionalDouble;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

// Forge 1.20.1 单边模式客户端指令树，在集成服或支持服务端协议的服务器下自动让位
public final class DirtyCommands {
    private DirtyCommands() {}

    // 构建单边模式 /dirtyshoe 指令树，由动态 requires 判定是否接管
    public static LiteralArgumentBuilder<CommandSourceStack> buildCommandTree() {
        LiteralArgumentBuilder<CommandSourceStack> root = LiteralArgumentBuilder.<CommandSourceStack>literal("dirtyshoe")
            .requires(src -> DirtyShoeClient.shouldUseClientCommands())
            .executes(ctx -> executeHelp());
        LiteralArgumentBuilder<CommandSourceStack> setNode = LiteralArgumentBuilder.literal("set");
        LiteralArgumentBuilder<CommandSourceStack> effectNode = LiteralArgumentBuilder.literal("effect");

        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("help").executes(ctx -> executeHelp()));
        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("current").executes(ctx -> executeCurrent()));
        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("armorcheck")
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("disable").executes(ctx -> executeArmorCheck(false)))
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("enable").executes(ctx -> executeArmorCheck(true))));
        setNode.then(buildSetBranch("coverage", true));
        setNode.then(buildSetBranch("concentration", false));
        root.then(setNode);
        effectNode.then(buildEffectBranch("wet", true));
        effectNode.then(buildEffectBranch("dry", false));
        root.then(effectNode);
        return root;
    }

    // 构建 set 子命令的百分比参数节点与补全提示
    private static LiteralArgumentBuilder<CommandSourceStack> buildSetBranch(String literalName, boolean coverage) {
        return LiteralArgumentBuilder.<CommandSourceStack>literal(literalName).then(
            RequiredArgumentBuilder.<CommandSourceStack, String>argument("value", StringArgumentType.greedyString())
                .suggests((ctx, builder) -> {
                    for (String s : CommandInput.Const.PERCENT_SUGGESTIONS) {
                        if (s.startsWith(builder.getRemaining())) builder.suggest(s);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> executeSet(ctx, coverage))
        );
    }

    // 构建 effect 子命令的等级与时长参数节点（支持等级归零省略时长清除）
    private static LiteralArgumentBuilder<CommandSourceStack> buildEffectBranch(String literalName, boolean wet) {
        return LiteralArgumentBuilder.<CommandSourceStack>literal(literalName).then(
            RequiredArgumentBuilder.<CommandSourceStack, Integer>argument(
                "level",
                IntegerArgumentType.integer(CommandInput.Const.MIN_LEVEL, CommandInput.Const.MAX_LEVEL)
            )
                .suggests((ctx, builder) -> {
                    for (int n : CommandInput.Const.LEVEL_SUGGESTIONS) {
                        if (String.valueOf(n).startsWith(builder.getRemaining())) builder.suggest(n);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> executeEffectClear(ctx, wet))
                .then(RequiredArgumentBuilder.<CommandSourceStack, String>argument("seconds", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        for (String s : CommandInput.Const.DURATION_SUGGESTIONS) {
                            if (s.startsWith(builder.getRemaining())) builder.suggest(s);
                        }
                        return builder.buildFuture();
                    })
                    .executes(ctx -> executeEffect(ctx, wet)))
        );
    }

    // 解析客户端当前语言的格式化翻译文本
    public static String tr(String key, Object... args) {
        return I18n.get(key, args);
    }

    // 获取活跃模拟引擎实例，未进入世界或已由服务端接管时拒绝执行
    private static DirtyShoeEngine requireEngine() throws CommandSyntaxException {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (!DirtyShoeClient.shouldUseClientCommands() || engine == null) {
            throw error(DirtyMessages.notInWorld(DirtyCommands::tr));
        }
        return engine;
    }

    // 将传统颜色文本解析为命令错误异常
    private static CommandSyntaxException error(String message) {
        return new SimpleCommandExceptionType(legacy(message)).create();
    }

    // 执行单边帮助指令
    private static int executeHelp() throws CommandSyntaxException {
        requireEngine().session.localHelp();
        return 1;
    }

    // 执行单边状态查询指令
    private static int executeCurrent() throws CommandSyntaxException {
        requireEngine().session.localCurrent();
        return 1;
    }

    // 执行单边护甲沾灰开关指令
    private static int executeArmorCheck(boolean enabled) throws CommandSyntaxException {
        requireEngine().session.localArmorCheck(enabled);
        return 1;
    }

    // 校验百分比输入并执行单边覆盖率或浓度设置
    private static int executeSet(CommandContext<CommandSourceStack> ctx, boolean coverage) throws CommandSyntaxException {
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble parsed = CommandInput.parsePercent(StringArgumentType.getString(ctx, "value"));

        if (parsed.isEmpty()) throw error(DirtyMessages.invalidPercent(DirtyCommands::tr));
        if (coverage) engine.session.localSetCoverage(parsed.getAsDouble());
        else engine.session.localSetConcentration(parsed.getAsDouble());
        return 1;
    }

    // 处理省略时长的 effect 指令，仅允许等级归零快捷清除
    private static int executeEffectClear(CommandContext<CommandSourceStack> ctx, boolean wet) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();

        if (level != 0) throw error(DirtyMessages.invalidDuration(DirtyCommands::tr));
        engine.session.localEffect(wet, 0, 0.0);
        return 1;
    }

    // 校验持续时长并执行单边手动潮湿或干燥效果指令
    private static int executeEffect(CommandContext<CommandSourceStack> ctx, boolean wet) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble duration = CommandInput.parseDuration(StringArgumentType.getString(ctx, "seconds"));

        if (duration.isEmpty()) throw error(DirtyMessages.invalidDuration(DirtyCommands::tr));
        engine.session.localEffect(wet, level, duration.getAsDouble());
        return 1;
    }

    // 向本地玩家聊天栏输出无前缀富文本消息
    public static void line(String message) {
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

        if (text == null || text.isEmpty()) return Component.empty();
        for (int i = 0; i < text.length(); i++) {
            c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                if (chunk.length() > 0) {
                    result.append(Component.literal(chunk.toString()).setStyle(style));
                    chunk.setLength(0);
                }
                format = ChatFormatting.getByCode(text.charAt(++i));
                if (format != null) style = format == ChatFormatting.RESET ? Style.EMPTY : style.applyFormat(format);
            } else {
                chunk.append(c);
            }
        }
        if (chunk.length() > 0) result.append(Component.literal(chunk.toString()).setStyle(style));
        return result;
    }
}
