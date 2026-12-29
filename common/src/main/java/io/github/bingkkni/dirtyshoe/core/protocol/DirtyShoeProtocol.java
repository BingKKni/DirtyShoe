package io.github.bingkkni.dirtyshoe.core.protocol;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.WetParticleModel;
import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.UUID;

// 服务端权威线协议 v2 编解码器，帧格式为 [操作码][压缩标志][有界消息体]
public final class DirtyShoeProtocol {
    // 协议版本、通道标识及传输压缩阈值常量
    public static final class Const {
        public static final int PROTOCOL_VERSION = 2; // 线协议版本号
        public static final int COMPRESS_OFF = 0; // 未压缩帧标志
        public static final int COMPRESS_ON = 1; // 已启用 Zlib 压缩帧标志
        public static final int MIN_COMPRESS_BYTES = 8; // 尝试压缩的最小原始字节阈值
        public static final int MAX_C2S_BYTES = 32768; // 客户端上行自定义负载硬上限
        public static final String CHANNEL_NAMESPACE = "dirtyshoe"; // 网络通道命名空间
        public static final String CHANNEL_PATH = "sync"; // 网络通道路径名
        public static final String CHANNEL_ID = CHANNEL_NAMESPACE + ":" + CHANNEL_PATH; // 完整网络通道标识

        private Const() {}
    }

    // 线协议消息操作码定义
    public static final class Opcode {
        public static final int SERVER_HELLO = 1; // 服务端握手通告
        public static final int CLIENT_HELLO = 2; // 客户端握手响应或主动敲门
        public static final int SKIN_UPDATE = 3; // 客户端皮肤遮罩与裤腿显示更新
        public static final int SELF_STATE = 4; // 服务端下发自身气候快照与倍率指标
        public static final int REMOTE_VISUAL = 5; // 服务端下发自身或附近玩家可视脏污
        public static final int REMOTE_CLEAR = 6; // 服务端通知清除离场或超距玩家视觉

        private Opcode() {}
    }

    // 所有 v2 协议消息的封闭父接口，确保编译期穷举分发
    public sealed interface Message permits
        ServerHello, ClientHello, SkinUpdate, SelfState, RemoteVisual, RemoteClear {}

    // 服务端握手包，通告当前由服务端权威模拟及协议版本
    public record ServerHello(int protocolVersion) implements Message {}

    // 客户端握手响应或敲门包，可选携带初始皮肤遮罩
    public record ClientHello(int protocolVersion, SkinMask skinMask) implements Message {}

    // 客户端皮肤加载完成、换肤或切换左右裤腿外层显示时的轻量遮罩更新包
    public record SkinUpdate(SkinMask skinMask) implements Message {}

    // 服务端向已认证客户端同步其自身气候快照与当前地面/综合/配置倍率
    public record SelfState(
        Climate.Snapshot climate,
        double ground,
        double currentMultiplier,
        double dirtRateMultiplier,
        boolean showHudEffects
    ) implements Message {}

    // 服务端向已认证客户端下发自身或视野内玩家（含纯净客户端）的可视脏污层
    public record RemoteVisual(
        UUID playerUuid,
        boolean armorCheck,
        SoilLayer innerVisual,
        SoilLayer outerVisual,
        String bootsId,
        SoilLayer bootsVisual,
        String leggingsId,
        SoilLayer leggingsVisual,
        int wetParticleLevel
    ) implements Message {}

    // 通知客户端清除离场、超距、跨维度或死亡的远端玩家缓存
    public record RemoteClear(UUID playerUuid) implements Message {}

    private DirtyShoeProtocol() {}

    // 写入 UUID 高低位长整型
    private static void writeUuid(DataOutput out, UUID id) throws IOException {
        if (id == null) throw new IOException("Null UUID");
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    // 读取 UUID 高低位长整型
    private static UUID readUuid(DataInput in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    // 写入非负有限双精度标量
    private static void writeMetric(DataOutput out, double value) throws IOException {
        if (!Double.isFinite(value) || value < 0.0) throw new IOException("Invalid metric value");
        out.writeDouble(value);
    }

    // 读取并校验非负有限双精度标量
    private static double readMetric(DataInput in) throws IOException {
        double value = in.readDouble();

        if (!Double.isFinite(value) || value < 0.0) throw new IOException("Invalid metric value");
        return value;
    }

    // 本端只生成当前协议的握手，禁止将收到的异版版本头回写到线上
    private static void writeVersion(DataOutput out, int version) throws IOException {
        if (version != Const.PROTOCOL_VERSION) throw new IOException("Unsupported outgoing protocol version");
        out.writeInt(version);
    }

    // 读取定长皮肤遮罩并严格校验字节长度与字段范围
    private static SkinMask readSkinMask(DataInput in) throws IOException {
        byte[] bytes = new byte[SkinMask.Const.ENCODED_BYTES];

        in.readFully(bytes);
        return SkinMask.decode(bytes);
    }

    // 写入可选护甲 ID 与视觉精简脏污层
    private static void writeArmor(DataOutput out, String id, SoilLayer soil) throws IOException {
        boolean present = id != null && soil != null;

        out.writeBoolean(present);
        if (present) {
            DirtyShoeCodec.writeString(out, id);
            DirtyShoeCodec.writeLayerVisual(out, soil);
        }
    }

    // 读取可选护甲 ID 与视觉精简脏污层
    private static DirtyShoeCodec.EquippedArmorSnapshot readArmor(DataInput in) throws IOException {
        if (!DirtyShoeCodec.readFlag(in)) return null;
        return new DirtyShoeCodec.EquippedArmorSnapshot(
            DirtyShoeCodec.readString(in),
            DirtyShoeCodec.readLayerVisual(in)
        );
    }

    // 判断操作码是否属于允许客户端上行的消息类型
    private static boolean isClientToServer(int opcode) {
        return opcode == Opcode.CLIENT_HELLO || opcode == Opcode.SKIN_UPDATE;
    }

    // 将协议消息编码为带自适应 Zlib 压缩的二进制帧
    public static byte[] encode(Message message) throws IOException {
        int opcode;
        boolean useCompression;
        byte[] raw;
        byte[] compressed;
        byte[] body;
        byte[] result;
        DirtyShoeCodec.BoundedOutput bytes = new DirtyShoeCodec.BoundedOutput();
        DataOutputStream out = new DataOutputStream(bytes);

        if (message instanceof ServerHello m) {
            opcode = Opcode.SERVER_HELLO;
            writeVersion(out, m.protocolVersion());
            out.writeBoolean(false);
            out.writeBoolean(false);
        } else if (message instanceof ClientHello m) {
            opcode = Opcode.CLIENT_HELLO;
            writeVersion(out, m.protocolVersion());
            if (m.skinMask() != null) out.write(m.skinMask().encode());
        } else if (message instanceof SkinUpdate m) {
            if (m.skinMask() == null) throw new IOException("Null skin mask");
            opcode = Opcode.SKIN_UPDATE;
            out.write(m.skinMask().encode());
        } else if (message instanceof SelfState m) {
            opcode = Opcode.SELF_STATE;
            DirtyShoeCodec.writeClimate(out, m.climate());
            writeMetric(out, m.ground());
            writeMetric(out, m.currentMultiplier());
            writeMetric(out, m.dirtRateMultiplier());
            out.writeBoolean(m.showHudEffects());
        } else if (message instanceof RemoteVisual m) {
            opcode = Opcode.REMOTE_VISUAL;
            writeUuid(out, m.playerUuid());
            out.writeBoolean(m.armorCheck());
            DirtyShoeCodec.writeLayerVisual(out, m.innerVisual());
            DirtyShoeCodec.writeLayerVisual(out, m.outerVisual());
            writeArmor(out, m.bootsId(), m.bootsVisual());
            writeArmor(out, m.leggingsId(), m.leggingsVisual());
            out.writeByte(checkParticleLevel(m.wetParticleLevel()));
        } else if (message instanceof RemoteClear m) {
            opcode = Opcode.REMOTE_CLEAR;
            writeUuid(out, m.playerUuid());
        } else {
            throw new IOException("Unknown message");
        }
        out.flush();
        raw = bytes.toByteArray();
        // 仅在压缩确实缩短字节数时启用压缩，避免小帧额外膨胀
        compressed = raw.length > Const.MIN_COMPRESS_BYTES ? DirtyShoeCodec.compress(raw) : raw;
        useCompression = compressed.length < raw.length;
        body = useCompression ? compressed : raw;
        result = new byte[2 + body.length];
        result[0] = (byte) opcode;
        result[1] = (byte) (useCompression ? Const.COMPRESS_ON : Const.COMPRESS_OFF);
        System.arraycopy(body, 0, result, 2, body.length);
        if (isClientToServer(opcode) && result.length >= Const.MAX_C2S_BYTES) {
            throw new IOException("C2S payload exceeds limit");
        }
        return result;
    }

    // 严格放行客户端允许上行的操作码并拦截超限包（在进入解压器前执行）
    public static Message decodeClient(byte[] payload) throws IOException {
        if (payload == null || payload.length < 2 || payload.length >= Const.MAX_C2S_BYTES
                || !isClientToServer(Byte.toUnsignedInt(payload[0]))) {
            throw new IOException("Invalid client packet");
        }
        return decode(payload);
    }

    // 下行同样在解压前校验方向，不能把上行握手或遮罩当作服务端消息
    public static Message decodeServer(byte[] payload) throws IOException {
        if (payload == null || payload.length < 2) throw new IOException("Invalid server packet");
        return switch (Byte.toUnsignedInt(payload[0])) {
            case Opcode.SERVER_HELLO, Opcode.SELF_STATE, Opcode.REMOTE_VISUAL, Opcode.REMOTE_CLEAR -> decode(payload);
            default -> throw new IOException("Invalid server opcode");
        };
    }

    // 校验帧头与长度上限并将二进制帧解码为对应协议消息
    public static Message decode(byte[] payload) throws IOException {
        int opcode;
        int flag;
        int version;
        int rawLength;
        ByteArrayInputStream bodyStream;
        DataInputStream in;
        Message result;

        if (payload == null || payload.length < 2 || payload.length > DirtyShoeCodec.Const.MAX_ENCODED_BYTES) {
            throw new IOException("Invalid payload length");
        }
        opcode = payload[0] & 255;
        flag = payload[1] & 255;
        if (flag > Const.COMPRESS_ON) throw new IOException("Invalid compression flag");
        if (isClientToServer(opcode) && payload.length >= Const.MAX_C2S_BYTES) {
            throw new IOException("C2S payload exceeds limit");
        }
        if (flag == Const.COMPRESS_ON) {
            bodyStream = new ByteArrayInputStream(DirtyShoeCodec.decompress(payload, 2, payload.length - 2,
                isClientToServer(opcode) ? Const.MAX_C2S_BYTES - 2 : DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES));
            if (isClientToServer(opcode) && bodyStream.available() >= Const.MAX_C2S_BYTES - 2) {
                throw new IOException("Inflated C2S payload exceeds limit");
            }
        } else {
            rawLength = payload.length - 2;
            if (rawLength > DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES) throw new IOException("Body exceeds limit");
            bodyStream = new ByteArrayInputStream(payload, 2, rawLength);
        }
        in = new DataInputStream(bodyStream);
        if (opcode == Opcode.SERVER_HELLO || opcode == Opcode.CLIENT_HELLO) {
            version = in.readInt();
            if (version <= 0) throw new IOException("Invalid protocol version");
            // 异版只比较有界帧内的公共版本头，不按本版字段解释或校验其余内容
            if (version != Const.PROTOCOL_VERSION) {
                return opcode == Opcode.SERVER_HELLO ? new ServerHello(version) : new ClientHello(version, null);
            }
        }
        result = switch (opcode) {
            case Opcode.SERVER_HELLO -> {
                DirtyShoeCodec.readFlag(in);
                DirtyShoeCodec.readFlag(in);
                yield new ServerHello(Const.PROTOCOL_VERSION);
            }
            case Opcode.CLIENT_HELLO -> new ClientHello(Const.PROTOCOL_VERSION, in.available() > 0 ? readSkinMask(in) : null);
            case Opcode.SKIN_UPDATE -> new SkinUpdate(readSkinMask(in));
            case Opcode.SELF_STATE -> new SelfState(
                DirtyShoeCodec.readClimate(in),
                readMetric(in),
                readMetric(in),
                readMetric(in),
                DirtyShoeCodec.readFlag(in)
            );
            case Opcode.REMOTE_VISUAL -> readRemoteVisual(in);
            case Opcode.REMOTE_CLEAR -> new RemoteClear(readUuid(in));
            default -> throw new IOException("Unknown opcode: " + opcode);
        };
        DirtyShoeCodec.requireEnd(in);
        return result;
    }

    // 双向校验水花等级
    private static int checkParticleLevel(int level) throws IOException {
        if (level < 0 || level > WetParticleModel.Const.MAX_LEVEL) throw new IOException("Invalid wet particle level");
        return level;
    }

    // 解码 RemoteVisual 消息体（目标 UUID 与皮肤/护甲视觉精简层）
    private static RemoteVisual readRemoteVisual(DataInputStream in) throws IOException {
        boolean check;
        UUID id = readUuid(in);
        SoilLayer inner;
        SoilLayer outer;
        DirtyShoeCodec.EquippedArmorSnapshot boots;
        DirtyShoeCodec.EquippedArmorSnapshot leggings;

        check = DirtyShoeCodec.readFlag(in);
        inner = DirtyShoeCodec.readLayerVisual(in);
        outer = DirtyShoeCodec.readLayerVisual(in);
        boots = readArmor(in);
        leggings = readArmor(in);
        return new RemoteVisual(
            id, check, inner, outer,
            boots == null ? null : boots.signature(),
            boots == null ? null : boots.soil(),
            leggings == null ? null : leggings.signature(),
            leggings == null ? null : leggings.soil(),
            checkParticleLevel(in.readUnsignedByte())
        );
    }
}
