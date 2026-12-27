package io.github.bingkkni.dirtyshoe.core.session;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import java.util.List;
import java.util.OptionalDouble;

// 指令参数校验与效果显示格式化工具，供客户端单边模式与服务端原生指令共用
public final class CommandInput {
    // 指令参数边界、补全候选项与罗马数字映射常量
    public static final class Const {
        public static final int DEFAULT_LEVEL = 1; // 省略等级时的起始效果等级
        public static final int MIN_LEVEL = 0; // 允许设置的最低效果等级
        public static final int MAX_LEVEL = Climate.Const.MAX_LEVEL; // 允许设置的最高效果等级
        public static final long MIN_DURATION_SECONDS = 0L; // 清除效果允许的最短时长
        public static final double MIN_PERCENT = 0.0; // 允许输入的最小百分比
        public static final double MAX_PERCENT = 100.0; // 允许输入的最大百分比
        public static final double PERMANENT_DURATION = Climate.Const.PERMANENT; // 永久效果内部时长标记
        public static final String INFINITY_LITERAL = "infinity"; // 表示永久时长的指令关键字
        public static final List<String> PERCENT_SUGGESTIONS = List.of("0%", "25%", "50%", "75%", "100%"); // 百分比补全候选
        public static final List<String> DURATION_SUGGESTIONS = List.of("clear", "0", "30", "60", "300", "infinity"); // 时长补全候选
        public static final List<Integer> LEVEL_SUGGESTIONS = List.of(0, 1, 2, 3, 4, 5, 255); // 等级补全候选
        public static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"}; // 罗马数字等级表

        private Const() {}
    }

    private CommandInput() {}

    // 解析百分比字符串并归一化到单位区间，拒绝 NaN、无穷大或越界输入
    public static OptionalDouble parsePercent(String input) {
        double value;
        String number;

        if (input == null || input.isEmpty()) return OptionalDouble.empty();
        number = input.endsWith("%") ? input.substring(0, input.length() - 1) : input;
        try {
            value = Double.parseDouble(number);
            if (!Double.isFinite(value) || value < Const.MIN_PERCENT || value > Const.MAX_PERCENT) {
                return OptionalDouble.empty();
            }
            // 将百分数换算为单位小数比例
            return OptionalDouble.of(value / 100.0);
        } catch (NumberFormatException ex) {
            return OptionalDouble.empty();
        }
    }

    // 解析效果持续时长：接受非负整数秒或永久关键字
    public static OptionalDouble parseDuration(String input) {
        long seconds;

        if (input == null || input.isEmpty()) return OptionalDouble.empty();
        if (Const.INFINITY_LITERAL.equals(input)) return OptionalDouble.of(Const.PERMANENT_DURATION);
        try {
            seconds = Long.parseLong(input);
            return seconds >= Const.MIN_DURATION_SECONDS && seconds <= Climate.Const.MAX_DURATION
                ? OptionalDouble.of(seconds) : OptionalDouble.empty();
        } catch (NumberFormatException ex) {
            return OptionalDouble.empty();
        }
    }

    // 解析效果参数，清除指令统一归零
    public record Effect(boolean wet, int level, double seconds, boolean hideParticles) {}

    // 校验完整设置指令中的效果类型、时长、等级和隐藏标志
    public static Effect parseEffect(String[] args) {
        int level;
        boolean wet;
        boolean hide;

        if (args.length < 4 || args.length > 6) return null;
        wet = "wet".equals(args[2]);
        if (!wet && !"dry".equals(args[2])) return null;
        if (args.length == 4 && ("clear".equals(args[3]) || "0".equals(args[3]))) {
            return new Effect(wet, 0, 0.0, false);
        }
        try {
            level = args.length < 5 ? Const.DEFAULT_LEVEL : Integer.parseInt(args[4]);
        } catch (NumberFormatException ex) {
            return null;
        }
        hide = args.length == 6 && "true".equals(args[5]);
        if (args.length == 6 && !hide && !"false".equals(args[5])) return null;
        return effect(wet, args[3], level, hide);
    }

    // 两端的类型化指令参数使用同一校验与清除规则
    public static Effect effect(boolean wet, String seconds, int level, boolean hide) {
        OptionalDouble duration = parseDuration(seconds);

        if (duration.isEmpty() || level < Const.MIN_LEVEL || level > Const.MAX_LEVEL) return null;
        if (level == 0 || duration.getAsDouble() == 0.0) return new Effect(wet, 0, 0.0, false);
        return new Effect(wet, level, duration.getAsDouble(), hide);
    }

    // 校验归一化后的覆盖率或浓度比例是否位于合法范围
    public static boolean validRatio(double ratio) {
        return Double.isFinite(ratio) && ratio >= 0.0 && ratio <= 1.0;
    }

    // 将效果等级格式化为罗马数字（范围内）或阿拉伯数字
    public static String formatLevel(int level) {
        return level >= 1 && level < Const.ROMAN.length ? Const.ROMAN[level] : String.valueOf(level);
    }

    // 检测已启用资源包列表是否包含经典纹理包（兼容历史拼写）
    public static boolean isProgrammerArt(Iterable<String> selectedPackIds) {
        for (String id : selectedPackIds) {
            if ("programmer_art".equals(id) || "programer_art".equals(id)
                    || id.endsWith(":programmer_art") || id.endsWith(":programer_art")) {
                return true;
            }
        }
        return false;
    }
}
