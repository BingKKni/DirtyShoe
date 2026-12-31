package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.BlockEntry;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.BlockRow;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.Field;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.MessageMode;
import io.github.bingkkni.dirtyshoe.server.ServerAdapter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;

// 使用原版控件分页编辑，窗口重建时保留草稿和未完成输入
public final class DirtyShoeConfigScreen extends ConfigScreenBase {
    // 页面编号及布局边界
    static final class Const {
        static final int GENERAL = 0; // 通用页
        static final int MULTIPLAYER = 1; // 联机页
        static final int RAIN = 2; // 降雨页
        static final int DIMENSIONS = 3; // 维度页
        static final int BIOMES = 4; // 群系页
        static final int BLOCKS = 5; // 方块页
        static final int ACTIONS = 6; // 动作页
        static final int TOP = 42; // 原版导航栏下方的统一表单起点
        static final int NOTICE = 14; // 底栏每行提示占用高度
        static final int GAP = 8; // 通用与联机设置的额外间隔
        static final int MARGIN = 5; // 底栏外边距
        static final int ROW = 22; // 标准行距
        static final int MAX_WIDTH = 520; // 表单宽度上限
        static final int ERROR = 0xffff5555; // 非法输入颜色
        static final int NORMAL = 0xffe0e0e0; // 正常输入颜色
        static final int MAX_TEXT = 1024; // 注册名输入长度上限
        static final int SIZE_HINT_WIDTH = 90; // 完整尺寸提示所需宽度
        static final int BUTTON_TEXT_OFFSET = 1; // 原版按钮滚动文字的基线偏移
        static final int MIN_WIDTH = 240; // 最窄表单宽度
        static final int MIN_STEP = 16; // 输入框可容纳文字的最小行距
        static final int ROWS = 6; // 方块页表头、首行内容及底栏的必需行数
        static final List<String> TABS = List.of("general", "multiplayer", "rain", "dimensions", "biomes", "blocks", "actions"); // 导航顺序

        private Const() {}
    }

    // 区分写盘失败与写盘后集成服未完全生效
    static final class SaveResult {
        static final int OK = 0; // 保存与应用均成功
        static final int WRITE_FAILED = 1; // 本地写盘失败
        static final int RELOAD_FAILED = 2; // 已保存但服务端重载失败

        private SaveResult() {}
    }

    private int tab;
    private int left;
    private int span;
    private int step;
    private double wet;
    private double dry;
    private double factor = 1;
    private boolean materials;
    private boolean overrides;
    private boolean saving;
    private boolean authorityActive;
    private boolean refreshSearch;
    private boolean refreshingFactors;
    private boolean closed;
    private String retainedKey;
    private String query = "";
    private String biome = "";
    private String dimension = "";
    private String rule = "";
    private final Pager pager = new Pager();
    private final Screen parent;
    private final ConfigEditorModel model;
    private final List<IntConsumer> rows = new ArrayList<>();
    private final List<BlockEntry> registry = new ArrayList<>();
    private final Map<String, BlockEntry> registered = new HashMap<>();
    private final Map<String, EditBox> visibleFactors = new HashMap<>();
    private final Map<String, String> errors = new HashMap<>();
    private final Map<String, GuiEventListener> controls = new HashMap<>();
    private Component failure;
    private StringWidget notice;
    private Button save;
    private EditBox retainedInput;

    // 仅在刷新时记录仍然获焦的控件，按稳定字段名匹配重建后的表单
    static <T> String focusedKey(Map<String, T> widgets, T focused) {
        for (var entry : widgets.entrySet()) {
            if (entry.getValue() == focused) return entry.getKey();
        }
        return null;
    }

    // 保存期间不重建，写盘结束后再对比上次实际绘制的联机状态
    static boolean needsRefresh(boolean saving, boolean searchChanged, boolean displayed, boolean current) {
        return !saving && (searchChanged || displayed != current);
    }

    // 每轮重建重新计算页数，拒绝已离开当前页的翻页操作
    static final class Pager {
        int page;
        int pages;

        // 根据当前可见行数收紧页码边界
        void resize(int count, int size) {
            // 向上取整并保留空目录首页
            pages = Math.max(1, (count + size - 1) / size);
            // 将当前页限制在缩减后的有效页码内
            page = Math.max(0, Math.min(page, pages - 1));
        }

        // 鼠标和键盘共用边界校验
        boolean flip(int delta) {
            // 目标页必须仍在当前目录内
            int target = page + delta;

            if (target < 0 || target >= pages) return false;
            page = target;
            return true;
        }
    }

    // 按最拥挤的方块页预留表头和底栏，过小时仅显示尺寸提示
    record Layout(int span, int step, int footer, int end) {
        // 方块页至少保留一个可编辑条目，联机提示单独占行
        static Layout fit(int width, int height, boolean authority) {
            // 服务端接管配置时额外预留提示行
            int notices = Const.NOTICE * (authority ? 2 : 1);
            // 扣除顶部、提示区和底部留白得到可用高度
            int available = height - Const.TOP - notices - Const.MARGIN;
            // 按可用行数平分高度并限制行距
            int step = Math.min(Const.ROW, Math.max(Const.MIN_STEP, available / Const.ROWS));
            // 从窗口底部向上预留翻页行和操作行
            int footer = height - step * 2 - Const.MARGIN;

            // 限制表单宽度并以提示区上沿作为内容下界
            return new Layout(Math.max(1, Math.min(width - 10, Const.MAX_WIDTH)), step, footer, footer - notices);
        }

        // 表单过窄或无法容纳最小行数时仅显示尺寸提示
        boolean fits() {
            // 底栏已包含翻页和操作行
            return span >= Const.MIN_WIDTH && end >= Const.TOP + step * (Const.ROWS - 2);
        }

        // 极窄窗口只容纳方向图标
        boolean compactHint() {
            return span < Const.SIZE_HINT_WIDTH;
        }

        // 只使用提示区上方的完整行
        int capacity(int top, int spacing) {
            // 末行下方无需额外间距
            return Math.max(1, (end - top + spacing) / (step + spacing));
        }
    }

    // 按实际字宽将页码与两侧按钮对称放置
    record PagePositions(int previous, int text, int next) {
        // 原版按钮在文字居中后额外下移，页码沿用相同基线
        static int textY(int footer) {
            // 将页码起点下移至按钮文字基线
            return footer + Const.BUTTON_TEXT_OFFSET;
        }

        // 控件宽度扣除按钮间隙，奇数像素统一向下取整
        static PagePositions center(int width, int step, int textWidth) {
            // 页码区至少容纳文字和两侧留白
            int gap = Math.max(step * 3, textWidth + Const.GAP * 2);
            // 将页码区居中，得到左侧按钮的右边界
            int start = (width - gap) / 2;

            // 按字宽居中页码并将按钮贴齐页码区两端
            return new PagePositions(start - (step - 2), (width - textWidth) / 2, start + gap);
        }
    }

    // 主菜单与游戏内菜单共用同一份本地配置来源
    public DirtyShoeConfigScreen(Screen parent) {
        super(tr("title"));
        this.parent = parent;
        model = rules.editor();
    }

    // 统一配置翻译前缀
    private static MutableComponent tr(String key) {
        return Component.translatable("dirtyshoe.config." + key);
    }

    // 所有选项的标签和控件共享相同的悬停说明
    private static Tooltip help(String key) {
        return Tooltip.create(tr("tip." + key));
    }

    // 鼠标事件可能在按钮回调重建界面后才将旧按钮设为焦点
    @Override
    public void setFocused(GuiEventListener listener) {
        super.setFocused(activeFocus(children(), listener));
    }

    // 只允许当前组件树接收后续按键
    static <T> T activeFocus(List<? extends T> widgets, T listener) {
        return listener != null && widgets.contains(listener) ? listener : null;
    }

    // 控件使用原版滚动文字和悬停全文
    private Button button(String key, int x, int y, int w, Component text, Runnable action) {
        // 从行宽和行高扣除按钮间隙
        Button button = Button.builder(text, clicked -> {
            if (clicked.active && children().contains(clicked)) action.run();
        }).bounds(x, y, Math.max(1, w - 2), Math.max(1, step - 2)).build();

        // 按扣除内边距后的宽度判断文字是否溢出
        if (font.width(text) > w - 10) button.setTooltip(Tooltip.create(text));
        controls.put(key, button);
        button.active = !saving;
        return addRenderableWidget(button);
    }

    // 固定标签不会响应点击
    private StringWidget label(int x, int y, int w, Component text) {
        // 标签与按钮使用相同的行内留白
        StringWidget label = new StringWidget(x, y, Math.max(1, w - 2), Math.max(1, step - 2), text, font);

        // 标签文字超出可用宽度时显示全文
        if (font.width(text) > w - 4) label.setTooltip(Tooltip.create(text));
        return addRenderableWidget(label);
    }

    // 校验每次输入并保留尚未写入草稿的非法文本
    private EditBox input(int x, int y, int w, String key, Component hint, Tooltip tooltip, String value, Predicate<String> change) {
        // 输入框在行内缩进，刷新时复用当前输入框以保留光标和双向选区
        int boxWidth = Math.max(1, w - 4);
        // 扣除上下留白并保留可见高度
        int boxHeight = Math.max(1, step - 4);
        EditBox box;

        if (retainedInput != null && key.equals(retainedKey)) {
            box = retainedInput;
            // 将复用的输入框移到行内左边距处
            box.setX(x + 1);
            // 将输入框上沿对齐当前行的内边距
            box.setY(y + 1);
            box.setWidth(boxWidth);
            box.setHeight(boxHeight);
        } else {
            // 按行内缩进放置新输入框
            box = new EditBox(font, x + 1, y + 1, boxWidth, boxHeight, hint);
            // 允许完整载入已有的长文本
            box.setMaxLength(Math.max(Const.MAX_TEXT, value.length()));
            box.setValue(errors.getOrDefault(key, value));
        }
        controls.put(key, box);
        // 提示文字需能容纳在输入框内边距之间
        if (font.width(hint) <= box.getWidth() - 8) box.setHint(hint);
        box.setTooltip(tooltip);
        box.setTextColor(errors.containsKey(key) ? Const.ERROR : Const.NORMAL);
        box.setEditable(!saving);
        // 部分版本移动光标也会触发回调，不能因此创建覆盖
        box.setResponder(new Consumer<>() {
            private String previous = box.getValue();

            // 继承倍率刷新只更新显示
            @Override
            public void accept(String text) {
                if (previous.equals(text)) return;
                previous = text;
                if (refreshingFactors) return;
                if (change.test(text)) errors.remove(key);
                else errors.put(key, text);
                box.setTextColor(errors.containsKey(key) ? Const.ERROR : Const.NORMAL);
                updateStatus();
            }
        });
        return addRenderableWidget(box);
    }

    // 整数上限省略小数部分，保留非整数上限的精度
    static String rangeHint(double max) {
        return "0~" + (max == (int) max ? Integer.toString((int) max) : Double.toString(max));
    }

    // 悬停数值框时显示有效区间
    private EditBox number(int x, int y, int w, String key, String description, double value, double max, DoubleConsumer write) {
        return input(x, y, w, key, Component.literal(rangeHint(max)), help(description), Double.toString(value),
            text -> ConfigEditorModel.number(text, max, write));
    }

    // 非法输入可跨页保留，任何一处错误都会阻止提交
    private void updateStatus() {
        boolean pending = !dimension.isEmpty() || !rule.isEmpty() || !biome.isEmpty();
        Component message = !errors.isEmpty() ? tr("invalid").withStyle(ChatFormatting.RED)
            : pending ? tr("pending").withStyle(ChatFormatting.YELLOW) : failure;

        notice.setMessage(message == null ? Component.empty() : message);
        notice.setTooltip(message == null ? null : Tooltip.create(message));
        if (message != null) {
            // 按实际文字宽度居中，窄屏保留悬停全文
            notice.setWidth(Math.min(span, font.width(message)));
            // 按提示文字实际宽度水平居中
            notice.setX((width - notice.getWidth()) / 2);
        }
        save.setTooltip(message == null ? help("save") : Tooltip.create(message));
        save.active = !saving && errors.isEmpty() && !pending;
    }

    // 切换分区时从首屏开始
    private void navigate(int target) {
        tab = target;
        pager.page = 0;
        refreshSearch = false;
        rebuildWidgets();
    }

    // 仅远程权威服需要提示本地物理设置的生效范围
    private boolean authority() {
        DirtyShoeEngine engine = engine();

        return engine != null && engine.session.isServerHandled() && minecraft.getSingleplayerServer() == null;
    }

    // 将可用高度分配给页头、表单和固定操作栏
    @Override
    protected void init() {
        int y = Const.TOP;
        int size;
        int third;
        int minHeight;
        int spacing = tab == Const.GENERAL || tab == Const.MULTIPLAYER ? Const.GAP : 0;
        Layout layout;
        Component page;
        PagePositions positions;

        authorityActive = authority();
        layout = Layout.fit(width, height, authorityActive);

        setFocused(null);
        // 采用适配当前窗口的表单宽度
        span = layout.span();
        // 平分窗口两侧空白确定表单左边界
        left = (width - span) / 2;
        step = layout.step();
        // 按底栏按钮数均分表单宽度
        third = span / 3;
        closed = false;
        rows.clear();
        visibleFactors.clear();
        controls.clear();
        if (!layout.fits()) {
            refreshSearch = false;
            // 窗口缩小时保留编辑状态，只显示放大窗口提示
            step = Math.max(1, Math.min(step, height));
            // 在最小行高之外加回导航和底部提示占用的空间
            minHeight = Const.TOP + Const.MIN_STEP * Const.ROWS + Const.MARGIN + layout.footer() - layout.end();
            // 将尺寸提示垂直居中并限制在窗口内
            label(left, Math.max(0, (height - step) / 2), span,
                // 完整提示的最小窗口宽度需包含左右留白
                layout.compactHint() ? Component.literal("↔") : Component.literal("↔ " + (Const.MIN_WIDTH + 10) + " × " + minHeight + " ↕"));
            return;
        }
        controls.put("tabs", showTabs(Const.TABS.stream().<Component>map(DirtyShoeConfigScreen::tr).toList(), tab, saving, this::navigate));
        switch (tab) {
            case Const.GENERAL -> general();
            case Const.MULTIPLAYER -> multiplayer();
            case Const.RAIN -> model.rain().forEach(this::field);
            case Const.DIMENSIONS -> y = dimensions(y);
            case Const.BIOMES -> biomes();
            case Const.BLOCKS -> y = blocks(y);
            case Const.ACTIONS -> model.actions().forEach(this::field);
        }
        // 保留底部翻页和操作空间，删除末页最后一项时退回有效页
        size = layout.capacity(y, spacing);
        pager.resize(rows.size(), size);
        // 按页码映射到行索引
        for (int i = pager.page * size; i < Math.min(rows.size(), (pager.page + 1) * size); i++) {
            rows.get(i).accept(y);
            // 跳过当前行和行间距
            y += step + spacing;
        }
        // 提示区独立于翻页栏，避免输入错误引发重新分页
        if (authorityActive) {
            label(left, layout.end(), span, tr("authority").withStyle(ChatFormatting.GOLD)).setHeight(Const.NOTICE);
        }
        y = layout.footer();
        // 在翻页栏上方紧贴放置状态提示
        notice = addRenderableWidget(new StringWidget(left, y - Const.NOTICE, span, Const.NOTICE, Component.empty(), font));
        // 将内部页索引转换为显示页码
        page = Component.literal((pager.page + 1) + "/" + pager.pages);
        // 按本地字体的页码宽度定位翻页控件
        positions = PagePositions.center(width, step, font.width(page));
        button("previous", positions.previous(), y, step, Component.literal("<"), () -> flip(-1)).active = !saving && pager.page > 0;
        // 使页码控件与按钮等高并对齐文字基线
        addRenderableWidget(new StringWidget(positions.text(), PagePositions.textY(y), font.width(page), step - 2, page, font));
        // 仅在目标页未越界时允许向后翻页
        button("next", positions.next(), y, step, Component.literal(">"), () -> flip(1)).active = !saving && pager.page + 1 < pager.pages;
        // 底排按钮居中并均分表单宽度
        y += step;
        // 重置按钮从首列内边距开始
        button("reset", left + 1, y, third, tr("reset"), this::reset).setTooltip(help("reset"));
        // 取消按钮与中间列对齐
        button("cancel", left + third + 1, y, third, tr("cancel"), this::onClose).setTooltip(help("cancel"));
        // 保存按钮占用末列和均分后的余宽
        save = button("save", left + third * 2 + 1, y, span - third * 2, tr("save"), this::commit);
        updateStatus();
    }

    // 只实例化当前页的控件
    private void flip(int delta) {
        if (!saving && pager.flip(delta)) rebuildWidgets();
    }

    // 将数值字段绑定到同一行的名称和输入框
    private void field(Field field) {
        rows.add(y -> {
            // 左列显示名称，右列为数值输入框保留固定比例
            label(left, y, span * 2 / 3, tr(field.key())).setTooltip(help(field.key()));
            // 数值框从名称列右边界开始
            number(left + span * 2 / 3, y, span / 3, field.key(), field.key(), field.value(), field.max(), field.write());
        });
    }

    // 使用原版开关译文
    private void toggle(int x, int y, int w, String key, boolean value, Consumer<Boolean> change) {
        button(key, x, y, w, tr(key).append("  ").append(Component.translatable(value ? "options.on" : "options.off")), () -> {
            change.accept(!value);
            rebuildWidgets();
        }).setTooltip(help(key));
    }

    // 基础倍率独占首行，两项开关平分次行
    private void general() {
        // 在两列之间留出操作间隔
        int half = (span - Const.GAP) / 2;
        DirtyShoeConfig config = model.draft();

        field(new Field("dirt_rate_multiplier", config.dirtRateMultiplier, SurfaceRules.Const.MAX_FACTOR, value -> config.dirtRateMultiplier = value));
        rows.add(y -> {
            toggle(left, y, half, "armor_check", config.armorCheck, value -> config.armorCheck = value);
            // 右侧开关与左列隔开一个列间距
            toggle(left + half + Const.GAP, y, half, "show_hud_effects", config.showHudEffects, value -> config.showHudEffects = value);
        });
    }

    // 联机安装要求与消息语言策略
    private void multiplayer() {
        boolean follow;
        DirtyShoeConfig config = model.draft();

        follow = MessageMode.FOLLOW_CLIENT.equals(config.messageMode);
        rows.add(y -> toggle(left, y, span, "require_client_mod", config.requireClientMod, value -> config.requireClientMod = value));
        rows.add(y -> button("message_mode", left, y, span, tr("message_mode").append("  ").append(tr(follow ? "follow_client" : "server_only")), () -> {
            config.messageMode = follow ? MessageMode.SERVER_ONLY : MessageMode.FOLLOW_CLIENT;
            rebuildWidgets();
        }).setTooltip(help("message_mode")));
        rows.add(y -> {
            // 语言名称和语言码输入框均分可用宽度
            label(left, y, span / 2, tr("server_locale")).setTooltip(help("locale"));
            // 语言输入框占用右半行
            input(left + span / 2, y, span / 2, "locale", tr("server_locale"), help("locale"), config.serverLocale, text -> {
                if (!ConfigEditorModel.validLocale(text)) return false;
                config.serverLocale = text;
                return true;
            });
        });
    }

    // 浑水群系的添加与删除
    private void biomes() {
        DirtyShoeConfig config = model.draft();

        rows.add(y -> {
            // 为添加按钮预留行末空间
            input(left, y, span - step, "biome", tr("dirty_water_biomes").append(" · minecraft:swamp"), help("biome"), biome, text -> {
                biome = text;
                return text.isEmpty() || ConfigEditorModel.validId(text) && !config.dirtyWaterBiomes.contains(text);
            });
            // 添加按钮贴齐群系输入框右侧
            button("add_biome", left + span - step, y, step, Component.literal("+"), () -> {
                if (model.addBiome(biome)) {
                    biome = "";
                    errors.remove("biome");
                }
                rebuildWidgets();
            }).setTooltip(help("add_biome"));
        });
        for (String id : config.dirtyWaterBiomes) rows.add(y -> {
            // 群系名称占用删除按钮以外的宽度
            label(left, y, span - step, Component.literal(id)).setTooltip(Tooltip.create(Component.literal(id).append("\n").append(tr("tip.biome"))));
            // 删除按钮与添加按钮纵向对齐
            button("remove/" + id, left + span - step, y, step, Component.literal("×"), () -> {
                config.dirtyWaterBiomes.remove(id);
                if (id.equals(biome)) errors.remove("biome");
                rebuildWidgets();
            }).setTooltip(help("remove_biome"));
        });
    }

    // 维度表头同时标明两列强度，新条目与现有规则使用同一布局
    private int dimensions(int y) {
        // 预留删除按钮及两列等宽强度框
        int col = span / 5;
        // 扣除强度列和操作列得到维度名称宽度
        int idWidth = span - col * 2 - step;
        String current = currentDimension();

        if (!ConfigEditorModel.validId(current)) label(left, y, idWidth, tr("dimensions")).setTooltip(Tooltip.create(tr("dimensions").append("\n").append(tr("tip.dimension"))));
        else button("current", left, y, idWidth, tr("current"), () -> {
            DimensionClimate climate = model.currentDimension(current);

            dimension = current;
            wet = climate.wet;
            dry = climate.dry;
            errors.remove("dimension");
            errors.remove("wet");
            errors.remove("dry");
            rebuildWidgets();
        }).setTooltip(help("current"));
        // 湿度表头紧随维度名称列
        label(left + idWidth, y, col, tr("wet")).setTooltip(help("wet"));
        // 干燥度表头紧随湿度列
        label(left + idWidth + col, y, col, tr("dry")).setTooltip(help("dry"));
        // 在表头下方排列维度输入行
        y += step;
        input(left, y, idWidth, "dimension", Component.literal("minecraft:overworld"), help("dimension"), dimension, text -> {
            dimension = text;
            return text.isEmpty() || ConfigEditorModel.validId(text);
        });
        // 将新增湿度框对齐湿度表头
        number(left + idWidth, y, col, "wet", "wet", wet, Climate.Const.MAX_WET, value -> wet = value);
        // 将新增干燥度框对齐干燥度表头
        number(left + idWidth + col, y, col, "dry", "dry", dry, 1, value -> dry = value);
        // 添加按钮放在维度行末列
        button("add_dimension", left + span - step, y, step, Component.literal("+"), () -> {
            if (errors.containsKey("wet") || errors.containsKey("dry") || !ConfigEditorModel.validId(dimension)) return;
            model.putDimension(dimension, wet, dry);
            errors.remove("wet/" + dimension);
            errors.remove("dry/" + dimension);
            dimension = "";
            wet = dry = 0;
            rebuildWidgets();
        }).setTooltip(help("add_dimension"));
        model.draft().dimensions.forEach((id, climate) -> rows.add(row -> climate(row, idWidth, col, id, climate)));
        // 从新增维度行下方开始分页
        return y + step;
    }

    // 删除规则时同时丢弃对应的非法文本
    private void climate(int y, int idWidth, int col, String id, DimensionClimate climate) {
        label(left, y, idWidth, Component.literal(id)).setTooltip(Tooltip.create(Component.literal(id).append("\n").append(tr("tip.dimension"))));
        // 已有维度的湿度框与名称列相邻
        number(left + idWidth, y, col, "wet/" + id, "wet", climate.wet, Climate.Const.MAX_WET, v -> climate.wet = v);
        // 干燥度框与湿度框等宽相邻
        number(left + idWidth + col, y, col, "dry/" + id, "dry", climate.dry, 1, v -> climate.dry = v);
        // 将删除按钮对齐末列
        button("remove/" + id, left + span - step, y, step, Component.literal("×"), () -> {
            errors.remove("wet/" + id);
            errors.remove("dry/" + id);
            model.removeDimension(id);
            rebuildWidgets();
        }).setTooltip(help("remove_dimension"));
    }

    // 方块目录与默认档位共享分页栏
    private int blocks(int y) {
        // 子页入口平分首行，添加表单为倍率留出固定比例
        int half = span / 2;
        // 按表单宽度为新增倍率分配列宽
        int col = span / 5;
        // 将倍率框和按钮之外的空间分给注册名
        int idWidth = span - col - step;

        button("materials", left, y, half, tr(materials ? "blocks" : "block_defaults"), () -> {
            materials = !materials;
            navigate(Const.BLOCKS);
        }).setTooltip(help("block_defaults"));
        if (materials) {
            // 重置入口占用首行右半列
            button("reset_materials", left + half, y, half, tr("reset_materials"), () -> {
                model.materials().forEach(field -> errors.remove(field.key()));
                model.resetMaterials();
                rebuildWidgets();
            }).setTooltip(help("reset_materials"));
            model.materials().forEach(this::field);
            // 材料列表从入口行下方开始
            return y + step;
        }
        // 筛选开关放在入口行右半列
        button("overrides", left + half, y, half, tr(overrides ? "overrides" : "all"), () -> {
            overrides = !overrides;
            navigate(Const.BLOCKS);
        }).setTooltip(help("overrides"));
        // 将搜索框移至入口行下方
        y += step;
        input(left, y, span, "search", tr("search"), help("search"), query, text -> {
            query = text;
            refreshSearch = true;
            return true;
        });
        // 在搜索行下方放置新增规则表单
        y += step;
        input(left, y, idWidth, "rule", tr("block_tags").append(" · #minecraft:logs"), help("rule"), rule, text -> {
            rule = text;
            return text.isEmpty() || ConfigEditorModel.validId(text.startsWith("#") ? text.substring(1) : text);
        });
        // 倍率框紧接注册名输入框
        number(left + idWidth, y, col, "factor", "factor", factor, SurfaceRules.Const.MAX_FACTOR, value -> factor = value);
        // 添加按钮贴齐规则行右侧
        button("add_rule", left + span - step, y, step, Component.literal("+"), () -> {
            if (errors.containsKey("rule") || errors.containsKey("factor") || !model.putRule(rule, rule.startsWith("#"), factor)) return;
            errors.remove(rule);
            rule = "";
            rebuildWidgets();
        }).setTooltip(help("add_rule"));
        directory();
        // 方块目录从新增规则行下方开始
        return y + step;
    }

    // 首次进入时快照注册表，搜索不重复扫描游戏标签
    private void directory() {
        String filter = query.strip().toLowerCase(Locale.ROOT);

        if (registry.isEmpty()) {
            for (var block : BuiltInRegistries.BLOCK) {
                registry.add(new BlockEntry(BuiltInRegistries.BLOCK.getKey(block).toString(),
                    BuiltInRegistries.BLOCK.wrapAsHolder(block).tags().map(tag -> tag.location().toString()).toList()));
            }
            registry.forEach(entry -> registered.put(entry.id(), entry));
            registry.sort(Comparator.comparing(BlockEntry::id));
        }
        model.draft().blockTags.forEach((id, value) -> {
            if (id.contains(filter)) rows.add(y -> block(y, new BlockRow(id, value, true, true)));
        });
        // 保留当前整合包未安装的方块规则以便清理
        for (String id : model.draft().blocks.keySet()) {
            if (id.contains(filter) && !registered.containsKey(id)) {
                rows.add(y -> block(y, new BlockRow(id, model.draft().blocks.get(id), true, false)));
            }
        }
        for (BlockRow row : model.search(registry, query, overrides)) rows.add(y -> block(y, row));
    }

    // 直接修改倍率即创建覆盖，重置后重新显示继承值
    private void block(int y, BlockRow row) {
        // 在注册名右侧预留倍率与重置空间
        int col = span / 4;
        // 注册名列扣除倍率框和重置按钮的宽度
        int idWidth = span - col - step;
        String id = row.id();
        MutableComponent name = Component.literal(id);
        EditBox box;

        if (row.overridden()) name.withStyle(ChatFormatting.GREEN);
        label(left, y, idWidth, name).setTooltip(Tooltip.create(name.copy().append("\n").append(tr("tip.factor"))));
        // 将倍率框对齐注册名列右边界
        box = number(left + idWidth, y, col, id, "factor", row.factor(), SurfaceRules.Const.MAX_FACTOR, value -> {
            model.putRule(id, row.tag(), value);
            name.withStyle(ChatFormatting.GREEN);
            if (row.tag()) refreshFactors();
        });
        if (!row.tag()) visibleFactors.put(id, box);
        // 重置按钮固定在方块行最右侧
        button("remove/" + id, left + span - step, y, step, Component.literal("↺"), () -> {
            errors.remove(id);
            model.removeRule(row);
            rebuildWidgets();
        }).setTooltip(help("remove_rule"));
    }

    // 标签变化只更新本页未覆盖的方块，保留未完成的编辑
    private void refreshFactors() {
        BlockEntry entry;

        refreshingFactors = true;
        try {
            for (var field : visibleFactors.entrySet()) {
                entry = registered.get(field.getKey());
                if (entry == null || errors.containsKey(entry.id()) || model.draft().blocks.containsKey(entry.id())) continue;
                field.getValue().setValue(Double.toString(model.draft().blockFactor(entry.id(), entry.tags())));
            }
        } finally {
            refreshingFactors = false;
        }
    }

    // 合并搜索与权威状态刷新，仅搜索变化需要回到首页
    @Override
    public void tick() {
        super.tick();
        if (!needsRefresh(saving, refreshSearch, authorityActive, authority())) return;
        retainedKey = focusedKey(controls, getFocused());
        if (refreshSearch) pager.page = 0;
        refreshSearch = false;
        retainedInput = getFocused() instanceof EditBox box ? box : null;
        try {
            rebuildWidgets();
            setFocused(controls.get(retainedKey));
        } finally {
            retainedInput = null;
            retainedKey = null;
        }
    }

    // 重置只影响草稿
    private void reset() {
        failure = null;
        model.reset();
        errors.clear();
        biome = dimension = rule = query = "";
        wet = dry = 0;
        factor = 1;
        navigate(tab);
    }

    // 写盘期间冻结控件，失败时留在原页
    private void commit() {
        if (!save.active || saving) return;
        if (!model.valid()) {
            failure = tr("invalid").withStyle(ChatFormatting.RED);
            updateStatus();
            return;
        }
        failure = null;
        saving = true;
        rebuildWidgets();
        saveResult(rules.save(model, minecraft), this::applyRules, minecraft).thenAcceptAsync(this::finish, minecraft);
    }

    // 写盘成功后在客户端主线程发起重载，服务端拒绝调度或异常完成也按失败处理
    static CompletableFuture<Integer> saveResult(CompletableFuture<Boolean> saved,
            Supplier<CompletableFuture<Boolean>> reload, Executor client) {
        return saved.exceptionally(error -> false).thenComposeAsync(success -> {
            if (!success) return CompletableFuture.completedFuture(SaveResult.WRITE_FAILED);
            return reload.get().thenApply(loaded -> loaded ? SaveResult.OK : SaveResult.RELOAD_FAILED);
        }, client).exceptionally(error -> SaveResult.RELOAD_FAILED);
    }

    // 失败时保留草稿和错误提示，允许修复外部文件后重试
    private void finish(int result) {
        saving = false;
        if (closed) return;
        if (result == SaveResult.OK) {
            onClose();
            return;
        }
        failure = result == SaveResult.RELOAD_FAILED
            ? tr("save").append(" ✓ · ").append(Component.translatable("dirtyshoe.command.reload_failed").withStyle(ChatFormatting.RED))
            : Component.translatable("dirtyshoe.command.save_failed").withStyle(ChatFormatting.RED);
        rebuildWidgets();
    }

    // 仅在单边模式写入物理参数，集成服通过服务端队列重载
    private CompletableFuture<Boolean> applyRules() {
        DirtyShoeEngine engine = engine();
        MinecraftServer server = minecraft.getSingleplayerServer();

        if (engine != null && !engine.session.isServerHandled()) {
            engine.applyLocalArmorCheck(rules.armorCheck());
            engine.dirtRateMultiplier = rules.dirtRateMultiplier();
        }
        return server == null ? CompletableFuture.completedFuture(true) : ServerAdapter.reloadRules(server);
    }

    // 写盘期间若断线切屏，完成回调不能盖住新界面
    @Override
    public void removed() {
        closed = true;
        super.removed();
    }

    // 取消和退出键均不提交草稿
    @Override
    public void onClose() {
        if (!saving) restore(parent);
    }
}
