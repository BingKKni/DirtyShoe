package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

// 玩家参数和授权判断统一委托核心
final class Commands implements TabExecutor {
    private final BukkitBridge bridge;
    private final DirtyShoeServerCore core;

    // 绑定当前核心
    Commands(BukkitBridge bridge) {
        this.bridge = bridge;
        core = bridge.core;
    }

    // 只向本地和远程控制台开放管理入口
    private static boolean console(CommandSender sender) {
        return sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender;
    }

    // 控制台独立使用英文反馈
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String key;

        if (sender instanceof Player player && BukkitBridge.real(player)) {
            core.command(player.getUniqueId(), args);
        } else if (console(sender) && args.length == 1 && args[0].equals("status")) {
            sender.sendMessage("DirtyShoe sessions: " + core.sessionCount() + ", authenticated: " + core.authenticatedCount());
        } else if (console(sender) && args.length == 1 && args[0].equals("reload")) {
            key = bridge.reloadConfig() ? "dirtyshoe.command.reloaded" : "dirtyshoe.command.reload_failed";
            sender.sendMessage(bridge.getI18n().format("en_us", key));
        } else sender.sendMessage(bridge.getI18n().format("en_us", "dirtyshoe.command.player_only"));
        return true;
    }

    // 按权限构建可访问的设置子树
    private List<String> settings(UUID id) {
        List<String> names = new ArrayList<>();

        if (core.hasPermission(id, DirtyPermission.ARMOR_CHECK)) names.add("armorcheck");
        if (core.hasPermission(id, DirtyPermission.SET)) names.addAll(List.of("coverage", "concentration"));
        if (core.hasPermission(id, DirtyPermission.EFFECT)) names.add("effect");
        return names;
    }

    // 无权分支即使手动输入也不提供候选
    private List<String> suggestions(CommandSender sender, String[] args) {
        UUID id;
        List<String> root = new ArrayList<>();
        List<String> options;

        if (console(sender)) return args.length == 1 ? List.of("reload", "status") : List.of();
        if (!(sender instanceof Player player) || !BukkitBridge.real(player)) return List.of();
        id = player.getUniqueId();
        options = settings(id);
        if (args.length == 1) {
            if (core.hasPermission(id, DirtyPermission.HELP)) root.add("help");
            if (core.hasPermission(id, DirtyPermission.CURRENT)) root.add("current");
            if (!options.isEmpty()) root.add("set");
            if (core.hasPermission(id, DirtyPermission.RELOAD)) root.add("reload");
            return root;
        }
        if (!args[0].equals("set")) return List.of();
        if (args.length == 2) return options;
        if (!options.contains(args[1])) return List.of();
        if (args.length == 3) return switch (args[1]) {
            case "armorcheck" -> List.of("enable", "disable");
            case "effect" -> List.of("wet", "dry");
            default -> CommandInput.Const.PERCENT_SUGGESTIONS;
        };
        if (!args[1].equals("effect") || !List.of("wet", "dry").contains(args[2])) return List.of();
        if (args.length == 4) return CommandInput.Const.DURATION_SUGGESTIONS;
        if (CommandInput.parseDuration(args[3]).isEmpty()) return List.of();
        if (args.length == 5) return CommandInput.Const.LEVEL_SUGGESTIONS.stream().map(String::valueOf).toList();
        return args.length == 6 && CommandInput.parseEffect(Arrays.copyOf(args, 5)) != null ? List.of("true", "false") : List.of();
    }

    // 按当前词前缀筛选
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        String prefix;

        if (args.length == 0) return List.of();
        prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return suggestions(sender, args).stream().filter(value -> value.startsWith(prefix)).toList();
    }
}
