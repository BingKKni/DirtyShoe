package io.github.bingkkni.dirtyshoe.core.server;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

// 零游戏依赖的服务端多语言资源加载器，按语言码缓存并在缺失时回退英文模板
public final class ServerI18n {
    // 默认语言代码与资源路径常量
    public static final class Const {
        public static final String FALLBACK_LOCALE = "en_us"; // 缺省回退语言码
        public static final String LANG_PREFIX = "/assets/dirtyshoe/lang/"; // 类路径语言文件目录前缀
        public static final String LANG_SUFFIX = ".json"; // 语言文件扩展名
        private static final Pattern SAFE_LOCALE = Pattern.compile("[a-z0-9_]+"); // 允许的语言码字符集，防止路径穿越

        private Const() {}
    }

    private static final Gson GSON = new Gson(); // 语言 JSON 解析器
    public static final ServerI18n DEFAULT = new ServerI18n(ServerI18n.class::getResourceAsStream); // 默认类路径翻译器

    private final Function<String, InputStream> resourceLoader;
    private final ConcurrentHashMap<String, Map<String, String>> cache = new ConcurrentHashMap<>();

    // 使用指定资源流加载器初始化多语言缓存实例
    public ServerI18n(Function<String, InputStream> resourceLoader) {
        this.resourceLoader = resourceLoader;
    }

    // 通过默认类路径加载器格式化指定语言的翻译文本
    public static String tr(String locale, String key, Object... args) {
        return DEFAULT.format(locale, key, args);
    }

    // 将客户端语言码归一化为小写下划线形式并过滤非法字符
    public static String normalizeLocale(String locale) {
        String normalized;

        if (locale == null || locale.isBlank()) return Const.FALLBACK_LOCALE;
        normalized = locale.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return Const.SAFE_LOCALE.matcher(normalized).matches() ? normalized : Const.FALLBACK_LOCALE;
    }

    // 查询并格式化指定语言的翻译键，缺失语言或键时自动回退至默认语言
    public String format(String locale, String key, Object... args) {
        String normalized;
        String template;

        if (key == null) return "";
        normalized = normalizeLocale(locale);
        template = loadLocale(normalized).get(key);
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
    private Map<String, String> loadLocale(String normalizedLocale) {
        return cache.computeIfAbsent(normalizedLocale, this::readLocale);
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
