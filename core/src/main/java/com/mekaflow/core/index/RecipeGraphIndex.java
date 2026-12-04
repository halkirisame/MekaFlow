package com.mekaflow.core.index;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Thread-safe immutable index of all discovered recipes (merged from JEI / EMI + Stage B providers).
 * Supports upstream reverse lookup, downstream forward lookup, deduplication, and heuristic default selection.
 *
 * <p>At build time the index computes, for every resource, the fewest recipe steps from raw materials
 * (resources without producers). A recipe's steps are {@code 1 + max} over its consumed inputs, taking the
 * cheapest candidate of each slot; catalysts are ignored. Resources that can only be made inside a loop are
 * unreachable. Loop detection uses these steps.
 *
 * <p>Ranking uses a second count, the rank steps, in which a loop that nothing outside it can feed (cobblestone
 * and stone, raw ore and its block, water and water vapour) counts as raw material, as the chart draws it.
 * Without it, most resources of a mod that recycles its ores are unreachable and every tie falls to recipe-ID order.
 * Tag candidates, tie-breaks and the standard/advanced tiers use the rank steps.
 *
 * <p>With {@link RecipeTierPolicy#STANDARD}, loop detection ignores, for each resource, the producers whose machine
 * level is at least {@link #advancedMachineThreshold()} above the shallowest machine level among all its producers
 * (looping ones included), and never selects them automatically (a pin still can). An end-game machine that makes
 * a looped resource (the nucleosynthesizer's redstone block or diamond) then no longer feeds the loop from outside,
 * and the loop resolves to a raw material as it would without it.
 */
public final class RecipeGraphIndex {

    /** Default machine-level gap from the shallowest alternative at which a recipe counts as advanced. */
    public static final int DEFAULT_ADVANCED_MACHINE_THRESHOLD = 3;

    private static final int UNREACHABLE = Integer.MAX_VALUE;
    private static final int LOOP_SEARCH_MAX_DEPTH = 24;
    private static final int LOOP_SEARCH_MAX_VISITS = 4096;
    /** Reach bit: can be made without the target and its ancestors. */
    private static final int REACH_SAFE = 1;
    /** Reach bit: could be made if the target and its ancestors were raw materials. */
    private static final int REACH_FREE = 2;
    private static final int REACH_BOTH = REACH_SAFE | REACH_FREE;

    private static final List<String> DEFAULT_NAMESPACE_PRIORITY = List.of(
            "minecraft",
            "mekanism",
            "ae2",
            "astral_mekanism",
            "mekanismgenerators",
            "mekanism_extras",
            "appmek"
    );

    private final Map<String, NormalizedRecipe> recipesById;
    private final Map<ResourceKey, List<NormalizedRecipe>> producersByOutput;
    private final Map<ResourceKey, List<NormalizedRecipe>> consumersByInput;
    private final Map<String, ResourceKey> resourcesByCanonicalId;
    private final List<String> preferredNamespaces;
    private final Map<ResourceKey, Integer> stepsByResource;
    private final Map<ResourceKey, Integer> rankStepsByResource;
    private final int advancedMachineThreshold;
    /** Graph that loop detection sees with {@link RecipeTierPolicy#ALLOW_SHORTCUT}: every producer. */
    private final LoopView fullLoopView;
    /** Graph that loop detection sees with {@link RecipeTierPolicy#STANDARD}: without far deeper producers. */
    private final LoopView standardLoopView;
    /** Far deeper producers per resource (identity sets), left out of {@link #standardLoopView}. */
    private final Map<ResourceKey, Set<NormalizedRecipe>> farDeeperProducers;

    /**
     * Producers, strict steps and closed loops (see {@link Builder#computeRankSteps}) as one loop policy sees them.
     * Every resource with producers keeps at least one, so raw materials are the same in every view.
     */
    private record LoopView(
            Map<ResourceKey, List<NormalizedRecipe>> producers,
            Map<ResourceKey, Integer> steps,
            Map<ResourceKey, Integer> closedLoopOf
    ) {
        List<NormalizedRecipe> producersOf(ResourceKey resource) {
            return producers.getOrDefault(resource, List.of());
        }

        int stepsOf(ResourceKey resource) {
            Integer steps = this.steps.get(resource);
            if (steps != null) {
                return steps;
            }
            return producers.containsKey(resource) ? UNREACHABLE : 0;
        }
    }

    private RecipeGraphIndex(
            Map<String, NormalizedRecipe> recipesById,
            Map<ResourceKey, List<NormalizedRecipe>> producersByOutput,
            Map<ResourceKey, List<NormalizedRecipe>> consumersByInput,
            Map<String, ResourceKey> resourcesByCanonicalId,
            List<String> preferredNamespaces,
            Map<ResourceKey, Integer> stepsByResource,
            Map<ResourceKey, Integer> rankStepsByResource,
            LoopView fullLoopView,
            LoopView standardLoopView,
            Map<ResourceKey, Set<NormalizedRecipe>> farDeeperProducers,
            int advancedMachineThreshold
    ) {
        this.fullLoopView = fullLoopView;
        this.standardLoopView = standardLoopView;
        this.farDeeperProducers = farDeeperProducers;
        this.recipesById = Map.copyOf(recipesById);
        this.producersByOutput = producersByOutput;
        this.consumersByInput = consumersByInput;
        this.resourcesByCanonicalId = Map.copyOf(resourcesByCanonicalId);
        this.preferredNamespaces = List.copyOf(preferredNamespaces);
        this.stepsByResource = stepsByResource;
        this.rankStepsByResource = rankStepsByResource;
        this.advancedMachineThreshold = advancedMachineThreshold;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static RecipeGraphIndex empty() {
        return builder().build();
    }

    public int recipeCount() {
        return recipesById.size();
    }

    /** Every indexed recipe, after deduplication, in no particular order. */
    public Collection<NormalizedRecipe> recipes() {
        return recipesById.values();
    }

    public int resourceCount() {
        return resourcesByCanonicalId.size();
    }

    public Optional<NormalizedRecipe> findRecipeById(String recipeId) {
        return Optional.ofNullable(recipesById.get(recipeId));
    }

    public Optional<ResourceKey> findResourceByCanonicalId(String canonicalId) {
        return Optional.ofNullable(resourcesByCanonicalId.get(canonicalId));
    }

    public List<NormalizedRecipe> producersOf(ResourceKey resource) {
        return producersByOutput.getOrDefault(resource, List.of());
    }

    public List<NormalizedRecipe> consumersOf(ResourceKey resource) {
        return consumersByInput.getOrDefault(resource, List.of());
    }

    public ResourceKey selectPreferredCandidate(IngredientSlot slot) {
        if (slot.candidates().size() == 1) {
            return slot.primaryCandidate();
        }
        return slot.candidates().stream()
                .min(Comparator.comparingInt(this::rankStepsOf)
                        .thenComparingInt(this::namespaceRank)
                        .thenComparing(ResourceKey::canonicalId))
                .orElse(slot.primaryCandidate());
    }

    /** Machine-level gap from the shallowest alternative at which a recipe counts as advanced. */
    public int advancedMachineThreshold() {
        return advancedMachineThreshold;
    }

    /**
     * Fewest recipe steps from raw materials to {@code resource}: 0 for a resource without producers,
     * empty when it can only be made inside a loop.
     */
    public OptionalInt minimumSteps(ResourceKey resource) {
        return optional(stepsOf(resource));
    }

    /**
     * Rank steps (see the class comment) from raw materials to {@code resource}: 0 also for a loop that nothing
     * outside it feeds; empty only when the resource needs such a loop and something unreachable besides.
     */
    public OptionalInt rankSteps(ResourceKey resource) {
        return optional(rankStepsOf(resource));
    }

    /** {@code 1 + max} rank steps of the recipe's consumed inputs (cheapest candidate per slot); empty if unreachable. */
    public OptionalInt recipeSteps(NormalizedRecipe recipe) {
        return optional(recipeStepsOf(recipe));
    }

    /** Rank steps from raw materials to the recipe's machine; empty when there is no machine or no recipe for it. */
    public OptionalInt machineLevel(NormalizedRecipe recipe) {
        return optional(machineLevelOf(recipe));
    }

    /**
     * Selects the best upstream recipe for {@code target} with the {@link RecipeTierPolicy#STANDARD} policy.
     * Empty when the target should be drawn as a raw material.
     */
    public Optional<NormalizedRecipe> selectBestRecipe(
            ResourceKey target,
            Set<ResourceKey> activePath,
            Map<ResourceKey, String> recipeOverrides
    ) {
        return selectRecipe(target, activePath, recipeOverrides, RecipeTierPolicy.STANDARD).recipe();
    }

    /**
     * Selects the upstream recipe for {@code target} below the chart path {@code activePath}.
     * Order: the user's pinned recipe; producers whose inputs do not loop back to the target or an ancestor;
     * then looping producers whose loop takes outside input (drawn as a feedback cycle). When every producer
     * only converts back and forth, nothing is chosen and the outcome is {@link RecipeSelection.Outcome#CONVERSION_LOOP}.
     * Within each group, the tier policy ranks first and {@link #scoreRecipe} breaks ties.
     * With {@link RecipeTierPolicy#STANDARD}, far deeper producers (see the class comment) are never chosen
     * automatically, only when pinned.
     */
    public RecipeSelection selectRecipe(
            ResourceKey target,
            Set<ResourceKey> activePath,
            Map<ResourceKey, String> recipeOverrides,
            RecipeTierPolicy policy
    ) {
        return selectRecipe(target, unknownDemand(activePath), recipeOverrides, policy);
    }

    /**
     * {@link #selectRecipe(ResourceKey, Set, Map, RecipeTierPolicy)} with the chart path's demand: for each ancestor,
     * the units of {@code target} the path consumes per unit of that ancestor (null when unknown). A loop that closes
     * at an ancestor of known demand and returns less of it than it takes is then a conversion, not a feedback loop.
     */
    public RecipeSelection selectRecipe(
            ResourceKey target,
            Map<ResourceKey, BigRational> ancestorDemand,
            Map<ResourceKey, String> recipeOverrides,
            RecipeTierPolicy policy
    ) {
        List<NormalizedRecipe> producers = producersOf(target);
        if (producers.isEmpty()) {
            return RecipeSelection.none(RecipeSelection.Outcome.NO_PRODUCER);
        }

        if (recipeOverrides != null) {
            String pinnedId = recipeOverrides.get(target);
            if (pinnedId != null) {
                for (NormalizedRecipe candidate : producers) {
                    if (candidate.recipeId().equals(pinnedId)) {
                        return RecipeSelection.of(candidate, RecipeSelection.Outcome.OVERRIDE);
                    }
                }
            }
        }

        RecipeTierPolicy effectivePolicy = policy == null ? RecipeTierPolicy.STANDARD : policy;
        List<RecipeCandidate> assessed = assess(target, ancestorDemand, producers, effectivePolicy);
        RecipeCandidate best = bestOf(assessed, RecipeCandidate.LoopStatus.NONE, target, effectivePolicy);
        if (best != null) {
            return RecipeSelection.of(best.recipe(), RecipeSelection.Outcome.ACYCLIC);
        }
        best = bestOf(assessed, RecipeCandidate.LoopStatus.FEEDBACK, target, effectivePolicy);
        if (best != null) {
            return RecipeSelection.of(best.recipe(), RecipeSelection.Outcome.FEEDBACK_LOOP);
        }
        for (RecipeCandidate candidate : assessed) {
            if (!isTrivialSelfLoop(candidate.recipe(), target)) {
                return RecipeSelection.none(RecipeSelection.Outcome.CONVERSION_LOOP);
            }
        }
        return RecipeSelection.none(RecipeSelection.Outcome.NO_PRODUCER);
    }

    /**
     * For a chart root that {@link #selectRecipe} leaves as a {@link RecipeSelection.Outcome#CONVERSION_LOOP}:
     * the producer to expand it by one step anyway, so the loop is cut below the root (C1). The root is what the
     * user asked how to make, so showing it as its own raw material says nothing. Producers that consume the
     * target itself (anvil repairs and enchanting, and the like) never qualify: they only modify it.
     * First choice (C1″): a producer whose inputs can be made without the target, even by a deep machine that
     * {@link RecipeTierPolicy#STANDARD} leaves out (a nugget from an ingot, which comes from dust; not from
     * smelting a tool made of ingots). When the whole family has no way in (prismarine, its shards and stairs),
     * any producer that does not split fewer items into more (C1′: never wheat from its own hay bale).
     */
    public Optional<NormalizedRecipe> conversionLoopEntry(ResourceKey target, RecipeTierPolicy policy) {
        List<NormalizedRecipe> producers = producersOf(target);
        if (producers.isEmpty()) {
            return Optional.empty();
        }
        RecipeTierPolicy effectivePolicy = policy == null ? RecipeTierPolicy.STANDARD : policy;
        List<RecipeCandidate> fromOutside = new ArrayList<>();
        List<RecipeCandidate> notSplitting = new ArrayList<>();
        for (RecipeCandidate candidate : assess(target, Map.of(), producers, effectivePolicy)) {
            if (consumesTarget(candidate.recipe(), target)) {
                continue;
            }
            if (inputsMadeFromOutside(candidate.recipe(), target)) {
                fromOutside.add(candidate);
            }
            if (!splitsItems(candidate.recipe(), target)) {
                notSplitting.add(candidate);
            }
        }
        RecipeCandidate best = bestOf(fromOutside, RecipeCandidate.LoopStatus.CONVERSION, target, effectivePolicy);
        if (best == null) {
            best = bestOf(notSplitting, RecipeCandidate.LoopStatus.CONVERSION, target, effectivePolicy);
        }
        return best == null ? Optional.empty() : Optional.of(best.recipe());
    }

    /**
     * Assesses every producer of {@code target} (in {@link #producersOf} order) against the chart path
     * {@code ancestors} (the resources between the target and the chart root). Direct self-conversions
     * report {@link RecipeCandidate.LoopStatus#CONVERSION}. Loops are judged as with {@link RecipeTierPolicy#STANDARD}.
     */
    public List<RecipeCandidate> assessCandidates(ResourceKey target, Set<ResourceKey> ancestors) {
        return assessCandidates(target, ancestors, RecipeTierPolicy.STANDARD);
    }

    /** {@link #assessCandidates(ResourceKey, Set)} with the loops judged as {@code policy} sees them. */
    public List<RecipeCandidate> assessCandidates(ResourceKey target, Set<ResourceKey> ancestors,
                                                  RecipeTierPolicy policy) {
        return assessCandidates(target, unknownDemand(ancestors), policy);
    }

    /** {@link #assessCandidates(ResourceKey, Set, RecipeTierPolicy)} with the chart path's demand (see {@link #selectRecipe(ResourceKey, Map, Map, RecipeTierPolicy)}). */
    public List<RecipeCandidate> assessCandidates(ResourceKey target, Map<ResourceKey, BigRational> ancestorDemand,
                                                  RecipeTierPolicy policy) {
        List<NormalizedRecipe> producers = producersOf(target);
        if (producers.isEmpty()) {
            return List.of();
        }
        return List.copyOf(assess(target, ancestorDemand, producers,
                policy == null ? RecipeTierPolicy.STANDARD : policy));
    }

    private static Map<ResourceKey, BigRational> unknownDemand(Set<ResourceKey> ancestors) {
        Map<ResourceKey, BigRational> demand = new HashMap<>();
        if (ancestors != null) {
            for (ResourceKey ancestor : ancestors) {
                demand.put(ancestor, null);
            }
        }
        return demand;
    }

    private List<RecipeCandidate> assess(ResourceKey target, Map<ResourceKey, BigRational> ancestorDemand,
                                         List<NormalizedRecipe> producers, RecipeTierPolicy policy) {
        LoopProbe probe = new LoopProbe(target, ancestorDemand,
                policy == RecipeTierPolicy.STANDARD ? standardLoopView : fullLoopView);
        int size = producers.size();
        RecipeCandidate.LoopStatus[] loops = new RecipeCandidate.LoopStatus[size];
        int[] steps = new int[size];
        int[] levels = new int[size];
        boolean anyAcyclic = false;
        for (int i = 0; i < size; i++) {
            NormalizedRecipe recipe = producers.get(i);
            loops[i] = isTrivialSelfLoop(recipe, target)
                    ? RecipeCandidate.LoopStatus.CONVERSION
                    : probe.classify(recipe);
            steps[i] = recipeStepsOf(recipe);
            levels[i] = machineLevelOf(recipe);
            anyAcyclic |= loops[i] == RecipeCandidate.LoopStatus.NONE;
        }

        // Tiers compare against the non-looping producers (or every non-trivial producer when all loop)
        boolean[] inBase = new boolean[size];
        int baseLevel = UNREACHABLE;
        for (int i = 0; i < size; i++) {
            inBase[i] = anyAcyclic
                    ? loops[i] == RecipeCandidate.LoopStatus.NONE
                    : !isTrivialSelfLoop(producers.get(i), target);
            if (inBase[i]) {
                baseLevel = Math.min(baseLevel, levels[i]);
            }
        }
        int standardSteps = UNREACHABLE;
        for (int i = 0; i < size; i++) {
            if (inBase[i] && !isAdvancedLevel(levels[i], baseLevel)) {
                standardSteps = Math.min(standardSteps, steps[i]);
            }
        }

        List<RecipeCandidate> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            RecipeTier tier = RecipeTier.STANDARD;
            if (isAdvancedLevel(levels[i], baseLevel)) {
                tier = steps[i] != UNREACHABLE && steps[i] < standardSteps ? RecipeTier.SHORTCUT : RecipeTier.ADVANCED;
            } else if (policy == RecipeTierPolicy.STANDARD && isFarDeeper(target, producers.get(i))) {
                // Far deeper than a looping producer: the standard policy does not use it
                tier = RecipeTier.ADVANCED;
            }
            result.add(new RecipeCandidate(producers.get(i), loops[i], tier, optional(steps[i]), optional(levels[i])));
        }
        return result;
    }

    /** True when {@code recipe}'s machine is the threshold or more deeper than the shallowest producer of {@code resource}. */
    private boolean isFarDeeper(ResourceKey resource, NormalizedRecipe recipe) {
        Set<NormalizedRecipe> deeper = farDeeperProducers.get(resource);
        return deeper != null && deeper.contains(recipe);
    }

    private boolean isAdvancedLevel(int level, int baseLevel) {
        return level != UNREACHABLE && baseLevel != UNREACHABLE && level - baseLevel >= advancedMachineThreshold;
    }

    private RecipeCandidate bestOf(List<RecipeCandidate> assessed, RecipeCandidate.LoopStatus status,
                                   ResourceKey target, RecipeTierPolicy policy) {
        RecipeCandidate best = null;
        int bestRank = 0;
        int bestScore = 0;
        int bestSteps = UNREACHABLE;
        for (RecipeCandidate candidate : assessed) {
            if (candidate.loop() != status
                    || (policy == RecipeTierPolicy.STANDARD && isFarDeeper(target, candidate.recipe()))) {
                continue;
            }
            int rank = tierRank(candidate.tier(), policy);
            int score = scoreRecipe(candidate.recipe(), target);
            // Equal scores: prefer the inputs closest to raw materials before falling back to recipe-ID order
            int steps = stepsWithCatalystsOf(candidate.recipe());
            if (best == null || rank < bestRank
                    || (rank == bestRank && (score > bestScore || (score == bestScore && steps < bestSteps)))) {
                best = candidate;
                bestRank = rank;
                bestScore = score;
                bestSteps = steps;
            }
        }
        return best;
    }

    /** Like {@link #recipeStepsOf} but counting catalysts too (an inscriber press must be made once). */
    private int stepsWithCatalystsOf(NormalizedRecipe recipe) {
        int max = 0;
        for (IngredientSlot slot : recipe.inputs()) {
            int cheapest = UNREACHABLE;
            for (ResourceKey candidate : slot.candidates()) {
                cheapest = Math.min(cheapest, rankStepsOf(candidate));
            }
            if (cheapest == UNREACHABLE) {
                return UNREACHABLE;
            }
            max = Math.max(max, cheapest);
        }
        return max + 1;
    }

    private static int tierRank(RecipeTier tier, RecipeTierPolicy policy) {
        return switch (policy) {
            case STANDARD -> tier == RecipeTier.STANDARD ? 0 : 1;
            case ALLOW_SHORTCUT -> switch (tier) {
                case SHORTCUT -> 0;
                case STANDARD -> 1;
                case ADVANCED -> 2;
            };
        };
    }

    private int stepsOf(ResourceKey resource) {
        Integer steps = stepsByResource.get(resource);
        if (steps != null) {
            return steps;
        }
        return producersOf(resource).isEmpty() ? 0 : UNREACHABLE;
    }

    private int rankStepsOf(ResourceKey resource) {
        Integer steps = rankStepsByResource.get(resource);
        if (steps != null) {
            return steps;
        }
        return producersOf(resource).isEmpty() ? 0 : UNREACHABLE;
    }

    private int recipeStepsOf(NormalizedRecipe recipe) {
        if (recipe == null) {
            return UNREACHABLE;
        }
        int max = 0;
        for (IngredientSlot slot : recipe.inputs()) {
            if (slot.catalyst()) {
                continue;
            }
            int cheapest = UNREACHABLE;
            for (ResourceKey candidate : slot.candidates()) {
                cheapest = Math.min(cheapest, rankStepsOf(candidate));
            }
            if (cheapest == UNREACHABLE) {
                return UNREACHABLE;
            }
            max = Math.max(max, cheapest);
        }
        return max + 1;
    }

    private int machineLevelOf(NormalizedRecipe recipe) {
        ResourceKey machine = recipe == null ? null : recipe.machineIconKey();
        if (machine == null || producersOf(machine).isEmpty()) {
            return UNREACHABLE;
        }
        return rankStepsOf(machine);
    }

    private static OptionalInt optional(int steps) {
        return steps == UNREACHABLE ? OptionalInt.empty() : OptionalInt.of(steps);
    }

    public List<ResourceKey> searchResources(String query, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<ResourceKey> matches = new ArrayList<>();
        for (ResourceKey key : resourcesByCanonicalId.values()) {
            if (needle.isEmpty()
                    || key.id().toLowerCase(Locale.ROOT).contains(needle)
                    || key.displayName().toLowerCase(Locale.ROOT).contains(needle)) {
                matches.add(key);
            }
        }
        matches.sort(Comparator.comparingInt(this::namespaceRank).thenComparing(ResourceKey::id));
        return matches.size() <= limit ? matches : new ArrayList<>(matches.subList(0, limit));
    }

    private static boolean consumesTarget(NormalizedRecipe recipe, ResourceKey target) {
        for (IngredientSlot slot : recipe.inputs()) {
            if (!slot.catalyst() && slot.candidates().contains(target)) {
                return true;
            }
        }
        return false;
    }

    /** An all-item recipe that yields more of {@code target} than the items it consumes. */
    private boolean splitsItems(NormalizedRecipe recipe, ResourceKey target) {
        if (target.kind() != ResourceKind.ITEM) {
            return false;
        }
        BigRational consumed = BigRational.ZERO;
        for (IngredientSlot slot : recipe.inputs()) {
            if (slot.catalyst()) {
                continue;
            }
            if (selectPreferredCandidate(slot).kind() != ResourceKind.ITEM) {
                return false;
            }
            consumed = consumed.add(slot.effectiveAmountPerCraft(null));
        }
        return recipe.expectedOutputOf(target).compareTo(consumed) > 0;
    }

    /** Every consumed input of {@code recipe} is raw or has a producer that does not loop back to {@code target}. */
    private boolean inputsMadeFromOutside(NormalizedRecipe recipe, ResourceKey target) {
        // Loops among the input's own family (prismarine and its shards) are fine: only a way back to the target counts
        LoopProbe probe = new LoopProbe(target, Map.of(), fullLoopView);
        for (IngredientSlot slot : recipe.inputs()) {
            if (slot.catalyst()) {
                continue;
            }
            ResourceKey input = selectPreferredCandidate(slot);
            List<NormalizedRecipe> producers = producersOf(input);
            if (producers.isEmpty()) {
                continue;
            }
            boolean fromOutside = false;
            for (NormalizedRecipe producer : producers) {
                if (!isTrivialSelfLoop(producer, input)
                        && probe.classify(producer) == RecipeCandidate.LoopStatus.NONE) {
                    fromOutside = true;
                    break;
                }
            }
            if (!fromOutside) {
                return false;
            }
        }
        return true;
    }

    private boolean isTrivialSelfLoop(NormalizedRecipe recipe, ResourceKey target) {
        if (recipe.inputs().size() == 1 && recipe.outputs().size() == 1) {
            IngredientSlot onlyIn = recipe.inputs().get(0);
            if (!onlyIn.catalyst() && onlyIn.candidates().contains(target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Loop detection for one selection: the forbidden set is the target plus its chart ancestors.
     * Searches are bounded; an undecided search counts as "no loop" (keeps the previous behaviour).
     * Below the target the graph is the policy's {@link LoopView}.
     */
    private final class LoopProbe {
        private final ResourceKey target;
        private final LoopView view;
        private final Set<ResourceKey> forbidden;
        /** Units of an ancestor that one unit of the target makes along the chart path (inverse of its demand). */
        private final Map<ResourceKey, BigRational> ancestorYield = new HashMap<>();
        /** Fewest steps among forbidden resources: anything at or below it never needs them on its shortest route. */
        private final int forbiddenFloor;
        /** Closed loops holding a forbidden resource; the others are obtainable as raw materials. */
        private final Set<Integer> forbiddenLoops = new HashSet<>();
        /** Path-independent positive reach bits found so far. */
        private final Map<ResourceKey, Integer> proven = new HashMap<>();
        /** {@link #reachOf} results. */
        private final Map<ResourceKey, Integer> rootReach = new HashMap<>();
        private int visits;
        /** Budget of {@link #searchYield}, apart from the loop search that runs first. */
        private int yieldVisits;
        /** {@link #yieldOf} results; null values mean unbounded or undecided. */
        private final Map<ResourceKey, BigRational> yields = new HashMap<>();

        LoopProbe(ResourceKey target, Map<ResourceKey, BigRational> ancestorDemand, LoopView view) {
            this.target = target;
            this.view = view;
            this.forbidden = new HashSet<>();
            if (ancestorDemand != null) {
                forbidden.addAll(ancestorDemand.keySet());
                ancestorDemand.forEach((ancestor, demand) -> {
                    if (demand != null && demand.isPositive() && !ancestor.equals(target)) {
                        ancestorYield.put(ancestor, BigRational.ONE.divide(demand));
                    }
                });
            }
            forbidden.add(target);
            int floor = UNREACHABLE;
            for (ResourceKey key : forbidden) {
                floor = Math.min(floor, view.stepsOf(key));
            }
            this.forbiddenFloor = floor;
            for (ResourceKey key : forbidden) {
                Integer loop = view.closedLoopOf().get(key);
                if (loop != null) {
                    forbiddenLoops.add(loop);
                }
            }
        }

        RecipeCandidate.LoopStatus classify(NormalizedRecipe recipe) {
            // Each candidate gets the whole budget: one large family must not leave the next undecided
            visits = 0;
            yieldVisits = 0;
            List<IngredientSlot> loopSlots = new ArrayList<>();
            boolean outsideInput = false;
            for (IngredientSlot slot : recipe.inputs()) {
                if (slot.catalyst()) {
                    continue;
                }
                if (loopsBack(selectPreferredCandidate(slot))) {
                    loopSlots.add(slot);
                } else {
                    outsideInput = true;
                }
            }
            if (loopSlots.isEmpty()) {
                return RecipeCandidate.LoopStatus.NONE;
            }
            if (!productive(recipe, loopSlots)) {
                return RecipeCandidate.LoopStatus.CONVERSION;
            }
            if (outsideInput) {
                return RecipeCandidate.LoopStatus.FEEDBACK;
            }
            Set<ResourceKey> path = new HashSet<>();
            for (IngredientSlot slot : loopSlots) {
                if (!conversionOnly(selectPreferredCandidate(slot), path, 0)) {
                    return RecipeCandidate.LoopStatus.FEEDBACK;
                }
            }
            return RecipeCandidate.LoopStatus.CONVERSION;
        }

        /**
         * False when the loop returns no more of the target than it takes: a cycle that loses material (16 redstone
         * and cobblestone to one ore that enriches to 12 redstone) or only converts it back is not a way to make the
         * target. A loop that closes at an ancestor is judged the same way when the chart path's demand for the target
         * per unit of that ancestor is known; otherwise it counts as productive, as does a loop whose yield the bounded
         * search cannot settle.
         */
        private boolean productive(NormalizedRecipe recipe, List<IngredientSlot> loopSlots) {
            BigRational out = recipe.expectedOutputOf(target);
            if (!out.isPositive()) {
                return true;
            }
            BigRational targetPerCraft = BigRational.ZERO;
            for (IngredientSlot slot : loopSlots) {
                BigRational yield = yieldOf(selectPreferredCandidate(slot), new HashSet<>(), 0);
                if (yield == null) {
                    return true;
                }
                if (!yield.isPositive()) {
                    return false;
                }
                targetPerCraft = targetPerCraft.add(slot.effectiveAmountPerCraft(null).divide(yield));
            }
            return !targetPerCraft.isPositive() || out.compareTo(targetPerCraft) > 0;
        }

        /**
         * Most units of {@code resource} that one unit of the target makes through loop recipes (inputs made
         * without the forbidden set are free). An ancestor yields the inverse of the chart path's demand for the target
         * per unit of it. Null when unbounded or undecided, or when the loop closes at an ancestor of unknown demand.
         */
        private BigRational yieldOf(ResourceKey resource, Set<ResourceKey> path, int depth) {
            if (resource.equals(target)) {
                return BigRational.ONE;
            }
            BigRational viaChartPath = ancestorYield.get(resource);
            if (viaChartPath != null) {
                return viaChartPath;
            }
            if (forbidden.contains(resource)) {
                return null;
            }
            if (path.contains(resource)) {
                return BigRational.ZERO;
            }
            // Memoised by resource: a family of interconvertible blocks is otherwise searched once per route
            if (yields.containsKey(resource)) {
                return yields.get(resource);
            }
            BigRational yield = searchYield(resource, path, depth);
            yields.put(resource, yield);
            return yield;
        }

        private BigRational searchYield(ResourceKey resource, Set<ResourceKey> path, int depth) {
            if (depth >= LOOP_SEARCH_MAX_DEPTH || ++yieldVisits > LOOP_SEARCH_MAX_VISITS) {
                return null;
            }
            path.add(resource);
            try {
                BigRational best = BigRational.ZERO;
                for (NormalizedRecipe recipe : view.producersOf(resource)) {
                    BigRational out = recipe.expectedOutputOf(resource);
                    if (!out.isPositive()) {
                        continue;
                    }
                    BigRational targetPerCraft = BigRational.ZERO;
                    boolean usable = true;
                    for (IngredientSlot slot : recipe.inputs()) {
                        if (slot.catalyst()) {
                            continue;
                        }
                        ResourceKey input = selectPreferredCandidate(slot);
                        int bits = reachOf(input);
                        if (bits == 0) {
                            usable = false;
                            break;
                        }
                        if (bits != REACH_FREE) {
                            continue;
                        }
                        BigRational inputYield = yieldOf(input, path, depth + 1);
                        if (inputYield == null) {
                            return null;
                        }
                        if (!inputYield.isPositive()) {
                            usable = false;
                            break;
                        }
                        targetPerCraft = targetPerCraft.add(slot.effectiveAmountPerCraft(null).divide(inputYield));
                    }
                    if (!usable) {
                        continue;
                    }
                    if (!targetPerCraft.isPositive()) {
                        return null;
                    }
                    BigRational yield = out.divide(targetPerCraft);
                    if (yield.compareTo(best) > 0) {
                        best = yield;
                    }
                }
                return best;
            } finally {
                path.remove(resource);
            }
        }

        /**
         * True when {@code input} cannot be made without the forbidden set but could be if it were raw.
         * Inputs that cannot be made at all (a separate loop) do not loop back here: they become raw at their own node.
         */
        private boolean loopsBack(ResourceKey input) {
            return reachOf(input) == REACH_FREE;
        }

        /**
         * {@link #reach} from an empty path. That value is exact (a derivation never repeats its root), so it is
         * kept for the probe unless the search ran out of budget.
         */
        private int reachOf(ResourceKey resource) {
            Integer known = rootReach.get(resource);
            if (known != null) {
                return known;
            }
            int bits = reach(resource, new HashSet<>(), 0);
            if (visits <= LOOP_SEARCH_MAX_VISITS) {
                rootReach.put(resource, bits);
            }
            return bits;
        }

        /**
         * True when every recipe for {@code resource} inside the loop consumes only loop materials and the loop
         * closes at the target. Closing at a strict ancestor means that ancestor already accepted the loop.
         */
        private boolean conversionOnly(ResourceKey resource, Set<ResourceKey> path, int depth) {
            if (resource.equals(target) || path.contains(resource)) {
                return true;
            }
            if (forbidden.contains(resource)) {
                return false;
            }
            if (depth >= LOOP_SEARCH_MAX_DEPTH || ++visits > LOOP_SEARCH_MAX_VISITS) {
                return false;
            }
            path.add(resource);
            try {
                for (NormalizedRecipe recipe : view.producersOf(resource)) {
                    for (IngredientSlot slot : recipe.inputs()) {
                        if (slot.catalyst()) {
                            continue;
                        }
                        ResourceKey input = selectPreferredCandidate(slot);
                        if (!loopsBack(input) || !conversionOnly(input, path, depth + 1)) {
                            return false;
                        }
                    }
                }
                return true;
            } finally {
                path.remove(resource);
            }
        }

        /**
         * Reach bits of {@code resource}: {@link #REACH_SAFE} if it can be made avoiding the forbidden set,
         * {@link #REACH_FREE} if it could be made treating the forbidden set as raw. Resources on {@code path}
         * count as not yet made (least fixed point); positive results are path-independent and cached.
         */
        private int reach(ResourceKey resource, Set<ResourceKey> path, int depth) {
            if (forbidden.contains(resource)) {
                return REACH_FREE;
            }
            List<NormalizedRecipe> producers = view.producersOf(resource);
            if (producers.isEmpty()) {
                return REACH_BOTH;
            }
            int steps = view.stepsOf(resource);
            if (steps != UNREACHABLE && steps <= forbiddenFloor) {
                return REACH_BOTH;
            }
            Integer loop = view.closedLoopOf().get(resource);
            if (loop != null && !forbiddenLoops.contains(loop)) {
                // A closed loop away from the forbidden set is obtained at its own node without it
                return REACH_BOTH;
            }
            Integer known = proven.get(resource);
            int knownBits = known == null ? 0 : known;
            if (knownBits == REACH_BOTH || path.contains(resource)) {
                return knownBits;
            }
            if (depth >= LOOP_SEARCH_MAX_DEPTH || ++visits > LOOP_SEARCH_MAX_VISITS) {
                return REACH_BOTH;
            }
            path.add(resource);
            int result = knownBits;
            for (NormalizedRecipe recipe : producers) {
                int recipeBits = REACH_BOTH;
                for (IngredientSlot slot : recipe.inputs()) {
                    if (slot.catalyst()) {
                        continue;
                    }
                    int slotBits = 0;
                    for (ResourceKey candidate : slot.candidates()) {
                        slotBits |= reach(candidate, path, depth + 1);
                        if (slotBits == REACH_BOTH) {
                            break;
                        }
                    }
                    recipeBits &= slotBits;
                    if (recipeBits == 0) {
                        break;
                    }
                }
                result |= recipeBits;
                if (result == REACH_BOTH) {
                    break;
                }
            }
            path.remove(resource);
            if (result != 0) {
                proven.put(resource, result);
            }
            return result;
        }
    }

    private int scoreRecipe(NormalizedRecipe recipe, ResourceKey target) {
        int score = recipe.priorityScore() * 100;
        // Prefer recipes with higher accuracy (Stage B enriched)
        score += accuracyRank(recipe.processSpec().accuracy()) * 25;

        List<IngredientSlot> consumedInputs = recipe.inputs().stream()
                .filter(slot -> !slot.catalyst())
                .toList();
        if (consumedInputs.size() == 1 && recipe.outputs().size() == 1) {
            IngredientSlot onlyIn = consumedInputs.get(0);
            String inId = onlyIn.primaryCandidate().id().toLowerCase(Locale.ROOT);
            String targetId = target.id().toLowerCase(Locale.ROOT);
            boolean blockInput = inId.contains("block") || inId.contains("storage_blocks");
            // Penalize recipes that look like unpackaging (1 block -> 9 ingots) or repacking (9 nuggets -> 1 ingot)
            if (blockInput && !targetId.contains("block")) {
                score -= 150;
            }
            if (inId.contains("nugget") && !targetId.contains("nugget")) {
                score -= 150;
            }
            // Slightly penalize crushing an ingot back into dust when primary synthesis/enriching exists
            if (inId.contains("ingot") && targetId.contains("dust")) {
                score -= 40;
            }
            // Prefer enriched materials (e.g. Mekanism Enriched Redstone/Diamond/Obsidian -> 80 mB)
            // over un-enriched dust (10 mB) for chemical/infusion conversion recipes
            if (target.kind().isFluidLike() && !blockInput) {
                String recipeId = recipe.recipeId().toLowerCase(Locale.ROOT);
                String categoryId = recipe.categoryId().toLowerCase(Locale.ROOT);
                boolean enrichedInput = inId.contains("enriched") || recipeId.contains("from_enriched");
                if (enrichedInput) {
                    score += 120;
                }
                if (categoryId.contains("conversion") && onlyIn.amount().isPositive()) {
                    double yieldPerInput = recipe.outputs().get(0).expectedAmountPerCraft()
                            .divide(onlyIn.amount()).toDouble();
                    if (Double.isFinite(yieldPerInput) && yieldPerInput > 0.0d) {
                        score += Math.min(60, (int) Math.floor(yieldPerInput / 2.0d));
                    }
                }
            }
        }
        // Prefer primary output matching target
        if (!recipe.outputs().isEmpty() && recipe.outputs().get(0).resource().equals(target)) {
            score += 40;
        }
        return score;
    }

    private int accuracyRank(AccuracyLevel level) {
        return switch (level) {
            case EXACT -> 5;
            case CONFIG_DERIVED -> 4;
            case USER_DEFINED -> 3;
            case ESTIMATED -> 2;
            case UNKNOWN -> 1;
        };
    }

    private int namespaceRank(ResourceKey key) {
        int idx = preferredNamespaces.indexOf(key.namespace());
        return idx >= 0 ? idx : preferredNamespaces.size() + 1;
    }

    public static final class Builder {
        private final Map<String, NormalizedRecipe> byId = new LinkedHashMap<>();
        private final Map<String, String> ioSignatureToId = new HashMap<>();
        private List<String> preferredNamespaces = DEFAULT_NAMESPACE_PRIORITY;
        private int advancedMachineThreshold = DEFAULT_ADVANCED_MACHINE_THRESHOLD;

        public Builder preferredNamespaces(List<String> namespaces) {
            if (namespaces != null && !namespaces.isEmpty()) {
                this.preferredNamespaces = List.copyOf(namespaces);
            }
            return this;
        }

        /** Machine-level gap (at least 1) from the shallowest alternative at which a recipe counts as advanced. */
        public Builder advancedMachineThreshold(int threshold) {
            this.advancedMachineThreshold = Math.max(1, threshold);
            return this;
        }

        /**
         * Adds a recipe with automatic JEI/EMI deduplication. If an equivalent recipe already exists,
         * retains the version with richer accuracy / priority metadata.
         */
        public Builder addRecipe(NormalizedRecipe recipe) {
            if (recipe == null || recipe.outputs().isEmpty()) {
                return this;
            }
            NormalizedRecipe existingById = byId.get(recipe.recipeId());
            if (existingById != null) {
                if (isRicher(recipe, existingById)) {
                    String oldSig = existingById.ioSignature();
                    String newSig = recipe.ioSignature();
                    if (!oldSig.equals(newSig) && recipe.recipeId().equals(ioSignatureToId.get(oldSig))) {
                        ioSignatureToId.remove(oldSig);
                    }
                    String collidingId = ioSignatureToId.get(newSig);
                    if (collidingId != null && !collidingId.equals(recipe.recipeId())) {
                        NormalizedRecipe colliding = byId.get(collidingId);
                        if (colliding != null && !isRicher(recipe, colliding)) {
                            byId.remove(recipe.recipeId());
                            return this;
                        }
                        byId.remove(collidingId);
                    }
                    byId.put(recipe.recipeId(), recipe);
                    ioSignatureToId.put(newSig, recipe.recipeId());
                }
                return this;
            }

            String sig = recipe.ioSignature();
            String existingSigId = ioSignatureToId.get(sig);
            if (existingSigId != null) {
                NormalizedRecipe existingBySig = byId.get(existingSigId);
                if (existingBySig != null && isRicher(recipe, existingBySig)) {
                    byId.remove(existingSigId);
                    byId.put(recipe.recipeId(), recipe);
                    ioSignatureToId.put(sig, recipe.recipeId());
                }
                return this;
            }

            byId.put(recipe.recipeId(), recipe);
            ioSignatureToId.put(sig, recipe.recipeId());
            return this;
        }

        public Builder addAll(Iterable<NormalizedRecipe> recipes) {
            for (NormalizedRecipe recipe : recipes) {
                addRecipe(recipe);
            }
            return this;
        }

        private boolean isRicher(NormalizedRecipe candidate, NormalizedRecipe existing) {
            int candAcc = accuracyWeight(candidate.processSpec().accuracy());
            int existAcc = accuracyWeight(existing.processSpec().accuracy());
            if (candAcc != existAcc) {
                return candAcc > existAcc;
            }
            if (candidate.priorityScore() != existing.priorityScore()) {
                return candidate.priorityScore() > existing.priorityScore();
            }
            // Prefer recipes that declare supported upgrades or positive base ticks
            int candMeta = candidate.processSpec().supportedUpgrades().size()
                    + (candidate.processSpec().baseTicks().isPositive() ? 1 : 0);
            int existMeta = existing.processSpec().supportedUpgrades().size()
                    + (existing.processSpec().baseTicks().isPositive() ? 1 : 0);
            return candMeta > existMeta;
        }

        private int accuracyWeight(AccuracyLevel level) {
            return switch (level) {
                case EXACT -> 5;
                case CONFIG_DERIVED -> 4;
                case USER_DEFINED -> 3;
                case ESTIMATED -> 2;
                case UNKNOWN -> 1;
            };
        }

        public RecipeGraphIndex build() {
            Map<ResourceKey, List<NormalizedRecipe>> producers = new HashMap<>();
            Map<ResourceKey, Set<NormalizedRecipe>> consumerSets = new HashMap<>();
            Map<String, ResourceKey> resources = new LinkedHashMap<>();

            for (NormalizedRecipe recipe : byId.values()) {
                for (OutputSlot out : recipe.outputs()) {
                    ResourceKey key = out.resource();
                    resources.putIfAbsent(key.canonicalId(), key);
                    producers.computeIfAbsent(key, k -> new ArrayList<>()).add(recipe);
                }
                for (IngredientSlot in : recipe.inputs()) {
                    for (ResourceKey candidate : in.candidates()) {
                        resources.putIfAbsent(candidate.canonicalId(), candidate);
                        consumerSets.computeIfAbsent(candidate, k -> new LinkedHashSet<>()).add(recipe);
                    }
                }
            }

            Map<ResourceKey, List<NormalizedRecipe>> immutableProducers = new HashMap<>();
            for (Map.Entry<ResourceKey, List<NormalizedRecipe>> e : producers.entrySet()) {
                e.getValue().sort(Comparator
                        .comparingInt(NormalizedRecipe::priorityScore).reversed()
                        .thenComparing(NormalizedRecipe::recipeId));
                immutableProducers.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
            }

            Map<ResourceKey, List<NormalizedRecipe>> immutableConsumers = new HashMap<>();
            for (Map.Entry<ResourceKey, Set<NormalizedRecipe>> e : consumerSets.entrySet()) {
                List<NormalizedRecipe> list = new ArrayList<>(e.getValue());
                list.sort(Comparator
                        .comparingInt(NormalizedRecipe::priorityScore).reversed()
                        .thenComparing(NormalizedRecipe::recipeId));
                immutableConsumers.put(e.getKey(), Collections.unmodifiableList(list));
            }

            Map<ResourceKey, Integer> strictSteps =
                    computeMinimumSteps(byId.values(), resources.values(), Map.of(), producers, Set.of());
            Map<ResourceKey, Integer> closedLoopOf = new HashMap<>();
            Map<ResourceKey, Integer> rankSteps = computeRankSteps(
                    byId.values(), resources.values(), immutableProducers, Map.of(), strictSteps, closedLoopOf);
            LoopView fullView = new LoopView(Collections.unmodifiableMap(immutableProducers),
                    Collections.unmodifiableMap(strictSteps), Collections.unmodifiableMap(closedLoopOf));

            Map<ResourceKey, Set<NormalizedRecipe>> farDeeper =
                    farDeeperProducers(immutableProducers, rankSteps, advancedMachineThreshold);
            LoopView standardView = fullView;
            if (!farDeeper.isEmpty()) {
                Map<ResourceKey, List<NormalizedRecipe>> standardProducers = new HashMap<>(immutableProducers);
                for (Map.Entry<ResourceKey, Set<NormalizedRecipe>> e : farDeeper.entrySet()) {
                    List<NormalizedRecipe> kept = new ArrayList<>(immutableProducers.get(e.getKey()));
                    kept.removeIf(e.getValue()::contains);
                    standardProducers.put(e.getKey(), Collections.unmodifiableList(kept));
                }
                Map<ResourceKey, Integer> standardStrict = computeMinimumSteps(
                        byId.values(), resources.values(), farDeeper, standardProducers, Set.of());
                Map<ResourceKey, Integer> standardClosed = new HashMap<>();
                computeRankSteps(byId.values(), resources.values(), standardProducers, farDeeper,
                        standardStrict, standardClosed);
                standardView = new LoopView(Collections.unmodifiableMap(standardProducers),
                        Collections.unmodifiableMap(standardStrict), Collections.unmodifiableMap(standardClosed));
            }
            return new RecipeGraphIndex(
                    byId,
                    Collections.unmodifiableMap(immutableProducers),
                    Collections.unmodifiableMap(immutableConsumers),
                    resources,
                    preferredNamespaces,
                    Collections.unmodifiableMap(strictSteps),
                    Collections.unmodifiableMap(rankSteps),
                    fullView,
                    standardView,
                    Collections.unmodifiableMap(farDeeper),
                    advancedMachineThreshold
            );
        }

        /**
         * For each resource, the producers (identity set) whose machine level is at least {@code threshold} above
         * the shallowest machine level among all its producers; resources with none are absent. Machine levels are
         * rank steps of the machine, as {@link RecipeGraphIndex#machineLevel}. Never holds a resource's every producer.
         */
        private static Map<ResourceKey, Set<NormalizedRecipe>> farDeeperProducers(
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                Map<ResourceKey, Integer> rankSteps,
                int threshold
        ) {
            Map<ResourceKey, Set<NormalizedRecipe>> result = new HashMap<>();
            for (Map.Entry<ResourceKey, List<NormalizedRecipe>> e : producers.entrySet()) {
                List<NormalizedRecipe> list = e.getValue();
                if (list.size() < 2) {
                    continue;
                }
                int[] levels = new int[list.size()];
                int shallowest = UNREACHABLE;
                for (int i = 0; i < levels.length; i++) {
                    ResourceKey machine = list.get(i).machineIconKey();
                    levels[i] = machine == null || !producers.containsKey(machine)
                            ? UNREACHABLE
                            : rankSteps.getOrDefault(machine, UNREACHABLE);
                    shallowest = Math.min(shallowest, levels[i]);
                }
                if (shallowest == UNREACHABLE) {
                    continue;
                }
                Set<NormalizedRecipe> deeper = null;
                for (int i = 0; i < levels.length; i++) {
                    if (levels[i] != UNREACHABLE && levels[i] - shallowest >= threshold) {
                        if (deeper == null) {
                            deeper = Collections.newSetFromMap(new IdentityHashMap<>());
                        }
                        deeper.add(list.get(i));
                    }
                }
                if (deeper != null) {
                    result.put(e.getKey(), deeper);
                }
            }
            return result;
        }

        /**
         * Rank steps: repeats {@link #computeMinimumSteps} with more raw materials until every producible resource
         * is settled. Each round adds the closed loops among the unsettled resources: strongly connected groups whose
         * blocked inputs all lie inside the group, so nothing outside can feed them. Records each group's members
         * in {@code closedLoopOf}. {@code producers} must already leave out {@code excluded}
         * (see {@link #computeMinimumSteps}).
         */
        private static Map<ResourceKey, Integer> computeRankSteps(
                Collection<NormalizedRecipe> recipeSet,
                Collection<ResourceKey> allResources,
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                Map<ResourceKey, Set<NormalizedRecipe>> excluded,
                Map<ResourceKey, Integer> strictSteps,
                Map<ResourceKey, Integer> closedLoopOf
        ) {
            Map<ResourceKey, Integer> steps = strictSteps;
            Set<ResourceKey> seeds = new HashSet<>();
            int nextGroupId = 0;
            while (true) {
                List<ResourceKey> unsettled = new ArrayList<>();
                for (ResourceKey key : allResources) {
                    if (!steps.containsKey(key) && producers.containsKey(key)) {
                        unsettled.add(key);
                    }
                }
                if (unsettled.isEmpty()) {
                    return steps;
                }
                Map<ResourceKey, Integer> closed = closedLoopMembers(unsettled, steps, producers, nextGroupId);
                if (closed.isEmpty()) {
                    return steps;
                }
                nextGroupId += unsettled.size();
                closedLoopOf.putAll(closed);
                seeds.addAll(closed.keySet());
                steps = computeMinimumSteps(recipeSet, allResources, excluded, producers, seeds);
            }
        }

        /**
         * Members of the strongly connected groups of {@code unsettled} (edge: resource -> unsettled candidate of a
         * slot with no settled candidate, in one of its recipes) that have no edge leaving the group, each mapped to
         * a group number unique across rounds ({@code firstId} and up).
         */
        private static Map<ResourceKey, Integer> closedLoopMembers(
                List<ResourceKey> unsettled,
                Map<ResourceKey, Integer> settled,
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                int firstId
        ) {
            Map<ResourceKey, Integer> indexOf = new HashMap<>();
            for (int i = 0; i < unsettled.size(); i++) {
                indexOf.put(unsettled.get(i), i);
            }
            int n = unsettled.size();
            List<int[]> edges = new ArrayList<>(n);
            for (ResourceKey key : unsettled) {
                Set<Integer> targets = new LinkedHashSet<>();
                for (NormalizedRecipe recipe : producers.get(key)) {
                    for (IngredientSlot slot : recipe.inputs()) {
                        if (slot.catalyst() || slot.candidates().stream().anyMatch(settled::containsKey)) {
                            continue;
                        }
                        for (ResourceKey candidate : slot.candidates()) {
                            Integer target = indexOf.get(candidate);
                            if (target != null) {
                                targets.add(target);
                            }
                        }
                    }
                }
                edges.add(targets.stream().mapToInt(Integer::intValue).toArray());
            }

            // Iterative Tarjan
            int[] order = new int[n];
            int[] low = new int[n];
            int[] component = new int[n];
            java.util.Arrays.fill(order, -1);
            boolean[] onStack = new boolean[n];
            int[] stack = new int[n];
            int stackSize = 0;
            int[] callNode = new int[n];
            int[] callEdge = new int[n];
            int counter = 0;
            int components = 0;
            for (int start = 0; start < n; start++) {
                if (order[start] >= 0) {
                    continue;
                }
                int depth = 0;
                callNode[0] = start;
                callEdge[0] = 0;
                order[start] = low[start] = counter++;
                stack[stackSize++] = start;
                onStack[start] = true;
                while (depth >= 0) {
                    int v = callNode[depth];
                    if (callEdge[depth] < edges.get(v).length) {
                        int w = edges.get(v)[callEdge[depth]++];
                        if (order[w] < 0) {
                            order[w] = low[w] = counter++;
                            stack[stackSize++] = w;
                            onStack[w] = true;
                            depth++;
                            callNode[depth] = w;
                            callEdge[depth] = 0;
                        } else if (onStack[w]) {
                            low[v] = Math.min(low[v], order[w]);
                        }
                        continue;
                    }
                    if (low[v] == order[v]) {
                        int w;
                        do {
                            w = stack[--stackSize];
                            onStack[w] = false;
                            component[w] = components;
                        } while (w != v);
                        components++;
                    }
                    depth--;
                    if (depth >= 0) {
                        int parent = callNode[depth];
                        low[parent] = Math.min(low[parent], low[v]);
                    }
                }
            }

            boolean[] leaves = new boolean[components];
            java.util.Arrays.fill(leaves, true);
            for (int v = 0; v < n; v++) {
                for (int w : edges.get(v)) {
                    if (component[w] != component[v]) {
                        leaves[component[v]] = false;
                    }
                }
            }
            Map<ResourceKey, Integer> closed = new HashMap<>();
            for (int v = 0; v < n; v++) {
                if (leaves[component[v]]) {
                    closed.put(unsettled.get(v), firstId + component[v]);
                }
            }
            return closed;
        }

        /**
         * Fewest steps from raw materials for every reachable resource (Knuth's generalisation of Dijkstra for
         * AND-OR graphs; every recipe costs 1, so resources are settled level by level). A slot is ready as soon
         * as its first candidate settles, which is its cheapest one; a recipe completes when its last consumed slot
         * is ready, at that slot's level + 1. Resources never settled are only made inside loops.
         * {@code seeds} start at level 0 as raw materials although they have producers.
         * A recipe in {@code excluded} for one of its outputs does not make that output.
         */
        private static Map<ResourceKey, Integer> computeMinimumSteps(
                Collection<NormalizedRecipe> recipeSet,
                Collection<ResourceKey> allResources,
                Map<ResourceKey, Set<NormalizedRecipe>> excluded,
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                Set<ResourceKey> seeds
        ) {
            List<NormalizedRecipe> recipes = new ArrayList<>(recipeSet);
            int[] pendingSlots = new int[recipes.size()];
            boolean[][] slotReady = new boolean[recipes.size()][];
            Map<ResourceKey, List<int[]>> waitingSlots = new HashMap<>();
            List<ResourceKey> current = new ArrayList<>();
            List<ResourceKey> next = new ArrayList<>();

            for (int r = 0; r < recipes.size(); r++) {
                List<IngredientSlot> inputs = recipes.get(r).inputs();
                slotReady[r] = new boolean[inputs.size()];
                for (int s = 0; s < inputs.size(); s++) {
                    IngredientSlot slot = inputs.get(s);
                    if (slot.catalyst()) {
                        continue;
                    }
                    pendingSlots[r]++;
                    for (ResourceKey candidate : slot.candidates()) {
                        waitingSlots.computeIfAbsent(candidate, k -> new ArrayList<>()).add(new int[]{r, s});
                    }
                }
                if (pendingSlots[r] == 0) {
                    addOutputs(recipes.get(r), excluded, next);
                }
            }
            for (ResourceKey key : allResources) {
                if (!producers.containsKey(key) || seeds.contains(key)) {
                    current.add(key);
                }
            }

            Map<ResourceKey, Integer> steps = new HashMap<>();
            int level = 0;
            while (!current.isEmpty() || !next.isEmpty()) {
                for (ResourceKey key : current) {
                    if (steps.putIfAbsent(key, level) != null) {
                        continue;
                    }
                    for (int[] use : waitingSlots.getOrDefault(key, List.of())) {
                        int r = use[0];
                        int s = use[1];
                        if (slotReady[r][s]) {
                            continue;
                        }
                        slotReady[r][s] = true;
                        if (--pendingSlots[r] == 0) {
                            addOutputs(recipes.get(r), excluded, next);
                        }
                    }
                }
                current = next;
                next = new ArrayList<>();
                level++;
            }
            return steps;
        }

        private static void addOutputs(NormalizedRecipe recipe, Map<ResourceKey, Set<NormalizedRecipe>> excluded,
                                       List<ResourceKey> into) {
            for (OutputSlot out : recipe.outputs()) {
                Set<NormalizedRecipe> skip = excluded.get(out.resource());
                if (skip == null || !skip.contains(recipe)) {
                    into.add(out.resource());
                }
            }
        }
    }
}
