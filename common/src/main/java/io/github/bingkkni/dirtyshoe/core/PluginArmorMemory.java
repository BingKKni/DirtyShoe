package io.github.bingkkni.dirtyshoe.core;

import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;

/** Session-only, one-to-one armor tracking. Adapters supply canonical signatures excluding durability/dirtyshoe_id.
 * Indistinguishable identical stacks are matched deterministically; never duplicate a piece's soil.
 * Call tick with current equipment before restoreEquipped, and onDimensionChanged at the transition.
 */
public final class PluginArmorMemory {
    public enum SlotType { EQUIPPED_FEET, EQUIPPED_LEGS, PLAYER_INVENTORY, CURSOR, EXTERNAL_CONTAINER }
    public interface ChunkLoadedPredicate { boolean isLoaded(int chunkX, int chunkZ); }
    public static final class SlotEntry {
        public final String slotKey, signature; public final SlotType type;
        public SlotEntry(String slotKey, SlotType type, String signature) { this.slotKey = slotKey; this.type = type; this.signature = signature; }
    }
    public static final class WorldDropSnapshot {
        public final int entityId, chunkX, chunkZ; public final String signature; public final double x, y, z;
        public WorldDropSnapshot(int entityId, String signature, double x, double y, double z, int chunkX, int chunkZ) {
            this.entityId = entityId; this.signature = signature; this.x = x; this.y = y; this.z = z; this.chunkX = chunkX; this.chunkZ = chunkZ;
        }
    }
    public static final class OtherPlayerPos {
        public final double x, y, z;
        public OtherPlayerPos(double x, double y, double z) { this.x = x; this.y = y; this.z = z; }
    }
    public static final class Piece {
        public final String signature; public final SoilLayer soil = new SoilLayer();
        private Piece(String signature) { this.signature = signature; }
    }
    private static final class Located {
        final SlotType type; final Piece piece;
        Located(SlotType type, Piece piece) { this.type = type; this.piece = piece; }
    }
    private static final class Drop {
        final Piece piece; final long born; WorldDropSnapshot snapshot;
        Drop(Piece piece, long born, WorldDropSnapshot snapshot) { this.piece = piece; this.born = born; this.snapshot = snapshot; }
    }
    private static final class Pending {
        final Piece piece; final long until; final WorldDropSnapshot pickup;
        Pending(Piece piece, long until, WorldDropSnapshot pickup) { this.piece = piece; this.until = until; this.pickup = pickup; }
    }
    private Map<String, Located> slots = new LinkedHashMap<String, Located>();
    private Map<Integer, Drop> drops = new LinkedHashMap<Integer, Drop>();
    private final List<Pending> history = new ArrayList<Pending>();
    private long ticks;
    private boolean containerOpen;
    private int containerId;
    public static long chunkKey(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }
    private static double distance(double x, double y, double z, double a, double b, double c) {
        return (x-a)*(x-a) + (y-b)*(y-b) + (z-c)*(z-c);
    }
    public boolean hasTrackedDrops() { return !drops.isEmpty(); }
    public double dropSearchRadius() { return drops.isEmpty() ? 5.0 : 96.0; }
    public void tick(List<SlotEntry> entries, boolean externalContainerOpen, int containerId,
                     List<WorldDropSnapshot> worldDrops, List<OtherPlayerPos> otherPlayers,
                     double selfX, double selfY, double selfZ, final Set<Long> loadedChunks) {
        tick(entries, externalContainerOpen, containerId, worldDrops, otherPlayers, selfX, selfY, selfZ,
            new ChunkLoadedPredicate() {
                @Override public boolean isLoaded(int cx, int cz) { return loadedChunks.contains(chunkKey(cx, cz)); }
            });
    }
    public void tick(List<SlotEntry> entries, boolean externalContainerOpen, int containerId,
                     List<WorldDropSnapshot> worldDrops, List<OtherPlayerPos> otherPlayers,
                     double selfX, double selfY, double selfZ, ChunkLoadedPredicate chunkLoaded) {
        ticks++;
        if (containerOpen && (!externalContainerOpen || this.containerId != containerId)) onContainerClosed();
        containerOpen = externalContainerOpen; this.containerId = containerId;
        Map<Integer, WorldDropSnapshot> visible = worldDrops.isEmpty()
            ? Collections.<Integer, WorldDropSnapshot>emptyMap()
            : new LinkedHashMap<Integer, WorldDropSnapshot>(worldDrops.size() * 2);
        for (WorldDropSnapshot s : worldDrops) visible.put(s.entityId, s);
        List<Piece> candidates = new ArrayList<Piece>(slots.size() + 2);
        for (Located old : slots.values()) candidates.add(old.piece);
        Map<Piece, Pending> pickups = new IdentityHashMap<Piece, Pending>();
        Iterator<Pending> pendingIterator = history.iterator();
        while (pendingIterator.hasNext()) {
            Pending p = pendingIterator.next();
            if (p.until < ticks) { pendingIterator.remove(); continue; }
            if (p.pickup != null) {
                if (chunkLoaded.isLoaded(p.pickup.chunkX, p.pickup.chunkZ)
                        && ownPickup(p.pickup, selfX, selfY, selfZ, otherPlayers)) {
                    candidates.add(p.piece); pickups.put(p.piece, p);
                }
                pendingIterator.remove();
            }
        }
        Map<Integer, Drop> nextDrops = new LinkedHashMap<Integer, Drop>();
        for (Map.Entry<Integer, Drop> e : drops.entrySet()) {
            Drop d = e.getValue(); WorldDropSnapshot now = visible.get(e.getKey());
            WorldDropSnapshot at = now == null ? d.snapshot : now;
            if (ticks - d.born >= 6000 || !chunkLoaded.isLoaded(at.chunkX, at.chunkZ)
                    || distance(selfX, selfY, selfZ, at.x, at.y, at.z) > 96*96) continue;
            if (now != null && now.signature.equals(d.piece.signature)) { d.snapshot = now; nextDrops.put(e.getKey(), d); }
            else if (now == null) {
                if (ownPickup(at, selfX, selfY, selfZ, otherPlayers)) {
                    candidates.add(d.piece); pickups.put(d.piece, new Pending(d.piece, ticks + 2, at));
                }
            }
        }
        Map<String, Located> nextSlots = new LinkedHashMap<String, Located>(entries.size() * 2);
        // Reserve unchanged slots before matching moves and newly spawned drops.
        for (SlotEntry s : entries) {
            if (s.signature == null || (s.type == SlotType.EXTERNAL_CONTAINER && !externalContainerOpen)) continue;
            Located old = slots.get(s.slotKey);
            if (old != null && old.type == s.type && old.piece.signature.equals(s.signature) && candidates.remove(old.piece))
                nextSlots.put(s.slotKey, old);
        }
        // Local slot moves are stronger evidence than a same-signature item lying nearby.
        for (SlotEntry s : entries) {
            if (s.signature == null || nextSlots.containsKey(s.slotKey) || (s.type == SlotType.EXTERNAL_CONTAINER && !externalContainerOpen)) continue;
            Piece piece = take(candidates, s.signature);
            if (piece != null) nextSlots.put(s.slotKey, new Located(s.type, piece));
        }
        for (WorldDropSnapshot s : worldDrops) {
            if (nextDrops.containsKey(s.entityId) || !chunkLoaded.isLoaded(s.chunkX, s.chunkZ)
                    || distance(selfX, selfY, selfZ, s.x, s.y, s.z) > 4*4) continue;
            // A known invalidated entity must never be rebound via history.
            if (drops.containsKey(s.entityId)) continue;
            Piece piece = take(candidates, s.signature);
            if (piece == null) {
                Iterator<Pending> it = history.iterator();
                while (it.hasNext()) { Pending p = it.next(); if (p.piece.signature.equals(s.signature)) { piece = p.piece; it.remove(); break; } }
            }
            if (piece != null) nextDrops.put(s.entityId, new Drop(piece, ticks, s));
        }
        for (SlotEntry s : entries) {
            if (s.signature == null || nextSlots.containsKey(s.slotKey) || (s.type == SlotType.EXTERNAL_CONTAINER && !externalContainerOpen)) continue;
            nextSlots.put(s.slotKey, new Located(s.type, new Piece(s.signature)));
        }
        // Only bridge short entity-spawn delays, never restore arbitrary historical inventory items.
        for (Piece p : candidates) {
            boolean fromPlayer = false;
            for (Located old : slots.values()) if (old.piece == p && old.type != SlotType.EXTERNAL_CONTAINER) fromPlayer = true;
            if (pickups.containsKey(p)) history.add(pickups.get(p));
            else if (fromPlayer) history.add(new Pending(p, ticks + 2, null));
        }
        slots = nextSlots; drops = nextDrops;
    }
    private static boolean ownPickup(WorldDropSnapshot at, double x, double y, double z, List<OtherPlayerPos> others) {
        if (distance(x, y, z, at.x, at.y, at.z) > 2.5*2.5) return false;
        for (OtherPlayerPos p : others) if (distance(p.x, p.y, p.z, at.x, at.y, at.z) <= 3*3) return false;
        return true;
    }
    private static Piece take(List<Piece> candidates, String signature) {
        Iterator<Piece> it = candidates.iterator();
        while (it.hasNext()) { Piece p = it.next(); if (p.signature.equals(signature)) { it.remove(); return p; } }
        return null;
    }
    public Piece pieceForSlot(String slotKey) { Located l = slots.get(slotKey); return l == null ? null : l.piece; }
    private Piece equipped(SlotType type) { for (Located l : slots.values()) if (l.type == type) return l.piece; return null; }
    public Piece equippedBoots() { return equipped(SlotType.EQUIPPED_FEET); }
    public Piece equippedLeggings() { return equipped(SlotType.EQUIPPED_LEGS); }
    public void onContainerClosed() {
        slots.values().removeIf(l -> l.type == SlotType.EXTERNAL_CONTAINER);
        containerOpen = false;
    }
    public void onDimensionChanged() {
        slots.values().removeIf(l -> l.type != SlotType.EQUIPPED_FEET && l.type != SlotType.EQUIPPED_LEGS);
        drops.clear(); history.clear(); containerOpen = false;
    }
    public void clearAll() { slots.clear(); drops.clear(); history.clear(); containerOpen = false; ticks = 0; }
    public EquippedArmorSnapshot[] exportEquipped() {
        return new EquippedArmorSnapshot[] { snapshot(equippedBoots()), snapshot(equippedLeggings()) };
    }
    private static EquippedArmorSnapshot snapshot(Piece p) { return p == null ? null : new EquippedArmorSnapshot(p.signature, copyLayer(p.soil)); }
    public void restoreEquipped(EquippedArmorSnapshot bootsSnap, EquippedArmorSnapshot leggingsSnap) {
        restore(equippedBoots(), bootsSnap); restore(equippedLeggings(), leggingsSnap);
    }
    private static void restore(Piece piece, EquippedArmorSnapshot snapshot) {
        if (piece == null) return;
        piece.soil.clear();
        if (snapshot != null && piece.signature.equals(snapshot.signature)) piece.soil.copyFrom(snapshot.soil);
    }
}
