package io.github.bingkkni.dirtyshoe.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Client-thread-only, bounded close barrier. Never blocks an integrated server/render thread. */
public final class DisconnectBarrier {
    private final List<Runnable> closing = new ArrayList<Runnable>();
    private boolean completing, completed, acknowledged;
    private long deadline;

    public boolean pending() { return !closing.isEmpty(); }
    public boolean defer(Runnable close, Runnable flush, Runnable requestSnapshot) {
        if (completing || completed) return false;
        boolean first = !pending();
        closing.add(close);
        if (first) {
            acknowledged = false;
            deadline = System.nanoTime() + 2_000_000_000L;
            flush.run();
            // A current-state RestoreSelf after this hello acknowledges the preceding upload.
            requestSnapshot.run();
        }
        return true;
    }
    public void acknowledge() { if (pending()) acknowledged = true; }
    public void tick(boolean connected) { tick(connected, new Consumer<Runnable>() { @Override public void accept(Runnable r) { r.run(); } }); }
    public void tick(boolean connected, Consumer<Runnable> scheduler) {
        if (!pending() || (connected && !acknowledged && System.nanoTime() < deadline)) return;
        final List<Runnable> actions = new ArrayList<Runnable>(closing);
        closing.clear(); completed = true; acknowledged = false;
        scheduler.accept(new Runnable() {
            @Override public void run() {
                completing = true;
                try { for (Runnable close : actions) close.run(); }
                finally { completing = false; }
            }
        });
    }
}
