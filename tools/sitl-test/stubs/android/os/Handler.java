package android.os;
import java.util.*;
import java.util.concurrent.*;
public class Handler {
    private final Map<Runnable, List<ScheduledFuture<?>>> pending = new IdentityHashMap<>();
    public Handler(Looper l) {}
    public boolean post(Runnable r) { return postDelayed(r, 0); }
    public synchronized boolean postDelayed(Runnable r, long ms) {
        final ScheduledFuture<?>[] f = new ScheduledFuture<?>[1];
        f[0] = Looper.EXEC.schedule(() -> { synchronized (Handler.this) { List<ScheduledFuture<?>> l = pending.get(r); if (l != null) l.remove(f[0]); }
            try { r.run(); } catch (Throwable t) { t.printStackTrace(); } }, ms, TimeUnit.MILLISECONDS);
        pending.computeIfAbsent(r, k -> new ArrayList<>()).add(f[0]);
        return true;
    }
    public synchronized void removeCallbacks(Runnable r) { List<ScheduledFuture<?>> l = pending.remove(r); if (l != null) for (ScheduledFuture<?> f : l) f.cancel(false); }
}
