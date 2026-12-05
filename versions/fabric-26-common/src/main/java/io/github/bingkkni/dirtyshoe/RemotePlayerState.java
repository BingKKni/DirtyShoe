package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.util.Arrays;

/** Detached visual state; never participates in local simulation or persistence. */
public final class RemotePlayerState {
    public final SoilState soil = new SoilState(0);
    private final SoilLayer bootsLayer = new SoilLayer();
    private final SoilLayer leggingsLayer = new SoilLayer();
    public String bootsId, leggingsId;

    public RemotePlayerState(DirtyShoeProtocol.RemoteVisual visual) {
        update(visual);
    }

    public void update(DirtyShoeProtocol.RemoteVisual visual) {
        soil.armorCheck = visual.armorCheck;
        soil.inner.copyVisualIfChanged(visual.innerVisual);
        soil.outer.copyVisualIfChanged(visual.outerVisual);
        if (visual.bootsId == null || visual.bootsVisual == null) {
            if (!bootsLayer.isEmpty()) bootsLayer.clear();
            soil.boots = null;
            bootsId = null;
        } else {
            if (!visual.bootsId.equals(bootsId)) {
                Arrays.fill(bootsLayer.original, 0xffb6a58d);
                bootsLayer.clear();
            }
            bootsLayer.copyVisualIfChanged(visual.bootsVisual);
            soil.boots = bootsLayer;
            bootsId = visual.bootsId;
        }
        if (visual.leggingsId == null || visual.leggingsVisual == null) {
            if (!leggingsLayer.isEmpty()) leggingsLayer.clear();
            soil.leggings = null;
            leggingsId = null;
        } else {
            if (!visual.leggingsId.equals(leggingsId)) {
                Arrays.fill(leggingsLayer.original, 0xffb6a58d);
                leggingsLayer.clear();
            }
            leggingsLayer.copyVisualIfChanged(visual.leggingsVisual);
            soil.leggings = leggingsLayer;
            leggingsId = visual.leggingsId;
        }
    }
}
