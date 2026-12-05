package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.util.Objects;

/** Detached visual state; never participates in local simulation or persistence. */
public final class RemotePlayerState {
    public final SoilState soil = new SoilState(0);
    private SoilLayer bootsLayer;
    private SoilLayer leggingsLayer;
    public String bootsId, leggingsId;

    public RemotePlayerState(DirtyShoeProtocol.RemoteVisual visual) {
        apply(visual);
    }

    public void apply(DirtyShoeProtocol.RemoteVisual visual) {
        soil.inner.copyVisualIfChanged(visual.innerVisual);
        soil.outer.copyVisualIfChanged(visual.outerVisual);
        soil.armorCheck = visual.armorCheck;
        if (visual.bootsId != null && visual.bootsVisual != null) {
            if (bootsLayer == null || !Objects.equals(bootsId, visual.bootsId)) {
                bootsLayer = new SoilLayer();
            }
            bootsLayer.copyVisualIfChanged(visual.bootsVisual);
            bootsId = visual.bootsId;
            soil.boots = bootsLayer;
        } else {
            bootsId = null;
            bootsLayer = null;
            soil.boots = null;
        }
        if (visual.leggingsId != null && visual.leggingsVisual != null) {
            if (leggingsLayer == null || !Objects.equals(leggingsId, visual.leggingsId)) {
                leggingsLayer = new SoilLayer();
            }
            leggingsLayer.copyVisualIfChanged(visual.leggingsVisual);
            leggingsId = visual.leggingsId;
            soil.leggings = leggingsLayer;
        } else {
            leggingsId = null;
            leggingsLayer = null;
            soil.leggings = null;
        }
    }
}
