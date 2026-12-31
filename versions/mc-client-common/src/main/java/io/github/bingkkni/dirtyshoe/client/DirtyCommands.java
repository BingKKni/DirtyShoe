package io.github.bingkkni.dirtyshoe.client;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServerCommands;
import java.util.List;
import java.util.OptionalDouble;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;

// 平台补全与本地执行共用指令树，只有发送阶段会主动分发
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

    private static final CommandDispatcher<Object> LOCAL = new CommandDispatcher<>(); // 仅解析本模组指令
    private static final Object SOURCE = new Object(); // 本地指令不依赖平台来源
    private static volatile Extension extension; // 可选客户端兼容指令扩展

    // 可选客户端扩展指令回调，允许在发送拦截与帮助菜单中按需接入额外子命令
    public interface Extension {
        // 返回 true 表示当前扩展已消费该输入并取消原版发送
        boolean intercept(String input);

        // 返回 true 表示当前环境允许在帮助菜单中展示血渍子命令
        boolean showBloodHelp();
    }

    static {
        LOCAL.register(buildCommandTree());
    }

    // 注册或清除可选客户端兼容指令扩展
    public static void setExtension(Extension ext) {
        extension = ext;
    }

    // 分离指令校验和实际会话操作
    @FunctionalInterface
    interface Handler {
        // 效果动作的标志表示隐藏粒子，护甲动作的标志表示开启检查
        void run(int action, double value, int level, boolean flag);
    }

    // 将校验错误交给当前客户端语言处理，直接派发和发送拦截共用同一出口
    @FunctionalInterface
    interface Feedback {
        // 使用当前语言显示一条参数错误提示
        void show(Function<DirtyMessages.Translator, String> message);
    }

    private DirtyCommands() {}

    // 由各加载器注册用于补全和高亮的树
    public static <S> LiteralArgumentBuilder<S> buildCommandTree() {
        return tree(DirtyShoeSession::localCommands, DirtyCommands::dispatch, message -> rawLine(message.apply(CLIENT_TR)));
    }

    // 动态检查当前连接，切换模式无需重复注册
    static <S> LiteralArgumentBuilder<S> tree(BooleanSupplier local, Handler handler, Feedback feedback) {
        return DirtyCommands.<S>branch("dirtyshoe", feedback, local)
            .executes(ctx -> run(handler, Action.HELP, false))
            .then(DirtyCommands.<S>branch("help", feedback, local).executes(ctx -> run(handler, Action.HELP, false)))
            .then(DirtyCommands.<S>branch("current", feedback, local).executes(ctx -> run(handler, Action.CURRENT, false)))
            .then(DirtyCommands.<S>branch("set", feedback, local)
                .then(DirtyCommands.<S>branch("armorcheck", feedback, local)
                    .then(DirtyCommands.<S>branch("enable", feedback, local).executes(ctx -> run(handler, Action.ARMOR_CHECK, true)))
                    .then(DirtyCommands.<S>branch("disable", feedback, local).executes(ctx -> run(handler, Action.ARMOR_CHECK, false))))
                .then(percent("coverage", Action.SET_COVERAGE, handler, feedback, local))
                .then(percent("concentration", Action.SET_CONCENTRATION, handler, feedback, local))
                .then(DirtyCommands.<S>branch("effect", feedback, local)
                    .then(effect("wet", Action.EFFECT_WET, handler, feedback, local))
                    .then(effect("dry", Action.EFFECT_DRY, handler, feedback, local))));
    }

    // 错误只在执行阶段提示，避免补全时发送消息
    private static int fail(Feedback feedback, Function<DirtyMessages.Translator, String> message) {
        feedback.show(message);
        return 0;
    }

    // 未知子命令和多余参数由本地树消费，避免加载器转发
    private static <S> RequiredArgumentBuilder<S, String> invalid(Feedback feedback,
            Function<DirtyMessages.Translator, String> message, BooleanSupplier local) {
        return RequiredArgumentBuilder.<S, String>argument("invalid", StringArgumentType.greedyString()).requires(source -> local.getAsBoolean())
            .executes(ctx -> fail(feedback, message));
    }

    // 字面量匹配优先于兜底参数，缺失子命令也给出本地提示
    private static <S> LiteralArgumentBuilder<S> branch(String name, Feedback feedback, BooleanSupplier local) {
        return LiteralArgumentBuilder.<S>literal(name).requires(source -> local.getAsBoolean())
            .executes(ctx -> fail(feedback, DirtyMessages::invalidSyntax))
            .then(DirtyCommands.<S>invalid(feedback, DirtyMessages::invalidSyntax, local));
    }

    // 无数值参数的动作直接派发
    private static int run(Handler handler, int action, boolean flag) {
        handler.run(action, 0, 0, flag);
        return 1;
    }

    // 按输入前缀筛选补全项
    private static <S> SuggestionProvider<S> suggest(List<?> values) {
        return (ctx, builder) -> {
            for (Object value : values) {
                if (value.toString().startsWith(builder.getRemaining())) builder.suggest(value.toString());
            }
            return builder.buildFuture();
        };
    }

    // 百分号不属于普通单词，读取剩余输入并完整校验
    private static <S> LiteralArgumentBuilder<S> percent(String name, int action, Handler handler, Feedback feedback, BooleanSupplier local) {
        return LiteralArgumentBuilder.<S>literal(name).requires(source -> local.getAsBoolean())
            .executes(ctx -> fail(feedback, DirtyMessages::invalidPercent))
            .then(RequiredArgumentBuilder.<S, String>argument("value", StringArgumentType.greedyString()).requires(source -> local.getAsBoolean())
                .suggests(suggest(CommandInput.Const.PERCENT_SUGGESTIONS))
                .executes(ctx -> {
                    OptionalDouble value = CommandInput.parsePercent(ctx.getArgument("value", String.class));

                    if (value.isEmpty()) return fail(feedback, DirtyMessages::invalidPercent);
                    handler.run(action, value.getAsDouble(), 0, false);
                    return 1;
                }));
    }

    // 时长、可选等级和隐藏标志按原版顺序解析
    private static <S> LiteralArgumentBuilder<S> effect(String name, int action, Handler handler, Feedback feedback, BooleanSupplier local) {
        return LiteralArgumentBuilder.<S>literal(name).requires(source -> local.getAsBoolean())
            .executes(ctx -> fail(feedback, DirtyMessages::invalidDuration))
            .then(DirtyCommands.<S>branch("clear", feedback, local).executes(ctx -> run(handler, action, false)))
            .then(RequiredArgumentBuilder.<S, String>argument("seconds", StringArgumentType.word()).requires(source -> local.getAsBoolean())
                .suggests(suggest(CommandInput.Const.DURATION_SUGGESTIONS))
                .executes(ctx -> apply(handler, feedback, action, ctx, CommandInput.Const.DEFAULT_LEVEL, false))
                .then(RequiredArgumentBuilder.<S, Integer>argument("level",
                        IntegerArgumentType.integer(CommandInput.Const.MIN_LEVEL, CommandInput.Const.MAX_LEVEL)).requires(source -> local.getAsBoolean())
                    .suggests(suggest(CommandInput.Const.LEVEL_SUGGESTIONS))
                    .executes(ctx -> apply(handler, feedback, action, ctx, ctx.getArgument("level", Integer.class), false))
                    .then(RequiredArgumentBuilder.<S, Boolean>argument("hideParticles", BoolArgumentType.bool()).requires(source -> local.getAsBoolean())
                        .executes(ctx -> apply(handler, feedback, action, ctx, ctx.getArgument("level", Integer.class),
                            ctx.getArgument("hideParticles", Boolean.class)))
                        .then(DirtyCommands.<S>invalid(feedback, DirtyMessages::invalidSyntax, local)))
                    .then(DirtyCommands.<S>invalid(feedback, DirtyMessages::invalidSyntax, local)))
                .then(DirtyCommands.<S>invalid(feedback, DirtyMessages::invalidLevel, local)))
            .then(DirtyCommands.<S>invalid(feedback, DirtyMessages::invalidDuration, local));
    }

    // 时长和等级任一归零时统一清除
    private static int apply(Handler handler, Feedback feedback, int action, CommandContext<?> ctx, int level, boolean hide) {
        CommandInput.Effect effect = CommandInput.effect(action == Action.EFFECT_WET,
            ctx.getArgument("seconds", String.class), level, hide);

        if (effect == null) return fail(feedback, DirtyMessages::invalidDuration);
        handler.run(action, effect.seconds(), effect.level(), effect.hideParticles());
        return 1;
    }

    // 发送入口先交由可选扩展处理，再接管单边指令并取消原始发送
    public static boolean intercept(String input) {
        Extension ext = extension;

        if (ext != null && ext.intercept(input)) return true;
        return intercept(input, DirtyShoeSession.localCommands(), LOCAL,
            () -> rawLine(DirtyMessages.invalidSyntax(CLIENT_TR)));
    }

    // 精确匹配首词，避免拦截同前缀的其他模组命令
    static boolean intercept(String input, boolean local, CommandDispatcher<Object> dispatcher, Runnable invalid) {
        String command;

        if (!local) return false;
        command = input.strip();
        if (command.startsWith("/")) command = command.substring(1).stripLeading();
        if (!"dirtyshoe".equalsIgnoreCase(command.split("\\p{javaWhitespace}", 2)[0])) return false;
        try {
            dispatcher.execute(command, SOURCE);
        } catch (CommandSyntaxException ex) {
            invalid.run();
        }
        return true;
    }

    // 执行时重新取得当前会话，避免捕获旧连接
    private static void dispatch(int action, double value, int level, boolean flag) {
        DirtyShoeEngine engine = DirtyShoeSession.currentEngine();

        if (engine == null) rawLine(DirtyMessages.notInWorld(CLIENT_TR));
        else engine.session.commandLocal(action, value, level, flag);
    }

    // 通过共享文本生成器输出无前缀当前状态统计
    public static void printCurrent(DirtyShoeEngine engine) {
        for (String line : DirtyMessages.current(CLIENT_TR, engine.soil, engine.climate, engine.ground, engine.currentMultiplier)) {
            rawLine(line);
        }
    }

    // 单边模式仅展示客户端具备的指令，扩展授权时追加血渍条目
    static void printHelp() {
        Extension ext = extension;

        for (String line : DirtyMessages.help(CLIENT_TR, false, permission -> true, ext != null && ext.showBloodHelp())) {
            rawLine(line);
        }
    }

    // 消息统一使用原版聊天栏样式
    public static void rawLine(String message) {
        Minecraft mc = Minecraft.getInstance();

        if (mc.player != null) DirtyShoeSession.showChat(mc.player, DirtyShoeServerCommands.legacy(message));
    }
}
