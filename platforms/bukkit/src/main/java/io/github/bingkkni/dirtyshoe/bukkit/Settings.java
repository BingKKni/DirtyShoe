package io.github.bingkkni.dirtyshoe.bukkit;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// 完整校验后一次替换物理和消息配置
record Settings(DirtyShoeConfig physics, ServerI18n messages, Database database, Redis redis) {
    // 配置模式与格式转换器
    private static final class Const {
        static final Gson JSON = new Gson(); // 复用核心配置字段名
        static final Set<String> TYPES = Set.of("file", "sqlite", "h2", "mysql", "mariadb", "postgresql", "mongodb"); // 支持的存储类型

        static final Set<String> STORAGE = Set.of("sync-enabled", "type", "server-id", "url", "username", "password",
            "maximumPoolSize", "minimumIdle", "lease-ms", "wait-ms", "armor-retention-days"); // 存储字段白名单
        static final Set<String> REDIS = Set.of("enabled", "uri", "channel"); // 通知字段白名单
        static final String LOCALE = "[a-zA-Z0-9_-]{1,32}"; // 语言文件名格式
        static final String REDIS_URI = "redis://localhost:6379"; // 默认通知端点
        static final String CHANNEL = "[A-Za-z0-9_.:-]{1,128}"; // 通知频道格式
        static final String OWNER = "[A-Za-z0-9_.-]{0,64}"; // 服务器标识格式
        static final int MAX_PORT = 65535; // 网络端口上限
        static final int POOL = 4; // 默认连接数
        static final int MAX_POOL = 64; // 连接数上限
        static final int LEASE = 30000; // 默认租期
        static final int MIN_LEASE = 1000; // 最短租期
        static final int MAX_LEASE = 600000; // 最长租期
        static final int WAIT = 1500; // 默认交接等待时间
        static final int MAX_WAIT = 15000; // 交接等待上限
        static final int DAYS = 90; // 默认护甲保留期
        static final int MAX_DAYS = 36500; // 护甲保留期上限

        static final Map<String, String> OLD_DEFAULTS = Map.of(
            "dirtyshoe.command.invalid_level", "§cLevel must be an integer between 0 and 255.",
            "dirtyshoe.command.invalid_duration", "§cEnter a non-negative whole number of seconds (0 clears the effect) or infinity.",
            "dirtyshoe.command.targets_result", "§fApplied to §a%1$s§f players; skipped §e%2$s§f unavailable/dead, §e%3$s§f without dirt.",
            "dirtyshoe.command.targets_failed", "§cNo players changed; skipped %2$s unavailable/dead, %3$s without dirt.",
            "dirtyshoe.command.save_failed", "§cFailed to save configuration; please check write permissions for plugins/DirtyShoe/config.yml.",
            "dirtyshoe.menu.effect", "Set Wet/Dry (0 to clear)",
            "dirtyshoe.menu.effect_arg", "<seconds|infinity>"
        ); // 主消息文件中历史版本的英文默认值

        private Const() {}
    }

    // 连接参数仅在启动时应用
    record Database(String type, String owner, String url, String username, String password,
                    int maximum, int idle, int lease, int waitMs, int days) {}

    // 独立通知通道
    record Redis(boolean enabled, String uri, String channel) {}

    // 拒绝重复键和任意对象反序列化
    private static JsonObject yaml(Path path) throws IOException {
        LoaderOptions options = new LoaderOptions();
        Object value;

        options.setAllowDuplicateKeys(false);
        value = new Yaml(new SafeConstructor(options)).load(Files.readString(path));
        if (!(value instanceof Map)) throw new IOException("Expected mapping in " + path);
        validateYaml(value, new IdentityHashMap<>());
        return Const.JSON.toJsonTree(value).getAsJsonObject();
    }

    // 转换前拒绝显式空值和循环别名，缺失字段仍由配置模型补齐
    private static void validateYaml(Object value, IdentityHashMap<Object, Boolean> visiting) {
        if (value == null) throw new IllegalArgumentException("Unexpected YAML null");
        if (!(value instanceof Map || value instanceof Iterable)) return;
        if (visiting.put(value, true) != null) throw new IllegalArgumentException("Recursive YAML alias");
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String)) throw new IllegalArgumentException("Expected string key");
                validateYaml(entry.getValue(), visiting);
            }
        } else if (value instanceof Iterable<?> items) {
            for (Object item : items) validateYaml(item, visiting);
        }
        visiting.remove(value);
    }

    // 限定消息值为字符串，未修改的英文模板沿用核心翻译
    private static Map<String, String> messages(Path path, boolean defaults) throws IOException {
        Map<String, String> result = new HashMap<>();
        String key;
        String value;

        for (var entry : yaml(path).entrySet()) {
            key = entry.getKey();
            value = string(entry.getValue());
            if (defaults && (value.equals(ServerI18n.tr("en_us", key)) || value.equals(Const.OLD_DEFAULTS.get(key)))) continue;
            result.put(key, value);
        }
        return result;
    }

    // 检查配置字符串类型
    private static String string(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Expected string");
        return value.getAsString();
    }

    // 兼容未配置的独立子节
    private static JsonObject section(JsonObject root, String key) {
        return root.has(key) ? root.remove(key).getAsJsonObject() : new JsonObject();
    }

    // 读取可选文本
    private static String text(JsonObject root, String key, String fallback) {
        return root.has(key) ? string(root.get(key)) : fallback;
    }

    // 禁止误将文本解释为开关
    private static boolean flag(JsonObject root, String key, boolean fallback) {
        if (!root.has(key)) return fallback;
        if (!root.getAsJsonPrimitive(key).isBoolean()) throw new IllegalArgumentException(key);
        return root.get(key).getAsBoolean();
    }

    // 校验连接数和时间范围
    private static int number(JsonObject root, String key, int fallback, int min, int max) {
        int value;

        if (!root.has(key)) return fallback;
        if (!root.getAsJsonPrimitive(key).isNumber()) throw new IllegalArgumentException(key);
        value = root.get(key).getAsBigDecimal().intValueExact();
        if (value < min || value > max) throw new IllegalArgumentException(key);
        return value;
    }

    // 限制驱动类型，避免意外连接其他数据库
    private static Database database(JsonObject root) {
        int maximum = number(root, "maximumPoolSize", Const.POOL, 1, Const.MAX_POOL);
        String type = flag(root, "sync-enabled", true) ? text(root, "type", "file") : "file";
        String owner = text(root, "server-id", "").strip();
        String url = text(root, "url", "");

        if (!Const.TYPES.contains(type) || !owner.matches(Const.OWNER)) throw new IllegalArgumentException("storage");
        if (!type.equals("file") && !(url.isEmpty() && Set.of("h2", "sqlite").contains(type))
                && !(type.equals("mongodb") ? url.matches("mongodb(\\+srv)?://.+") : url.startsWith("jdbc:" + type + ":"))) {
            throw new IllegalArgumentException("storage.url");
        }
        return new Database(type, owner, url, text(root, "username", ""), text(root, "password", ""),
            maximum, number(root, "minimumIdle", 1, 0, maximum), number(root, "lease-ms", Const.LEASE, Const.MIN_LEASE, Const.MAX_LEASE),
            number(root, "wait-ms", Const.WAIT, 0, Const.MAX_WAIT), number(root, "armor-retention-days", Const.DAYS, 0, Const.MAX_DAYS));
    }

    // 禁止缺失主机、越界端口及驱动无法解释的数据库路径
    private static Redis redis(JsonObject root) {
        String channel = text(root, "channel", "dirtyshoe-unlock");
        URI uri = URI.create(text(root, "uri", Const.REDIS_URI));

        if (uri.getHost() == null || !("redis".equals(uri.getScheme()) || "rediss".equals(uri.getScheme()))
                || uri.getPort() == 0 || uri.getPort() > Const.MAX_PORT || uri.getRawAuthority().endsWith(":")
                || uri.getQuery() != null || uri.getFragment() != null || !uri.getRawPath().matches("(/([0-9]+)?)?")
                || !channel.matches(Const.CHANNEL)) throw new IllegalArgumentException("redis");
        if (uri.getPath().length() > 1) Integer.parseInt(uri.getPath().substring(1));
        return new Redis(flag(root, "enabled", false), uri.toString(), channel);
    }

    // 对比校验后的值以拒绝非法类型、未知字段与越界数值
    private static void validate(JsonObject input, JsonObject normalized) {
        JsonElement value;
        String key;

        for (var entry : input.entrySet()) {
            key = entry.getKey();
            value = normalized.get(key);
            if (value == null) throw new IllegalArgumentException(key);
            if (value.isJsonObject()) validate(entry.getValue().getAsJsonObject(), value.getAsJsonObject());
            else if (!value.equals(entry.getValue())) throw new IllegalArgumentException(key);
        }
    }

    // 热重载期间不向现有会话发布任何中间结果
    static Settings read(Path directory) throws IOException {
        JsonObject root = yaml(directory.resolve("config.yml"));
        JsonObject storage = section(root, "storage");
        JsonObject redis = section(root, "redis");
        JsonObject tags = section(root, "blockTags");
        JsonObject normalized = new JsonObject();
        DirtyShoeConfig physics;
        Map<String, Map<String, String>> localized = new HashMap<>();
        String name;

        if (!Const.STORAGE.containsAll(storage.keySet()) || !Const.REDIS.containsAll(redis.keySet())) {
            throw new IOException("Unknown storage or redis field");
        }
        for (var entry : tags.entrySet()) {
            name = DirtyShoeConfig.normalizeTagKey(entry.getKey());
            if (!name.matches("#[a-z0-9_.-]+:[a-z0-9_./-]+") || normalized.has(name)) throw new IOException("Invalid tag " + name);
            normalized.add(name, entry.getValue());
        }
        root.add("blockTags", normalized);
        physics = Const.JSON.fromJson(root, DirtyShoeConfig.class);
        physics.sanitize();
        validate(root, Const.JSON.toJsonTree(physics).getAsJsonObject());
        if (Files.isDirectory(directory.resolve("lang"))) {
            try (var files = Files.newDirectoryStream(directory.resolve("lang"), "*.yml")) {
                for (Path file : files) {
                    name = file.getFileName().toString().replaceFirst("\\.yml$", "");
                    if (!name.matches(Const.LOCALE)) throw new IOException("Invalid locale " + name);
                    localized.put(name, messages(file, false));
                }
            }
        }
        return new Settings(physics, new ServerI18n(messages(directory.resolve("messages.yml"), true), localized),
            database(storage), redis(redis));
    }
}
