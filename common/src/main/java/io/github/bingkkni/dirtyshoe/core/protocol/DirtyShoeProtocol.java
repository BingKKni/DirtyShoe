package io.github.bingkkni.dirtyshoe.core.protocol;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// 线协议编解码器，帧格式为 [操作码][压缩标志][有界消息体]
public final class DirtyShoeProtocol {
    // 协议版本、通道标识及传输压缩阈值常量
    public static final class Const {
        public static final int PROTOCOL_VERSION = 1; // 线协议版本号
        public static final String CHANNEL_NAMESPACE = "dirtyshoe"; // 网络通道命名空间
        public static final String CHANNEL_PATH = "sync"; // 网络通道路径名
        public static final String CHANNEL_ID = CHANNEL_NAMESPACE + ":" + CHANNEL_PATH; // 完整网络通道标识
        public static final int COMPRESS_OFF = 0; // 未压缩帧标志
        public static final int COMPRESS_ON = 1; // 已启用 Zlib 压缩帧标志
        public static final int MIN_COMPRESS_BYTES = 8; // 尝试压缩的最小原始字节阈值
        public static final int MAX_C2S_BYTES = 32768; // 客户端上行自定义负载硬上限

        private Const() {}
    }

    // 线协议消息操作码定义
    public static final class Opcode {
        public static final int SERVER_HELLO = 1; // 服务端握手通告
        public static final int CLIENT_HELLO = 2; // 客户端握手与屏障确认
        public static final int RESTORE_SELF = 3; // 服务端下发玩家权威快照
        public static final int SYNC_SELF = 4; // 客户端上报自身与护甲状态
        public static final int ARMOR_DATA = 5; // 服务端增量下发单件护甲脏污
        public static final int REMOTE_VISUAL = 6; // 服务端广播附近玩家可视脏污
        public static final int REMOTE_CLEAR = 7; // 服务端通知清除远端玩家视觉
        public static final int COMMAND_ACTION = 8; // 客户端发起指令鉴权请求
        public static final int COMMAND_RESULT = 9; // 服务端返回指令执行结果

        private Opcode() {}
    }

    // 客户端指令同步动作码定义
    public static final class Action {
        public static final byte SET_COVERAGE = 1; // 设置污渍覆盖面积
        public static final byte SET_CONCENTRATION = 2; // 设置污渍浓度
        public static final byte EFFECT_WET = 3; // 设置手动潮湿效果
        public static final byte EFFECT_DRY = 4; // 设置手动干燥效果
        public static final byte ARMOR_CHECK = 5; // 切换护甲沾灰开关
        public static final byte HELP = 6; // 查看指令帮助菜单
        public static final byte CURRENT = 7; // 查看当前脏污与环境状态

        private Action() {}
    }

    // 所有协议消息的封闭父接口，保证分发时编译期穷举覆盖
    public sealed interface Message permits
        ServerHello, ClientHello, RestoreSelf, SyncSelf, ArmorData,
        RemoteVisual, RemoteClear, CommandAction, CommandResult {}

    // 服务端握手包，通告协议版本、是否多人及管理权限状态
    public record ServerHello(int protocolVersion, boolean multiplayer, boolean canUseAdminCommands) implements Message {}

    // 客户端握手包与断线屏障探测包
    public record ClientHello(int protocolVersion) implements Message {}

    // 恢复客户端自身状态与已穿戴护甲脏污的权威快照包
    public record RestoreSelf(
        DirtyShoeCodec.PlayerPersistenceData playerData,
        Map<String, SoilLayer> armorById,
        boolean multiplayer,
        boolean canUseAdminCommands
    ) implements Message {
        // 防御性拷贝为不可变字典，防止外部修改协议消息内容
        public RestoreSelf {
            armorById = Collections.unmodifiableMap(new LinkedHashMap<>(armorById));
        }
    }

    // 客户端上报自身皮肤、气候与已穿戴护甲状态包
    public record SyncSelf(
        DirtyShoeCodec.PlayerPersistenceData playerData,
        String bootsId,
        SoilLayer boots,
        String leggingsId,
        SoilLayer leggings
    ) implements Message {}

    // 服务端下发单件护甲脏污数据的增量水合包
    public record ArmorData(String armorId, SoilLayer soil) implements Message {}

    // 服务端广播附近其他玩家的可视脏污精简包
    public record RemoteVisual(
        UUID playerUuid,
        boolean armorCheck,
        SoilLayer innerVisual,
        SoilLayer outerVisual,
        String bootsId,
        SoilLayer bootsVisual,
        String leggingsId,
        SoilLayer leggingsVisual
    ) implements Message {}

    // 通知客户端清除离场、超距、跨维度或死亡玩家的远端视觉缓存
    public record RemoteClear(UUID playerUuid) implements Message {}

    // 客户端发起指令鉴权与执行请求包
    public record CommandAction(byte actionType, double doubleValue, int intValue, boolean boolValue) implements Message {}

    // 服务端返回指令鉴权与执行结果包
    public record CommandResult(
        boolean success,
        byte actionType,
        double doubleValue,
        int intValue,
        boolean boolValue,
        String message
    ) implements Message {}

    private DirtyShoeProtocol() {}

    // 写入 UUID 高低位长整型
    private static void writeUuid(DataOutput out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    // 读取 UUID 高低位长整型
    private static UUID readUuid(DataInput in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    // 写入可选护甲 ID 与脏污层，按参数区分完整精度与视觉精度
    private static void writeArmor(DataOutput out, String id, SoilLayer soil, boolean visual) throws IOException {
        boolean present = id != null && soil != null;

        out.writeBoolean(present);
        if (present) {
            DirtyShoeCodec.writeString(out, id);
            if (visual) DirtyShoeCodec.writeLayerVisual(out, soil);
            else DirtyShoeCodec.writeLayerFull(out, soil);
        }
    }

    // 读取可选护甲 ID 与脏污层
    private static DirtyShoeCodec.EquippedArmorSnapshot readArmor(DataInput in, boolean visual) throws IOException {
        if (!in.readBoolean()) return null;
        return new DirtyShoeCodec.EquippedArmorSnapshot(
            DirtyShoeCodec.readString(in),
            visual ? DirtyShoeCodec.readLayerVisual(in) : DirtyShoeCodec.readLayerFull(in)
        );
    }

    // 写入指令动作通用四元组字段
    private static void writeAction(DataOutput out, byte type, double d, int i, boolean b) throws IOException {
        out.writeByte(type);
        out.writeDouble(d);
        out.writeInt(i);
        out.writeBoolean(b);
    }

    // 判断操作码是否属于受长度硬上限约束的客户端上行包
    private static boolean isClientToServer(int opcode) {
        return opcode == Opcode.CLIENT_HELLO || opcode == Opcode.SYNC_SELF || opcode == Opcode.COMMAND_ACTION;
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
            out.writeInt(m.protocolVersion());
            out.writeBoolean(m.multiplayer());
            out.writeBoolean(m.canUseAdminCommands());
        } else if (message instanceof ClientHello m) {
            opcode = Opcode.CLIENT_HELLO;
            out.writeInt(m.protocolVersion());
        } else if (message instanceof RestoreSelf m) {
            opcode = Opcode.RESTORE_SELF;
            DirtyShoeCodec.writePlayerData(out, m.playerData());
            DirtyShoeCodec.writeArmorStore(out, m.armorById());
            out.writeBoolean(m.multiplayer());
            out.writeBoolean(m.canUseAdminCommands());
        } else if (message instanceof SyncSelf m) {
            opcode = Opcode.SYNC_SELF;
            DirtyShoeCodec.writePlayerData(out, m.playerData());
            writeArmor(out, m.bootsId(), m.boots(), false);
            writeArmor(out, m.leggingsId(), m.leggings(), false);
        } else if (message instanceof ArmorData m) {
            opcode = Opcode.ARMOR_DATA;
            DirtyShoeCodec.writeString(out, m.armorId());
            DirtyShoeCodec.writeLayerFull(out, m.soil());
        } else if (message instanceof RemoteVisual m) {
            opcode = Opcode.REMOTE_VISUAL;
            writeUuid(out, m.playerUuid());
            out.writeBoolean(m.armorCheck());
            DirtyShoeCodec.writeLayerVisual(out, m.innerVisual());
            DirtyShoeCodec.writeLayerVisual(out, m.outerVisual());
            writeArmor(out, m.bootsId(), m.bootsVisual(), true);
            writeArmor(out, m.leggingsId(), m.leggingsVisual(), true);
        } else if (message instanceof RemoteClear m) {
            opcode = Opcode.REMOTE_CLEAR;
            writeUuid(out, m.playerUuid());
        } else if (message instanceof CommandAction m) {
            opcode = Opcode.COMMAND_ACTION;
            writeAction(out, m.actionType(), m.doubleValue(), m.intValue(), m.boolValue());
        } else if (message instanceof CommandResult m) {
            opcode = Opcode.COMMAND_RESULT;
            out.writeBoolean(m.success());
            writeAction(out, m.actionType(), m.doubleValue(), m.intValue(), m.boolValue());
            DirtyShoeCodec.writeString(out, m.message());
        } else {
            throw new IOException("Unknown message");
        }
        out.flush();
        raw = bytes.toByteArray();
        // 仅当压缩体积确实小于原始负载时才启用压缩，防止极短包反而膨胀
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

    // 在进入解压器前拦截非上行操作码
    public static Message decodeClient(byte[] payload) throws IOException {
        if (payload == null || payload.length < 2 || !isClientToServer(Byte.toUnsignedInt(payload[0]))) {
            throw new IOException("Invalid client opcode");
        }
        return decode(payload);
    }

    // 校验帧头与长度上限并将二进制帧解码为对应协议消息
    public static Message decode(byte[] payload) throws IOException {
        int opcode;
        int flag;
        int rawLength;
        InputStream bodyStream;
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
            bodyStream = new ByteArrayInputStream(DirtyShoeCodec.decompress(payload, 2, payload.length - 2));
        } else {
            rawLength = payload.length - 2;
            if (rawLength > DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES) throw new IOException("Body exceeds limit");
            bodyStream = new ByteArrayInputStream(payload, 2, rawLength);
        }
        in = new DataInputStream(bodyStream);
        result = switch (opcode) {
            case Opcode.SERVER_HELLO -> new ServerHello(in.readInt(), in.readBoolean(), in.readBoolean());
            case Opcode.CLIENT_HELLO -> new ClientHello(in.readInt());
            case Opcode.RESTORE_SELF -> new RestoreSelf(
                DirtyShoeCodec.readPlayerData(in),
                DirtyShoeCodec.readArmorStore(in),
                in.readBoolean(),
                in.readBoolean()
            );
            case Opcode.SYNC_SELF -> readSyncSelf(in);
            case Opcode.ARMOR_DATA -> new ArmorData(DirtyShoeCodec.readString(in), DirtyShoeCodec.readLayerFull(in));
            case Opcode.REMOTE_VISUAL -> readRemoteVisual(in);
            case Opcode.REMOTE_CLEAR -> new RemoteClear(readUuid(in));
            case Opcode.COMMAND_ACTION -> new CommandAction(in.readByte(), in.readDouble(), in.readInt(), in.readBoolean());
            case Opcode.COMMAND_RESULT -> new CommandResult(
                in.readBoolean(), in.readByte(), in.readDouble(), in.readInt(), in.readBoolean(),
                DirtyShoeCodec.readString(in)
            );
            default -> throw new IOException("Unknown opcode: " + opcode);
        };
        DirtyShoeCodec.requireEnd(in);
        return result;
    }

    // 解码 SyncSelf 消息体（玩家完整数据与靴子/护腿完整数据）
    private static SyncSelf readSyncSelf(DataInputStream in) throws IOException {
        DirtyShoeCodec.PlayerPersistenceData player = DirtyShoeCodec.readPlayerData(in);
        DirtyShoeCodec.EquippedArmorSnapshot boots = readArmor(in, false);
        DirtyShoeCodec.EquippedArmorSnapshot leggings = readArmor(in, false);

        return new SyncSelf(
            player,
            boots == null ? null : boots.signature(),
            boots == null ? null : boots.soil(),
            leggings == null ? null : leggings.signature(),
            leggings == null ? null : leggings.soil()
        );
    }

    // 解码 RemoteVisual 消息体（目标玩家 UUID 与皮肤/护甲视觉精简层）
    private static RemoteVisual readRemoteVisual(DataInputStream in) throws IOException {
        boolean check;
        UUID id = readUuid(in);
        SoilLayer inner;
        SoilLayer outer;
        DirtyShoeCodec.EquippedArmorSnapshot boots;
        DirtyShoeCodec.EquippedArmorSnapshot leggings;

        check = in.readBoolean();
        inner = DirtyShoeCodec.readLayerVisual(in);
        outer = DirtyShoeCodec.readLayerVisual(in);
        boots = readArmor(in, true);
        leggings = readArmor(in, true);
        return new RemoteVisual(
            id, check, inner, outer,
            boots == null ? null : boots.signature(),
            boots == null ? null : boots.soil(),
            leggings == null ? null : leggings.signature(),
            leggings == null ? null : leggings.soil()
        );
    }
}
