package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;

// Forge 1.20.1 纯客户端展示用潮湿/干燥虚拟状态效果，支持配置开关并隔离第三方 HUD 异常
public final class LocalEffects {
    // 效果图标图集路径与颜色常量
    public static final class Const {
        public static final ResourceLocation WET_SPRITE = new ResourceLocation("dirtyshoe", "wet"); // 现代风格潮湿图标名
        public static final ResourceLocation DRY_SPRITE = new ResourceLocation("dirtyshoe", "dry"); // 现代风格干燥图标名
        public static final ResourceLocation WET_CLASSIC_SPRITE = new ResourceLocation("dirtyshoe", "wet_classic"); // 经典纹理包潮湿图标名
        public static final ResourceLocation DRY_CLASSIC_SPRITE = new ResourceLocation("dirtyshoe", "dry_classic"); // 经典纹理包干燥图标名
        public static final int WET_COLOR = 0x4f9daa; // 潮湿效果颜色
        public static final int DRY_COLOR = 0xc89856; // 干燥效果颜色

        private Const() {}
    }

    // 轻量本地展示用状态效果定义
    private static final class VisualEffect extends MobEffect {
        private final String key;

        // 构造中性虚拟状态效果并绑定翻译键后缀
        VisualEffect(String key, int color) {
            super(MobEffectCategory.NEUTRAL, color);
            this.key = key;
        }

        // 返回该虚拟效果的语言翻译键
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

    // 包装虚拟效果实例：构造期借用原版注册效果占位防空指针，读取时返回真实虚拟效果
    private static final class VisualEffectInstance extends MobEffectInstance {
        private final MobEffect visual;

        // 绑定虚拟效果类型、剩余 tick 与放大等级
        VisualEffectInstance(MobEffect visual, int ticks, int amplifier) {
            super(MobEffects.MOVEMENT_SPEED, ticks, amplifier, false, false, true);
            this.visual = visual;
        }

        // 返回实际用于渲染与名称格式化的虚拟效果对象
        @Override
        public MobEffect getEffect() {
            return visual;
        }
    }

    public static final MobEffect WET = new VisualEffect("wet", Const.WET_COLOR);
    public static final MobEffect DRY = new VisualEffect("dry", Const.DRY_COLOR);
    private static volatile Boolean classicEffectStyle;

    private LocalEffects() {}

    // 资源包重载后清除经典材质风格检测缓存
    public static void invalidateResourceCache() {
        classicEffectStyle = null;
    }

    // 在原版活跃效果集合后追加潮湿与干燥虚拟效果（遵循配置开关、旁观隐藏及外部异常防护）
    public static Collection<MobEffectInstance> collect(Collection<MobEffectInstance> original, boolean hud) {
        int wetLevel;
        int dryLevel;
        DirtyShoeEngine engine;
        Minecraft mc;
        Climate climate;
        List<MobEffectInstance> result;

        try {
            engine = DirtyShoeClient.engine();
            mc = Minecraft.getInstance();
            if (original == null || engine == null || !(engine.session.serverSynced ? engine.showHudEffects : engine.rules.showHudEffects())
                    || mc.player == null || mc.player.isSpectator()) {
                return original;
            }
            climate = engine.climate;
            // 取自动气候等级与手动指令等级的较大值作为展示等级
            wetLevel = Math.max(Climate.level(climate.automaticWet), climate.wetCommand.level);
            dryLevel = Math.max(Climate.level(climate.automaticDry), climate.dryCommand.level);
            if (wetLevel == 0 && dryLevel == 0) return original;
            result = new ArrayList<>(original.size() + 2);
            result.addAll(original);
            if (wetLevel > 0) add(result, climate, true, wetLevel, hud);
            if (dryLevel > 0) add(result, climate, false, dryLevel, hud);
            return result;
        } catch (Exception ex) {
            return original;
        }
    }

    // 构造单个虚拟状态效果实例；HUD 模式隐藏倒计时闪烁，背包面板显示实际剩余时长
    private static void add(List<MobEffectInstance> list, Climate climate, boolean wet, int level, boolean hud) {
        int ticks;
        double remaining = hud ? Climate.Const.PERMANENT : climate.remaining(wet);

        // 将剩余秒数换算为游戏 tick 数（持续中或永久传 -1）
        ticks = remaining < 0.0 ? -1 : (int) Math.min(Integer.MAX_VALUE, Math.max(1.0, Math.ceil(remaining * 20.0)));
        list.add(new VisualEffectInstance(wet ? WET : DRY, ticks, level - 1));
    }

    // 检测当前是否启用了经典材质包并缓存结果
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

    // 为潮湿与干燥虚拟效果返回对应图集贴图路径，非本模组效果返回 null
    public static ResourceLocation sprite(MobEffect effect) {
        if (effect == WET) return useClassicEffectStyle() ? Const.WET_CLASSIC_SPRITE : Const.WET_SPRITE;
        if (effect == DRY) return useClassicEffectStyle() ? Const.DRY_CLASSIC_SPRITE : Const.DRY_SPRITE;
        return null;
    }

    // 拼接效果名称与等级文本，非本模组效果返回 null
    public static Component name(MobEffectInstance effect) {
        if (effect == null || (effect.getEffect() != WET && effect.getEffect() != DRY)) return null;
        return effect.getEffect().getDisplayName().copy().append(" " + CommandInput.formatLevel(effect.getAmplifier() + 1));
    }
}
