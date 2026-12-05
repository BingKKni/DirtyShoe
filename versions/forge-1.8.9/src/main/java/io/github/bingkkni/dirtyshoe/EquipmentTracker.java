package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import java.util.*;

/** Server IDs are authoritative. Plugin mode uses only the bounded session state machine. */
public final class EquipmentTracker {
    public static final class Piece {
        private final String id;
        private final SoilLayer soil;
        public Piece(String id, SoilLayer soil) { this.id = id; this.soil = soil; }
        public String id() { return id; }
        public SoilLayer soil() { return soil; }
    }
    public final PluginArmorMemory memory = new PluginArmorMemory();
    private final Map<String, Piece> serverPieces = new LinkedHashMap<String, Piece>();
    private final Set<String> hydrated = new HashSet<String>();
    private boolean synced;
    private Piece boots, leggings;
    private PluginArmorMemory.Piece lastLocalBoots, lastLocalLeggings;

    public void serverMode() {
        synced = true;
        memory.clearAll();
        boots = leggings = null;
        lastLocalBoots = lastLocalLeggings = null;
    }

    public void refreshSynced() {
        if (!synced) return;
        // Re-equipping an ID may inherit changes made by another wearer in the meantime.
        if (boots != null && !Objects.equals(boots.id(), ArmorIdentity.id(ClientPlatform.boots()))) hydrated.remove(boots.id());
        if (leggings != null && !Objects.equals(leggings.id(), ArmorIdentity.id(ClientPlatform.leggings()))) hydrated.remove(leggings.id());
        boots = serverPiece(ClientPlatform.boots());
        leggings = serverPiece(ClientPlatform.leggings());
        if (serverPieces.size() > 256) {
            Set<String> keep = new HashSet<String>();
            if (boots != null) keep.add(boots.id());
            if (leggings != null) keep.add(leggings.id());
            serverPieces.keySet().retainAll(keep);
            hydrated.retainAll(keep);
        }
    }

    public void tick(Minecraft mc) {
        if (synced) {
            refreshSynced();
        } else {
            ClientPlatform.tickMemory(memory);
            PluginArmorMemory.Piece mb = memory.equippedBoots();
            if (mb != lastLocalBoots) {
                lastLocalBoots = mb;
                boots = local(mb);
            }
            PluginArmorMemory.Piece ml = memory.equippedLeggings();
            if (ml != lastLocalLeggings) {
                lastLocalLeggings = ml;
                leggings = local(ml);
            }
        }
    }
    private static Piece local(PluginArmorMemory.Piece p) { return p == null ? null : new Piece("local/" + System.identityHashCode(p), p.soil); }
    private Piece serverPiece(ItemStack stack) {
        String id = ArmorIdentity.id(stack); if (id == null) return null;
        Piece piece = serverPieces.get(id);
        if (piece == null) { piece = new Piece(id, new SoilLayer()); serverPieces.put(id, piece); }
        return piece;
    }
    public void hydrate(String id, SoilLayer soil) {
        Piece piece = serverPieces.get(id);
        if (piece == null) { piece = new Piece(id, new SoilLayer()); serverPieces.put(id, piece); }
        piece.soil.copyFrom(soil); hydrated.add(id);
    }
    public boolean ready(Piece piece) { return piece == null || !synced || hydrated.contains(piece.id); }
    public Piece boots() { return boots; }
    public Piece leggings() { return leggings; }
    public Piece equipped(ItemStack stack) {
        if (!ArmorIdentity.eligible(stack)) return null;
        if (synced) return serverPiece(stack);
        if (stack == ClientPlatform.boots()) return boots;
        if (stack == ClientPlatform.leggings()) return leggings;
        return null;
    }
}
