package io.github.bingkkni.dirtyshoe.core;

import java.io.*;
import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;

/** Wire envelope: unsigned opcode, compression flag (0/1), bounded body. */
public final class DirtyShoeProtocol {
    public static final int PROTOCOL_VERSION = 1;
    public static final String CHANNEL_ID = "dirtyshoe:sync", CHANNEL_NAMESPACE = "dirtyshoe", CHANNEL_PATH = "sync";
    public static final byte ACTION_SET_COVERAGE = 1, ACTION_SET_CONCENTRATION = 2,
        ACTION_EFFECT_WET = 3, ACTION_EFFECT_DRY = 4, ACTION_ARMOR_CHECK = 5,
        ACTION_HELP = 6, ACTION_CURRENT = 7;
    private DirtyShoeProtocol() {}
    public interface Message {}
    public static final class ServerHello implements Message {
        public final int protocolVersion; public final boolean multiplayer, canUseAdminCommands;
        public ServerHello(int protocolVersion, boolean multiplayer, boolean canUseAdminCommands) {
            this.protocolVersion = protocolVersion; this.multiplayer = multiplayer; this.canUseAdminCommands = canUseAdminCommands;
        }
    }
    public static final class ClientHello implements Message {
        public final int protocolVersion;
        public ClientHello(int protocolVersion) { this.protocolVersion = protocolVersion; }
    }
    public static final class RestoreSelf implements Message {
        public final PlayerPersistenceData playerData; public final Map<String, SoilLayer> armorById;
        public final boolean multiplayer, canUseAdminCommands;
        public RestoreSelf(PlayerPersistenceData playerData, Map<String, SoilLayer> armorById, boolean multiplayer, boolean canUseAdminCommands) {
            this.playerData = playerData; this.armorById = Collections.unmodifiableMap(new LinkedHashMap<String, SoilLayer>(armorById));
            this.multiplayer = multiplayer; this.canUseAdminCommands = canUseAdminCommands;
        }
    }
    public static final class SyncSelf implements Message {
        public final PlayerPersistenceData playerData; public final String bootsId, leggingsId; public final SoilLayer boots, leggings;
        public SyncSelf(PlayerPersistenceData playerData, String bootsId, SoilLayer boots, String leggingsId, SoilLayer leggings) {
            this.playerData = playerData; this.bootsId = bootsId; this.boots = boots; this.leggingsId = leggingsId; this.leggings = leggings;
        }
    }
    public static final class ArmorData implements Message {
        public final String armorId; public final SoilLayer soil;
        public ArmorData(String armorId, SoilLayer soil) { this.armorId = armorId; this.soil = soil; }
    }
    public static final class RemoteVisual implements Message {
        public final UUID playerUuid; public final boolean armorCheck; public final SoilLayer innerVisual, outerVisual;
        public final String bootsId, leggingsId; public final SoilLayer bootsVisual, leggingsVisual;
        public RemoteVisual(UUID playerUuid, boolean armorCheck, SoilLayer innerVisual, SoilLayer outerVisual,
                String bootsId, SoilLayer bootsVisual, String leggingsId, SoilLayer leggingsVisual) {
            this.playerUuid = playerUuid; this.armorCheck = armorCheck; this.innerVisual = innerVisual; this.outerVisual = outerVisual;
            this.bootsId = bootsId; this.bootsVisual = bootsVisual; this.leggingsId = leggingsId; this.leggingsVisual = leggingsVisual;
        }
    }
    public static final class RemoteClear implements Message {
        public final UUID playerUuid;
        public RemoteClear(UUID playerUuid) { this.playerUuid = playerUuid; }
    }
    public static final class CommandAction implements Message {
        public final byte actionType; public final double doubleValue; public final int intValue; public final boolean boolValue;
        public CommandAction(byte actionType, double doubleValue, int intValue, boolean boolValue) {
            this.actionType = actionType; this.doubleValue = doubleValue; this.intValue = intValue; this.boolValue = boolValue;
        }
    }
    public static final class CommandResult implements Message {
        public final boolean success; public final byte actionType; public final double doubleValue;
        public final int intValue; public final boolean boolValue; public final String message;
        public CommandResult(boolean success, byte actionType, double doubleValue, int intValue, boolean boolValue, String message) {
            this.success = success; this.actionType = actionType; this.doubleValue = doubleValue; this.intValue = intValue;
            this.boolValue = boolValue; this.message = message;
        }
    }
    private static void uuid(DataOutput out, UUID id) throws IOException { out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits()); }
    private static UUID uuid(DataInput in) throws IOException { return new UUID(in.readLong(), in.readLong()); }
    private static void armor(DataOutput out, String id, SoilLayer soil, boolean visual) throws IOException {
        out.writeBoolean(id != null && soil != null);
        if (id != null && soil != null) { writeString(out, id); if (visual) writeLayerVisual(out, soil); else writeLayerFull(out, soil); }
    }
    private static EquippedArmorSnapshot armor(DataInput in, boolean visual) throws IOException {
        if (!in.readBoolean()) return null;
        return new EquippedArmorSnapshot(readString(in), visual ? readLayerVisual(in) : readLayerFull(in));
    }
    public static byte[] encode(Message message) throws IOException {
        BoundedOutput bytes = new BoundedOutput();
        DataOutputStream out = new DataOutputStream(bytes); int opcode;
        if (message instanceof ServerHello) {
            opcode = 1; ServerHello m = (ServerHello) message;
            out.writeInt(m.protocolVersion); out.writeBoolean(m.multiplayer); out.writeBoolean(m.canUseAdminCommands);
        } else if (message instanceof ClientHello) {
            opcode = 2; out.writeInt(((ClientHello) message).protocolVersion);
        } else if (message instanceof RestoreSelf) {
            opcode = 3; RestoreSelf m = (RestoreSelf) message; writePlayerData(out, m.playerData); writeArmorStore(out, m.armorById);
            out.writeBoolean(m.multiplayer); out.writeBoolean(m.canUseAdminCommands);
        } else if (message instanceof SyncSelf) {
            opcode = 4; SyncSelf m = (SyncSelf) message; writePlayerData(out, m.playerData);
            armor(out, m.bootsId, m.boots, false); armor(out, m.leggingsId, m.leggings, false);
        } else if (message instanceof ArmorData) {
            opcode = 5; ArmorData m = (ArmorData) message; writeString(out, m.armorId); writeLayerFull(out, m.soil);
        } else if (message instanceof RemoteVisual) {
            opcode = 6; RemoteVisual m = (RemoteVisual) message; uuid(out, m.playerUuid); out.writeBoolean(m.armorCheck);
            writeLayerVisual(out, m.innerVisual); writeLayerVisual(out, m.outerVisual);
            armor(out, m.bootsId, m.bootsVisual, true); armor(out, m.leggingsId, m.leggingsVisual, true);
        } else if (message instanceof RemoteClear) {
            opcode = 7; uuid(out, ((RemoteClear) message).playerUuid);
        } else if (message instanceof CommandAction) {
            opcode = 8; CommandAction m = (CommandAction) message;
            action(out, m.actionType, m.doubleValue, m.intValue, m.boolValue);
        } else if (message instanceof CommandResult) {
            opcode = 9; CommandResult m = (CommandResult) message; out.writeBoolean(m.success);
            action(out, m.actionType, m.doubleValue, m.intValue, m.boolValue); writeString(out, m.message);
        } else throw new IOException("Unknown message");
        out.flush();
        byte[] raw = bytes.toByteArray();
        // Zlib header (2B) + empty deflate block (2B) + Adler32 (4B) = 8B minimum; <= 8B can never shrink.
        byte[] compressed = raw.length > 8 ? compress(raw) : raw;
        boolean useCompression = compressed.length < raw.length;
        byte[] body = useCompression ? compressed : raw;
        byte[] result = new byte[2 + body.length];
        result[0] = (byte) opcode;
        result[1] = (byte) (useCompression ? 1 : 0);
        System.arraycopy(body, 0, result, 2, body.length);
        if ((opcode == 2 || opcode == 4 || opcode == 8) && result.length >= 32768) throw new IOException("C2S payload exceeds limit");
        return result;
    }
    private static void action(DataOutput out, byte type, double d, int i, boolean b) throws IOException {
        out.writeByte(type); out.writeDouble(d); out.writeInt(i); out.writeBoolean(b);
    }
    public static Message decode(byte[] payload) throws IOException {
        if (payload == null || payload.length < 2 || payload.length > MAX_ENCODED_BYTES) throw new IOException("Invalid payload length");
        int opcode = payload[0] & 255, flag = payload[1] & 255;
        if (flag > 1) throw new IOException("Invalid compression flag");
        if ((opcode == 2 || opcode == 4 || opcode == 8) && payload.length >= 32768) throw new IOException("C2S payload exceeds limit");
        InputStream bodyStream;
        if (flag == 1) {
            byte[] inflated = decompress(payload, 2, payload.length - 2);
            bodyStream = new ByteArrayInputStream(inflated);
        } else {
            int rawLen = payload.length - 2;
            if (rawLen > MAX_DECOMPRESSED_BYTES) throw new IOException("Body exceeds limit");
            bodyStream = new ByteArrayInputStream(payload, 2, rawLen);
        }
        DataInputStream in = new DataInputStream(bodyStream); Message result;
        switch (opcode) {
            case 1: result = new ServerHello(in.readInt(), in.readBoolean(), in.readBoolean()); break;
            case 2: result = new ClientHello(in.readInt()); break;
            case 3: result = new RestoreSelf(readPlayerData(in), readArmorStore(in), in.readBoolean(), in.readBoolean()); break;
            case 4: {
                PlayerPersistenceData p = readPlayerData(in); EquippedArmorSnapshot b = armor(in, false), l = armor(in, false);
                result = new SyncSelf(p, b == null ? null : b.signature, b == null ? null : b.soil,
                    l == null ? null : l.signature, l == null ? null : l.soil); break;
            }
            case 5: result = new ArmorData(readString(in), readLayerFull(in)); break;
            case 6: {
                UUID id = uuid(in); boolean check = in.readBoolean(); SoilLayer inner = readLayerVisual(in), outer = readLayerVisual(in);
                EquippedArmorSnapshot b = armor(in, true), l = armor(in, true);
                result = new RemoteVisual(id, check, inner, outer, b == null ? null : b.signature, b == null ? null : b.soil,
                    l == null ? null : l.signature, l == null ? null : l.soil); break;
            }
            case 7: result = new RemoteClear(uuid(in)); break;
            case 8: result = new CommandAction(in.readByte(), in.readDouble(), in.readInt(), in.readBoolean()); break;
            case 9: result = new CommandResult(in.readBoolean(), in.readByte(), in.readDouble(), in.readInt(), in.readBoolean(), readString(in)); break;
            default: throw new IOException("Unknown opcode: " + opcode);
        }
        requireEnd(in); return result;
    }
}
