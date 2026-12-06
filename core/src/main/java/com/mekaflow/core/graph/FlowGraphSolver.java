package com.mekaflow.core.graph;

import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.index.RecipeSelection;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessMetrics;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.core.model.UpgradeType;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Core processing graph builder and quantitative solver.
 * Handles DAG/Tree expansion, upstream/downstream/bidirectional views, cycle detection,
 * byproduct recycling net-balance, AE2 ME/inventory reverse-topological branch pruning,
 * and exact batch / steady-throughput machine & FE calculations.
 */
public final class FlowGraphSolver {

    private static final int MAX_RECYCLING_ITERATIONS = 12;

    private final RecipeGraphIndex index;

    public FlowGraphSolver(RecipeGraphIndex index) {
        this.index = Objects.requireNonNull(index, "index");
    }

    public FlowGraph solve(ChartConfig config) {
        return solve(config, Map.of());
    }

    public FlowGraph solve(ChartConfig config, Map<ResourceKey, BigRational> stockSnapshot) {
        Objects.requireNonNull(config, "config");
        Map<ResourceKey, BigRational> safeStock = stockSnapshot == null ? Map.of() : stockSnapshot;

        BuildState state = new BuildState(config);
        Map<ResourceKey, BigRational> stockForTags =
                (config.stockDiffEnabled() && !config.calculationMode().isThroughput() && !safeStock.isEmpty())
                        ? safeStock : Map.of();
        String rootNodeId;
        if (config.direction() == ChartDirection.DOWNSTREAM) {
            rootNodeId = state.createLeafNode(config.rootResource(), NodeKind.RAW_MATERIAL, 0, false, false, null);
        } else {
            rootNodeId = expandUpstream(state, config.rootResource(), 0, null,
                    new LinkedHashMap<>(), new HashMap<>(), stockForTags);
        }

        if (config.direction() == ChartDirection.DOWNSTREAM || config.direction() == ChartDirection.BIDIRECTIONAL) {
            expandDownstream(state, rootNodeId, config.rootResource());
        }

        // DAG merging can close a material cycle outside the active path (a depth-truncated node expanded later
        // from a shallower path); turn those edges into feedback edges before ordering.
        demoteResidualCycles(state, rootNodeId);

        // Topological ordering on non-feedback, non-derivative edges (upstream raw -> root)
        List<String> topoOrder = computeUpstreamTopoOrder(state);
        List<String> reverseTopo = new ArrayList<>(topoOrder);
        Collections.reverse(reverseTopo);

        // Pre-evaluate machine tier, upgrades, and ProcessMetrics per node
        Map<String, EvaluatedProcess> evaluated = new HashMap<>();
        for (MutableNode node : state.nodes.values()) {
            if (node.recipe != null) {
                evaluated.put(node.nodeId, evaluateNodeProcess(config, node));
            }
        }

        // Solve demand with optional byproduct recycling fixed-point loop
        Map<ResourceKey, BigRational> recyclePool = new LinkedHashMap<>();
        Map<ResourceKey, BigRational> prevRecyclePool = Map.of();
        Map<ResourceKey, BigRational> prevProduced = Map.of();
        SolvePassResult lastPass = null;
        BigRational two = BigRational.of(2L);
        for (int iter = 0; iter < MAX_RECYCLING_ITERATIONS; iter++) {
            SolvePassResult pass = runDemandPass(
                    config, state, reverseTopo, evaluated, safeStock, stockForTags, recyclePool, rootNodeId
            );
            lastPass = pass;

            if (!config.offsetByproducts()
                    || (pass.producedByproducts.isEmpty() && recyclePool.isEmpty())) {
                break;
            }

            Set<ResourceKey> candidateKeys = new LinkedHashSet<>(pass.producedByproducts.keySet());
            candidateKeys.addAll(recyclePool.keySet());

            // Compute updated recycle offsets from produced byproducts that match demanded resources.
            // Uses exact linear secant root-finding when recycling feeds back into the producer,
            // falling back to damped relaxation so oscillating loops converge without mass-balance drift.
            Map<ResourceKey, BigRational> nextRecycle = new LinkedHashMap<>();
            boolean changed = false;
            for (ResourceKey key : candidateKeys) {
                BigRational rCurr = recyclePool.getOrDefault(key, BigRational.ZERO);
                BigRational pCurr = pass.producedByproducts.getOrDefault(key, BigRational.ZERO);
                BigRational dCurr = pass.totalGrossByResource.getOrDefault(key, BigRational.ZERO);
                BigRational usable = pCurr.min(dCurr);

                BigRational target;
                if (usable.equals(rCurr)) {
                    target = usable;
                } else if (iter > 0) {
                    BigRational rPrev = prevRecyclePool.getOrDefault(key, BigRational.ZERO);
                    BigRational pPrev = prevProduced.getOrDefault(key, BigRational.ZERO);
                    BigRational dr = rCurr.subtract(rPrev);
                    BigRational dp = pCurr.subtract(pPrev);
                    BigRational denom = dr.subtract(dp);
                    if (!dr.isZero() && (dr.isPositive() ? denom.isPositive() : denom.isNegative())) {
                        BigRational num = pPrev.multiply(rCurr).subtract(pCurr.multiply(rPrev));
                        BigRational maxBound = dCurr.min(pPrev.max(pCurr));
                        target = num.divide(denom).max(BigRational.ZERO).min(maxBound);
                    } else {
                        target = rCurr.add(usable).divide(two);
                    }
                } else {
                    target = usable;
                }
                if (!config.calculationMode().isThroughput() && key.kind() == ResourceKind.ITEM) {
                    // Batch: item crafts produce whole items, so reuse whole item counts only;
                    // continuous fluid/chemical byproducts can be reused fractionally.
                    target = BigRational.of(target.floor());
                }

                if (target.isPositive()) {
                    nextRecycle.put(key, target);
                }
                if (!target.equals(rCurr)) {
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
            prevRecyclePool = recyclePool;
            prevProduced = pass.producedByproducts;
            recyclePool = nextRecycle;
        }

        // Guarantee mass balance: never consume more recycled byproduct than actually produced.
        // Whole batch crafts make production a step function, so one clamp may not settle it: repeat, and
        // drop the reuse when it still does not settle.
        if (config.offsetByproducts() && lastPass != null) {
            int clampPasses = 0;
            Map<ResourceKey, BigRational> clampedPool;
            while ((clampedPool = clampRecycleToProduced(lastPass)) != null) {
                if (++clampPasses > MAX_RECYCLING_ITERATIONS) {
                    lastPass = runDemandPass(
                            config, state, reverseTopo, evaluated, safeStock, stockForTags, Map.of(), rootNodeId
                    );
                    state.warnings.add("Byproduct reuse did not settle; byproducts are not offset in this chart.");
                    break;
                }
                lastPass = runDemandPass(
                        config, state, reverseTopo, evaluated, safeStock, stockForTags, clampedPool, rootNodeId
                );
            }
        }

        // Build final edges with resolved flow amounts + byproduct reuse feedback edges
        List<FlowEdge> finalEdges = new ArrayList<>();
        for (MutableEdge e : state.edges) {
            BigRational flow = lastPass.edgeFlows.getOrDefault(e.edgeKey(), BigRational.ZERO);
            finalEdges.add(new FlowEdge(e.fromNodeId, e.toNodeId, e.resource, flow, e.kind));
        }

        // Add BYPRODUCT_REUSE edges from byproduct producer -> every node that consumed recycled byproduct
        Map<ResourceKey, BigRational> recycledLoopFlows = new LinkedHashMap<>();
        if (config.offsetByproducts()) {
            for (Map.Entry<ResourceKey, BigRational> entry : lastPass.byproductOffsetUsed.entrySet()) {
                if (entry.getValue().isPositive()) {
                    recycledLoopFlows.put(entry.getKey(), entry.getValue());
                }
            }
            for (Map.Entry<String, BigRational> nodeOff : lastPass.byproductOffsetNode.entrySet()) {
                if (!nodeOff.getValue().isPositive()) {
                    continue;
                }
                MutableNode targetNode = state.nodes.get(nodeOff.getKey());
                if (targetNode == null) {
                    continue;
                }
                String producerId = lastPass.byproductProducerNode.get(targetNode.primaryResource);
                if (producerId != null && !producerId.equals(targetNode.nodeId)) {
                    finalEdges.add(new FlowEdge(
                            producerId, targetNode.nodeId, targetNode.primaryResource,
                            nodeOff.getValue(), EdgeKind.BYPRODUCT_REUSE
                    ));
                }
            }
        }

        // Forward topological pass for critical path ticks
        Map<String, BigRational> criticalPath = new HashMap<>();
        for (String nodeId : topoOrder) {
            BigRational maxUpstream = BigRational.ZERO;
            for (MutableEdge e : state.incomingByNode.getOrDefault(nodeId, List.of())) {
                if (e.kind == EdgeKind.MATERIAL_FLOW
                        && lastPass.edgeFlows.getOrDefault(e.edgeKey(), BigRational.ZERO).isPositive()) {
                    BigRational up = criticalPath.getOrDefault(e.fromNodeId, BigRational.ZERO);
                    if (up.compareTo(maxUpstream) > 0) {
                        maxUpstream = up;
                    }
                }
            }
            BigRational selfDur = lastPass.nodeDurationTicks.getOrDefault(nodeId, BigRational.ZERO);
            criticalPath.put(nodeId, maxUpstream.add(selfDur));
        }

        // Assemble immutable FlowNodes and GraphSummary
        Map<String, FlowNode> finalNodes = new LinkedHashMap<>();
        Map<ResourceKey, BigRational> netRawMaterials = new LinkedHashMap<>();
        Map<ResourceKey, BigRational> catalystsRequired = new LinkedHashMap<>();
        Map<MachineGroupKey, MachineAccumulator> machineGroups = new LinkedHashMap<>();

        BigRational totalFe = BigRational.ZERO;
        BigRational peakFePerTick = BigRational.ZERO;
        BigRational totalWorkTicks = BigRational.ZERO;
        int unknownProcessNodes = 0;
        List<String> warnings = new ArrayList<>(state.warnings);

        for (MutableNode mn : state.nodes.values()) {
            String id = mn.nodeId;
            BigRational gross = lastPass.grossDemand.getOrDefault(id, BigRational.ZERO);
            BigRational stockAlloc = lastPass.stockAllocated.getOrDefault(id, BigRational.ZERO);
            BigRational bypOff = lastPass.byproductOffsetNode.getOrDefault(id, BigRational.ZERO);
            BigRational net = lastPass.netDemand.getOrDefault(id, BigRational.ZERO);
            BigRational crafts = lastPass.craftCounts.getOrDefault(id, BigRational.ZERO);
            BigRational machExact = lastPass.machinesExact.getOrDefault(id, BigRational.ZERO);
            BigInteger machCeil = machExact.isPositive() ? machExact.ceil() : BigInteger.ZERO;
            BigRational nodeFe = lastPass.nodeTotalFe.getOrDefault(id, BigRational.ZERO);
            BigRational nodeFePerTick = lastPass.nodeActiveFePerTick.getOrDefault(id, BigRational.ZERO);
            BigRational nodeDur = lastPass.nodeDurationTicks.getOrDefault(id, BigRational.ZERO);
            BigRational crit = criticalPath.getOrDefault(id, BigRational.ZERO);

            EvaluatedProcess ep = evaluated.get(id);
            NodeKind resolvedKind = mn.kind;
            if (mn.kind == NodeKind.PRODUCTION && gross.isPositive() && net.isZero() && stockAlloc.isPositive()) {
                resolvedKind = NodeKind.STOCK_SATISFIED;
            }

            FlowNode fn = new FlowNode(
                    id,
                    mn.primaryResource,
                    resolvedKind,
                    mn.recipe,
                    mn.depth,
                    mn.truncatedByDepth,
                    mn.stoppedByUser,
                    gross,
                    stockAlloc,
                    bypOff,
                    net,
                    crafts,
                    machExact,
                    machCeil,
                    nodeFe,
                    nodeFePerTick,
                    nodeDur,
                    crit,
                    ep != null ? ep.metrics : null,
                    ep != null ? ep.tier : null,
                    ep != null ? ep.upgrades : Map.of()
            );
            finalNodes.put(id, fn);

            if ((resolvedKind == NodeKind.RAW_MATERIAL || resolvedKind == NodeKind.COLLAPSED_SUBGRAPH)
                    && net.isPositive()) {
                netRawMaterials.merge(mn.primaryResource, net, BigRational::add);
            } else if (resolvedKind == NodeKind.CATALYST && gross.isPositive()) {
                catalystsRequired.merge(mn.primaryResource, gross, BigRational::max);
            } else if (resolvedKind == NodeKind.PRODUCTION && crafts.isPositive()) {
                totalFe = totalFe.add(nodeFe);
                peakFePerTick = peakFePerTick.add(nodeFePerTick);
                totalWorkTicks = totalWorkTicks.add(nodeDur);
                if (ep != null && mn.recipe != null) {
                    if (ep.spec.accuracy() == AccuracyLevel.UNKNOWN) {
                        unknownProcessNodes++;
                    }
                    if (!ep.spec.isInstant()) {
                        MachineGroupKey gk = new MachineGroupKey(
                                mn.recipe.categoryId(),
                                mn.recipe.machineDisplayName(),
                                ep.tier,
                                ep.upgrades
                        );
                        machineGroups.computeIfAbsent(gk, k -> new MachineAccumulator(gk))
                                .add(machExact, nodeFePerTick);
                    }
                }
            }
        }

        // Account for lossy or pinned-conversion feedback cycles so they never fabricate resources for free
        Map<String, BigRational> feedbackDemandByNode = new LinkedHashMap<>();
        for (MutableEdge e : state.edges) {
            if (e.kind == EdgeKind.FEEDBACK_CYCLE) {
                BigRational flow = lastPass.edgeFlows.getOrDefault(e.edgeKey(), BigRational.ZERO);
                if (flow.isPositive()) {
                    feedbackDemandByNode.merge(e.fromNodeId, flow, BigRational::add);
                }
            }
        }
        for (Map.Entry<String, BigRational> fb : feedbackDemandByNode.entrySet()) {
            MutableNode anc = state.nodes.get(fb.getKey());
            if (anc == null || anc.kind != NodeKind.PRODUCTION || anc.recipe == null) {
                continue;
            }
            BigRational crafts = lastPass.craftCounts.getOrDefault(anc.nodeId, BigRational.ZERO);
            BigRational produced = crafts.multiply(anc.recipe.expectedOutputOf(anc.primaryResource));
            BigRational extDemand = lastPass.netDemand.getOrDefault(anc.nodeId, BigRational.ZERO);
            BigRational fbConsumed = fb.getValue();
            boolean strictlyLossy = fbConsumed.compareTo(produced) > 0;
            boolean pinnedNonIncreasing = fbConsumed.compareTo(produced) >= 0
                    && anc.nodeId.equals(rootNodeId)
                    && config.recipeOverrides().containsKey(anc.primaryResource);
            if (strictlyLossy || pinnedNonIncreasing) {
                // Mass balance: to deliver extDemand while feeding fbConsumed back into the cycle,
                // external makeup of (extDemand + fbConsumed - produced) is unavoidable.
                BigRational makeup = extDemand.add(fbConsumed).subtract(produced);
                if (makeup.isPositive()) {
                    netRawMaterials.merge(anc.primaryResource, makeup, BigRational::add);
                    String lossWarn = anc.primaryResource.displayName()
                            + " feedback cycle consumes at least as much as it produces; external supply required.";
                    if (!warnings.contains(lossWarn)) {
                        warnings.add(lossWarn);
                    }
                }
            }
        }

        // Surplus byproducts = produced - internally offset
        Map<ResourceKey, BigRational> surplusByproducts = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, BigRational> e : lastPass.producedByproducts.entrySet()) {
            BigRational used = lastPass.byproductOffsetUsed.getOrDefault(e.getKey(), BigRational.ZERO);
            BigRational rem = e.getValue().subtract(used);
            if (rem.isPositive()) {
                surplusByproducts.put(e.getKey(), rem);
            }
        }
        // Batch remainders of whole crafts are surplus too (the summary lists them with the byproducts)
        for (Map.Entry<ResourceKey, BigRational> e : lastPass.primaryLeftover.entrySet()) {
            surplusByproducts.merge(e.getKey(), e.getValue(), BigRational::add);
        }

        if (unknownProcessNodes > 0) {
            warnings.add(unknownProcessNodes + " process node(s) have unknown FE/time metadata (treated as 0 unless overridden).");
        }
        if (config.stockDiffEnabled() && config.calculationMode().isThroughput()) {
            warnings.add("ME stock deduction is disabled in throughput mode because steady-state rates ignore initial stock.");
        }

        List<MachineRequirement> requiredMachines = new ArrayList<>();
        for (MachineAccumulator acc : machineGroups.values()) {
            requiredMachines.add(acc.toRequirement());
        }
        requiredMachines.sort(Comparator.comparing(MachineRequirement::categoryId)
                .thenComparing(r -> r.tier().id()));

        GraphSummary summary = new GraphSummary(
                netRawMaterials,
                lastPass.consumedStock,
                catalystsRequired,
                surplusByproducts,
                recycledLoopFlows,
                requiredMachines,
                totalFe,
                peakFePerTick,
                criticalPath.getOrDefault(rootNodeId, BigRational.ZERO),
                totalWorkTicks,
                unknownProcessNodes,
                warnings
        );

        return new FlowGraph(config, rootNodeId, finalNodes, finalEdges, summary);
    }

    /** The recycle pool capped at what the pass produced, or null when the pass already used no more than that. */
    private static Map<ResourceKey, BigRational> clampRecycleToProduced(SolvePassResult pass) {
        boolean needsClamp = false;
        Map<ResourceKey, BigRational> clampedPool = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, BigRational> usedEntry : pass.byproductOffsetUsed.entrySet()) {
            ResourceKey key = usedEntry.getKey();
            BigRational used = usedEntry.getValue();
            BigRational produced = pass.producedByproducts.getOrDefault(key, BigRational.ZERO);
            if (used.compareTo(produced) > 0) {
                needsClamp = true;
                if (produced.isPositive()) {
                    clampedPool.put(key, produced);
                }
            } else if (used.isPositive()) {
                clampedPool.put(key, used);
            }
        }
        return needsClamp ? clampedPool : null;
    }

    /**
     * @param pathDemand for each resource on {@code activePathNodes}, the units of {@code resource} that the chosen
     *                   recipes between it and {@code resource} consume per unit of it (null when unknown); lets the
     *                   index tell a loop that loses material at an ancestor from a feedback loop
     */
    private String expandUpstream(BuildState state, ResourceKey resource, int depth, String parentNodeId,
                                  Map<ResourceKey, String> activePathNodes,
                                  Map<ResourceKey, BigRational> pathDemand,
                                  Map<ResourceKey, BigRational> stockForTags) {
        MutableNode promotedTruncated = null;
        if (state.config.graphMode() == GraphMode.DAG_MERGED) {
            String existingId = state.dagNodesByResource.get(resource);
            if (existingId != null) {
                MutableNode existing = state.nodes.get(existingId);
                if (existing == null || !existing.truncatedByDepth || depth >= state.config.maxDepth()) {
                    return existingId;
                }
                promotedTruncated = existing;
            }
        }

        // User stop-list check (allow stopping non-root)
        if (depth > 0 && state.config.stopResources().contains(resource)) {
            if (promotedTruncated != null) {
                promotedTruncated.truncatedByDepth = false;
                promotedTruncated.stoppedByUser = true;
                return promotedTruncated.nodeId;
            }
            return state.createLeafNode(resource, NodeKind.RAW_MATERIAL, depth, false, true, parentNodeId);
        }

        RecipeSelection selection = index.selectRecipe(
                resource, pathDemand, state.config.recipeOverrides(), state.config.recipeTierPolicy()
        );
        Optional<NormalizedRecipe> chosenOpt = selection.recipe();
        if (depth == 0 && selection.outcome() == RecipeSelection.Outcome.CONVERSION_LOOP) {
            // C1: never answer "how is X made" with "X"; cut the loop one step below the root instead
            chosenOpt = index.conversionLoopEntry(resource, state.config.recipeTierPolicy());
        }
        if (chosenOpt.isEmpty() && selection.outcome() == RecipeSelection.Outcome.CONVERSION_LOOP) {
            String warning = resource.displayName()
                    + " is only produced through conversion loops back to itself; treated as a raw material.";
            if (!state.warnings.contains(warning)) {
                state.warnings.add(warning);
            }
        }
        if (chosenOpt.isEmpty()) {
            if (promotedTruncated != null) {
                promotedTruncated.truncatedByDepth = false;
                return promotedTruncated.nodeId;
            }
            return state.createLeafNode(resource, NodeKind.RAW_MATERIAL, depth, false, false, parentNodeId);
        }

        if (depth >= state.config.maxDepth()) {
            return state.createLeafNode(resource, NodeKind.RAW_MATERIAL, depth, true, false, parentNodeId);
        }

        NormalizedRecipe recipe = chosenOpt.get();
        String nodeId;
        if (promotedTruncated != null) {
            promotedTruncated.kind = NodeKind.PRODUCTION;
            promotedTruncated.recipe = recipe;
            promotedTruncated.depth = depth;
            promotedTruncated.truncatedByDepth = false;
            nodeId = promotedTruncated.nodeId;
        } else {
            nodeId = state.createProductionNode(resource, recipe, depth, parentNodeId);
        }

        NodeOverride override = state.config.nodeOverrides().get(nodeId);
        if (override != null && override.collapsed()) {
            state.nodes.get(nodeId).kind = NodeKind.COLLAPSED_SUBGRAPH;
            return nodeId;
        }

        String previousPathNode = activePathNodes.put(resource, nodeId);
        BigRational outputPerCraft = recipe.expectedOutputOf(resource);
        // Apply secondary input scaling (e.g. Mekanism Gas Upgrade) so pathDemand matches real consumption
        BigRational secMult = evaluateNodeProcess(state.config, state.nodes.get(nodeId))
                .metrics.secondaryInputMultiplier();
        Map<ResourceKey, BigRational> inputPerCraft = new HashMap<>();
        for (IngredientSlot slot : recipe.inputs()) {
            if (!slot.catalyst()) {
                ResourceKey chosen = index.selectPreferredCandidate(slot, stockForTags);
                inputPerCraft.merge(chosen, slot.effectiveAmountPerCraft(secMult), BigRational::add);
            }
        }
        Set<ResourceKey> expandedInputs = new LinkedHashSet<>();
        for (IngredientSlot slot : recipe.inputs()) {
            ResourceKey inputKey = index.selectPreferredCandidate(slot, stockForTags);
            if (slot.catalyst()) {
                String catId = state.createOrGetCatalystNode(inputKey, depth + 1);
                state.addEdge(catId, nodeId, inputKey, EdgeKind.CATALYST_LINK);
                continue;
            }
            if (!expandedInputs.add(inputKey)) {
                // Multiple slots for the same ingredient share one edge carrying their summed demand
                continue;
            }
            if (activePathNodes.containsKey(inputKey)) {
                // Direct/indirect cycle detected -> emit FEEDBACK_CYCLE edge to the active ancestor
                String ancestorId = activePathNodes.get(inputKey);
                if (ancestorId != null) {
                    state.addEdge(ancestorId, nodeId, inputKey, EdgeKind.FEEDBACK_CYCLE);
                    state.warnings.add("Detected cyclic dependency involving " + inputKey.displayName()
                            + "; marked as feedback loop.");
                }
                continue;
            }
            String childId = expandUpstream(state, inputKey, depth + 1, nodeId, activePathNodes,
                    childDemand(pathDemand, resource, inputPerCraft.get(inputKey), outputPerCraft), stockForTags);
            state.addEdge(childId, nodeId, inputKey, EdgeKind.MATERIAL_FLOW);
        }
        if (previousPathNode != null) {
            activePathNodes.put(resource, previousPathNode);
        } else {
            activePathNodes.remove(resource);
        }
        return nodeId;
    }

    /** The path demand for an input that {@code resource}'s recipe consumes {@code inputAmount} of per {@code outputAmount}. */
    private static Map<ResourceKey, BigRational> childDemand(Map<ResourceKey, BigRational> pathDemand,
                                                             ResourceKey resource, BigRational inputAmount,
                                                             BigRational outputAmount) {
        BigRational perUnit = inputAmount != null && inputAmount.isPositive() && outputAmount.isPositive()
                ? inputAmount.divide(outputAmount) : null;
        Map<ResourceKey, BigRational> child = new HashMap<>();
        pathDemand.forEach((ancestor, demand) ->
                child.put(ancestor, demand == null || perUnit == null ? null : demand.multiply(perUnit)));
        child.put(resource, perUnit);
        return child;
    }

    private void expandDownstream(BuildState state, String rootNodeId, ResourceKey rootResource) {
        List<NormalizedRecipe> consumers = index.consumersOf(rootResource);
        int limit = Math.min(consumers.size(), state.config.maxDownstreamPerNode());
        Set<ResourceKey> seenOutputs = new HashSet<>();
        for (int i = 0; i < limit; i++) {
            NormalizedRecipe consumer = consumers.get(i);
            if (consumer.outputs().isEmpty()) {
                continue;
            }
            ResourceKey primaryOut = consumer.outputs().get(0).resource();
            if (primaryOut.equals(rootResource) || !seenOutputs.add(primaryOut)) {
                continue;
            }
            String derivId = state.createDerivativeNode(primaryOut, consumer);
            state.addEdge(rootNodeId, derivId, rootResource, EdgeKind.DERIVATIVE_FLOW);
        }
    }

    /**
     * Walks MATERIAL_FLOW edges from the root toward the inputs, in recipe input order, and demotes every edge
     * that closes a cycle to FEEDBACK_CYCLE. This is the same cut {@link #expandUpstream} makes when the input is
     * still on the active path, so the demand pass never processes a node before its consumers.
     */
    private static void demoteResidualCycles(BuildState state, String rootNodeId) {
        Map<String, Integer> color = new HashMap<>(); // absent = unvisited, 1 = on the DFS stack, 2 = done
        List<String> starts = new ArrayList<>();
        starts.add(rootNodeId);
        starts.addAll(state.nodes.keySet());
        for (String start : starts) {
            if (color.containsKey(start) || state.nodes.get(start).kind == NodeKind.DERIVATIVE) {
                continue;
            }
            Deque<String> stack = new ArrayDeque<>();
            Deque<Integer> nextEdge = new ArrayDeque<>();
            color.put(start, 1);
            stack.push(start);
            nextEdge.push(0);
            while (!stack.isEmpty()) {
                String current = stack.peek();
                int i = nextEdge.pop();
                List<MutableEdge> incoming = state.incomingByNode.getOrDefault(current, List.of());
                if (i >= incoming.size()) {
                    color.put(current, 2);
                    stack.pop();
                    continue;
                }
                nextEdge.push(i + 1);
                MutableEdge edge = incoming.get(i);
                if (edge.kind != EdgeKind.MATERIAL_FLOW) {
                    continue;
                }
                Integer inputColor = color.get(edge.fromNodeId);
                if (inputColor == null) {
                    color.put(edge.fromNodeId, 1);
                    stack.push(edge.fromNodeId);
                    nextEdge.push(0);
                } else if (inputColor == 1) {
                    if (state.demoteToFeedback(edge)) {
                        // The edge was dropped from this list, so the next one now sits at index i
                        nextEdge.pop();
                        nextEdge.push(i);
                    }
                    String warning = "Detected cyclic dependency involving " + edge.resource.displayName()
                            + "; marked as feedback loop.";
                    if (!state.warnings.contains(warning)) {
                        state.warnings.add(warning);
                    }
                }
            }
        }
    }

    private List<String> computeUpstreamTopoOrder(BuildState state) {
        Map<String, Integer> inDegree = new LinkedHashMap<>();
        Map<String, List<String>> adj = new HashMap<>();
        for (MutableNode node : state.nodes.values()) {
            if (node.kind == NodeKind.DERIVATIVE) {
                continue;
            }
            inDegree.put(node.nodeId, 0);
            adj.put(node.nodeId, new ArrayList<>());
        }
        for (MutableEdge edge : state.edges) {
            if (edge.kind != EdgeKind.MATERIAL_FLOW && edge.kind != EdgeKind.CATALYST_LINK) {
                continue;
            }
            if (!inDegree.containsKey(edge.fromNodeId) || !inDegree.containsKey(edge.toNodeId)) {
                continue;
            }
            adj.get(edge.fromNodeId).add(edge.toNodeId);
            inDegree.merge(edge.toNodeId, 1, Integer::sum);
        }

        Deque<String> queue = new ArrayDeque<>();
        for (Map.Entry<String, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) {
                queue.add(e.getKey());
            }
        }
        List<String> order = new ArrayList<>(inDegree.size());
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            order.add(cur);
            for (String next : adj.getOrDefault(cur, List.of())) {
                int deg = inDegree.merge(next, -1, Integer::sum);
                if (deg == 0) {
                    queue.add(next);
                }
            }
        }
        // Append any remaining nodes if an exotic cycle persisted
        if (order.size() < inDegree.size()) {
            Set<String> placed = new HashSet<>(order);
            for (String id : inDegree.keySet()) {
                if (!placed.contains(id)) {
                    order.add(id);
                }
            }
        }
        return order;
    }

    private EvaluatedProcess evaluateNodeProcess(ChartConfig config, MutableNode node) {
        NormalizedRecipe recipe = node.recipe;
        ProcessSpec spec = recipe.processSpec();
        NodeOverride override = config.nodeOverrides().get(node.nodeId);

        if (override != null && (override.manualBaseTicks() != null || override.manualBaseFePerTick() != null)) {
            spec = spec.withManualOverride(override.manualBaseTicks(), override.manualBaseFePerTick());
        }

        // Resolve selected tier: per-node override > global tier preset > recipe default
        MachineTier tier = spec.defaultTier();
        String desiredTierId = (override != null && override.tierId() != null)
                ? override.tierId()
                : config.globalTierPreset();
        if (desiredTierId != null) {
            for (MachineTier candidate : spec.availableTiers()) {
                if (candidate.id().equals(desiredTierId)) {
                    tier = candidate;
                    break;
                }
            }
        }

        // Resolve upgrades: default -> global preset -> per-node override, clamped to supported upgrade max
        Map<String, Integer> resolvedUpgrades = new LinkedHashMap<>();
        for (UpgradeType ut : spec.supportedUpgrades()) {
            int val = ut.defaultCount();
            if (config.globalUpgradePreset().containsKey(ut.id())) {
                val = config.globalUpgradePreset().get(ut.id());
            }
            if (override != null && override.upgradeCounts().containsKey(ut.id())) {
                val = override.upgradeCounts().get(ut.id());
            }
            val = Math.max(0, Math.min(ut.maxCount(), val));
            if (val > 0) {
                resolvedUpgrades.put(ut.id(), val);
            }
        }

        ProcessMetrics metrics = spec.evaluate(resolvedUpgrades, tier);
        return new EvaluatedProcess(spec, tier, resolvedUpgrades, metrics);
    }

    private SolvePassResult runDemandPass(
            ChartConfig config,
            BuildState state,
            List<String> reverseTopo,
            Map<String, EvaluatedProcess> evaluated,
            Map<ResourceKey, BigRational> initialStock,
            Map<ResourceKey, BigRational> stockForTags,
            Map<ResourceKey, BigRational> recyclePoolInput,
            String rootNodeId
    ) {
        SolvePassResult res = new SolvePassResult();
        Map<ResourceKey, BigRational> remainingStock = new LinkedHashMap<>(initialStock);
        Map<ResourceKey, BigRational> remainingRecycle = new LinkedHashMap<>(recyclePoolInput);
        boolean applyStock = config.stockDiffEnabled() && !config.calculationMode().isThroughput();

        res.grossDemand.put(rootNodeId, config.targetQuantity());

        for (String nodeId : reverseTopo) {
            MutableNode node = state.nodes.get(nodeId);
            BigRational gross = res.grossDemand.getOrDefault(nodeId, BigRational.ZERO);
            if (!gross.isPositive()) {
                res.netDemand.put(nodeId, BigRational.ZERO);
                continue;
            }
            if (node.kind == NodeKind.CATALYST) {
                // Non-consumed catalysts must never deduct from stock or byproduct recycling pools
                res.netDemand.put(nodeId, gross);
                continue;
            }
            res.totalGrossByResource.merge(node.primaryResource, gross, BigRational::add);

            // 1. Offset against internal byproduct recycling pool first (so steady-state recycled flows reduce net load)
            BigRational bypAvail = remainingRecycle.getOrDefault(node.primaryResource, BigRational.ZERO);
            BigRational bypUsed = gross.min(bypAvail);
            if (bypUsed.isPositive()) {
                remainingRecycle.put(node.primaryResource, bypAvail.subtract(bypUsed));
                res.byproductOffsetNode.put(nodeId, bypUsed);
                res.byproductOffsetUsed.merge(node.primaryResource, bypUsed, BigRational::add);
            }
            BigRational afterRecycle = gross.subtract(bypUsed);

            // 2. Apply ME + inventory stock deduction (BATCH mode only, reverse-topological branch pruning)
            BigRational stockAlloc = BigRational.ZERO;
            if (applyStock && afterRecycle.isPositive()) {
                BigRational avail = remainingStock.getOrDefault(node.primaryResource, BigRational.ZERO);
                stockAlloc = afterRecycle.min(avail);
                if (stockAlloc.isPositive()) {
                    remainingStock.put(node.primaryResource, avail.subtract(stockAlloc));
                    res.stockAllocated.put(nodeId, stockAlloc);
                    res.consumedStock.merge(node.primaryResource, stockAlloc, BigRational::add);
                }
            }

            BigRational net = afterRecycle.subtract(stockAlloc);
            res.netDemand.put(nodeId, net);

            if (!net.isPositive() || node.kind != NodeKind.PRODUCTION || node.recipe == null) {
                continue;
            }

            NormalizedRecipe recipe = node.recipe;
            BigRational outputPerCraft = recipe.expectedOutputOf(node.primaryResource);
            if (!outputPerCraft.isPositive()) {
                continue;
            }
            BigRational crafts = net.divide(outputPerCraft);
            boolean discreteBatch = isDiscreteBatchRecipe(node.primaryResource, recipe);
            if (!config.calculationMode().isThroughput() && discreteBatch) {
                // Batch (§5.4): operations producing or consuming discrete items cannot run in part, so craft whole
                // times and leave the remainder over; pure fluid/chemical operations process continuously.
                crafts = BigRational.of(crafts.ceil());
                BigRational leftover = crafts.multiply(outputPerCraft).subtract(net);
                if (leftover.isPositive()) {
                    res.primaryLeftover.merge(node.primaryResource, leftover, BigRational::add);
                }
            }
            res.craftCounts.put(nodeId, crafts);

            EvaluatedProcess ep = evaluated.get(nodeId);
            ProcessMetrics metrics = ep.metrics;

            // Compute FE, machines, duration for this node
            if (config.calculationMode().isThroughput()) {
                BigRational windowTicks = config.calculationMode().windowTicks();
                BigRational reqOpsPerTick = crafts.divide(windowTicks);
                BigRational machExact = metrics.operationsPerTick().isPositive()
                        ? reqOpsPerTick.divide(metrics.operationsPerTick())
                        : BigRational.ZERO;
                res.machinesExact.put(nodeId, machExact);
                BigRational activeFePerTick = machExact.multiply(metrics.fePerTick());
                res.nodeActiveFePerTick.put(nodeId, activeFePerTick);
                res.nodeTotalFe.put(nodeId, crafts.multiply(metrics.fePerOperation()));
                res.nodeDurationTicks.put(nodeId, metrics.ticksPerBatch());
            } else {
                // Batch mode
                BigRational nodeFe = crafts.multiply(metrics.fePerOperation());
                res.nodeTotalFe.put(nodeId, nodeFe);

                BigRational opsPerBatch = metrics.operationsPerBatch();
                BigRational duration;
                if (!metrics.ticksPerBatch().isPositive()) {
                    duration = BigRational.ZERO;
                } else if (discreteBatch) {
                    // Discrete batches execute in integer cycles of up to opsPerBatch parallel operations
                    if (opsPerBatch.isPositive()) {
                        BigInteger batchCycles = crafts.divide(opsPerBatch).ceil();
                        duration = BigRational.of(batchCycles).multiply(metrics.ticksPerBatch());
                    } else {
                        duration = BigRational.ZERO;
                    }
                } else {
                    // Pure fluid / chemical steps process continuously
                    duration = metrics.operationsPerTick().isPositive()
                            ? crafts.divide(metrics.operationsPerTick())
                            : BigRational.ZERO;
                }
                res.nodeDurationTicks.put(nodeId, duration);

                // Active FE/t of a single machine running this batch; instant processes need 0 machines
                BigRational utilization = opsPerBatch.isPositive()
                        ? crafts.min(opsPerBatch).divide(opsPerBatch)
                        : BigRational.ONE;
                res.nodeActiveFePerTick.put(nodeId, metrics.fePerTick().multiply(utilization));
                res.machinesExact.put(nodeId, ep.spec.isInstant() ? BigRational.ZERO : BigRational.ONE);
            }

            // Record byproducts produced by this node
            for (OutputSlot out : recipe.outputs()) {
                if (!out.resource().equals(node.primaryResource)) {
                    BigRational produced = crafts.multiply(out.expectedAmountPerCraft());
                    if (produced.isPositive()) {
                        res.producedByproducts.merge(out.resource(), produced, BigRational::add);
                        res.byproductProducerNode.putIfAbsent(out.resource(), nodeId);
                    }
                }
            }

            // Propagate input requirements along incoming edges
            Map<ResourceKey, BigRational> inputReqByKey = new LinkedHashMap<>();
            Map<ResourceKey, BigRational> catalystReqByKey = new LinkedHashMap<>();
            for (IngredientSlot slot : recipe.inputs()) {
                ResourceKey inKey = index.selectPreferredCandidate(slot, stockForTags);
                if (slot.catalyst()) {
                    catalystReqByKey.merge(inKey, slot.amount(), BigRational::max);
                } else {
                    BigRational req = crafts.multiply(slot.effectiveAmountPerCraft(metrics.secondaryInputMultiplier()));
                    inputReqByKey.merge(inKey, req, BigRational::add);
                    // What the consumed input leaves behind (an empty bucket) comes back like a byproduct
                    OutputSlot left = slot.remainderOf(inKey, req);
                    if (left != null) {
                        res.producedByproducts.merge(left.resource(), left.amount(), BigRational::add);
                        res.byproductProducerNode.putIfAbsent(left.resource(), nodeId);
                    }
                }
            }

            for (MutableEdge e : state.incomingByNode.getOrDefault(nodeId, List.of())) {
                if (e.kind == EdgeKind.CATALYST_LINK) {
                    BigRational catAmt = catalystReqByKey.getOrDefault(e.resource, BigRational.ONE);
                    res.edgeFlows.put(e.edgeKey(), catAmt);
                    res.grossDemand.merge(e.fromNodeId, catAmt, BigRational::max);
                } else if (e.kind == EdgeKind.MATERIAL_FLOW || e.kind == EdgeKind.FEEDBACK_CYCLE) {
                    BigRational reqAmt = inputReqByKey.getOrDefault(e.resource, BigRational.ZERO);
                    res.edgeFlows.put(e.edgeKey(), reqAmt);
                    if (e.kind == EdgeKind.MATERIAL_FLOW) {
                        res.grossDemand.merge(e.fromNodeId, reqAmt, BigRational::add);
                    }
                }
            }
        }

        // Propagate sample flows for downstream derivative preview edges
        for (MutableEdge e : state.edges) {
            if (e.kind == EdgeKind.DERIVATIVE_FLOW) {
                res.edgeFlows.put(e.edgeKey(), config.targetQuantity());
            }
        }

        return res;
    }

    /**
     * In batch mode, any recipe that produces or consumes discrete items must execute an integer number of crafts
     * (you cannot melt 1/90 of an amethyst shard or liquify 1/8 of a berry); pure fluid/chemical recipes process
     * continuously without rounding up.
     */
    private static boolean isDiscreteBatchRecipe(ResourceKey primaryResource, NormalizedRecipe recipe) {
        if (primaryResource.kind() == ResourceKind.ITEM) {
            return true;
        }
        for (IngredientSlot slot : recipe.inputs()) {
            if (!slot.catalyst() && slot.primaryCandidate().kind() == ResourceKind.ITEM) {
                return true;
            }
        }
        return false;
    }

    private static final class BuildState {
        final ChartConfig config;
        final Map<String, MutableNode> nodes = new LinkedHashMap<>();
        final Map<ResourceKey, String> dagNodesByResource = new HashMap<>();
        final Map<ResourceKey, String> catalystNodesByResource = new HashMap<>();
        final List<MutableEdge> edges = new ArrayList<>();
        final Set<String> edgeKeys = new HashSet<>();
        final Map<String, List<MutableEdge>> incomingByNode = new HashMap<>();
        final List<String> warnings = new ArrayList<>();
        private int seq = 0;

        BuildState(ChartConfig config) {
            this.config = config;
        }

        String allocateId(ResourceKey key, boolean isDerivative, boolean isCatalyst, String parentId) {
            if (isCatalyst) {
                return "cat:" + key.canonicalId();
            }
            if (isDerivative) {
                return "deriv:" + (seq++) + ":" + key.canonicalId();
            }
            if (config.graphMode() == GraphMode.DAG_MERGED) {
                return key.canonicalId();
            }
            // Path-based stable ID in TREE_EXPANDED mode so nodeOverrides survive re-expansion and JSON import
            String base = parentId == null ? key.canonicalId() : parentId + ">" + key.canonicalId();
            if (!nodes.containsKey(base)) {
                return base;
            }
            int dup = 2;
            while (nodes.containsKey(base + "#" + dup)) {
                dup++;
            }
            return base + "#" + dup;
        }

        String createProductionNode(ResourceKey resource, NormalizedRecipe recipe, int depth, String parentId) {
            String id = allocateId(resource, false, false, parentId);
            MutableNode node = new MutableNode(id, resource, NodeKind.PRODUCTION, recipe, depth, false, false);
            nodes.put(id, node);
            dagNodesByResource.putIfAbsent(resource, id);
            return id;
        }

        String createLeafNode(ResourceKey resource, NodeKind kind, int depth, boolean truncated, boolean stopped,
                              String parentId) {
            String id = allocateId(resource, false, false, parentId);
            MutableNode node = new MutableNode(id, resource, kind, null, depth, truncated, stopped);
            nodes.put(id, node);
            dagNodesByResource.putIfAbsent(resource, id);
            return id;
        }

        String createOrGetCatalystNode(ResourceKey resource, int depth) {
            String existing = catalystNodesByResource.get(resource);
            if (existing != null) {
                return existing;
            }
            String id = allocateId(resource, false, true, null);
            MutableNode node = new MutableNode(id, resource, NodeKind.CATALYST, null, depth, false, false);
            nodes.put(id, node);
            catalystNodesByResource.put(resource, id);
            return id;
        }

        String createDerivativeNode(ResourceKey resource, NormalizedRecipe recipe) {
            String id = allocateId(resource, true, false, null);
            MutableNode node = new MutableNode(id, resource, NodeKind.DERIVATIVE, recipe, -1, false, false);
            nodes.put(id, node);
            return id;
        }

        void addEdge(String fromId, String toId, ResourceKey resource, EdgeKind kind) {
            MutableEdge e = new MutableEdge(fromId, toId, resource, kind);
            if (edgeKeys.add(e.edgeKey())) {
                edges.add(e);
                incomingByNode.computeIfAbsent(toId, k -> new ArrayList<>()).add(e);
            }
        }

        /**
         * Replaces a MATERIAL_FLOW edge in place with the FEEDBACK_CYCLE edge between the same nodes.
         * Returns true when that feedback edge already existed and the material edge was only removed.
         */
        boolean demoteToFeedback(MutableEdge material) {
            MutableEdge feedback = new MutableEdge(
                    material.fromNodeId, material.toNodeId, material.resource, EdgeKind.FEEDBACK_CYCLE);
            edgeKeys.remove(material.edgeKey());
            List<MutableEdge> incoming = incomingByNode.get(material.toNodeId);
            if (edgeKeys.add(feedback.edgeKey())) {
                edges.set(edges.indexOf(material), feedback);
                incoming.set(incoming.indexOf(material), feedback);
                return false;
            }
            edges.remove(material);
            incoming.remove(material);
            return true;
        }
    }

    private static final class MutableNode {
        final String nodeId;
        final ResourceKey primaryResource;
        NodeKind kind;
        NormalizedRecipe recipe;
        int depth;
        boolean truncatedByDepth;
        boolean stoppedByUser;

        MutableNode(String nodeId, ResourceKey primaryResource, NodeKind kind, NormalizedRecipe recipe,
                    int depth, boolean truncatedByDepth, boolean stoppedByUser) {
            this.nodeId = nodeId;
            this.primaryResource = primaryResource;
            this.kind = kind;
            this.recipe = recipe;
            this.depth = depth;
            this.truncatedByDepth = truncatedByDepth;
            this.stoppedByUser = stoppedByUser;
        }
    }

    private record MutableEdge(String fromNodeId, String toNodeId, ResourceKey resource, EdgeKind kind) {
        String edgeKey() {
            return fromNodeId + "->" + toNodeId + "|" + resource.canonicalId() + "|" + kind.name();
        }
    }

    private record EvaluatedProcess(
            ProcessSpec spec,
            MachineTier tier,
            Map<String, Integer> upgrades,
            ProcessMetrics metrics
    ) {
    }

    private static final class SolvePassResult {
        final Map<String, BigRational> grossDemand = new HashMap<>();
        final Map<String, BigRational> stockAllocated = new HashMap<>();
        final Map<String, BigRational> byproductOffsetNode = new HashMap<>();
        final Map<String, BigRational> netDemand = new HashMap<>();
        final Map<String, BigRational> craftCounts = new HashMap<>();
        final Map<String, BigRational> machinesExact = new HashMap<>();
        final Map<String, BigRational> nodeTotalFe = new HashMap<>();
        final Map<String, BigRational> nodeActiveFePerTick = new HashMap<>();
        final Map<String, BigRational> nodeDurationTicks = new HashMap<>();
        final Map<String, BigRational> edgeFlows = new HashMap<>();
        final Map<ResourceKey, BigRational> totalGrossByResource = new LinkedHashMap<>();
        final Map<ResourceKey, BigRational> consumedStock = new LinkedHashMap<>();
        final Map<ResourceKey, BigRational> producedByproducts = new LinkedHashMap<>();
        final Map<ResourceKey, String> byproductProducerNode = new HashMap<>();
        final Map<ResourceKey, BigRational> byproductOffsetUsed = new LinkedHashMap<>();
        /** Batch only: primary output made beyond the demand because crafts are rounded up. */
        final Map<ResourceKey, BigRational> primaryLeftover = new LinkedHashMap<>();
    }

    private record MachineGroupKey(
            String categoryId,
            String machineDisplayName,
            MachineTier tier,
            Map<String, Integer> upgrades
    ) {
    }

    private static final class MachineAccumulator {
        final MachineGroupKey key;
        BigRational exactMachines = BigRational.ZERO;
        BigRational activeFePerTick = BigRational.ZERO;

        MachineAccumulator(MachineGroupKey key) {
            this.key = key;
        }

        void add(BigRational machines, BigRational fePerTick) {
            exactMachines = exactMachines.add(machines);
            activeFePerTick = activeFePerTick.add(fePerTick);
        }

        MachineRequirement toRequirement() {
            return new MachineRequirement(
                    key.categoryId,
                    key.machineDisplayName,
                    key.tier,
                    key.upgrades,
                    exactMachines,
                    exactMachines.isPositive() ? exactMachines.ceil() : BigInteger.ZERO,
                    activeFePerTick
            );
        }
    }
}
