package com.mekaflow.neoforge.extract;

import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.ModIntegrations;
import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Builds the global recipe graph index from EMI and JEI.
 *
 * <p>EMI is collected first because it exposes structured probabilities and backing recipes;
 * JEI is then merged in by {@link RecipeGraphIndex.Builder}, which deduplicates by recipe ID and
 * normalised IO signature and keeps the richer metadata.</p>
 *
 * <p>Slot extraction runs on the client thread because JEI and EMI APIs are client oriented.
 * JEI layout extraction is time-sliced across short bursts so large modpacks do not freeze the
 * render loop. The extracted immutable recipe list is then indexed on a daemon worker thread.</p>
 */
public final class UnifiedRecipeCollector {

    public enum BuildState {
        IDLE,
        BUILDING,
        READY
    }

    /** Timing and skip diagnostics from the most recent completed index build. */
    public record BuildStats(
            int recipeCount,
            int resourceCount,
            long snapshotMs,
            long indexBuildMs,
            int skippedCategories,
            int skippedRecipes
    ) {
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Max client-thread CPU time per JEI extraction slice before yielding to the render loop. */
    private static final long SLICE_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(10L);
    /** Pause between JEI extraction slices so rendering and network ticks stay responsive. */
    private static final long SLICE_PAUSE_MS = 16L;

    private static final Object STATE_LOCK = new Object();
    private static final AtomicReference<BuildState> STATE =
            new AtomicReference<>(BuildState.IDLE);
    private static final AtomicInteger RECIPE_COUNT = new AtomicInteger(0);
    private static final AtomicLong RUN_GENERATION = new AtomicLong(0L);
    private static volatile BuildStats lastBuildStats;
    private static volatile Runnable indexRebuiltListener;
    private static boolean building;
    private static boolean rebuildRequested;
    private static long activeGeneration;

    private static final ScheduledExecutorService SLICE_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(runnable -> daemonThread(runnable, "mekaflow-index-dispatch"));
    private static final ExecutorService BUILD_EXECUTOR =
            Executors.newSingleThreadExecutor(runnable -> daemonThread(runnable, "mekaflow-index-build"));

    private UnifiedRecipeCollector() {
    }

    public static BuildState state() {
        return STATE.get();
    }

    public static BuildStats lastBuildStats() {
        return lastBuildStats;
    }

    /**
     * True while an index build is running or JEI is still completing deferred recipe loading.
     */
    public static boolean isBuilding() {
        if (STATE.get() == BuildState.BUILDING) {
            return true;
        }
        return ModIntegrations.isLoaded(ModIntegrations.JEI) && JeiSourceAdapter.isDeferredLoading();
    }

    /**
     * Triggers an asynchronous rebuild when the index is empty or JEI now exposes a different
     * number of recipes than during the last snapshot, provided no build or deferred JEI load is
     * already in progress. Must be called on the client thread.
     */
    public static void triggerRebuildIfStale(boolean indexEmpty) {
        if (FMLEnvironment.dist != Dist.CLIENT || isBuilding()) {
            return;
        }
        if (indexEmpty) {
            triggerRebuildAsync();
            return;
        }
        if (ModIntegrations.isLoaded(ModIntegrations.JEI) && JeiSourceAdapter.isIndexStale()) {
            LOGGER.info("Detected JEI recipe count change; rebuilding MekaFlow recipe index");
            triggerRebuildAsync();
            return;
        }
        if (ModIntegrations.isLoaded(ModIntegrations.EMI) && EmiSourceAdapter.isIndexStale()) {
            LOGGER.info("Detected EMI recipe count change; rebuilding MekaFlow recipe index");
            triggerRebuildAsync();
        }
    }

    /**
     * Cancels any in-flight snapshot/build and clears the live index when leaving a world or
     * disconnecting from a server so the next session never displays stale recipes.
     */
    public static void resetOnDisconnect() {
        synchronized (STATE_LOCK) {
            RUN_GENERATION.incrementAndGet();
            building = false;
            rebuildRequested = false;
        }
        STATE.set(BuildState.IDLE);
        RECIPE_COUNT.set(0);
        lastBuildStats = null;
        MekaFlowNeoForge.updateLiveIndex(RecipeGraphIndex.empty());
        if (ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            JeiSourceAdapter.resetCollectedCount();
        }
        if (ModIntegrations.isLoaded(ModIntegrations.EMI)) {
            EmiSourceAdapter.resetCollectedCount();
        }
    }

    public static int recipeCount() {
        return RECIPE_COUNT.get();
    }

    public static void setIndexRebuiltListener(Runnable listener) {
        indexRebuiltListener = listener;
    }

    /**
     * Requests an asynchronous rebuild. Repeated requests while a build is running are collapsed
     * into one follow-up build so a JEI/EMI reload that arrives mid-build is not lost.
     */
    public static void triggerRebuildAsync() {
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }
        long generation;
        synchronized (STATE_LOCK) {
            if (building) {
                rebuildRequested = true;
                return;
            }
            building = true;
            rebuildRequested = false;
            generation = RUN_GENERATION.incrementAndGet();
            activeGeneration = generation;
        }
        STATE.set(BuildState.BUILDING);
        try {
            SLICE_SCHEDULER.execute(() -> dispatchStart(generation));
        } catch (RejectedExecutionException exception) {
            LOGGER.warn("Unable to schedule a MekaFlow recipe index rebuild", exception);
            finishWithoutSnapshot(generation);
        }
    }

    private static void dispatchStart(long generation) {
        if (RUN_GENERATION.get() != generation) {
            finishWithoutSnapshot(generation);
            return;
        }
        try {
            if (!ClientScheduler.schedule(() -> startSnapshotOnClientThread(generation))) {
                LOGGER.warn("Minecraft client is not ready; skipping the recipe snapshot");
                finishWithoutSnapshot(generation);
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("Unable to dispatch the MekaFlow client recipe snapshot", exception);
            finishWithoutSnapshot(generation);
        }
    }

    private static void startSnapshotOnClientThread(long generation) {
        if (RUN_GENERATION.get() != generation) {
            finishWithoutSnapshot(generation);
            return;
        }
        SnapshotWork work = new SnapshotWork(generation, System.nanoTime());
        if (ModIntegrations.isLoaded(ModIntegrations.EMI)) {
            try {
                int[] emiSkipped = new int[2];
                work.recipes.addAll(EmiSourceAdapter.collectInto(emiSkipped));
                work.skippedCategories += emiSkipped[0];
                work.skippedRecipes += emiSkipped[1];
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.warn("EMI recipe extraction failed", exception);
            }
        }
        if (ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            try {
                work.jeiStepper = JeiSourceAdapter.startSession();
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.warn("JEI recipe extraction failed", exception);
            }
        }
        if (work.jeiStepper != null) {
            stepSnapshotOnClientThread(work);
            return;
        }
        submitIndexBuild(work);
    }

    private static void dispatchSlice(SnapshotWork work) {
        if (RUN_GENERATION.get() != work.generation) {
            finishWithoutSnapshot(work.generation);
            return;
        }
        try {
            if (!ClientScheduler.schedule(() -> stepSnapshotOnClientThread(work))) {
                finishWithoutSnapshot(work.generation);
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("Unable to schedule the next MekaFlow recipe snapshot slice", exception);
            finishWithoutSnapshot(work.generation);
        }
    }

    private static void stepSnapshotOnClientThread(SnapshotWork work) {
        if (RUN_GENERATION.get() != work.generation) {
            finishWithoutSnapshot(work.generation);
            return;
        }
        boolean done;
        try {
            done = work.jeiStepper.step(SLICE_BUDGET_NANOS);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("MekaFlow recipe snapshot failed; keeping the previous index", exception);
            finishWithoutSnapshot(work.generation);
            return;
        }
        if (!done) {
            try {
                SLICE_SCHEDULER.schedule(() -> dispatchSlice(work), SLICE_PAUSE_MS, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException exception) {
                LOGGER.warn("Unable to schedule the next MekaFlow recipe snapshot slice", exception);
                finishWithoutSnapshot(work.generation);
            }
            return;
        }
        if (work.jeiStepper.isAborted()) {
            finishWithoutSnapshot(work.generation);
            return;
        }
        work.recipes.addAll(work.jeiStepper.results());
        work.skippedCategories += work.jeiStepper.skippedCategories();
        work.skippedRecipes += work.jeiStepper.skippedRecipes();
        submitIndexBuild(work);
    }

    private static void submitIndexBuild(SnapshotWork work) {
        long snapshotMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - work.startNanos);
        List<NormalizedRecipe> snapshot = List.copyOf(work.recipes);
        int skippedCategories = work.skippedCategories;
        int skippedRecipes = work.skippedRecipes;
        try {
            BUILD_EXECUTOR.execute(() -> buildIndex(
                    work.generation, snapshot, snapshotMs, skippedCategories, skippedRecipes));
        } catch (RejectedExecutionException exception) {
            LOGGER.warn("Unable to schedule the MekaFlow index build", exception);
            finishWithoutSnapshot(work.generation);
        }
    }

    private static void buildIndex(long generation,
                                   List<NormalizedRecipe> recipes,
                                   long snapshotMs,
                                   int skippedCategories,
                                   int skippedRecipes) {
        try {
            if (RUN_GENERATION.get() != generation) {
                return;
            }
            long buildStart = System.nanoTime();
            RecipeGraphIndex.Builder builder = RecipeGraphIndex.builder();
            builder.addAll(recipes);
            RecipeGraphIndex index = builder.build();
            if (RUN_GENERATION.get() != generation) {
                return;
            }
            long indexBuildMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - buildStart);
            MekaFlowNeoForge.updateLiveIndex(index);
            RECIPE_COUNT.set(index.recipeCount());
            lastBuildStats = new BuildStats(index.recipeCount(), index.resourceCount(),
                    snapshotMs, indexBuildMs, skippedCategories, skippedRecipes);
            STATE.set(BuildState.READY);
            if (skippedCategories > 0 || skippedRecipes > 0) {
                LOGGER.info("MekaFlow recipe index rebuilt: {} recipe(s), {} resource(s) "
                                + "(snapshot {} ms, index {} ms; skipped {} category(ies), {} recipe(s) - see debug.log)",
                        index.recipeCount(), index.resourceCount(),
                        snapshotMs, indexBuildMs, skippedCategories, skippedRecipes);
            } else {
                LOGGER.info("MekaFlow recipe index rebuilt: {} recipe(s), {} resource(s) "
                                + "(snapshot {} ms, index {} ms)",
                        index.recipeCount(), index.resourceCount(), snapshotMs, indexBuildMs);
            }
            Runnable listener = indexRebuiltListener;
            if (listener != null) {
                ClientScheduler.schedule(listener);
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.error("Failed to build the MekaFlow recipe index", exception);
            if (RUN_GENERATION.get() == generation) {
                STATE.set(BuildState.IDLE);
            }
        } finally {
            completeBuildAndCheckFollowUp(generation);
        }
    }

    private static void finishWithoutSnapshot(long generation) {
        if (RUN_GENERATION.get() == generation) {
            STATE.set(RECIPE_COUNT.get() > 0 ? BuildState.READY : BuildState.IDLE);
        }
        completeBuildAndCheckFollowUp(generation);
    }

    private static void completeBuildAndCheckFollowUp(long generation) {
        boolean shouldRestart = false;
        synchronized (STATE_LOCK) {
            if (activeGeneration == generation) {
                building = false;
                shouldRestart = rebuildRequested;
                rebuildRequested = false;
            }
        }
        if (shouldRestart) {
            triggerRebuildAsync();
        }
    }

    private static Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private static final class SnapshotWork {

        private final long generation;
        private final long startNanos;
        private final List<NormalizedRecipe> recipes = new ArrayList<>();
        private RecipeSnapshotStepper jeiStepper;
        private int skippedCategories;
        private int skippedRecipes;

        private SnapshotWork(long generation, long startNanos) {
            this.generation = generation;
            this.startNanos = startNanos;
        }
    }

    /**
     * Isolates the client-only {@code Minecraft} reference from the main collector class so the
     * latter remains loadable on a dedicated server.
     */
    private static final class ClientScheduler {

        private ClientScheduler() {
        }

        private static boolean schedule(Runnable task) {
            net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
            if (minecraft == null) {
                return false;
            }
            minecraft.execute(task);
            return true;
        }
    }
}
