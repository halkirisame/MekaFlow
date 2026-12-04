package com.mekaflow.neoforge.extract;

import com.mekaflow.neoforge.MekaFlowNeoForge;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.recipe.EmiRecipeManager;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * EMI entrypoint boundary.
 *
 * <p>EMI's NeoForge loader scans for {@link EmiEntrypoint} only when EMI is installed, keeping the
 * EMI API out of the class-loading graph of environments without EMI.</p>
 *
 * <p>EMI calls {@link #register(EmiRegistry)} on its reload worker <em>before</em>
 * {@code EmiRecipes.bake()} publishes the new {@link EmiRecipeManager}. We therefore capture the
 * pre-bake manager reference and poll briefly until EMI publishes the baked manager before
 * triggering {@link UnifiedRecipeCollector#triggerRebuildAsync()}.</p>
 */
@EmiEntrypoint
public final class EmiPluginBridge implements EmiPlugin {

    private static final long POLL_INTERVAL_MS = 250L;
    private static final int MAX_POLL_ATTEMPTS = 240;

    private static final AtomicLong GENERATION = new AtomicLong(0L);
    private static final ScheduledExecutorService BAKER_WAITER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "mekaflow-emi-bake-wait");
                thread.setDaemon(true);
                return thread;
            });

    @Override
    public void register(EmiRegistry registry) {
        MekaFlowNeoForge.LOGGER.debug("EMI registry reload detected; waiting for EMI recipe bake");
        EmiRecipeManager previousManager = safeGetManager();
        long generation = GENERATION.incrementAndGet();
        schedulePoll(generation, previousManager, 0);
    }

    private static void schedulePoll(long generation, EmiRecipeManager previousManager, int attempt) {
        BAKER_WAITER.schedule(
                () -> checkBaked(generation, previousManager, attempt),
                POLL_INTERVAL_MS,
                TimeUnit.MILLISECONDS
        );
    }

    private static void checkBaked(long generation, EmiRecipeManager previousManager, int attempt) {
        if (GENERATION.get() != generation) {
            return;
        }
        EmiRecipeManager current = safeGetManager();
        boolean swapped = current != null && current != previousManager;
        boolean hasCategories = current != null && !safeCategoriesEmpty(current);
        if (swapped && hasCategories) {
            UnifiedRecipeCollector.triggerRebuildAsync();
            return;
        }
        if (attempt + 1 < MAX_POLL_ATTEMPTS) {
            schedulePoll(generation, previousManager, attempt + 1);
            return;
        }
        if (hasCategories) {
            UnifiedRecipeCollector.triggerRebuildAsync();
        }
    }

    private static EmiRecipeManager safeGetManager() {
        try {
            return EmiApi.getRecipeManager();
        } catch (RuntimeException | LinkageError exception) {
            return null;
        }
    }

    private static boolean safeCategoriesEmpty(EmiRecipeManager manager) {
        try {
            return manager.getCategories() == null || manager.getCategories().isEmpty();
        } catch (RuntimeException | LinkageError exception) {
            return true;
        }
    }
}
