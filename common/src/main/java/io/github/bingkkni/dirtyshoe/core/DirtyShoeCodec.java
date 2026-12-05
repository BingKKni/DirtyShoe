package io.github.bingkkni.dirtyshoe.core;

import java.io.*;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/** Versioned, bounded binary storage. Texture originals are intentionally never persisted. */
public final class DirtyShoeCodec {
    public static final int MAGIC = 0x44534831, FORMAT_VERSION = 1;
    public static final int MAX_DECOMPRESSED_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ENCODED_BYTES = MAX_DECOMPRESSED_BYTES + 65536;
    // Sparse layers still allocate fixed-size texel arrays; bound decoded heap use as well as wire size.
    public static final int MAX_ARMOR_ENTRIES = 4096;
    private static final ThreadLocal<Deflater> DEFLATER = new ThreadLocal<Deflater>() {
        @Override protected Deflater initialValue() { return new Deflater(Deflater.BEST_SPEED); }
    };
    private static final ThreadLocal<Inflater> INFLATER = new ThreadLocal<Inflater>() {
        @Override protected Inflater initialValue() { return new Inflater(); }
    };
    private DirtyShoeCodec() {}

    public static final class PlayerPersistenceData {
        public final SoilLayer inner, outer;
        public final Climate.Snapshot climate;
        public final boolean armorCheck;
        public final long contacts;
        public final double dustBudget, stain0, stain1;
        public PlayerPersistenceData(SoilLayer inner, SoilLayer outer, Climate.Snapshot climate,
                boolean armorCheck, long contacts, double dustBudget, double stain0, double stain1) {
            this.inner = inner; this.outer = outer; this.climate = climate; this.armorCheck = armorCheck;
            this.contacts = contacts; this.dustBudget = dustBudget; this.stain0 = stain0; this.stain1 = stain1;
        }
        public static PlayerPersistenceData capture(SoilState state, Climate climate) {
            return new PlayerPersistenceData(copyLayer(state.inner), copyLayer(state.outer), climate.snapshot(),
                state.armorCheck, state.contacts(), state.dustBudget(), state.stainBudget(0), state.stainBudget(1));
        }
        public static PlayerPersistenceData empty() { return capture(new SoilState(0), new Climate()); }
        /** Detaches caller-owned mutable pixel arrays and validates finite scalars without zlib round-tripping. */
        public static PlayerPersistenceData copyAndValidate(PlayerPersistenceData p) throws IOException {
            if (p == null || p.inner == null || p.outer == null || p.climate == null) throw new IOException("Null player data");
            Climate.Snapshot s = p.climate;
            requireFinite(s.waterAge); requireFinite(s.rainBonus); requireFinite(s.snowBonus);
            requireFinite(s.lavaProtection); requireFinite(s.interval); requireFinite(s.activity);
            requireFinite(s.automaticWet); requireFinite(s.automaticDry); requireFinite(s.wet); requireFinite(s.dry);
            requireFinite(s.wetManualRemaining); requireFinite(s.dryManualRemaining);
            requireFinite(p.dustBudget); requireFinite(p.stain0); requireFinite(p.stain1);
            return new PlayerPersistenceData(sanitizeLayer(p.inner), sanitizeLayer(p.outer), s,
                p.armorCheck, p.contacts, p.dustBudget, p.stain0, p.stain1);
        }
        private static void requireFinite(double v) throws IOException {
            if (!Double.isFinite(v)) throw new IOException("Non-finite scalar");
        }
        private static SoilLayer sanitizeLayer(SoilLayer src) {
            SoilLayer out = new SoilLayer();
            if (src.isEmpty()) return out;
            for (int i = 0; i < LegPixel.COUNT; i++) {
                if (src.dirty(i)) {
                    float d = Math.max(1, quantize(src.depth[i], 65535)) / 65535f;
                    float l = quantize(src.loose[i], 65535) / 65535f;
                    out.restorePixel(i, d, l, src.tint[i], src.hits(i));
                }
            }
            return out;
        }
        public void applyTo(SoilState state, Climate targetClimate) {
            state.inner.copyFrom(inner); state.outer.copyFrom(outer); targetClimate.restore(climate);
            state.restoreScalars(armorCheck, contacts, dustBudget, stain0, stain1);
        }
    }
    public static final class EquippedArmorSnapshot {
        public final String signature;
        public final SoilLayer soil;
        public EquippedArmorSnapshot(String signature, SoilLayer soil) { this.signature = signature; this.soil = soil; }
    }
    public static final class ClientServerPersistenceData {
        public final PlayerPersistenceData player;
        public final EquippedArmorSnapshot boots, leggings;
        public ClientServerPersistenceData(PlayerPersistenceData player, EquippedArmorSnapshot boots, EquippedArmorSnapshot leggings) {
            this.player = player; this.boots = boots; this.leggings = leggings;
        }
    }
    public static SoilLayer copyLayer(SoilLayer src) { SoilLayer result = new SoilLayer(); result.copyFrom(src); return result; }

    public static byte[] compress(byte[] raw) throws IOException {
        if (raw.length > MAX_DECOMPRESSED_BYTES) throw new IOException("Data exceeds limit");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(Math.min(raw.length + 16, 4096));
        Deflater deflater = DEFLATER.get();
        deflater.reset();
        try {
            try (DeflaterOutputStream out = new DeflaterOutputStream(bytes, deflater)) { out.write(raw); }
        } finally { deflater.reset(); }
        return bytes.toByteArray();
    }
    public static byte[] decompress(byte[] compressed) throws IOException {
        if (compressed == null) throw new IOException("Null compressed data");
        return decompress(compressed, 0, compressed.length);
    }
    static byte[] decompress(byte[] compressed, int offset, int length) throws IOException {
        if (length > MAX_ENCODED_BYTES) throw new IOException("Compressed data exceeds limit");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(Math.min(Math.max(64, length * 2), 8192));
        Inflater inflater = INFLATER.get();
        inflater.reset();
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(compressed, offset, length), inflater)) {
            byte[] buffer = new byte[4096]; int n;
            while ((n = in.read(buffer)) != -1) {
                if (bytes.size() > MAX_DECOMPRESSED_BYTES - n) throw new IOException("Inflated data exceeds limit");
                bytes.write(buffer, 0, n);
            }
        } finally { inflater.reset(); }
        return bytes.toByteArray();
    }
    static int quantize(float value, int scale) {
        return Float.isNaN(value) ? 0 : Math.max(0, Math.min(scale, Math.round(value * scale)));
    }
    private static void rgb(DataOutput out, int color) throws IOException { out.writeByte(color >> 16); out.writeByte(color >> 8); out.writeByte(color); }
    private static int rgb(DataInput in) throws IOException { return in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte(); }
    public static void writeLayerFull(DataOutput out, SoilLayer layer) throws IOException { writeLayer(out, layer, false); }
    public static void writeLayerVisual(DataOutput out, SoilLayer layer) throws IOException { writeLayer(out, layer, true); }
    private static void writeLayer(DataOutput out, SoilLayer layer, boolean visual) throws IOException {
        int count = layer.dirtyCount();
        out.writeShort(count);
        if (count == 0) return;
        for (int i = 0; i < LegPixel.COUNT; i++) if (layer.dirty(i)) {
            out.writeShort(i);
            // Never quantize a dirty texel down to zero.
            if (visual) out.writeByte(Math.max(1, quantize(layer.depth[i], 255)));
            else { out.writeShort(Math.max(1, quantize(layer.depth[i], 65535))); out.writeShort(quantize(layer.loose[i], 65535)); }
            rgb(out, layer.tint[i]);
            if (!visual) out.writeByte(layer.hits(i));
        }
    }
    public static SoilLayer readLayerFull(DataInput in) throws IOException { return readLayer(in, false); }
    public static SoilLayer readLayerVisual(DataInput in) throws IOException { return readLayer(in, true); }
    private static SoilLayer readLayer(DataInput in, boolean visual) throws IOException {
        SoilLayer layer = new SoilLayer();
        int count = in.readUnsignedShort();
        if (count > LegPixel.COUNT) throw new IOException("Invalid pixel count");
        if (count == 0) return layer;
        boolean[] seen = new boolean[LegPixel.COUNT];
        for (int n = 0; n < count; n++) {
            int i = in.readUnsignedShort();
            if (i >= LegPixel.COUNT || seen[i]) throw new IOException("Invalid/duplicate pixel index");
            seen[i] = true;
            float d = visual ? in.readUnsignedByte() / 255f : in.readUnsignedShort() / 65535f;
            float l = visual ? 0 : in.readUnsignedShort() / 65535f;
            int color = rgb(in);
            if (visual) layer.applyVisualPixel(i, d, color);
            else layer.restorePixel(i, d, l, color, in.readUnsignedByte());
        }
        return layer;
    }
    public static void writeClimate(DataOutput out, Climate.Snapshot s) throws IOException {
        out.writeDouble(s.waterAge); out.writeDouble(s.rainBonus); out.writeDouble(s.snowBonus);
        out.writeDouble(s.lavaProtection); out.writeDouble(s.interval); out.writeDouble(s.activity);
        out.writeBoolean(s.wasWater); out.writeBoolean(s.wasLava); out.writeBoolean(s.wasRain); out.writeBoolean(s.wasSnow);
        out.writeDouble(s.automaticWet); out.writeDouble(s.automaticDry); out.writeDouble(s.wet); out.writeDouble(s.dry);
        out.writeInt(s.wetManualLevel); out.writeDouble(s.wetManualRemaining);
        out.writeInt(s.dryManualLevel); out.writeDouble(s.dryManualRemaining);
    }
    public static Climate.Snapshot readClimate(DataInput in) throws IOException {
        return new Climate.Snapshot(number(in), number(in), number(in), number(in), number(in), number(in),
            in.readBoolean(), in.readBoolean(), in.readBoolean(), in.readBoolean(), number(in), number(in), number(in), number(in),
            in.readInt(), number(in), in.readInt(), number(in));
    }
    private static double number(DataInput in) throws IOException {
        double v = in.readDouble(); if (!Double.isFinite(v)) throw new IOException("Non-finite scalar"); return v;
    }
    public static void writePlayerData(DataOutput out, PlayerPersistenceData p) throws IOException {
        writeLayerFull(out, p.inner); writeLayerFull(out, p.outer); writeClimate(out, p.climate);
        out.writeBoolean(p.armorCheck); out.writeLong(p.contacts); out.writeDouble(p.dustBudget); out.writeDouble(p.stain0); out.writeDouble(p.stain1);
    }
    public static PlayerPersistenceData readPlayerData(DataInput in) throws IOException {
        return new PlayerPersistenceData(readLayerFull(in), readLayerFull(in), readClimate(in), in.readBoolean(), in.readLong(), number(in), number(in), number(in));
    }
    public static void writeSnapshot(DataOutput out, EquippedArmorSnapshot s) throws IOException {
        out.writeBoolean(s != null);
        if (s != null) { writeString(out, s.signature); writeLayerFull(out, s.soil); }
    }
    public static EquippedArmorSnapshot readSnapshot(DataInput in) throws IOException {
        return in.readBoolean() ? new EquippedArmorSnapshot(readString(in), readLayerFull(in)) : null;
    }
    public static void writeClientServerData(DataOutput out, ClientServerPersistenceData p) throws IOException {
        writePlayerData(out, p.player); writeSnapshot(out, p.boots); writeSnapshot(out, p.leggings);
    }
    public static ClientServerPersistenceData readClientServerData(DataInput in) throws IOException {
        return new ClientServerPersistenceData(readPlayerData(in), readSnapshot(in), readSnapshot(in));
    }
    public static void writeString(DataOutput out, String value) throws IOException {
        if (value == null || value.length() > 4096) throw new IOException("Invalid string"); out.writeUTF(value);
    }
    public static String readString(DataInput in) throws IOException {
        String s = in.readUTF(); if (s.length() > 4096) throw new IOException("String exceeds limit"); return s;
    }
    public static void writeArmorStore(DataOutput out, Map<String, SoilLayer> armor) throws IOException {
        int count = 0; for (SoilLayer soil : armor.values()) if (soil != null && !soil.isEmpty()) count++;
        if (count > MAX_ARMOR_ENTRIES) throw new IOException("Too many armor pieces");
        out.writeInt(count);
        if (count == 0) return;
        if (count == 1) {
            for (Map.Entry<String, SoilLayer> e : armor.entrySet()) {
                if (e.getValue() != null && !e.getValue().isEmpty()) {
                    writeString(out, e.getKey()); writeLayerFull(out, e.getValue()); break;
                }
            }
            return;
        }
        for (Map.Entry<String, SoilLayer> e : new TreeMap<String, SoilLayer>(armor).entrySet()) {
            if (e.getValue() == null || e.getValue().isEmpty()) continue;
            writeString(out, e.getKey()); writeLayerFull(out, e.getValue());
        }
    }
    public static Map<String, SoilLayer> readArmorStore(DataInput in) throws IOException {
        int count = in.readInt(); if (count < 0 || count > MAX_ARMOR_ENTRIES) throw new IOException("Invalid armor count");
        Map<String, SoilLayer> armor = new LinkedHashMap<String, SoilLayer>();
        Set<String> seen = new HashSet<String>();
        for (int i = 0; i < count; i++) {
            String id = readString(in); SoilLayer soil = readLayerFull(in);
            if (!seen.add(id)) throw new IOException("Duplicate armor ID");
            if (!soil.isEmpty()) armor.put(id, soil);
        }
        return armor;
    }
    /** Bound output before allocating the complete raw body, not only at compression time. */
    static final class BoundedOutput extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        @Override public void write(int value) throws IOException {
            if (bytes.size() >= MAX_DECOMPRESSED_BYTES) throw new IOException("Data exceeds limit");
            bytes.write(value);
        }
        @Override public void write(byte[] data, int offset, int length) throws IOException {
            if (length > MAX_DECOMPRESSED_BYTES - bytes.size()) throw new IOException("Data exceeds limit");
            bytes.write(data, offset, length);
        }
        byte[] toByteArray() { return bytes.toByteArray(); }
    }
    private interface Writer { void write(DataOutputStream out) throws IOException; }
    private static byte[] encode(int kind, Writer writer) throws IOException {
        BoundedOutput bytes = new BoundedOutput();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC); out.writeByte(FORMAT_VERSION); out.writeByte(kind); writer.write(out);
        }
        return compress(bytes.toByteArray());
    }
    private static DataInputStream open(byte[] bytes, int kind) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(decompress(bytes)));
        if (in.readInt() != MAGIC || in.readUnsignedByte() != FORMAT_VERSION || in.readUnsignedByte() != kind) throw new IOException("Unsupported DirtyShoe file");
        return in;
    }
    static void requireEnd(DataInputStream in) throws IOException { if (in.read() != -1) throw new IOException("Trailing data"); }
    public static byte[] encodePlayerData(final PlayerPersistenceData p) throws IOException { return encode(1, out -> writePlayerData(out, p)); }
    public static PlayerPersistenceData decodePlayerData(byte[] bytes) throws IOException {
        try (DataInputStream in = open(bytes, 1)) { PlayerPersistenceData p = readPlayerData(in); requireEnd(in); return p; }
    }
    public static byte[] encodeClientServerData(final ClientServerPersistenceData p) throws IOException { return encode(2, out -> writeClientServerData(out, p)); }
    public static ClientServerPersistenceData decodeClientServerData(byte[] bytes) throws IOException {
        try (DataInputStream in = open(bytes, 2)) { ClientServerPersistenceData p = readClientServerData(in); requireEnd(in); return p; }
    }
    public static byte[] encodeArmorStore(final Map<String, SoilLayer> armor) throws IOException { return encode(3, out -> writeArmorStore(out, armor)); }
    public static Map<String, SoilLayer> decodeArmorStore(byte[] bytes) throws IOException {
        try (DataInputStream in = open(bytes, 3)) { Map<String, SoilLayer> result = readArmorStore(in); requireEnd(in); return result; }
    }
}
