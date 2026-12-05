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
 * (looping ones included, those that consume the resource itself not), and never selects them automatically (a pin
 * still can). An end-game machine that makes a looped resource (the nucleosynthesizer's redstone block or diamond) then no longer feeds the loop from outside,
 * and the loop resolves to a raw material as it would without it.
 *
 * <p>A conversion, a producer that only goes round a cycle without making more than it takes (evaporating liquid
 * sulfuric acid that only comes from condensing the gas back), is no producer: the steps and loop detection leave it
 * out, no policy selects it automatically, and its machine does not count as the shallowest one.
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

    /**
     * Categories whose output is decided by something the viewer shows but the materials do not: the crafting
     * pattern (dropped on import) and the stonecutter's pick. Never judged ambiguous
     * (see {@link Builder#ambiguousProducers}).
     */
    private static final Set<String> SHOWN_CHOICE_CATEGORIES = Set.of("minecraft:crafting", "minecraft:stonecutting");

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
    /** Conversions per resource (identity sets; see {@link Builder#conversionProducers}). */
    private final Map<ResourceKey, Set<NormalizedRecipe>> conversionProducers;
    /** Producers with ambiguous materials per resource (identity sets; see {@link Builder#ambiguousProducers}). */
    private final Map<ResourceKey, Set<NormalizedRecipe>> ambiguousProducers;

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
            Map<ResourceKey, Set<NormalizedRecipe>> conversionProducers,
            Map<ResourceKey, Set<NormalizedRecipe>> ambiguousProducers,
            int advancedMachineThreshold
    ) {
        this.ambiguousProducers = ambiguousProducers;
        this.fullLoopView = fullLoopView;
        this.standardLoopView = standardLoopView;
        this.farDeeperProducers = farDeeperProducers;
        this.conversionProducers = conversionProducers;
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
        // Namespace first: a modded block found only in world generation is raw, so it would beat vanilla planks
        // made from logs. The viewer's first candidate then breaks ties among equally deep vanilla ones.
        ResourceKey primary = slot.primaryCandidate();
        return slot.candidates().stream()
                .min(Comparator.comparingInt(this::namespaceRank)
                        .thenComparingInt(this::rankStepsOf)
                        .thenComparing(candidate -> !candidate.equals(primary))
                        .thenComparing(ResourceKey::canonicalId))
                .orElse(primary);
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
     * automatically, only when pinned. Under every policy, neither are conversions (see the class comment).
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
            anyAcyclic |= loops[i] == RecipeCandidate.LoopStatus.NONE && !isConversionProducer(target, recipe);
        }

        // Tiers compare against the non-looping producers (or every non-trivial producer when all loop), never
        // against a conversion: it is not a candidate, so its shallow machine must not push others out
        boolean[] inBase = new boolean[size];
        int baseLevel = UNREACHABLE;
        for (int i = 0; i < size; i++) {
            inBase[i] = !isConversionProducer(target, producers.get(i)) && (anyAcyclic
                    ? loops[i] == RecipeCandidate.LoopStatus.NONE
                    : !isTrivialSelfLoop(producers.get(i), target));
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

    /**
     * {@link #assessCandidates(ResourceKey, Set, RecipeTierPolicy)} in automatic-selection order. First the producers
     * that automatic selection may use, by loop status ({@code NONE}, {@code FEEDBACK}, {@code CONVERSION}), each
     * group in the order {@link #selectRecipe} prefers them; then, ranked the same way, the producers only used when
     * pinned: conversions, and with {@link RecipeTierPolicy#STANDARD} the far deeper producers.
     */
    public List<RecipeCandidate> rankCandidates(ResourceKey target, Set<ResourceKey> ancestors,
                                                RecipeTierPolicy policy) {
        RecipeTierPolicy effectivePolicy = policy == null ? RecipeTierPolicy.STANDARD : policy;
        List<RecipeCandidate> assessed = assessCandidates(target, ancestors, effectivePolicy);
        List<RecipeCandidate> ranked = new ArrayList<>(assessed.size());
        for (boolean excluded : new boolean[] {false, true}) {
            for (RecipeCandidate.LoopStatus status : RecipeCandidate.LoopStatus.values()) {
                List<RecipeCandidate> group = new ArrayList<>();
                for (RecipeCandidate candidate : assessed) {
                    if (candidate.loop() == status && excludedFromAuto(target, candidate, effectivePolicy) == excluded) {
                        group.add(candidate);
                    }
                }
                ranked.addAll(rankWithin(group, target, effectivePolicy));
            }
        }
        return List.copyOf(ranked);
    }

    private boolean excludedFromAuto(ResourceKey target, RecipeCandidate candidate, RecipeTierPolicy policy) {
        return isConversionProducer(target, candidate.recipe())
                || (policy == RecipeTierPolicy.STANDARD && isFarDeeper(target, candidate.recipe()));
    }

    /** True when {@code recipe} is a conversion for {@code resource} (see {@link Builder#conversionProducers}). */
    private boolean isConversionProducer(ResourceKey resource, NormalizedRecipe recipe) {
        Set<NormalizedRecipe> conversions = conversionProducers.get(resource);
        return conversions != null && conversions.contains(recipe);
    }

    private RecipeCandidate bestOf(List<RecipeCandidate> assessed, RecipeCandidate.LoopStatus status,
                                   ResourceKey target, RecipeTierPolicy policy) {
        List<RecipeCandidate> group = new ArrayList<>();
        for (RecipeCandidate candidate : assessed) {
            if (candidate.loop() == status && !excludedFromAuto(target, candidate, policy)) {
                group.add(candidate);
            }
        }
        return group.isEmpty() ? null : rankWithin(group, target, policy).get(0);
    }

    /**
     * {@code group} from most to least preferred: rank (last resorts last, then the tier policy), then the higher
     * {@link #scoreRecipe}, then the recipe ID's namespace priority, then the inputs closest to raw materials,
     * then the given order.
     */
    private List<RecipeCandidate> rankWithin(List<RecipeCandidate> group, ResourceKey target,
                                             RecipeTierPolicy policy) {
        int size = group.size();
        int[] rank = new int[size];
        int[] score = new int[size];
        int[] origin = new int[size];
        int[] steps = new int[size];
        List<Integer> order = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            RecipeCandidate candidate = group.get(i);
            // Recycling (smelting gear back into nuggets), byproducts (one of a loot roll's many outcomes) and
            // ambiguous materials (melting a scroll of any rarity) are a last resort, ahead of the tiers. Unwrapping
            // (draining a tank that comes back) makes something from nothing, so it comes after them
            int lastResort = 0;
            if (size > 1) {
                NormalizedRecipe recipe = candidate.recipe();
                if (isUnwrapping(recipe, target)) {
                    lastResort = 11;
                } else if (isByproduct(recipe, target)
                        || ambiguousProducers.getOrDefault(target, Set.of()).contains(recipe)
                        || isRecycling(recipe, target, policy)) {
                    lastResort = 10;
                }
            }
            rank[i] = lastResort + tierRank(candidate.tier(), policy);
            score[i] = scoreRecipe(candidate.recipe(), target);
            // Equal scores: vanilla and the core mods' own recipes first. A modded recipe from a raw drop is
            // otherwise a step closer to raw materials than the vanilla one (sticks from a root item vs from planks)
            origin[i] = recipeNamespaceRank(candidate.recipe().recipeId());
            // Then the inputs closest to raw materials before falling back to recipe-ID order
            steps[i] = stepsWithCatalystsOf(candidate.recipe());
            order.add(i);
        }
        order.sort(Comparator.<Integer>comparingInt(i -> rank[i])
                .thenComparing(i -> score[i], Comparator.reverseOrder())
                .thenComparingInt(i -> origin[i])
                .thenComparingInt(i -> steps[i]));
        List<RecipeCandidate> ranked = new ArrayList<>(size);
        for (int i : order) {
            ranked.add(group.get(i));
        }
        return ranked;
    }

    /**
     * {@code target} is not the recipe's first output, among three or more output resources. Viewers list every
     * outcome of a loot roll (a brushing, an Alakarkinos conversion) as a sure output, so these read as cheap.
     */
    private static boolean isByproduct(NormalizedRecipe recipe, ResourceKey target) {
        List<OutputSlot> outputs = recipe.outputs();
        if (outputs.isEmpty() || outputs.get(0).resource().equals(target)) {
            return false;
        }
        Set<ResourceKey> distinct = new HashSet<>();
        for (OutputSlot out : outputs) {
            distinct.add(out.resource());
        }
        return distinct.size() >= 3;
    }

    /**
     * Every consumed input comes back as an output, at least as much as it takes (expected amounts, chance
     * included; for a tag, any candidate), and {@code target} is something else. Viewers drop an item's contents,
     * so draining a filled creative tank reads as "tank in, the same tank and its fluid out": fluid from nothing.
     */
    private static boolean isUnwrapping(NormalizedRecipe recipe, ResourceKey target) {
        if (!recipe.expectedOutputOf(target).isPositive() || consumesTarget(recipe, target)) {
            return false;
        }
        boolean consumesAny = false;
        for (IngredientSlot slot : recipe.inputs()) {
            BigRational used = slot.effectiveAmountPerCraft(null);
            if (slot.catalyst()) {
                continue;
            }
            consumesAny = true;
            boolean returned = false;
            for (ResourceKey candidate : slot.candidates()) {
                if (recipe.expectedOutputOf(candidate).compareTo(used) >= 0) {
                    returned = true;
                    break;
                }
            }
            if (!returned) {
                return false;
            }
        }
        return consumesAny;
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

    /**
     * Recycling: some candidate X of a consumed slot is made from a material Y that pairs with {@code target}
     * (each is made from the other alone, as an ingot and its nuggets), and the way through X gives less
     * {@code target} per Y than the direct recipe (an iron pickaxe takes 3 ingots and smelts to 1 nugget; an ingot
     * splits into 9). One recycled candidate marks the recipe, so smelting chainmail (never crafted) counts too,
     * through the iron pickaxe in the same slot. Without the pair, a lossy detour is just another route (stairs
     * crafted from bricks, wool from string). Direct recipes the policy does not use are not compared.
     */
    private boolean isRecycling(NormalizedRecipe recipe, ResourceKey target, RecipeTierPolicy policy) {
        BigRational made = recipe.expectedOutputOf(target);
        if (!made.isPositive()) {
            return false;
        }
        for (IngredientSlot slot : recipe.inputs()) {
            BigRational used = slot.effectiveAmountPerCraft(null);
            if (slot.catalyst()) {
                continue;
            }
            BigRational targetPerX = made.divide(used);
            for (ResourceKey x : slot.candidates()) {
                if (!x.equals(target) && recyclesThrough(x, targetPerX, recipe, target, policy)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean recyclesThrough(ResourceKey x, BigRational targetPerX, NormalizedRecipe recycling,
                                    ResourceKey target, RecipeTierPolicy policy) {
        for (NormalizedRecipe producer : producersOf(x)) {
            BigRational madeX = producer.expectedOutputOf(x);
            if (!madeX.isPositive() || consumesTarget(producer, x)) {
                continue;
            }
            for (IngredientSlot slot : producer.inputs()) {
                BigRational used = slot.effectiveAmountPerCraft(null);
                if (slot.catalyst()) {
                    continue;
                }
                BigRational through = targetPerX.multiply(madeX.divide(used));
                for (ResourceKey y : slot.candidates()) {
                    if (y.equals(target) || y.equals(x) || !madeFromAlone(y, target) || !madeFromAlone(target, y)) {
                        continue;
                    }
                    BigRational direct = directYield(target, y, recycling, policy);
                    if (direct != null && through.compareTo(direct) < 0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Some recipe makes {@code product} from {@code material} as its only consumed input. */
    private boolean madeFromAlone(ResourceKey product, ResourceKey material) {
        for (NormalizedRecipe recipe : producersOf(product)) {
            IngredientSlot only = null;
            int consumed = 0;
            for (IngredientSlot slot : recipe.inputs()) {
                if (!slot.catalyst()) {
                    only = slot;
                    consumed++;
                }
            }
            if (consumed == 1 && only.candidates().contains(material)) {
                return true;
            }
        }
        return false;
    }

    /** Most {@code target} per unit of {@code material} among recipes that consume it directly; null when none. */
    private BigRational directYield(ResourceKey target, ResourceKey material, NormalizedRecipe except,
                                    RecipeTierPolicy policy) {
        BigRational best = null;
        for (NormalizedRecipe producer : producersOf(target)) {
            if (producer == except || consumesTarget(producer, target)
                    || (policy == RecipeTierPolicy.STANDARD && isFarDeeper(target, producer))) {
                continue;
            }
            BigRational made = producer.expectedOutputOf(target);
            for (IngredientSlot slot : producer.inputs()) {
                BigRational used = slot.effectiveAmountPerCraft(null);
                if (slot.catalyst() || !slot.candidates().contains(material)) {
                    continue;
                }
                BigRational yield = made.divide(used);
                if (best == null || yield.compareTo(best) > 0) {
                    best = yield;
                }
            }
        }
        return best;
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

    private int recipeNamespaceRank(String recipeId) {
        int colon = recipeId.indexOf(':');
        int idx = colon < 0 ? -1 : preferredNamespaces.indexOf(recipeId.substring(0, colon));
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

            // Conversions (cycles that make no more than they take) are no producers for the steps or loop detection.
            // They are judged on the graph the standard policy uses, so first the far deeper producers as before
            Map<ResourceKey, Integer> strictSteps =
                    computeMinimumSteps(byId.values(), resources.values(), Map.of(), immutableProducers, Set.of());
            Map<ResourceKey, Integer> closedLoopOf = new HashMap<>();
            Map<ResourceKey, Integer> rankSteps = computeRankSteps(
                    byId.values(), resources.values(), immutableProducers, Map.of(), strictSteps, closedLoopOf);
            Map<ResourceKey, Set<NormalizedRecipe>> conversions = conversionProducers(byId.values(), resources.values(),
                    immutableProducers, farDeeperProducers(immutableProducers, rankSteps, Map.of(),
                            advancedMachineThreshold));
            Map<ResourceKey, List<NormalizedRecipe>> producing = immutableProducers;
            if (!conversions.isEmpty()) {
                producing = without(immutableProducers, conversions);
                strictSteps = computeMinimumSteps(byId.values(), resources.values(), conversions, producing, Set.of());
                closedLoopOf = new HashMap<>();
                rankSteps = computeRankSteps(
                        byId.values(), resources.values(), producing, conversions, strictSteps, closedLoopOf);
            }
            LoopView fullView = new LoopView(Collections.unmodifiableMap(producing),
                    Collections.unmodifiableMap(strictSteps), Collections.unmodifiableMap(closedLoopOf));

            Map<ResourceKey, Set<NormalizedRecipe>> farDeeper =
                    farDeeperProducers(immutableProducers, rankSteps, conversions, advancedMachineThreshold);
            LoopView standardView = fullView;
            if (!farDeeper.isEmpty()) {
                Map<ResourceKey, Set<NormalizedRecipe>> standardExcluded = union(conversions, farDeeper);
                Map<ResourceKey, List<NormalizedRecipe>> standardProducers =
                        without(immutableProducers, standardExcluded);
                Map<ResourceKey, Integer> standardStrict = computeMinimumSteps(
                        byId.values(), resources.values(), standardExcluded, standardProducers, Set.of());
                Map<ResourceKey, Integer> standardClosed = new HashMap<>();
                computeRankSteps(byId.values(), resources.values(), standardProducers, standardExcluded,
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
                    Collections.unmodifiableMap(conversions),
                    Collections.unmodifiableMap(ambiguousProducers(byId.values())),
                    advancedMachineThreshold
            );
        }

        /**
         * For each resource, the producers (identity set) whose materials are ambiguous: another recipe of the same
         * category and machine takes the very same materials (resources, amounts, chances, catalysts; slot order
         * aside) and does not make the resource. Viewers drop what the materials do not show (a scroll's rarity, a
         * tank's contents), so the same scroll melts into ink of every rarity. Crafting and stonecutting are left out:
         * there the pattern or the player's pick, both shown, decides. Resources with none are absent.
         */
        private static Map<ResourceKey, Set<NormalizedRecipe>> ambiguousProducers(
                Collection<NormalizedRecipe> recipes) {
            Map<String, List<NormalizedRecipe>> byMaterials = new HashMap<>();
            for (NormalizedRecipe recipe : recipes) {
                if (SHOWN_CHOICE_CATEGORIES.contains(recipe.categoryId())) {
                    continue;
                }
                byMaterials.computeIfAbsent(materialsKey(recipe), k -> new ArrayList<>()).add(recipe);
            }
            Map<ResourceKey, Set<NormalizedRecipe>> result = new HashMap<>();
            for (List<NormalizedRecipe> same : byMaterials.values()) {
                if (same.size() < 2) {
                    continue;
                }
                Map<ResourceKey, List<NormalizedRecipe>> makers = new HashMap<>();
                for (NormalizedRecipe recipe : same) {
                    Set<ResourceKey> made = new HashSet<>();
                    for (OutputSlot out : recipe.outputs()) {
                        if (made.add(out.resource())) {
                            makers.computeIfAbsent(out.resource(), k -> new ArrayList<>()).add(recipe);
                        }
                    }
                }
                for (Map.Entry<ResourceKey, List<NormalizedRecipe>> e : makers.entrySet()) {
                    if (e.getValue().size() < same.size()) {
                        Set<NormalizedRecipe> set = result.computeIfAbsent(e.getKey(),
                                k -> Collections.newSetFromMap(new IdentityHashMap<>()));
                        set.addAll(e.getValue());
                    }
                }
            }
            return result;
        }

        /**
         * The category, the machine and the materials a recipe takes, slot order aside. The materials part is
         * {@link NormalizedRecipe#inputsKey()}, the same rule {@link NormalizedRecipe#ioSignature()} deduplicates by.
         */
        private static String materialsKey(NormalizedRecipe recipe) {
            ResourceKey machine = recipe.machineIconKey();
            return recipe.categoryId() + '|' + (machine == null ? "" : machine.canonicalId()) + '|'
                    + recipe.inputsKey();
        }

        /**
         * For each resource, the producers (identity set) whose machine level is at least {@code threshold} above
         * the shallowest machine level among its producers that do not consume the resource itself; resources with
         * none are absent. Producers that consume it (anvil repairs) only modify it, so a shallow anvil must not push
         * the one real recipe out. Conversions count, unless that would leave only conversions (the chemical oxidizer
         * turning antimatter pellets back into antimatter must not push the SPS out). Machine levels are rank steps of
         * the machine, as {@link RecipeGraphIndex#machineLevel}. Never holds every producer that is neither of those.
         */
        private static Map<ResourceKey, Set<NormalizedRecipe>> farDeeperProducers(
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                Map<ResourceKey, Integer> rankSteps,
                Map<ResourceKey, Set<NormalizedRecipe>> conversions,
                int threshold
        ) {
            Map<ResourceKey, Set<NormalizedRecipe>> result = new HashMap<>();
            for (Map.Entry<ResourceKey, List<NormalizedRecipe>> e : producers.entrySet()) {
                List<NormalizedRecipe> list = e.getValue();
                if (list.size() < 2) {
                    continue;
                }
                ResourceKey resource = e.getKey();
                Set<NormalizedRecipe> deeper = deeperAmong(list, resource, producers, rankSteps, Set.of(), threshold);
                Set<NormalizedRecipe> converting = conversions.getOrDefault(resource, Set.of());
                if (deeper != null && !converting.isEmpty()) {
                    Set<NormalizedRecipe> far = deeper;
                    boolean onlyConversionsLeft = list.stream()
                            .allMatch(p -> far.contains(p) || converting.contains(p) || consumesTarget(p, resource));
                    if (onlyConversionsLeft) {
                        deeper = deeperAmong(list, resource, producers, rankSteps, converting, threshold);
                    }
                }
                if (deeper != null) {
                    result.put(resource, deeper);
                }
            }
            return result;
        }

        /** The far deeper producers in {@code list}, with the machine levels of {@code skipped} left out; null if none. */
        private static Set<NormalizedRecipe> deeperAmong(
                List<NormalizedRecipe> list,
                ResourceKey resource,
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                Map<ResourceKey, Integer> rankSteps,
                Set<NormalizedRecipe> skipped,
                int threshold
        ) {
            int[] levels = new int[list.size()];
            int shallowest = UNREACHABLE;
            for (int i = 0; i < levels.length; i++) {
                ResourceKey machine = list.get(i).machineIconKey();
                levels[i] = machine == null || !producers.containsKey(machine)
                        || consumesTarget(list.get(i), resource) || skipped.contains(list.get(i))
                        ? UNREACHABLE
                        : rankSteps.getOrDefault(machine, UNREACHABLE);
                shallowest = Math.min(shallowest, levels[i]);
            }
            if (shallowest == UNREACHABLE) {
                return null;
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
            return deeper;
        }

        /**
         * Conversions per resource Y (identity sets): producers that only go round a cycle through Y without making
         * more of it, in the graph the standard policy uses (without {@code farDeeper}: the nucleosynthesizer's
         * redstone block does not make crafting the block from redstone a conversion). A producer is one when some consumed slot cannot really be made without Y (no candidate can),
         * and it makes no more Y than those slots take back through the cycle: evaporating liquid sulfuric acid that
         * only comes from condensing the gas (1 for 1), draining a bucket filled from the same liquid (1000 for 1000).
         * Really made means from raw materials without Y, in the graph without unwrapping (see
         * {@link RecipeGraphIndex#isUnwrapping}), where as for the rank steps a loop nothing outside feeds counts as raw
         * (heavy water and its bucket, pumped in game). A cycle that makes more Y than it takes (an ore loop that gains
         * material) still produces Y, as does one whose yield the bounded search cannot settle. A resource is absent
         * unless it keeps a producer that is no conversion and does not consume it.
         */
        private static Map<ResourceKey, Set<NormalizedRecipe>> conversionProducers(
                Collection<NormalizedRecipe> recipeSet,
                Collection<ResourceKey> allResources,
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                Map<ResourceKey, Set<NormalizedRecipe>> farDeeper
        ) {
            Map<ResourceKey, Set<NormalizedRecipe>> unwrapping = new HashMap<>();
            for (NormalizedRecipe recipe : recipeSet) {
                for (OutputSlot out : recipe.outputs()) {
                    if (isUnwrapping(recipe, out.resource())) {
                        unwrapping.computeIfAbsent(out.resource(),
                                k -> Collections.newSetFromMap(new IdentityHashMap<>())).add(recipe);
                    }
                }
            }
            unwrapping = union(unwrapping, farDeeper);
            Map<ResourceKey, List<NormalizedRecipe>> genuineProducers = new HashMap<>();
            for (Map.Entry<ResourceKey, List<NormalizedRecipe>> e : producers.entrySet()) {
                Set<NormalizedRecipe> skip = unwrapping.getOrDefault(e.getKey(), Set.of());
                List<NormalizedRecipe> kept = new ArrayList<>(e.getValue());
                kept.removeIf(skip::contains);
                if (!kept.isEmpty()) {
                    genuineProducers.put(e.getKey(), kept);
                }
            }
            Map<ResourceKey, Integer> genuineSteps = computeRankSteps(recipeSet, allResources, genuineProducers,
                    unwrapping, computeMinimumSteps(recipeSet, allResources, unwrapping, genuineProducers, Set.of()),
                    new HashMap<>());
            Map<ResourceKey, Set<NormalizedRecipe>> result = new HashMap<>();
            for (Map.Entry<ResourceKey, List<NormalizedRecipe>> e : producers.entrySet()) {
                if (e.getValue().size() < 2) {
                    continue;
                }
                ResourceKey target = e.getKey();
                CycleProbe probe = null;
                for (NormalizedRecipe recipe : e.getValue()) {
                    if (consumesTarget(recipe, target)) {
                        continue;
                    }
                    if (probe == null) {
                        probe = new CycleProbe(target, genuineSteps, genuineProducers);
                    }
                    if (probe.isConversion(recipe)) {
                        result.computeIfAbsent(target, k -> Collections.newSetFromMap(new IdentityHashMap<>()))
                                .add(recipe);
                    }
                }
            }
            result.entrySet().removeIf(e -> producers.get(e.getKey()).stream()
                    .allMatch(p -> e.getValue().contains(p) || consumesTarget(p, e.getKey())));
            return result;
        }

        /** {@code producers} without, for each resource, the recipes {@code excluded} for it. */
        private static Map<ResourceKey, List<NormalizedRecipe>> without(
                Map<ResourceKey, List<NormalizedRecipe>> producers,
                Map<ResourceKey, Set<NormalizedRecipe>> excluded
        ) {
            Map<ResourceKey, List<NormalizedRecipe>> result = new HashMap<>(producers);
            for (Map.Entry<ResourceKey, Set<NormalizedRecipe>> e : excluded.entrySet()) {
                List<NormalizedRecipe> kept = new ArrayList<>(producers.get(e.getKey()));
                kept.removeIf(e.getValue()::contains);
                result.put(e.getKey(), Collections.unmodifiableList(kept));
            }
            return result;
        }

        /** Union of two maps of identity sets. */
        private static Map<ResourceKey, Set<NormalizedRecipe>> union(
                Map<ResourceKey, Set<NormalizedRecipe>> a,
                Map<ResourceKey, Set<NormalizedRecipe>> b
        ) {
            Map<ResourceKey, Set<NormalizedRecipe>> result = new HashMap<>();
            for (Map<ResourceKey, Set<NormalizedRecipe>> map : List.of(a, b)) {
                for (Map.Entry<ResourceKey, Set<NormalizedRecipe>> e : map.entrySet()) {
                    result.computeIfAbsent(e.getKey(), k -> Collections.newSetFromMap(new IdentityHashMap<>()))
                            .addAll(e.getValue());
                }
            }
            return result;
        }

        /**
         * Cycles through one resource Y, in the graph and with the rank steps of {@link #conversionProducers}.
         * Searches are bounded like {@link LoopProbe}'s; an undecided search counts as made without Y, and an
         * undecided yield as unbounded (the producer stays one).
         */
        private static final class CycleProbe {
            private final ResourceKey avoided;
            private final Map<ResourceKey, Integer> genuineSteps;
            private final Map<ResourceKey, List<NormalizedRecipe>> producers;
            /** Steps of {@code avoided}: anything made in as few never needs it on its shortest route. */
            private final int floor;
            /** {@link #madeWithout} results that the search settled. */
            private final Map<ResourceKey, Boolean> made = new HashMap<>();
            private final Set<ResourceKey> proven = new HashSet<>();
            /** Units of a resource per unit of {@code avoided}; null values mean unbounded or undecided. */
            private final Map<ResourceKey, BigRational> yields = new HashMap<>();
            private int visits;
            private int yieldVisits;

            CycleProbe(ResourceKey avoided, Map<ResourceKey, Integer> genuineSteps,
                       Map<ResourceKey, List<NormalizedRecipe>> producers) {
                this.avoided = avoided;
                this.genuineSteps = genuineSteps;
                this.producers = producers;
                this.floor = genuineSteps.getOrDefault(avoided, UNREACHABLE);
            }

            /** True when {@code recipe} only turns back into {@code avoided} what its cycle took from it, or less. */
            boolean isConversion(NormalizedRecipe recipe) {
                BigRational out = recipe.expectedOutputOf(avoided);
                if (!out.isPositive()) {
                    return false;
                }
                yieldVisits = 0;
                BigRational takenBack = BigRational.ZERO;
                boolean cycles = false;
                for (IngredientSlot slot : recipe.inputs()) {
                    BigRational used = slot.effectiveAmountPerCraft(null);
                    if (slot.catalyst() || anyMadeWithout(slot)) {
                        continue;
                    }
                    cycles = true;
                    BigRational best = bestYield(slot, new HashSet<>(), 0);
                    if (best == null || !best.isPositive()) {
                        // Unbounded, undecided, or not made from Y either (no cycle through Y)
                        return false;
                    }
                    takenBack = takenBack.add(used.divide(best));
                }
                return cycles && out.compareTo(takenBack) <= 0;
            }

            private boolean anyMadeWithout(IngredientSlot slot) {
                for (ResourceKey candidate : slot.candidates()) {
                    if (madeWithout(candidate)) {
                        return true;
                    }
                }
                return false;
            }

            /** Most units of a candidate of {@code slot} per unit of {@code avoided}; null when unbounded or undecided. */
            private BigRational bestYield(IngredientSlot slot, Set<ResourceKey> path, int depth) {
                BigRational best = BigRational.ZERO;
                for (ResourceKey candidate : slot.candidates()) {
                    BigRational yield = yieldOf(candidate, path, depth);
                    if (yield == null) {
                        return null;
                    }
                    if (yield.compareTo(best) > 0) {
                        best = yield;
                    }
                }
                return best;
            }

            private BigRational yieldOf(ResourceKey resource, Set<ResourceKey> path, int depth) {
                if (resource.equals(avoided)) {
                    return BigRational.ONE;
                }
                if (path.contains(resource)) {
                    return BigRational.ZERO;
                }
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
                    for (NormalizedRecipe recipe : producers.getOrDefault(resource, List.of())) {
                        BigRational out = recipe.expectedOutputOf(resource);
                        if (!out.isPositive()) {
                            continue;
                        }
                        BigRational perCraft = BigRational.ZERO;
                        boolean usable = true;
                        for (IngredientSlot slot : recipe.inputs()) {
                            BigRational used = slot.effectiveAmountPerCraft(null);
                            if (slot.catalyst() || anyMadeWithout(slot)) {
                                continue;
                            }
                            BigRational slotYield = bestYield(slot, path, depth + 1);
                            if (slotYield == null) {
                                return null;
                            }
                            if (!slotYield.isPositive()) {
                                usable = false;
                                break;
                            }
                            perCraft = perCraft.add(used.divide(slotYield));
                        }
                        if (!usable) {
                            continue;
                        }
                        if (!perCraft.isPositive()) {
                            // Made without Y after all (a search ran out of budget)
                            return null;
                        }
                        BigRational yield = out.divide(perCraft);
                        if (yield.compareTo(best) > 0) {
                            best = yield;
                        }
                    }
                    return best;
                } finally {
                    path.remove(resource);
                }
            }

            /** Whether {@code resource} can be made without {@code avoided}. */
            private boolean madeWithout(ResourceKey resource) {
                Boolean known = made.get(resource);
                if (known != null) {
                    return known;
                }
                visits = 0;
                boolean result = made(resource, new HashSet<>(), 0);
                if (visits <= LOOP_SEARCH_MAX_VISITS) {
                    made.put(resource, result);
                }
                return result;
            }

            private boolean made(ResourceKey resource, Set<ResourceKey> path, int depth) {
                if (resource.equals(avoided)) {
                    return false;
                }
                List<NormalizedRecipe> list = producers.get(resource);
                if (list == null) {
                    return true;
                }
                Integer steps = genuineSteps.get(resource);
                if (steps == null) {
                    return false;
                }
                if (floor == UNREACHABLE || steps <= floor || proven.contains(resource)) {
                    return true;
                }
                if (path.contains(resource)) {
                    return false;
                }
                if (depth >= LOOP_SEARCH_MAX_DEPTH || ++visits > LOOP_SEARCH_MAX_VISITS) {
                    return true;
                }
                path.add(resource);
                try {
                    for (NormalizedRecipe recipe : list) {
                        boolean all = true;
                        for (IngredientSlot slot : recipe.inputs()) {
                            if (slot.catalyst()) {
                                continue;
                            }
                            boolean any = false;
                            for (ResourceKey candidate : slot.candidates()) {
                                if (made(candidate, path, depth + 1)) {
                                    any = true;
                                    break;
                                }
                            }
                            if (!any) {
                                all = false;
                                break;
                            }
                        }
                        if (all) {
                            proven.add(resource);
                            return true;
                        }
                    }
                    return false;
                } finally {
                    path.remove(resource);
                }
            }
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
