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
    private static final class Const {
        static final int GENERAL = 0; // 通用页
        static final int RAIN = 1; // 降雨页
        static final int DIMENSIONS = 2; // 维度页
        static final int BLOCKS = 3; // 方块页
        static final int ROW = 22; // 标准行距
        static final int MAX_WIDTH = 520; // 表单宽度上限
        static final int ERROR = 0xffff5555; // 非法输入颜色
        static final int NORMAL = 0xffe0e0e0; // 正常输入颜色
        static final int MAX_TEXT = 1024; // 注册名输入长度上限
        static final int MIN_WIDTH = 240; // 最窄表单宽度
        static final int MIN_STEP = 16; // 输入框可容纳文字的最小行距
        static final int ROWS = 8; // 含联机提示和操作栏的最大必需行数
        static final List<String> TABS = List.of("general", "rain", "dimensions", "blocks"); // 导航顺序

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
    private boolean refreshSearch;
    private boolean refreshingFactors;
    private boolean closed;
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
    private Component failure;
    private Button status;
    private Button save;
    private EditBox search;

    // 每轮重建重新计算页数，拒绝已离开当前页的翻页操作
    static final class Pager {
        int page;
        int pages;

        // 根据当前可见行数收紧页码边界
        void resize(int count, int size) {
            // 向上取整并保留空目录首页
            pages = Math.max(1, (count + size - 1) / size);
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
    record Layout(int span, int step, int footer) {
        // 将可用高度分配给固定行和可翻页区域
        static Layout fit(int width, int height) {
            // 扣除上下边距后平分必需行
            int step = Math.min(Const.ROW, Math.max(Const.MIN_STEP, (height - 6) / Const.ROWS));

            // 底部两行始终留给翻页和保存操作
            return new Layout(Math.max(1, Math.min(width - 10, Const.MAX_WIDTH)), step, height - step * 2 - 3);
        }

        // 五行页头之后至少能放下一行内容
        boolean fits() {
            // 按行距推算必需内容的下边界，检查底栏是否留足空间
            return span >= Const.MIN_WIDTH && footer >= 3 + step * (Const.ROWS - 2);
        }

        // 只计算底栏上方完整的行
        int capacity(int top) {
            // 将首行到底栏的可用高度按行距取整，至少保留一行
            return Math.max(1, (footer - top) / step);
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
    private Button button(int x, int y, int w, Component text, Runnable action) {
        Button button = Button.builder(text, clicked -> {
            if (clicked.active && children().contains(clicked)) action.run();
        }).bounds(x, y, Math.max(1, w - 2), Math.max(1, step - 2)).build();

        if (font.width(text) > w - 10) button.setTooltip(Tooltip.create(text));
        button.active = !saving;
        return addRenderableWidget(button);
    }

    // 固定标签不会响应点击
    private void label(int x, int y, int w, Component text) {
        StringWidget label = new StringWidget(x, y, Math.max(1, w - 2), Math.max(1, step - 2), text, font);

        if (font.width(text) > w - 4) label.setTooltip(Tooltip.create(text));
        addRenderableWidget(label);
    }

    // 校验每次输入并保留尚未写入草稿的非法文本
    private EditBox input(int x, int y, int w, String key, Component hint, String value, Predicate<String> change) {
        EditBox box = new EditBox(font, x + 1, y + 1, Math.max(1, w - 4), Math.max(1, step - 4), hint);

        box.setMaxLength(Math.max(Const.MAX_TEXT, value.length()));
        box.setValue(errors.getOrDefault(key, value));
        if (font.width(hint) <= box.getWidth() - 8) box.setHint(hint);
        box.setTooltip(Tooltip.create(hint));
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
    private EditBox number(int x, int y, int w, String key, Component name, double value, double max, DoubleConsumer write) {
        String range = rangeHint(max);
        EditBox box = input(x, y, w, key, name.copy().append(" [" + range + "]"), Double.toString(value),
            text -> ConfigEditorModel.number(text, max, write));

        // 原版不会裁剪空框提示，完整字段名仅保留在悬停说明中
        box.setHint(font.width(range) <= box.getWidth() - 8 ? Component.literal(range) : null);
        return box;
    }

    // 非法输入可跨页保留，任何一处错误都会阻止提交
    private void updateStatus() {
        boolean pending = !dimension.isEmpty() || !rule.isEmpty() || !biome.isEmpty();
        Component message = !errors.isEmpty() ? tr("invalid").withStyle(ChatFormatting.RED)
            : pending ? tr("pending").withStyle(ChatFormatting.YELLOW) : failure != null ? failure : getTitle();

        status.setMessage(message);
        status.setTooltip(Tooltip.create(message));
        save.active = !saving && errors.isEmpty() && !pending;
    }

    // 切换分区时从首屏开始
    private void navigate(int target) {
        tab = target;
        pager.page = 0;
        refreshSearch = false;
        rebuildWidgets();
    }

    // 将可用高度分配给页头、表单和固定操作栏
    @Override
    protected void init() {
        int y = 3;
        int size;
        int third;
        int quarter;
        Layout layout = Layout.fit(width, height);
        DirtyShoeEngine engine = engine();

        setFocused(null);
        // 将表单居中并平分底栏和导航宽度
        span = layout.span();
        left = (width - span) / 2;
        step = layout.step();
        third = span / 3;
        quarter = span / 4;
        closed = false;
        rows.clear();
        visibleFactors.clear();
        search = null;
        if (!layout.fits()) {
            refreshSearch = false;
            // 窗口缩小时保留编辑状态，只显示放大窗口提示
            step = Math.max(1, Math.min(step, height));
            label(left, Math.max(0, (height - step) / 2), span,
                span < 90 ? Component.literal("↔") : Component.literal("↔ " + (Const.MIN_WIDTH + 10) + " × " + (Const.MIN_STEP * Const.ROWS + 6) + " ↕"));
            return;
        }
        if (engine != null && engine.session.isServerHandled() && minecraft.getSingleplayerServer() == null) {
            button(left, y, span, tr("authority").withStyle(ChatFormatting.GOLD), () -> {}).active = false;
            y += step;
        }
        for (int i = 0; i < Const.TABS.size(); i++) {
            addTab(i, y, quarter);
        }
        y += step;
        switch (tab) {
            case Const.GENERAL -> general();
            case Const.RAIN -> model.rain().forEach(this::field);
            case Const.DIMENSIONS -> y = dimensions(y);
            case Const.BLOCKS -> y = blocks(y);
        }
        // 保留底部翻页和操作空间，删除末页最后一项时退回有效页
        size = layout.capacity(y);
        pager.resize(rows.size(), size);
        // 按页码映射到行索引
        for (int i = pager.page * size; i < Math.min(rows.size(), (pager.page + 1) * size); i++) {
            rows.get(i).accept(y);
            y += step;
        }
        // 分页状态与保存操作始终贴近底边
        y = layout.footer();
        button(left, y, step, Component.literal("<"), () -> flip(-1)).active = !saving && pager.page > 0;
        label(left + step, y, step * 3, Component.literal((pager.page + 1) + "/" + pager.pages));
        button(left + step * 4, y, step, Component.literal(">"), () -> flip(1)).active = !saving && pager.page + 1 < pager.pages;
        status = button(left + step * 5, y, span - step * 5, getTitle(), () -> {});
        status.active = false;
        y += step;
        button(left, y, third, tr("reset"), this::reset);
        button(left + third, y, third, tr("cancel"), this::onClose);
        save = button(left + third * 2, y, span - third * 2, tr("save"), this::commit);
        updateStatus();
    }

    // 当前标签高亮显示
    private void addTab(int index, int y, int width) {
        MutableComponent title = tr(Const.TABS.get(index));

        if (index == tab) title.withStyle(ChatFormatting.YELLOW);
        button(left + index * width, y, width, title, () -> navigate(index));
    }

    // 只实例化当前页的控件
    private void flip(int delta) {
        if (!saving && pager.flip(delta)) rebuildWidgets();
    }

    // 将数值字段绑定到同一行的名称和输入框
    private void field(Field field) {
        rows.add(y -> {
            label(left, y, span * 2 / 3, tr(field.key()));
            number(left + span * 2 / 3, y, span / 3, field.key(), tr(field.key()), field.value(), field.max(), field.write());
        });
    }

    // 使用原版开关译文
    private void toggle(String key, boolean value, Consumer<Boolean> change) {
        rows.add(y -> button(left, y, span, tr(key).append("  ").append(Component.translatable(value ? "options.on" : "options.off")), () -> {
            change.accept(!value);
            rebuildWidgets();
        }));
    }

    // 通用设置、消息策略及浑水群系列表
    private void general() {
        boolean follow;
        DirtyShoeConfig config = model.draft();

        follow = MessageMode.FOLLOW_CLIENT.equals(config.messageMode);

        toggle("armor_check", config.armorCheck, value -> config.armorCheck = value);
        toggle("show_hud_effects", config.showHudEffects, value -> config.showHudEffects = value);
        field(new Field("dirt_rate_multiplier", config.dirtRateMultiplier, SurfaceRules.Const.MAX_FACTOR, value -> config.dirtRateMultiplier = value));
        toggle("require_client_mod", config.requireClientMod, value -> config.requireClientMod = value);
        rows.add(y -> button(left, y, span, tr("message_mode").append("  ").append(tr(follow ? "follow_client" : "server_only")), () -> {
            config.messageMode = follow ? MessageMode.SERVER_ONLY : MessageMode.FOLLOW_CLIENT;
            rebuildWidgets();
        }));
        rows.add(y -> {
            label(left, y, span / 2, tr("server_locale"));
            input(left + span / 2, y, span / 2, "locale", tr("server_locale"), config.serverLocale, text -> {
                if (!ConfigEditorModel.validLocale(text)) return false;
                config.serverLocale = text;
                return true;
            });
        });
        rows.add(y -> {
            input(left, y, span - step, "biome", tr("dirty_water_biomes").append(" · minecraft:swamp"), biome, text -> {
                biome = text;
                return text.isEmpty() || ConfigEditorModel.validId(text) && !config.dirtyWaterBiomes.contains(text);
            });
            button(left + span - step, y, step, Component.literal("+"), () -> {
                if (model.addBiome(biome)) {
                    biome = "";
                    errors.remove("biome");
                }
                rebuildWidgets();
            });
        });
        for (String id : config.dirtyWaterBiomes) rows.add(y -> {
            label(left, y, span - step, Component.literal(id));
            button(left + span - step, y, step, Component.literal("×"), () -> {
                config.dirtyWaterBiomes.remove(id);
                if (id.equals(biome)) errors.remove("biome");
                rebuildWidgets();
            });
        });
    }

    // 维度表头同时标明两列强度，新条目与现有规则使用同一布局
    private int dimensions(int y) {
        // 预留删除按钮及两列等宽强度框
        int col = span / 5;
        int idWidth = span - col * 2 - step;
        String current = currentDimension();

        if (!ConfigEditorModel.validId(current)) label(left, y, idWidth, tr("dimensions"));
        else button(left, y, idWidth, tr("current"), () -> {
            DimensionClimate climate = model.currentDimension(current);

            dimension = current;
            wet = climate.wet;
            dry = climate.dry;
            errors.remove("dimension");
            errors.remove("wet");
            errors.remove("dry");
            rebuildWidgets();
        });
        label(left + idWidth, y, col, tr("wet"));
        label(left + idWidth + col, y, col, tr("dry"));
        y += step;
        input(left, y, idWidth, "dimension", Component.literal("minecraft:overworld"), dimension, text -> {
            dimension = text;
            return text.isEmpty() || ConfigEditorModel.validId(text);
        });
        number(left + idWidth, y, col, "wet", tr("wet"), wet, Climate.Const.MAX_WET, value -> wet = value);
        number(left + idWidth + col, y, col, "dry", tr("dry"), dry, 1, value -> dry = value);
        button(left + span - step, y, step, Component.literal("+"), () -> {
            if (errors.containsKey("wet") || errors.containsKey("dry") || !ConfigEditorModel.validId(dimension)) return;
            model.putDimension(dimension, wet, dry);
            errors.remove("wet/" + dimension);
            errors.remove("dry/" + dimension);
            dimension = "";
            wet = dry = 0;
            rebuildWidgets();
        });
        model.draft().dimensions.forEach((id, climate) -> rows.add(row -> climate(row, idWidth, col, id, climate)));
        return y + step;
    }

    // 删除规则时同时丢弃对应的非法文本
    private void climate(int y, int idWidth, int col, String id, DimensionClimate climate) {
        label(left, y, idWidth, Component.literal(id));
        number(left + idWidth, y, col, "wet/" + id, tr("wet"), climate.wet, Climate.Const.MAX_WET, v -> climate.wet = v);
        number(left + idWidth + col, y, col, "dry/" + id, tr("dry"), climate.dry, 1, v -> climate.dry = v);
        button(left + span - step, y, step, Component.literal("×"), () -> {
            errors.remove("wet/" + id);
            errors.remove("dry/" + id);
            model.removeDimension(id);
            rebuildWidgets();
        });
    }

    // 方块目录与默认档位共享分页栏
    private int blocks(int y) {
        // 子页入口平分首行，添加表单为倍率留出固定比例
        int half = span / 2;
        int col = span / 5;
        int idWidth = span - col - step;

        button(left, y, half, tr(materials ? "blocks" : "block_defaults"), () -> {
            materials = !materials;
            navigate(Const.BLOCKS);
        });
        if (materials) {
            button(left + half, y, half, tr("reset_materials"), () -> {
                model.materials().forEach(field -> errors.remove(field.key()));
                model.resetMaterials();
                rebuildWidgets();
            });
            model.materials().forEach(this::field);
            return y + step;
        }
        button(left + half, y, half, tr(overrides ? "overrides" : "all"), () -> {
            overrides = !overrides;
            navigate(Const.BLOCKS);
        });
        y += step;
        search = input(left, y, span, "search", tr("search"), query, text -> {
            query = text;
            refreshSearch = true;
            return true;
        });
        y += step;
        input(left, y, idWidth, "rule", tr("block_tags").append(" · #minecraft:logs"), rule, text -> {
            rule = text;
            return text.isEmpty() || ConfigEditorModel.validId(text.startsWith("#") ? text.substring(1) : text);
        });
        number(left + idWidth, y, col, "factor", tr("blocks"), factor, SurfaceRules.Const.MAX_FACTOR, value -> factor = value);
        button(left + span - step, y, step, Component.literal("+"), () -> {
            if (errors.containsKey("rule") || errors.containsKey("factor") || !model.putRule(rule, rule.startsWith("#"), factor)) return;
            errors.remove(rule);
            rule = "";
            rebuildWidgets();
        });
        directory();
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
        int idWidth = span - col - step;
        String id = row.id();
        MutableComponent name = Component.literal(id);
        EditBox box;

        if (row.overridden()) name.withStyle(ChatFormatting.GREEN);
        label(left, y, idWidth, name);
        box = number(left + idWidth, y, col, id, name, row.factor(), SurfaceRules.Const.MAX_FACTOR, value -> {
            model.putRule(id, row.tag(), value);
            name.withStyle(ChatFormatting.GREEN);
            if (row.tag()) refreshFactors();
        });
        if (!row.tag()) visibleFactors.put(id, box);
        button(left + span - step, y, step, Component.literal("↺"), () -> {
            errors.remove(id);
            model.removeRule(row);
            rebuildWidgets();
        });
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

    // 推迟到输入事件结束再重建，保持搜索焦点
    @Override
    public void tick() {
        int cursor;

        super.tick();
        if (refreshSearch && search != null && !saving) {
            cursor = search.getCursorPosition();
            navigate(Const.BLOCKS);
            setFocused(search);
            search.setCursorPosition(cursor);
            search.setHighlightPos(cursor);
        }
    }

    // 重置只影响草稿
    private void reset() {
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
            status.setMessage(tr("invalid").withStyle(ChatFormatting.RED));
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
