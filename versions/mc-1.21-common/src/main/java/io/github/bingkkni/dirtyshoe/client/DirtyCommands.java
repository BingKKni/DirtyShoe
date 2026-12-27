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
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

// 1.21 共享客户端单边指令树构建器，仅在未连接安装模组的服务端时启用
public final class DirtyCommands {
    // 客户端单边模式指令动作编码
    public static final class Action {
        public static final int HELP = 1; // 输出帮助菜单
        public static final int CURRENT = 2; // 输出当前状态
        public static final int ARMOR_CHECK = 3; // 切换护甲沾灰开关
        public static final int SET_COVERAGE = 4; // 设置污渍覆盖率
        public static final int SET_CONCENTRATION = 5; // 设置污渍浓度
        public static final int EFFECT_WET = 6; // 设置手动潮湿效果
        public static final int EFFECT_DRY = 7; // 设置手动干燥效果

        private Action() {}
    }

    public static final DirtyMessages.Translator CLIENT_TR = I18n::get; // 绑定当前客户端语言的共享翻译器

    private DirtyCommands() {}

    // 构建完整的 /dirtyshoe 客户端 Brigadier 指令树（权威模式与单人服下自动让位）
    public static <S> LiteralArgumentBuilder<S> buildCommandTree() {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("dirtyshoe")
            .requires(src -> ClientRuntime.shouldUseClientCommands())
            .executes(ctx -> dispatchSimple(Action.HELP));
        LiteralArgumentBuilder<S> setNode = LiteralArgumentBuilder.literal("set");
        LiteralArgumentBuilder<S> effectNode = LiteralArgumentBuilder.literal("effect");

        root.then(LiteralArgumentBuilder.<S>literal("help").executes(ctx -> dispatchSimple(Action.HELP)));
        root.then(LiteralArgumentBuilder.<S>literal("current").executes(ctx -> dispatchSimple(Action.CURRENT)));
        root.then(LiteralArgumentBuilder.<S>literal("armorcheck")
            .then(LiteralArgumentBuilder.<S>literal("disable").executes(ctx -> dispatchArmorCheck(false)))
            .then(LiteralArgumentBuilder.<S>literal("enable").executes(ctx -> dispatchArmorCheck(true))));
        setNode.then(buildSetBranch("coverage", Action.SET_COVERAGE));
        setNode.then(buildSetBranch("concentration", Action.SET_CONCENTRATION));
        root.then(setNode);
        effectNode.then(buildEffectBranch("wet", Action.EFFECT_WET));
        effectNode.then(buildEffectBranch("dry", Action.EFFECT_DRY));
        root.then(effectNode);
        return root;
    }

    // 构建 set 子命令的百分比参数节点与补全提示
    private static <S> LiteralArgumentBuilder<S> buildSetBranch(String literalName, int action) {
        return LiteralArgumentBuilder.<S>literal(literalName).then(
            RequiredArgumentBuilder.<S, String>argument("value", StringArgumentType.greedyString())
                .suggests((ctx, builder) -> {
                    for (String s : CommandInput.Const.PERCENT_SUGGESTIONS) {
                        if (s.startsWith(builder.getRemaining())) builder.suggest(s);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> executeSet(ctx, action))
        );
    }

    // 构建 effect 子命令的等级与时长参数节点（支持等级归零时省略时长快捷清除）
    private static <S> LiteralArgumentBuilder<S> buildEffectBranch(String literalName, int action) {
        return LiteralArgumentBuilder.<S>literal(literalName).then(
            RequiredArgumentBuilder.<S, Integer>argument(
                "level",
                IntegerArgumentType.integer(CommandInput.Const.MIN_LEVEL, CommandInput.Const.MAX_LEVEL)
            )
                .suggests((ctx, builder) -> {
                    for (int n : CommandInput.Const.LEVEL_SUGGESTIONS) {
                        if (String.valueOf(n).startsWith(builder.getRemaining())) builder.suggest(n);
                    }
                    return builder.buildFuture();
                })
                .executes(ctx -> executeEffectClear(ctx, action))
                .then(RequiredArgumentBuilder.<S, String>argument("seconds", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        for (String s : CommandInput.Const.DURATION_SUGGESTIONS) {
                            if (s.startsWith(builder.getRemaining())) builder.suggest(s);
                        }
                        return builder.buildFuture();
                    })
                    .executes(ctx -> executeEffect(ctx, action)))
        );
    }

    // 获取当前模拟引擎实例，未进入世界时抛出指令语法错误
    private static DirtyShoeEngine requireEngine() throws CommandSyntaxException {
        DirtyShoeEngine engine = ClientRuntime.engine();

        if (engine == null) throw error(DirtyMessages.notInWorld(CLIENT_TR));
        return engine;
    }

    // 构造向玩家直接展示错误提示的 Brigadier 异常
    private static CommandSyntaxException error(String message) {
        return new SimpleCommandExceptionType(legacy(message)).create();
    }

    // 派发无参指令（help / current）到会话层
    private static int dispatchSimple(int action) throws CommandSyntaxException {
        requireEngine().session.commandLocal(action, 0.0, 0, false);
        return 1;
    }

    // 派发护甲沾灰开关指令到会话层
    private static int dispatchArmorCheck(boolean enabled) throws CommandSyntaxException {
        requireEngine().session.commandLocal(Action.ARMOR_CHECK, 0.0, 0, enabled);
        return 1;
    }

    // 校验百分比参数并派发覆盖面积或浓度调整指令
    private static int executeSet(CommandContext<?> ctx, int action) throws CommandSyntaxException {
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble parsed = CommandInput.parsePercent(StringArgumentType.getString(ctx, "value"));

        if (parsed.isEmpty()) throw error(DirtyMessages.invalidPercent(CLIENT_TR));
        engine.session.commandLocal(action, parsed.getAsDouble(), 0, false);
        return 1;
    }

    // 处理省略时长参数的 effect 指令，仅允许等级归零快捷清除
    private static int executeEffectClear(CommandContext<?> ctx, int action) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();

        if (level != 0) throw error(DirtyMessages.invalidDuration(CLIENT_TR));
        engine.session.commandLocal(action, 0.0, 0, false);
        return 1;
    }

    // 校验等级与持续时长并派发手动潮湿/干燥效果指令
    private static int executeEffect(CommandContext<?> ctx, int action) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble duration = CommandInput.parseDuration(StringArgumentType.getString(ctx, "seconds"));

        if (duration.isEmpty()) throw error(DirtyMessages.invalidDuration(CLIENT_TR));
        engine.session.commandLocal(action, duration.getAsDouble(), level, false);
        return 1;
    }

    // 通过共享文本生成器输出无前缀当前状态统计
    public static void printCurrent(DirtyShoeEngine engine) {
        for (String line : DirtyMessages.current(CLIENT_TR, engine.soil, engine.climate, engine.ground, engine.currentMultiplier)) {
            rawLine(line);
        }
    }

    // 通过共享文本生成器输出无前缀五条帮助行
    public static void printHelp() {
        for (String line : DirtyMessages.help(CLIENT_TR)) rawLine(line);
    }

    // 向本地玩家聊天栏发送无模组前缀的单行格式化消息
    public static void rawLine(String message) {
        Minecraft mc = Minecraft.getInstance();

        if (mc.player != null) mc.player.displayClientMessage(legacy(message), false);
    }

    // 将包含传统 § 颜色代码的字符串解析为原版富文本 Component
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
