package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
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
        LiteralArgumentBuilder<CommandSourceStack> root = CommandPlatform.guarded("dirtyshoe", source -> source != null)
            .executes(ctx -> help(ctx.getSource()));

        root.then(playerCommand(DirtyPermission.HELP).executes(ctx -> help(ctx.getSource())));
        root.then(playerCommand(DirtyPermission.CURRENT).executes(ctx -> current(ctx.getSource())));
        root.then(CommandPlatform.guarded("set", source -> canUse(source, DirtyPermission.SET)
                || canUse(source, DirtyPermission.ARMOR_CHECK) || canUse(source, DirtyPermission.EFFECT))
            .then(playerCommand(DirtyPermission.ARMOR_CHECK)
                .then(CommandPlatform.literal("enable").executes(ctx -> armorCheck(ctx.getSource(), true)))
                .then(CommandPlatform.literal("disable").executes(ctx -> armorCheck(ctx.getSource(), false))))
            .then(buildSetBranch("coverage", true))
            .then(buildSetBranch("concentration", false))
            .then(playerCommand(DirtyPermission.EFFECT)
                .then(buildEffectBranch("wet", true))
                .then(buildEffectBranch("dry", false))));
        root.then(CommandPlatform.guarded("reload", source -> isConsole(source) || canUse(source, DirtyPermission.RELOAD))
            .executes(ctx -> reload(ctx.getSource())));
        root.then(CommandPlatform.guarded("status", DirtyShoeServerCommands::isConsole)
            .executes(ctx -> status(ctx.getSource())));
        dispatcher.register(root);
    }

    // 按权限节点名称创建玩家子命令，执行时仍由核心复核权限
    private static LiteralArgumentBuilder<CommandSourceStack> playerCommand(DirtyPermission permission) {
        return CommandPlatform.guarded(permission.id, source -> canUse(source, permission));
    }

    // 构建 set 子命令的百分比参数分支与自动补全
    private static LiteralArgumentBuilder<CommandSourceStack> buildSetBranch(String literalName, boolean coverage) {
        return CommandPlatform.guarded(literalName, source -> canUse(source, DirtyPermission.SET)).then(
            CommandPlatform.greedyString("value", CommandInput.Const.PERCENT_SUGGESTIONS)
                .executes(ctx -> executeSet(ctx, coverage))
        );
    }

    // 时长在前，明确清除指令不接收后续参数
    private static LiteralArgumentBuilder<CommandSourceStack> buildEffectBranch(String name, boolean wet) {
        return CommandPlatform.literal(name)
            .then(CommandPlatform.literal("clear").executes(ctx -> applyEffect(ctx, new CommandInput.Effect(wet, 0, 0, false))))
            .then(CommandPlatform.word("seconds", CommandInput.Const.DURATION_SUGGESTIONS)
                .executes(ctx -> executeEffect(ctx, wet, CommandInput.Const.DEFAULT_LEVEL, false))
                .then(CommandPlatform.integer("level", CommandInput.Const.MIN_LEVEL, CommandInput.Const.MAX_LEVEL,
                        CommandInput.Const.LEVEL_SUGGESTIONS)
                    .executes(ctx -> executeEffect(ctx, wet, ctx.getArgument("level", Integer.class), false))
                    .then(CommandPlatform.hideParticles().executes(ctx -> executeEffect(ctx, wet,
                        ctx.getArgument("level", Integer.class), ctx.getArgument("hideParticles", Boolean.class))))));
    }

    // 判断原始来源是否为服务器控制台，排除玩家、命令方块和远程控制台
    private static boolean isConsole(CommandSourceStack source) {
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
        // 首次下发命令树时玩家可能尚未加入在线玩家索引，直接检查指令源持有的实例
        return adapter != null && adapter.canUseCommand(player, permission);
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
        parsed = CommandInput.parsePercent(ctx.getArgument("value", String.class));
        if (parsed.isEmpty()) {
            source.sendFailure(legacy(DirtyMessages.invalidPercent(adapter.core.translator(source.getPlayer().getUUID()))));
            return 0;
        }
        return (coverage
            ? adapter.core.commandSetCoverage(source.getPlayer().getUUID(), parsed.getAsDouble())
            : adapter.core.commandSetConcentration(source.getPlayer().getUUID(), parsed.getAsDouble()))
            ? Command.SINGLE_SUCCESS : 0;
    }

    // 在执行前统一校验时长和等级
    private static int executeEffect(CommandContext<CommandSourceStack> ctx, boolean wet, int level, boolean hide) {
        return applyEffect(ctx, CommandInput.effect(wet, ctx.getArgument("seconds", String.class), level, hide));
    }

    // 核心负责玩家权限复核和效果同步
    private static int applyEffect(CommandContext<CommandSourceStack> ctx, CommandInput.Effect effect) {
        CommandSourceStack source = ctx.getSource();
        DirtyShoeServer adapter = requireAdapter(source);

        if (adapter == null) return 0;
        if (effect == null) {
            source.sendFailure(legacy(DirtyMessages.invalidDuration(adapter.core.translator(source.getPlayer().getUUID()))));
            return 0;
        }
        return adapter.core.commandEffect(source.getPlayer().getUUID(), effect.wet(), effect.level(),
            effect.seconds(), effect.hideParticles()) ? Command.SINGLE_SUCCESS : 0;
    }

    // 仅允许本机控制台绕过玩家会话检查
    private static int reload(CommandSourceStack source) {
        boolean console = isConsole(source);
        DirtyShoeServer adapter = console ? DirtyShoeServer.get(source.getServer()) : requireAdapter(source);

        if (adapter == null) return 0;
        return adapter.core.commandReload(console ? null : source.getPlayer().getUUID()) ? Command.SINGLE_SUCCESS : 0;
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
