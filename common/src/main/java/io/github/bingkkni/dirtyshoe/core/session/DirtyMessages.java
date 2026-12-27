package io.github.bingkkni.dirtyshoe.core.session;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;

// 极简无前缀聊天反馈文案生成器，供服务端原生命令与客户端单边命令统一调用
public final class DirtyMessages {
    // 统一翻译回调接口
    @FunctionalInterface
    public interface Translator {
        // 根据翻译键与参数生成本地化文本
        String tr(String key, Object... args);
    }

    private static final IntPredicate ALL_PIXELS = i -> true; // 统计全腿有效像素的复用谓词

    private DirtyMessages() {}

    // 创建绑定指定语言代码的服务端翻译器
    public static Translator translator(String locale) {
        return (key, args) -> ServerI18n.tr(locale, key, args);
    }

    // 生成无标题无前缀的五条指令帮助菜单
    public static List<String> help(Translator tr) {
        return List.of(
            "§a/dirtyshoe current §7- §f" + tr.tr("dirtyshoe.menu.current"),
            "§a/dirtyshoe armorcheck <enable|disable> §7- §f" + tr.tr("dirtyshoe.menu.armorcheck"),
            "§a/dirtyshoe set coverage <0%~100%> §7- §f" + tr.tr("dirtyshoe.menu.coverage"),
            "§a/dirtyshoe set concentration <0%~100%> §7- §f" + tr.tr("dirtyshoe.menu.concentration"),
            "§a/dirtyshoe effect <wet|dry> <0~255> " + tr.tr("dirtyshoe.menu.effect_arg") + " §7- §f" + tr.tr("dirtyshoe.menu.effect")
        );
    }

    // 生成当前综合倍率、护甲开关、各图层覆盖率与手动效果状态行列表
    public static List<String> current(Translator tr, SoilState soil, Climate climate, double ground, double currentMultiplier) {
        List<String> lines = new ArrayList<>(8);

        // 结合当前暴露腿部底色的平均显色系数得出有效沾灰倍率
        lines.add(tr.tr(
            "dirtyshoe.status.multiplier",
            SurfaceRules.pct(currentMultiplier * soil.meanColor(ALL_PIXELS)),
            SurfaceRules.number(ground),
            SurfaceRules.pct(climate.wet),
            SurfaceRules.pct(climate.dry)
        ));
        lines.add(tr.tr("dirtyshoe.status.armor", tr.tr(soil.armorCheck ? "dirtyshoe.status.enabled" : "dirtyshoe.status.disabled")));
        appendLayer(lines, tr, "dirtyshoe.layer.boots", soil.boots);
        appendLayer(lines, tr, "dirtyshoe.layer.leggings", soil.leggings);
        appendLayer(lines, tr, "dirtyshoe.layer.outer", soil.outer);
        appendLayer(lines, tr, "dirtyshoe.layer.inner", soil.inner);
        appendManual(lines, tr, "effect.dirtyshoe.wet", climate.wetCommand);
        appendManual(lines, tr, "effect.dirtyshoe.dry", climate.dryCommand);
        return lines;
    }

    // 追加单个存在有效像素的图层状态行
    private static void appendLayer(List<String> lines, Translator tr, String nameKey, SoilLayer layer) {
        if (layer == null || layer.count(ALL_PIXELS) == 0) return;
        lines.add(tr.tr(
            "dirtyshoe.status.layer",
            tr.tr(nameKey),
            SurfaceRules.pct(layer.coverage(ALL_PIXELS)),
            SurfaceRules.pct(layer.concentration())
        ));
    }

    // 追加处于生效中的手动效果等级与剩余时长行
    private static void appendManual(List<String> lines, Translator tr, String effectKey, Climate.Manual manual) {
        String remaining;

        if (manual.level == 0) return;
        remaining = manual.remaining < 0.0
            ? tr.tr("dirtyshoe.duration.permanent")
            : tr.tr("dirtyshoe.duration.remaining_seconds", (long) Math.ceil(manual.remaining));
        lines.add(tr.tr("dirtyshoe.status.manual", tr.tr(effectKey), manual.level, remaining));
    }

    // 护甲开关切换反馈
    public static String armorChanged(Translator tr, boolean enabled) {
        return tr.tr(enabled ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled");
    }

    // 覆盖率修改成功反馈
    public static String setCoverage(Translator tr, double ratio) {
        return tr.tr("dirtyshoe.command.set_coverage", SurfaceRules.pct(ratio));
    }

    // 浓度修改成功反馈
    public static String setConcentration(Translator tr, double ratio) {
        return tr.tr("dirtyshoe.command.set_concentration", SurfaceRules.pct(ratio));
    }

    // 手动效果设置或清除反馈
    public static String effectResult(Translator tr, boolean wet, int level, double seconds) {
        String name = tr.tr(wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
        String duration;

        if (level == 0) return tr.tr("dirtyshoe.command.effect_cleared", name);
        duration = seconds < 0.0
            ? tr.tr("dirtyshoe.duration.permanent")
            : tr.tr("dirtyshoe.duration.seconds", (long) seconds);
        return tr.tr("dirtyshoe.command.effect_set", name, CommandInput.formatLevel(level), duration);
    }

    // 无污渍可调节反馈
    public static String noStain(Translator tr) {
        return tr.tr("dirtyshoe.command.no_stain");
    }

    // 非法百分比参数反馈
    public static String invalidPercent(Translator tr) {
        return tr.tr("dirtyshoe.command.invalid_percent", "0%~100%");
    }

    // 非法效果等级参数反馈
    public static String invalidLevel(Translator tr) {
        return tr.tr("dirtyshoe.command.invalid_level");
    }

    // 非法持续时长参数反馈
    public static String invalidDuration(Translator tr) {
        return tr.tr("dirtyshoe.command.invalid_duration");
    }

    // 权限不足反馈
    public static String denied(Translator tr) {
        return tr.tr("dirtyshoe.command.denied");
    }

    // 仅限玩家执行指令反馈
    public static String playerOnly(Translator tr) {
        return tr.tr("dirtyshoe.command.player_only");
    }

    // 尚未进入世界反馈
    public static String notInWorld(Translator tr) {
        return tr.tr("dirtyshoe.command.not_in_world");
    }

    // 等待同步就绪反馈
    public static String waitSync(Translator tr) {
        return tr.tr("dirtyshoe.command.wait_sync");
    }

    // 存档保存失败反馈
    public static String saveFailed(Translator tr) {
        return tr.tr("dirtyshoe.command.save_failed");
    }

    // 通用已应用反馈
    public static String applied(Translator tr) {
        return tr.tr("dirtyshoe.command.applied");
    }

    // 协议版本不匹配软降级提示
    public static String protocolMismatch(Translator tr) {
        return tr.tr("dirtyshoe.command.protocol_mismatch");
    }
}
