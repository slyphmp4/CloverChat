package com.slyph.cloverchat.feature.censor;

import com.slyph.cloverchat.CloverChatPlugin;

import java.io.IOException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** A single writer coalesces rapid reloads. Readers never take the writer lock. */
public final class CensorService {
    private final DictionaryLoader loader;
    private final Supplier<CensorSettings> settings;
    private final Consumer<Runnable> schedule;
    private final Consumer<String> info;
    private final Consumer<String> warning;

    private volatile CensorEngine active;
    private CensorSettings pending;
    private boolean scheduled;
    private boolean closed;

    public CensorService(CloverChatPlugin plugin) {
        this(new DictionaryLoader(plugin.getDataFolder().toPath()),
                () -> new CensorSettings(plugin.configuration()),
                task -> {
                    if (plugin.scheduler().runAsync(task) == null) throw new IllegalStateException("Scheduler unavailable");
                }, plugin.getLogger()::info, plugin.getLogger()::warning);
    }

    CensorService(DictionaryLoader loader, Supplier<CensorSettings> settings, Consumer<Runnable> schedule,
                  Consumer<String> info, Consumer<String> warning) {
        this.loader = loader;
        this.settings = settings;
        this.schedule = schedule;
        this.info = info;
        this.warning = warning;
        // Bootstrap before accepting chat. No future, join or main-thread wait for a worker.
        CensorSettings initial = settings.get();
        try {
            active = loader.load(initial);
        } catch (IOException | RuntimeException e) {
            warning.accept("[Censor] Cannot load local files. Trying bundled defaults. " + e.getMessage());
            try {
                active = loader.bundled(initial);
            } catch (IOException | RuntimeException invalidConfig) {
                // Invalid legacy entries must not take down chat or overwrite any local files.
                warning.accept("[Censor] Invalid censor.words. Using bundled lists only.");
                try {
                    active = loader.defaultsOnly(initial);
                } catch (IOException | RuntimeException brokenJar) {
                    throw new IllegalStateException("Cannot read bundled CloverChat dictionaries", brokenJar);
                }
            }
        }
        announce();
    }

    public String censor(String message) {
        return active.censor(message);
    }

    public void reload() {
        CensorSettings next = settings.get();
        synchronized (this) {
            if (closed) return;
            pending = next;
            if (scheduled) return;
            scheduled = true;
        }
        try {
            schedule.accept(this::compilePending);
        } catch (RuntimeException error) {
            synchronized (this) {
                scheduled = false;
            }
            warning.accept("[Censor] Reload could not be scheduled. Previous rules retained.");
        }
    }

    private void compilePending() {
        while (true) {
            CensorSettings next;
            synchronized (this) {
                if (closed || pending == null) {
                    scheduled = false;
                    return;
                }
                next = pending;
                pending = null;
            }
            try {
                CensorEngine candidate = loader.load(next);
                synchronized (this) {
                    if (closed || pending != null) continue;
                    active = candidate;
                }
                announce();
            } catch (IOException | RuntimeException e) {
                warning.accept("[Censor] Reload rejected. Previous rules retained. " + e.getMessage());
            }
        }
    }

    private void announce() {
        info.accept("[Censor] Activated " + active.size() + " distinct entries.");
    }

    public synchronized void close() {
        closed = true;
        pending = null;
    }
}
