package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import java.util.OptionalDouble;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands.CommandSelection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// 全环境（集成服与专用服）原生 Brigadier 指令树，玩家指令直接交由权威核心处理
public final class DirtyShoeServerCommands {
    private DirtyShoeServerCommands() {}

    // 注册完整 /dirtyshoe 指令树与控制台专属 status 查询
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandSelection selection) {
        LiteralArgumentBuilder<CommandSourceStack> root = LiteralArgumentBuilder.<CommandSourceStack>literal("dirtyshoe")
            .requires(source -> source != null)
            .executes(ctx -> help(ctx.getSource()));
        LiteralArgumentBuilder<CommandSourceStack> setNode = LiteralArgumentBuilder.<CommandSourceStack>literal("set")
            .requires(source -> canUse(source, DirtyPermission.SET));
        LiteralArgumentBuilder<CommandSourceStack> effectNode = LiteralArgumentBuilder.<CommandSourceStack>literal("effect")
            .requires(source -> canUse(source, DirtyPermission.EFFECT));

        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("help")
            .requires(source -> canUse(source, DirtyPermission.HELP))
            .executes(ctx -> help(ctx.getSource())));
        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("current")
            .requires(source -> canUse(source, DirtyPermission.CURRENT))
            .executes(ctx -> current(ctx.getSource())));
        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("armorcheck")
            .requires(source -> canUse(source, DirtyPermission.ARMOR_CHECK))
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("enable").executes(ctx -> armorCheck(ctx.getSource(), true)))
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("disable").executes(ctx -> armorCheck(ctx.getSource(), false))));
        setNode.then(buildSetBranch("coverage", true));
        setNode.then(buildSetBranch("concentration", false));
        root.then(setNode);
        effectNode.then(buildEffectBranch("wet", true));
        effectNode.then(buildEffectBranch("dry", false));
        root.then(effectNode);
        root.then(LiteralArgumentBuilder.<CommandSourceStack>literal("status")
            .requires(ConsoleRequirement.consoleOnly())
            .executes(ctx -> status(ctx.getSource())));
        dispatcher.register(root);
    }

    // 构建 set 子命令的百分比参数分支与自动补全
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

    // 构建 effect 子命令的等级与时长参数分支（等级为零时允许省略时长快捷清除）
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

    // 判断原始来源是否为服务器控制台，排除玩家、命令方块和远程控制台
    static boolean isConsole(CommandSourceStack source) {
        MinecraftServer server;

        if (source == null || source.getEntity() != null) return false;
        server = source.getServer();
        return server != null && source.withSource(server) == source;
    }

    // 校验玩家来源与对应权限节点
    private static boolean canUse(CommandSourceStack source, DirtyPermission permission) {
        ServerPlayer player;
        DirtyShoeServer adapter;

        if (source == null) return false;
        player = source.getPlayer();
        if (player == null || source.getServer() == null) return false;
        adapter = DirtyShoeServer.get(source.getServer());
        return adapter != null && adapter.core.hasPermission(player.getUUID(), permission);
    }

    // 解析并获取当前执行源对应的玩家与服务端适配器，失败时返回 null 并提示原因
    private static DirtyShoeServer requireAdapter(CommandSourceStack source) {
        ServerPlayer player;
        DirtyShoeServer adapter;

        if (source == null) return null;
        player = source.getPlayer();
        if (player == null) {
            source.sendFailure(legacy(DirtyMessages.playerOnly(DirtyMessages.translator("en_us"))));
            return null;
        }
        adapter = source.getServer() == null ? null : DirtyShoeServer.get(source.getServer());
        if (adapter == null) {
            source.sendFailure(legacy(DirtyMessages.notInWorld(DirtyMessages.translator("en_us"))));
            return null;
        }
        return adapter;
    }

    // 执行帮助菜单指令
    private static int help(CommandSourceStack source) {
        DirtyShoeServer adapter = requireAdapter(source);

        if (adapter == null) return 0;
        return adapter.core.commandHelp(source.getPlayer().getUUID()) ? Command.SINGLE_SUCCESS : 0;
    }

    // 执行当前状态查询指令
    private static int current(CommandSourceStack source) {
        DirtyShoeServer adapter = requireAdapter(source);

        if (adapter == null) return 0;
        return adapter.core.commandCurrent(source.getPlayer().getUUID()) ? Command.SINGLE_SUCCESS : 0;
    }

    // 执行护甲沾灰开关指令
    private static int armorCheck(CommandSourceStack source, boolean enabled) {
        DirtyShoeServer adapter = requireAdapter(source);

        if (adapter == null) return 0;
        return adapter.core.commandArmorCheck(source.getPlayer().getUUID(), enabled) ? Command.SINGLE_SUCCESS : 0;
    }

    // 解析百分比并执行覆盖率或浓度设置指令
    private static int executeSet(CommandContext<CommandSourceStack> ctx, boolean coverage) {
        CommandSourceStack source = ctx.getSource();
        DirtyShoeServer adapter = requireAdapter(source);
        OptionalDouble parsed;

        if (adapter == null) return 0;
        parsed = CommandInput.parsePercent(StringArgumentType.getString(ctx, "value"));
        if (parsed.isEmpty()) {
            source.sendFailure(legacy(DirtyMessages.invalidPercent(adapter.core.translator(source.getPlayer().getUUID()))));
            return 0;
        }
        return (coverage
            ? adapter.core.commandSetCoverage(source.getPlayer().getUUID(), parsed.getAsDouble())
            : adapter.core.commandSetConcentration(source.getPlayer().getUUID(), parsed.getAsDouble()))
            ? Command.SINGLE_SUCCESS : 0;
    }

    // 处理省略时长的 effect 指令，仅允许等级归零清除效果
    private static int executeEffectClear(CommandContext<CommandSourceStack> ctx, boolean wet) {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        CommandSourceStack source = ctx.getSource();
        DirtyShoeServer adapter = requireAdapter(source);

        if (adapter == null) return 0;
        if (level != 0) {
            source.sendFailure(legacy(DirtyMessages.invalidDuration(adapter.core.translator(source.getPlayer().getUUID()))));
            return 0;
        }
        return adapter.core.commandEffect(source.getPlayer().getUUID(), wet, 0, 0.0) ? Command.SINGLE_SUCCESS : 0;
    }

    // 解析时长并执行手动潮湿或干燥效果指令
    private static int executeEffect(CommandContext<CommandSourceStack> ctx, boolean wet) {
        int level = IntegerArgumentType.getInteger(ctx, "level");
        CommandSourceStack source = ctx.getSource();
        DirtyShoeServer adapter = requireAdapter(source);
        OptionalDouble duration;

        if (adapter == null) return 0;
        duration = CommandInput.parseDuration(StringArgumentType.getString(ctx, "seconds"));
        if (duration.isEmpty()) {
            source.sendFailure(legacy(DirtyMessages.invalidDuration(adapter.core.translator(source.getPlayer().getUUID()))));
            return 0;
        }
        return adapter.core.commandEffect(source.getPlayer().getUUID(), wet, level, duration.getAsDouble())
            ? Command.SINGLE_SUCCESS : 0;
    }

    // 执行仅控制台可用的只读状态查询，输出会话数与已认证客户端数
    private static int status(CommandSourceStack source) {
        DirtyShoeServer adapter;

        if (!isConsole(source)) return 0;
        adapter = DirtyShoeServer.get(source.getServer());
        if (adapter == null) {
            source.sendFailure(Component.literal("DirtyShoe server is not running"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(
            "DirtyShoe: sessions=" + adapter.core.sessionCount()
                + ", authenticated=" + adapter.core.authenticatedCount()
        ), false);
        return Command.SINGLE_SUCCESS;
    }

    // 将传统 § 颜色代码文本解析为原版样式化消息组件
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
