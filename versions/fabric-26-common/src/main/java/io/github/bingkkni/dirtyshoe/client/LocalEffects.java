package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;

// 纯客户端界面展示用的潮湿与干燥虚拟状态效果，不注册到游戏注册表也不影响玩家真实药水表
public final class LocalEffects {
    // 效果图标路径与主题颜色常量
    public static final class Const {
        public static final Identifier WET_SPRITE = Identifier.parse("dirtyshoe:mob_effect/wet"); // 现代风格潮湿图标路径
        public static final Identifier DRY_SPRITE = Identifier.parse("dirtyshoe:mob_effect/dry"); // 现代风格干燥图标路径
        public static final Identifier WET_CLASSIC_SPRITE = Identifier.parse("dirtyshoe:mob_effect/wet_classic"); // 经典纹理包潮湿图标路径
        public static final Identifier DRY_CLASSIC_SPRITE = Identifier.parse("dirtyshoe:mob_effect/dry_classic"); // 经典纹理包干燥图标路径
        public static final int WET_COLOR = 0x4f9daa; // 潮湿效果颜色
        public static final int DRY_COLOR = 0xc89856; // 干燥效果颜色

        private Const() {}
    }

    // 轻量本地展示用状态效果定义
    private static final class VisualEffect extends MobEffect {
        private final String key;

        // 构造中性虚拟状态效果并绑定语言键后缀
        VisualEffect(String key, int color) {
            super(MobEffectCategory.NEUTRAL, color);
            this.key = key;
        }

        // 返回该虚拟效果对应的语言翻译键
        @Override
        public String getDescriptionId() {
            return "effect.dirtyshoe." + key;
        }

        // 返回本地化显示名称组件
        @Override
        public Component getDisplayName() {
            return Component.translatable(getDescriptionId());
        }
    }

    public static final Holder<MobEffect> WET = Holder.direct(new VisualEffect("wet", Const.WET_COLOR));
    public static final Holder<MobEffect> DRY = Holder.direct(new VisualEffect("dry", Const.DRY_COLOR));
    private static volatile Boolean classicEffectStyle;

    private LocalEffects() {}

    // 资源包重载后清除经典纹理风格检测缓存
    public static void invalidateStyleCache() {
        classicEffectStyle = null;
    }

    // 在原版活跃效果集合末尾追加当前生效的潮湿与干燥虚拟效果（旁观或关闭开关时隐藏）
    public static Collection<MobEffectInstance> collect(Collection<MobEffectInstance> original, boolean hud) {
        int wetLevel;
        int dryLevel;
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        Climate climate;
        List<MobEffectInstance> result;

        if (mc.player == null || mc.player.isSpectator() || engine == null || !(engine.session.serverSynced ? engine.showHudEffects : engine.rules.showHudEffects())) return original;
        climate = engine.climate;
        // 取自动环境等级与手动指令等级的较大值作为展示等级
        wetLevel = Math.max(Climate.level(climate.automaticWet), climate.wetCommand.level);
        dryLevel = Math.max(Climate.level(climate.automaticDry), climate.dryCommand.level);
        if (wetLevel == 0 && dryLevel == 0) return original;
        result = new ArrayList<>(original.size() + 2);
        result.addAll(original);
        if (wetLevel > 0) add(result, climate, true, wetLevel, hud);
        if (dryLevel > 0) add(result, climate, false, dryLevel, hud);
        return result;
    }

    // 构造单个虚拟状态效果实例；HUD 模式隐藏倒计时闪烁，背包面板显示实际剩余秒数
    private static void add(List<MobEffectInstance> list, Climate climate, boolean wet, int level, boolean hud) {
        int ticks;
        double remaining = hud ? Climate.Const.PERMANENT : climate.remaining(wet);

        // 将剩余秒数换算为游戏 tick 数（持续中或永久返回 -1）
        ticks = remaining < 0.0 ? -1 : (int) Math.min(Integer.MAX_VALUE, Math.max(1.0, Math.ceil(remaining * 20.0)));
        list.add(new MobEffectInstance(wet ? WET : DRY, ticks, level - 1, false, false, true));
    }

    // 检测当前是否启用了经典材质包并缓存判定结果
    private static boolean useClassicEffectStyle() {
        boolean classic;
        Boolean cached = classicEffectStyle;
        Minecraft mc;

        if (cached != null) return cached;
        mc = Minecraft.getInstance();
        if (mc == null || mc.getResourcePackRepository() == null) return false;
        classic = CommandInput.isProgrammerArt(mc.getResourcePackRepository().getSelectedIds());
        classicEffectStyle = classic;
        return classic;
    }

    // 返回潮湿或干燥虚拟效果对应的贴图路径，非本模组效果返回 null
    public static Identifier sprite(Holder<MobEffect> effect) {
        if (effect == WET) return useClassicEffectStyle() ? Const.WET_CLASSIC_SPRITE : Const.WET_SPRITE;
        if (effect == DRY) return useClassicEffectStyle() ? Const.DRY_CLASSIC_SPRITE : Const.DRY_SPRITE;
        return null;
    }

    // 拼接效果显示名与等级文本，非本模组效果返回 null
    public static Component name(MobEffectInstance effect) {
        if (effect.getEffect() != WET && effect.getEffect() != DRY) return null;
        return effect.getEffect().value().getDisplayName().copy().append(" " + CommandInput.formatLevel(effect.getAmplifier() + 1));
    }
}
