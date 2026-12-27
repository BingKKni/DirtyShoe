package io.github.bingkkni.dirtyshoe.core.server;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

// 零游戏依赖的服务端多语言资源加载器，按语言码缓存并在缺失时回退英文模板
public final class ServerI18n {
    // 默认语言代码与资源路径常量
    public static final class Const {
        public static final int MAX_LOCALE_LENGTH = 32; // 语言标识长度上限
        public static final int CACHE_LIMIT = 128; // 含缺失资源的缓存上限
        public static final String FALLBACK_LOCALE = "en_us"; // 缺省回退语言码
        public static final String LANG_PREFIX = "/assets/dirtyshoe/lang/"; // 类路径语言文件目录前缀
        public static final String LANG_SUFFIX = ".json"; // 语言文件扩展名
        private static final Pattern SAFE_LOCALE = Pattern.compile("[a-z0-9_]+"); // 允许的语言码字符集，防止路径穿越

        private Const() {}
    }

    private static final Gson GSON = new Gson(); // 语言 JSON 解析器
    public static final ServerI18n DEFAULT = new ServerI18n(ServerI18n.class::getResourceAsStream); // 默认类路径翻译器

    private final Map<String, String> overrides;
    private final Map<String, Map<String, String>> localized;
    private final Map<String, Map<String, String>> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final Function<String, InputStream> resourceLoader;

    // 使用指定资源流加载器初始化多语言缓存实例
    public ServerI18n(Function<String, InputStream> resourceLoader) {
        this(resourceLoader, Map.of(), Map.of());
    }

    // 使用插件提供的默认消息和分语言覆写
    public ServerI18n(Map<String, String> overrides, Map<String, Map<String, String>> localized) {
        this(ServerI18n.class::getResourceAsStream, overrides, localized);
    }

    // 独立保存消息快照，避免重载期间读取半更新的映射
    private ServerI18n(Function<String, InputStream> loader, Map<String, String> overrides,
                       Map<String, Map<String, String>> localized) {
        Map<String, Map<String, String>> copy = new HashMap<>();

        resourceLoader = loader;
        this.overrides = Map.copyOf(overrides);
        localized.forEach((locale, map) -> copy.put(normalizeLocale(locale), Map.copyOf(map)));
        this.localized = Map.copyOf(copy);
    }

    // 同名目录兼容既有配置，独立语言目录优先
    public static ServerI18n load(Path configDir) throws IOException {
        Path file = configDir.resolve("dirtyshoe_messages.json");
        Map<String, Map<String, String>> localized = new HashMap<>();
        loadDirectory(configDir.resolve("dirtyshoe_messages"), localized);
        loadDirectory(configDir.resolve("dirtyshoe_lang"), localized);
        return new ServerI18n(Files.exists(file) ? readOverrides(file) : Map.of(), localized);
    }

    // 逐键合并同一语言的覆写，拒绝非法文件名
    private static void loadDirectory(Path directory, Map<String, Map<String, String>> localized) throws IOException {
        String locale;

        if (Files.isDirectory(directory)) {
            try (var paths = Files.newDirectoryStream(directory, "*.json")) {
                for (Path path : paths) {
                    locale = path.getFileName().toString();
                    locale = locale.substring(0, locale.length() - Const.LANG_SUFFIX.length());
                    if (locale.length() <= Const.MAX_LOCALE_LENGTH && Const.SAFE_LOCALE.matcher(locale).matches()) {
                        localized.computeIfAbsent(locale, ignored -> new HashMap<>()).putAll(readOverrides(path));
                    }
                }
            }
        }
    }

    // 只接受字符串消息，格式错误交由调用方报告重载失败
    private static Map<String, String> readOverrides(Path path) throws IOException {
        Map<String, String> values = new HashMap<>();
        JsonObject object = GSON.fromJson(Files.readString(path), JsonObject.class);

        if (object == null) throw new IOException("Empty messages: " + path);
        for (var entry : object.entrySet()) {
            if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) {
                throw new IOException("Invalid message: " + entry.getKey());
            }
            values.put(entry.getKey(), entry.getValue().getAsString());
        }
        return values;
    }

    // 通过默认类路径加载器格式化指定语言的翻译文本
    public static String tr(String locale, String key, Object... args) {
        return DEFAULT.format(locale, key, args);
    }

    // 将客户端语言码归一化为小写下划线形式并过滤非法字符
    public static String normalizeLocale(String locale) {
        String normalized;

        if (locale == null || locale.length() > Const.MAX_LOCALE_LENGTH || locale.isBlank()) return Const.FALLBACK_LOCALE;
        normalized = locale.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return Const.SAFE_LOCALE.matcher(normalized).matches() ? normalized : Const.FALLBACK_LOCALE;
    }

    // 查询并格式化指定语言的翻译键，缺失语言或键时自动回退至默认语言
    public String format(String locale, String key, Object... args) {
        String normalized;
        String template;

        if (key == null) return "";
        normalized = normalizeLocale(locale);
        template = localized.getOrDefault(normalized, Map.of()).get(key);
        if (template == null) template = overrides.get(key);
        if (template == null) template = loadLocale(normalized).get(key);
        if (template == null && !Const.FALLBACK_LOCALE.equals(normalized)) {
            template = loadLocale(Const.FALLBACK_LOCALE).get(key);
        }
        if (template == null) return key;
        if (args == null || args.length == 0) return template;
        try {
            return String.format(Locale.ROOT, template, args);
        } catch (IllegalFormatException ex) {
            return template;
        }
    }

    // 惰性读取并缓存单个语言文件，缺失或损坏时缓存空映射以避免重复读取
    private synchronized Map<String, String> loadLocale(String normalizedLocale) {
        Map<String, String> values = cache.computeIfAbsent(normalizedLocale, this::readLocale);

        if (cache.size() > Const.CACHE_LIMIT) cache.remove(cache.keySet().iterator().next());
        return values;
    }

    // 从资源流解析语言 JSON 中的字符串键值对
    private Map<String, String> readLocale(String normalizedLocale) {
        String path = Const.LANG_PREFIX + normalizedLocale + Const.LANG_SUFFIX;
        InputStream stream = resourceLoader.apply(path);
        JsonElement parsed;
        JsonObject object;
        Map<String, String> map;

        if (stream == null) return Map.of();
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            parsed = GSON.fromJson(reader, JsonElement.class);
            if (parsed == null || !parsed.isJsonObject()) return Map.of();
            object = parsed.getAsJsonObject();
            map = new HashMap<>(object.size() * 2);
            for (var entry : object.entrySet()) {
                if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
                    map.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
            return Collections.unmodifiableMap(map);
        } catch (Exception ex) {
            return Map.of();
        }
    }
}
