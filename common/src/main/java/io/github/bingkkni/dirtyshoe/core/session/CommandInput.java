package io.github.bingkkni.dirtyshoe.core.session;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import java.util.List;
import java.util.OptionalDouble;

// 指令参数校验与效果显示格式化工具，供客户端解析与服务端二次校验共用
public final class CommandInput {
    // 指令参数边界、补全候选项与罗马数字映射常量
    public static final class Const {
        public static final double MIN_PERCENT = 0.0; // 允许输入的最小百分比
        public static final double MAX_PERCENT = 100.0; // 允许输入的最大百分比
        public static final int MIN_LEVEL = 0; // 允许设置的最低效果等级
        public static final int MAX_LEVEL = Climate.Const.MAX_LEVEL; // 允许设置的最高效果等级
        public static final long MIN_DURATION_SECONDS = 1L; // 非永久效果允许的最短持续秒数
        public static final double PERMANENT_DURATION = Climate.Const.PERMANENT; // 永久效果内部时长标记
        public static final String INFINITY_LITERAL = "infinity"; // 表示永久时长的指令关键字
        public static final List<String> PERCENT_SUGGESTIONS = List.of("0%", "25%", "50%", "75%", "100%"); // 百分比补全候选
        public static final List<Integer> LEVEL_SUGGESTIONS = List.of(0, 1, 2, 3, 4, 5, 255); // 等级补全候选
        public static final List<String> DURATION_SUGGESTIONS = List.of("30", "60", "300", "infinity"); // 时长补全候选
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

    // 解析效果持续时长：仅接受合法正整数秒或永久关键字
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

    // 校验网络收到的指令参数合法性，杜绝伪造包传入越界比例或非法等级
    public static boolean isValidAction(byte actionType, double doubleValue, int intValue) {
        if (!Double.isFinite(doubleValue)) return false;
        return switch (actionType) {
            case DirtyShoeProtocol.Action.SET_COVERAGE, DirtyShoeProtocol.Action.SET_CONCENTRATION ->
                doubleValue >= 0.0 && doubleValue <= 1.0;
            case DirtyShoeProtocol.Action.EFFECT_WET, DirtyShoeProtocol.Action.EFFECT_DRY ->
                intValue >= Const.MIN_LEVEL && intValue <= Const.MAX_LEVEL
                    && (intValue == 0 && doubleValue == 0.0 || Climate.Manual.validDuration(doubleValue));
            case DirtyShoeProtocol.Action.ARMOR_CHECK, DirtyShoeProtocol.Action.HELP, DirtyShoeProtocol.Action.CURRENT ->
                true;
            default -> false;
        };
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
