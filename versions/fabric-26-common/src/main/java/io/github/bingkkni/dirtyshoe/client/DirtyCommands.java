package io.github.bingkkni.dirtyshoe.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import java.util.OptionalDouble;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

// Fabric 26.x 客户端单边模式指令树与无前缀聊天反馈输出器
public final class DirtyCommands {
    // 单边本地命令动作编码定义
    public static final class LocalAction {
        public static final int HELP = 0; // 输出帮助菜单
        public static final int CURRENT = 1; // 查询当前倍率与各层数据
        public static final int ARMOR_CHECK = 2; // 切换护甲沾灰开关
        public static final int SET_COVERAGE = 3; // 设置污渍覆盖比例
        public static final int SET_CONCENTRATION = 4; // 设置污渍浓度
        public static final int EFFECT_WET = 5; // 施加或清除手动潮湿效果
        public static final int EFFECT_DRY = 6; // 施加或清除手动干燥效果

        private LocalAction() {}
    }

    private static final DirtyMessages.Translator TRANSLATOR = DirtyCommands::tr; // 复用客户端语言翻译器

    private DirtyCommands() {}

    // 构建仅在单边模式生效的 /dirtyshoe Brigadier 指令树
    public static <S> LiteralArgumentBuilder<S> buildCommandTree() {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("dirtyshoe")
            .requires(src -> DirtyShoeClient.shouldUseClientCommands())
            .executes(ctx -> dispatchSimple(LocalAction.HELP));
        LiteralArgumentBuilder<S> setNode = LiteralArgumentBuilder.literal("set");
        LiteralArgumentBuilder<S> effectNode = LiteralArgumentBuilder.literal("effect");

        root.then(LiteralArgumentBuilder.<S>literal("help").executes(ctx -> dispatchSimple(LocalAction.HELP)));
        root.then(LiteralArgumentBuilder.<S>literal("current").executes(ctx -> dispatchSimple(LocalAction.CURRENT)));
        root.then(LiteralArgumentBuilder.<S>literal("armorcheck")
            .then(LiteralArgumentBuilder.<S>literal("disable").executes(ctx -> dispatchArmorCheck(false)))
            .then(LiteralArgumentBuilder.<S>literal("enable").executes(ctx -> dispatchArmorCheck(true))));
        setNode.then(buildSetBranch("coverage", LocalAction.SET_COVERAGE));
        setNode.then(buildSetBranch("concentration", LocalAction.SET_CONCENTRATION));
        root.then(setNode);
        effectNode.then(buildEffectBranch("wet", LocalAction.EFFECT_WET));
        effectNode.then(buildEffectBranch("dry", LocalAction.EFFECT_DRY));
        root.then(effectNode);
        return root;
    }

    // 构建 set 子命令的百分比参数节点与自动补全
    private static <S> LiteralArgumentBuilder<S> buildSetBranch(String literalName, int actionType) {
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

    // 构建 effect 子命令的等级与时长参数节点（等级为零时允许省略时长快捷清除）
    private static <S> LiteralArgumentBuilder<S> buildEffectBranch(String literalName, int actionType) {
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

    // 返回绑定客户端语言的共享翻译回调
    public static DirtyMessages.Translator translator() {
        return TRANSLATOR;
    }

    // 解析客户端当前语言的格式化翻译文本
    public static String tr(String key, Object... args) {
        return I18n.get(key, args);
    }

    // 获取活跃模拟引擎实例，未进入世界时抛出语法异常提示玩家
    private static DirtyShoeEngine requireEngine() throws CommandSyntaxException {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine == null) throw error(DirtyMessages.notInWorld(TRANSLATOR));
        return engine;
    }

    // 构造带本地化提示文本的指令语法异常
    private static CommandSyntaxException error(String message) {
        return new SimpleCommandExceptionType(legacy(message)).create();
    }

    // 派发无参指令（help / current）到会话层
    private static int dispatchSimple(int actionType) throws CommandSyntaxException {
        requireEngine().session.command(actionType, 0.0, 0, false);
        return 1;
    }

    // 派发护甲沾灰开关指令到会话层
    private static int dispatchArmorCheck(boolean enabled) throws CommandSyntaxException {
        requireEngine().session.command(LocalAction.ARMOR_CHECK, 0.0, 0, enabled);
        return 1;
    }

    // 校验百分比输入并派发面积或浓度设置指令
    private static int executeSet(CommandContext<?> ctx, int actionType) throws CommandSyntaxException {
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble parsed = CommandInput.parsePercent(StringArgumentType.getString(ctx, "value"));

        if (parsed.isEmpty()) throw error(DirtyMessages.invalidPercent(TRANSLATOR));
        engine.session.command(actionType, parsed.getAsDouble(), 0, false);
        return 1;
    }

    // 处理省略时长的 effect 指令，仅允许等级归零快捷清除
    private static int executeEffectClear(CommandContext<?> ctx, int actionType) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();

        if (level != 0) throw error(DirtyMessages.invalidDuration(TRANSLATOR));
        engine.session.command(actionType, 0.0, 0, false);
        return 1;
    }

    // 校验等级与持续时长并派发手动潮湿或干燥效果指令
    private static int executeEffect(CommandContext<?> ctx, int actionType) throws CommandSyntaxException {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        DirtyShoeEngine engine = requireEngine();
        OptionalDouble duration = CommandInput.parseDuration(StringArgumentType.getString(ctx, "seconds"));

        if (duration.isEmpty()) throw error(DirtyMessages.invalidDuration(TRANSLATOR));
        engine.session.command(actionType, duration.getAsDouble(), level, false);
        return 1;
    }

    // 向聊天栏输出无前缀的当前倍率、护甲开关、各图层数据与手动效果状态
    public static void printCurrent(DirtyShoeEngine engine) {
        for (String line : DirtyMessages.current(TRANSLATOR, engine.soil, engine.climate, engine.ground, engine.currentMultiplier)) {
            tellRaw(line);
        }
    }

    // 向聊天栏输出无标题无前缀的五条帮助行
    public static void printMenu() {
        for (String line : DirtyMessages.help(TRANSLATOR)) tellRaw(line);
    }

    // 向本地玩家聊天栏直接输出无模组前缀的样式化系统消息
    public static void tellRaw(String message) {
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
