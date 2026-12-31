package io.github.bingkkni.dirtyshoe.core.protocol;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

// 带版本头与字节上限保护的二进制编解码器；贴图原始颜色从不写入存档或网络
public final class DirtyShoeCodec {
    // 二进制魔数、格式版本及防炸包容量上限常量
    public static final class Const {
        public static final int MAGIC = 0x44534831; // 存档文件魔数头
        public static final int FORMAT_VERSION = 1; // 二进制存档格式版本号
        private static final int STORED_CLIMATE = -1; // 从存档流中读取布局标记
        public static final int THUNDER_CLIMATE_MARKER = 0x7d; // 含有效雷暴标志的存档布局
        public static final int FIRE_CLIMATE_MARKER = 0x7e; // 含火焰余热和着火标志的存档布局
        public static final int EXTENDED_CLIMATE_MARKER = 0x7f; // 与旧版护甲布尔位互斥的存档标记
        public static final int MAX_DECOMPRESSED_BYTES = 2 * 1024 * 1024; // 解压后最大允许字节数
        public static final int MAX_ENCODED_BYTES = MAX_DECOMPRESSED_BYTES + 65536; // 压缩后最大允许字节数
        public static final int MAX_ARMOR_ENTRIES = 4096; // 单文件允许存储的最大护甲条目数
        public static final int MAX_STRING_LENGTH = 4096; // 单个序列化字符串最大长度

        private Const() {}
    }

    // 二进制存档文件类型编号
    public static final class FileKind {
        public static final int PLAYER = 1; // 服务端单个玩家存档
        public static final int CLIENT_SERVER = 2; // 客户端本地服务器缓存存档
        public static final int ARMOR_STORE = 3; // 服务端世界级护甲脏污字典

        private FileKind() {}
    }

    // 玩家皮肤脏污、气候快照与预算标量的完整持久化结构
    public record PlayerPersistenceData(
        SoilLayer inner,
        SoilLayer outer,
        Climate.Snapshot climate,
        boolean armorCheck,
        int armorOverride,
        long contacts,
        double dustBudget,
        double stain0,
        double stain1
    ) {
        // 捕获当前玩家状态为独立拷贝，避免后续模拟修改污染已捕获快照
        public static PlayerPersistenceData capture(SoilState state, Climate climate) {
            return new PlayerPersistenceData(
                copyLayer(state.inner),
                copyLayer(state.outer),
                climate.snapshot(),
                state.armorCheck,
                state.armorOverride,
                state.contacts(),
                state.dustBudget(),
                state.stainBudget(SoilState.Const.CHANNEL_LOW),
                state.stainBudget(SoilState.Const.CHANNEL_HIGH)
            );
        }

        // 按当前配置重新解析持久化覆写，保留快照中的其余标量
        public PlayerPersistenceData resolveArmorCheck(boolean globalConfig) {
            return new PlayerPersistenceData(inner, outer, climate,
                SoilState.ArmorOverride.resolve(armorOverride, globalConfig), armorOverride,
                contacts, dustBudget, stain0, stain1);
        }

        // 生成一份全干净的默认玩家持久化数据
        public static PlayerPersistenceData empty() {
            return capture(new SoilState(0L), new Climate());
        }

        // 校验玩家标量并深拷贝净化像素数组，避免信任外部状态
        public static PlayerPersistenceData copyAndValidate(PlayerPersistenceData p) throws IOException {
            if (p == null) throw new IOException("Null player data");
            p.validate();
            return new PlayerPersistenceData(
                sanitizeLayer(p.inner),
                sanitizeLayer(p.outer),
                p.climate,
                p.armorCheck,
                p.armorOverride,
                p.contacts,
                p.dustBudget,
                p.stain0,
                p.stain1
            );
        }

        // 预算只保存未结算的小数部分，防止异常积压随存档传递
        private void validate() throws IOException {
            if (inner == null || outer == null || climate == null || !climate.valid() || contacts < 0
                    || !SoilState.ArmorOverride.valid(armorOverride)
                    || !SoilState.validBudget(dustBudget) || !SoilState.validBudget(stain0) || !SoilState.validBudget(stain1)) {
                throw new IOException("Invalid player state");
            }
        }

        // 按线协议量化精度重建干净的脏污层，与网络编解码保持一致且脱离调用方引用
        public static SoilLayer sanitizeLayer(SoilLayer src) {
            SoilLayer out = new SoilLayer();

            if (src.isEmpty()) return out;
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                if (src.dirty(i)) {
                    // 按全精度量化后再还原为浮点，确保内存值与写盘值完全一致
                    out.restorePixel(
                        i,
                        Math.max(1, quantize(src.depth[i], 65535)) / 65535f,
                        quantize(src.loose[i], 65535) / 65535f,
                        src.tint[i],
                        src.hits(i)
                    );
                }
            }
            return out;
        }

        // 将持久化数据恢复到目标脏污状态与气候实例，保留目标原有的贴图原色
        public void applyTo(SoilState state, Climate targetClimate) {
            state.inner.copyFrom(inner);
            state.outer.copyFrom(outer);
            targetClimate.restore(climate);
            state.restoreScalars(armorCheck, contacts, dustBudget, stain0, stain1);
            state.armorOverride = armorOverride;
        }
    }

    // 单件已穿戴护甲的规范签名与脏污层快照
    public record EquippedArmorSnapshot(String signature, SoilLayer soil) {}

    // 客户端连接未装模组服务器时的本地复合存档结构
    public record ClientServerPersistenceData(
        PlayerPersistenceData player,
        EquippedArmorSnapshot boots,
        EquippedArmorSnapshot leggings
    ) {}

    // 带容量上限的字节输出流，在序列化阶段即截断超限数据而非等到压缩阶段
    static final class BoundedOutput extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        // 写入单字节并在超限时抛出异常
        @Override
        public void write(int value) throws IOException {
            if (bytes.size() >= Const.MAX_DECOMPRESSED_BYTES) throw new IOException("Data exceeds limit");
            bytes.write(value);
        }

        // 写入字节区间并在超限时抛出异常
        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            if (length > Const.MAX_DECOMPRESSED_BYTES - bytes.size()) throw new IOException("Data exceeds limit");
            bytes.write(data, offset, length);
        }

        // 导出当前已写入的字节数组
        byte[] toByteArray() {
            return bytes.toByteArray();
        }
    }

    // 二进制负载写入回调接口
    @FunctionalInterface
    private interface Writer {
        // 将具体数据结构写入流
        void write(DataOutputStream out) throws IOException;
    }

    // 线程局部复用压缩与解压器，避免高频编解码反复分配原生 zlib 内存
    private static final ThreadLocal<Deflater> DEFLATER = ThreadLocal.withInitial(() -> new Deflater(Deflater.BEST_SPEED)); // 按线程复用压缩器
    private static final ThreadLocal<Inflater> INFLATER = ThreadLocal.withInitial(Inflater::new); // 按线程复用解压器

    private DirtyShoeCodec() {}

    // 仅接受标准格式的护甲标识，统一跨端查表键
    public static String normalizeArmorId(String id) {
        if (id == null || id.length() != 36) return null;
        for (int i = 0; i < id.length(); i++) {
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (id.charAt(i) != '-') return null;
            } else if (!HexFormat.isHexDigit(id.charAt(i))) return null;
        }
        return id.toLowerCase(Locale.ROOT);
    }

    // 线协议布尔位只接受明确的开关值，不能把任意非零字节当作真
    public static boolean readFlag(DataInput in) throws IOException {
        int flag = in.readUnsignedByte();

        if (flag > 1) throw new IOException("Invalid boolean flag");
        return flag != 0;
    }

    // 创建一份独立拷贝的脏污层
    public static SoilLayer copyLayer(SoilLayer src) {
        SoilLayer result = new SoilLayer();

        result.copyFrom(src);
        return result;
    }

    // 使用 Zlib 极速档压缩原始字节数组
    public static byte[] compress(byte[] raw) throws IOException {
        ByteArrayOutputStream bytes;
        Deflater deflater;

        if (raw.length > Const.MAX_DECOMPRESSED_BYTES) throw new IOException("Data exceeds limit");
        // 预估压缩输出容量并限制初始分配
        bytes = new ByteArrayOutputStream(Math.min(raw.length + 16, 4096));
        deflater = DEFLATER.get();
        deflater.reset();
        try {
            try (var out = new DeflaterOutputStream(bytes, deflater)) {
                out.write(raw);
            }
        } finally {
            // 始终重置以释放输入缓冲区引用，防止线程局部长期持有大数组
            deflater.reset();
        }
        return bytes.toByteArray();
    }

    // 解压完整 Zlib 字节数组
    public static byte[] decompress(byte[] compressed) throws IOException {
        if (compressed == null) throw new IOException("Null compressed data");
        return decompress(compressed, 0, compressed.length, Const.MAX_DECOMPRESSED_BYTES);
    }

    // 带解压字节上限保护的 Zlib 区间解压，防御压缩炸弹攻击
    public static byte[] decompress(byte[] compressed, int offset, int length, int maxDecompressedBytes) throws IOException {
        int read;
        byte[] buffer = new byte[4096];
        ByteArrayOutputStream bytes;
        ByteArrayInputStream input;
        Inflater inflater;

        // 通过减法检查输入切片以免下标溢出
        if (compressed == null || offset < 0 || length < 0 || offset > compressed.length - length
                || maxDecompressedBytes < 0 || maxDecompressedBytes > Const.MAX_DECOMPRESSED_BYTES) {
            throw new IOException("Invalid decompression bounds");
        }
        if (length > Const.MAX_ENCODED_BYTES) throw new IOException("Compressed data exceeds limit");
        // 按压缩长度预估初始缓冲容量，不按外部输入无限预分配
        bytes = new ByteArrayOutputStream(Math.min(Math.max(64, length * 2), Math.min(8192, maxDecompressedBytes)));
        inflater = INFLATER.get();
        inflater.reset();
        input = new ByteArrayInputStream(compressed, offset, length);
        try (var in = new InflaterInputStream(input, inflater)) {
            while ((read = in.read(buffer)) != -1) {
                // 追加前检查剩余解压额度
                if (bytes.size() > maxDecompressedBytes - read) {
                    throw new IOException("Inflated data exceeds limit");
                }
                bytes.write(buffer, 0, read);
            }
            // 同时检查解压器预读的尾部与底层尚未读入的数据
            if (!inflater.finished() || inflater.getRemaining() != 0 || input.available() != 0) {
                throw new IOException("Invalid compressed stream");
            }
        } finally {
            inflater.reset();
        }
        return bytes.toByteArray();
    }

    // 按线协议量化精度比较污渍，视觉对比忽略浮尘和命中次数
    public static boolean sameLayer(SoilLayer a, SoilLayer b, boolean visual) {
        int scale = visual ? 255 : 65535;

        if (a == b) return true;
        if (a == null || a.isEmpty()) return b == null || b.isEmpty();
        if (b == null || a.dirtyCount() != b.dirtyCount()) return false;
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (a.dirty(i) != b.dirty(i)) return false;
            if (!a.dirty(i)) continue;
            // 非空像素在线上至少保留最小非零浓度
            if (a.tint[i] != b.tint[i] || Math.max(1, quantize(a.depth[i], scale)) != Math.max(1, quantize(b.depth[i], scale))) return false;
            if (!visual && (a.hits(i) != b.hits(i) || quantize(a.loose[i], scale) != quantize(b.loose[i], scale))) return false;
        }
        return true;
    }

    // 将浮点比例量化为指定量程的整型值
    static int quantize(float value, int scale) {
        // 将单位区间量化为有界整数
        return Float.isNaN(value) ? 0 : Math.max(0, Math.min(scale, Math.round(value * scale)));
    }

    // 写入 RGB 三字节颜色通道
    private static void writeRgb(DataOutput out, int color) throws IOException {
        // 按红绿蓝顺序从高位依次写出颜色分量
        out.writeByte(color >> 16);
        out.writeByte(color >> 8);
        out.writeByte(color);
    }

    // 读取 RGB 三字节颜色并拼装为整型颜色值
    private static int readRgb(DataInput in) throws IOException {
        // 按大端顺序合并无符号颜色分量
        return (in.readUnsignedByte() << 16) | (in.readUnsignedByte() << 8) | in.readUnsignedByte();
    }

    // 以完整精度写入脏污层（含深度、松散量、色调与命中次数）
    public static void writeLayerFull(DataOutput out, SoilLayer layer) throws IOException {
        writeLayer(out, layer, false);
    }

    // 以紧凑视觉精度写入脏污层（仅含深度与色调，用于广播给附近玩家）
    public static void writeLayerVisual(DataOutput out, SoilLayer layer) throws IOException {
        writeLayer(out, layer, true);
    }

    // 稀疏编码脏污层：仅写出脏像素，且绝不将已脏像素向下量化成零
    private static void writeLayer(DataOutput out, SoilLayer layer, boolean visual) throws IOException {
        int count = layer.dirtyCount();

        out.writeShort(count);
        if (count == 0) return;
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (!layer.dirty(i)) continue;
            out.writeShort(i);
            // 极浅污渍至少量化为最小非零步进，避免对端解码后脏计数与条目数不一致
            if (visual) {
                out.writeByte(Math.max(1, quantize(layer.depth[i], 255)));
            } else {
                out.writeShort(Math.max(1, quantize(layer.depth[i], 65535)));
                out.writeShort(quantize(layer.loose[i], 65535));
            }
            writeRgb(out, layer.tint[i]);
            if (!visual) out.writeByte(layer.hits(i));
        }
    }

    // 读取完整精度脏污层
    public static SoilLayer readLayerFull(DataInput in) throws IOException {
        return readLayer(in, false);
    }

    // 读取视觉精度脏污层
    public static SoilLayer readLayerVisual(DataInput in) throws IOException {
        return readLayer(in, true);
    }

    // 解码稀疏脏污层，严格拒绝越界或重复像素索引
    private static SoilLayer readLayer(DataInput in, boolean visual) throws IOException {
        int count = in.readUnsignedShort();
        int index;
        int color;
        float depth;
        float loose;
        boolean[] seen;
        SoilLayer layer = new SoilLayer();

        if (count > LegPixel.Const.COUNT) throw new IOException("Invalid pixel count");
        if (count == 0) return layer;
        seen = new boolean[LegPixel.Const.COUNT];
        for (int n = 0; n < count; n++) {
            index = in.readUnsignedShort();
            if (index >= LegPixel.Const.COUNT || seen[index]) {
                throw new IOException("Invalid/duplicate pixel index");
            }
            seen[index] = true;
            // 按对应模式的量程反量化回浮点浓度与松散度
            depth = visual ? in.readUnsignedByte() / 255f : in.readUnsignedShort() / 65535f;
            // 视觉快照省略浮灰，完整快照恢复浮灰比例
            loose = visual ? 0.0f : in.readUnsignedShort() / 65535f;
            color = readRgb(in);
            if (visual) layer.applyVisualPixel(index, depth, color);
            else layer.restorePixel(index, depth, loose, color, in.readUnsignedByte());
        }
        return layer;
    }

    // 序列化完整气候快照的全部字段
    public static void writeClimate(DataOutput out, Climate.Snapshot s) throws IOException {
        writeClimate(out, s, false);
    }

    // 仅持久化布局在扩展字段前插入标记
    private static void writeClimate(DataOutput out, Climate.Snapshot s, boolean persistent) throws IOException {
        if (s == null || !s.valid()) throw new IOException("Invalid climate");
        out.writeDouble(s.waterAge());
        out.writeDouble(s.rainBonus());
        out.writeDouble(s.snowBonus());
        out.writeDouble(s.lavaProtection());
        out.writeDouble(s.interval());
        out.writeDouble(s.activity());
        out.writeBoolean(s.wasWater());
        out.writeBoolean(s.wasLava());
        out.writeBoolean(s.wasRain());
        out.writeBoolean(s.wasSnow());
        out.writeDouble(s.automaticWet());
        out.writeDouble(s.automaticDry());
        out.writeDouble(s.wet());
        out.writeDouble(s.dry());
        out.writeInt(s.wetManualLevel());
        out.writeDouble(s.wetManualRemaining());
        out.writeInt(s.dryManualLevel());
        out.writeDouble(s.dryManualRemaining());
        if (persistent) out.writeByte(Const.THUNDER_CLIMATE_MARKER);
        out.writeDouble(s.dimensionWetValue());
        out.writeDouble(s.dimensionDryValue());
        out.writeBoolean(s.wetManualHideParticles());
        out.writeBoolean(s.dryManualHideParticles());
        out.writeDouble(s.rainDecay());
        out.writeDouble(s.fireProtection());
        out.writeBoolean(s.wasFire());
        out.writeBoolean(s.wasOnFire());
        out.writeBoolean(s.wasThunder());
    }

    // 反序列化气候快照并校验物理范围及手动时长
    public static Climate.Snapshot readClimate(DataInput in) throws IOException {
        return readClimateFields(in, Const.THUNDER_CLIMATE_MARKER).climate();
    }

    // 旧版存档的护甲开关同时承担布局判别职责
    private record ClimateFields(Climate.Snapshot climate, boolean armorCheck, boolean legacy) {}

    // 网络固定读取完整气候字段，存档按首个扩展字节唯一确定布局
    private static ClimateFields readClimateFields(DataInput in, int layout) throws IOException {
        int wetLevel;
        int dryLevel;
        int next;
        double waterAge = readFinite(in);
        double rainBonus = readFinite(in);
        double snowBonus = readFinite(in);
        double lavaProtection = readFinite(in);
        double interval = readFinite(in);
        double activity = readFinite(in);
        double automaticWet;
        double automaticDry;
        double wet;
        double dry;
        double wetRemaining;
        double dryRemaining;
        double dimensionWet;
        double dimensionDry;
        boolean persistent = layout == Const.STORED_CLIMATE;
        boolean wasWater = readFlag(in);
        boolean wasLava = readFlag(in);
        boolean wasRain = readFlag(in);
        boolean wasSnow = readFlag(in);
        boolean legacy;
        boolean hasFire;
        boolean hasThunder;
        Climate.Snapshot snapshot;

        automaticWet = readFinite(in);
        automaticDry = readFinite(in);
        wet = readFinite(in);
        dry = readFinite(in);
        wetLevel = in.readInt();
        wetRemaining = readFinite(in);
        dryLevel = in.readInt();
        dryRemaining = readFinite(in);
        next = persistent ? in.readUnsignedByte() : layout;
        hasThunder = next == Const.THUNDER_CLIMATE_MARKER;
        hasFire = hasThunder || next == Const.FIRE_CLIMATE_MARKER;
        legacy = next == 0 || next == 1;
        if (!legacy && !hasFire && next != Const.EXTENDED_CLIMATE_MARKER) throw new IOException("Invalid climate marker");
        dimensionWet = legacy ? 0.0 : readFinite(in);
        // 旧档只在自动干燥明显超过岩浆分量时恢复常驻维度源
        dimensionDry = legacy ? automaticDry > lavaProtection + Climate.Const.DIMENSION_EPSILON ? automaticDry : 0.0 : readFinite(in);
        snapshot = new Climate.Snapshot(waterAge, rainBonus, snowBonus, lavaProtection, interval, activity,
            wasWater, wasLava, wasRain, wasSnow, automaticWet, automaticDry, wet, dry,
            wetLevel, wetRemaining, dryLevel, dryRemaining, dimensionWet, dimensionDry,
            !legacy && readFlag(in), !legacy && readFlag(in), legacy ? Climate.Const.RAIN_DECAY : readFinite(in),
            hasFire ? readFinite(in) : 0.0, hasFire && readFlag(in), hasFire && readFlag(in), hasThunder && readFlag(in));
        if (!snapshot.valid()) throw new IOException("Invalid climate");
        return new ClimateFields(snapshot, legacy ? next == 1 : persistent && readFlag(in), legacy);
    }

    // 读取单个双精度浮点数并拦截 NaN 与无穷大
    private static double readFinite(DataInput in) throws IOException {
        double value = in.readDouble();

        if (!Double.isFinite(value)) throw new IOException("Non-finite scalar");
        return value;
    }

    // 写入完整玩家持久化数据
    public static void writePlayerData(DataOutput out, PlayerPersistenceData p) throws IOException {
        p.validate();
        writeLayerFull(out, p.inner());
        writeLayerFull(out, p.outer());
        writeClimate(out, p.climate(), true);
        out.writeBoolean(p.armorCheck());
        out.writeByte(p.armorOverride());
        out.writeLong(p.contacts());
        out.writeDouble(p.dustBudget());
        out.writeDouble(p.stain0());
        out.writeDouble(p.stain1());
    }

    // 读取完整玩家持久化数据
    public static PlayerPersistenceData readPlayerData(DataInput in) throws IOException {
        SoilLayer inner = readLayerFull(in);
        SoilLayer outer = readLayerFull(in);
        ClimateFields fields = readClimateFields(in, Const.STORED_CLIMATE);
        PlayerPersistenceData data = new PlayerPersistenceData(
            inner, outer, fields.climate(), fields.armorCheck(),
            fields.legacy() ? (fields.armorCheck() ? SoilState.ArmorOverride.ENABLE : SoilState.ArmorOverride.DISABLE) : in.readUnsignedByte(),
            in.readLong(),
            readFinite(in),
            readFinite(in),
            readFinite(in)
        );

        data.validate();
        return data;
    }

    // 写入可选的已穿戴护甲快照
    public static void writeSnapshot(DataOutput out, EquippedArmorSnapshot s) throws IOException {
        out.writeBoolean(s != null);
        if (s != null) {
            writeString(out, s.signature());
            writeLayerFull(out, s.soil());
        }
    }

    // 读取可选的已穿戴护甲快照
    public static EquippedArmorSnapshot readSnapshot(DataInput in) throws IOException {
        return readFlag(in) ? new EquippedArmorSnapshot(readString(in), readLayerFull(in)) : null;
    }

    // 写入客户端无服务端模式下的本地复合数据
    public static void writeClientServerData(DataOutput out, ClientServerPersistenceData p) throws IOException {
        writePlayerData(out, p.player());
        writeSnapshot(out, p.boots());
        writeSnapshot(out, p.leggings());
    }

    // 读取客户端无服务端模式下的本地复合数据
    public static ClientServerPersistenceData readClientServerData(DataInput in) throws IOException {
        return new ClientServerPersistenceData(readPlayerData(in), readSnapshot(in), readSnapshot(in));
    }

    // 写入带长度上限保护的 UTF 字符串
    public static void writeString(DataOutput out, String value) throws IOException {
        if (value == null || value.length() > Const.MAX_STRING_LENGTH) throw new IOException("Invalid string");
        out.writeUTF(value);
    }

    // 读取并校验长度不超过上限的 UTF 字符串
    public static String readString(DataInput in) throws IOException {
        String value = in.readUTF();

        if (value.length() > Const.MAX_STRING_LENGTH) throw new IOException("String exceeds limit");
        return value;
    }

    // 写出护甲脏污字典，自动跳过全干净条目并在多条时按键排序以保证字节输出确定
    public static void writeArmorStore(DataOutput out, Map<String, SoilLayer> armor) throws IOException {
        int count = 0;

        // 文件头只统计需要实际写出的非空层
        for (SoilLayer soil : armor.values()) {
            if (soil != null && !soil.isEmpty()) count++;
        }
        if (count > Const.MAX_ARMOR_ENTRIES) throw new IOException("Too many armor pieces");
        out.writeInt(count);
        if (count == 0) return;
        if (count == 1) {
            for (var entry : armor.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                    writeString(out, entry.getKey());
                    writeLayerFull(out, entry.getValue());
                    return;
                }
            }
            return;
        }
        for (var entry : new TreeMap<>(armor).entrySet()) {
            if (entry.getValue() == null || entry.getValue().isEmpty()) continue;
            writeString(out, entry.getKey());
            writeLayerFull(out, entry.getValue());
        }
    }

    // 读取护甲脏污字典，拒绝超限数量与重复护甲 ID，自动滤除干净条目
    public static Map<String, SoilLayer> readArmorStore(DataInput in) throws IOException {
        int count = in.readInt();
        String id;
        SoilLayer soil;
        Map<String, SoilLayer> armor;
        Set<String> seen;

        if (count < 0 || count > Const.MAX_ARMOR_ENTRIES) throw new IOException("Invalid armor count");
        armor = new LinkedHashMap<>();
        seen = new HashSet<>();
        for (int i = 0; i < count; i++) {
            id = readString(in);
            soil = readLayerFull(in);
            if (!seen.add(id)) throw new IOException("Duplicate armor ID");
            if (!soil.isEmpty()) armor.put(id, soil);
        }
        return armor;
    }

    // 封装文件头（魔数、版本与文件类型）并执行 Zlib 压缩
    private static byte[] encode(int kind, Writer writer) throws IOException {
        BoundedOutput bytes = new BoundedOutput();

        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(Const.MAGIC);
            out.writeByte(Const.FORMAT_VERSION);
            out.writeByte(kind);
            writer.write(out);
        }
        return compress(bytes.toByteArray());
    }

    // 解压并校验文件头魔数、格式版本与预期文件类型
    private static DataInputStream open(byte[] bytes, int kind) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(decompress(bytes)));

        if (in.readInt() != Const.MAGIC || in.readUnsignedByte() != Const.FORMAT_VERSION || in.readUnsignedByte() != kind) {
            throw new IOException("Unsupported DirtyShoe file");
        }
        return in;
    }

    // 校验数据流已完整消费，拒绝包含尾部残留字节的损坏数据
    static void requireEnd(DataInputStream in) throws IOException {
        if (in.read() != -1) throw new IOException("Trailing data");
    }

    // 编码服务端单个玩家存档文件
    public static byte[] encodePlayerData(PlayerPersistenceData data) throws IOException {
        return encode(FileKind.PLAYER, out -> writePlayerData(out, data));
    }

    // 解码服务端单个玩家存档文件
    public static PlayerPersistenceData decodePlayerData(byte[] bytes) throws IOException {
        PlayerPersistenceData player;

        try (var in = open(bytes, FileKind.PLAYER)) {
            player = readPlayerData(in);
            requireEnd(in);
            return player;
        }
    }

    // 编码客户端本地服务器缓存文件
    public static byte[] encodeClientServerData(ClientServerPersistenceData data) throws IOException {
        return encode(FileKind.CLIENT_SERVER, out -> writeClientServerData(out, data));
    }

    // 解码客户端本地服务器缓存文件
    public static ClientServerPersistenceData decodeClientServerData(byte[] bytes) throws IOException {
        ClientServerPersistenceData data;

        try (var in = open(bytes, FileKind.CLIENT_SERVER)) {
            data = readClientServerData(in);
            requireEnd(in);
            return data;
        }
    }

    // 编码世界级护甲脏污存储文件
    public static byte[] encodeArmorStore(Map<String, SoilLayer> armor) throws IOException {
        return encode(FileKind.ARMOR_STORE, out -> writeArmorStore(out, armor));
    }

    // 解码世界级护甲脏污存储文件
    public static Map<String, SoilLayer> decodeArmorStore(byte[] bytes) throws IOException {
        Map<String, SoilLayer> result;

        try (var in = open(bytes, FileKind.ARMOR_STORE)) {
            result = readArmorStore(in);
            requireEnd(in);
            return result;
        }
    }
}
