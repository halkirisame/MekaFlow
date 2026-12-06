package com.mekaflow.core.export;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mekaflow.core.graph.CalculationMode;
import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.EdgeKind;
import com.mekaflow.core.graph.FlowEdge;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.GraphMode;
import com.mekaflow.core.graph.GraphSummary;
import com.mekaflow.core.graph.MachineRequirement;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.graph.NodeOverride;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.index.RecipeTierPolicy;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.LayoutDirection;
import com.mekaflow.core.layout.NodeLayout;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Versioned JSON exporter and importer for MekaFlow charts.
 * Preserves both reproducible ChartConfig and computed summary/node snapshots so exported files
 * can be re-solved in matching environments or inspected in snapshot mode elsewhere.
 */
public final class ChartJsonCodec {

    public static final int SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private ChartJsonCodec() {
    }

    public static String exportToJson(FlowGraph graph, ChartLayout layout) {
        Objects.requireNonNull(graph, "graph");
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        root.addProperty("rootNodeId", graph.rootNodeId());
        if (layout != null) {
            root.addProperty("layoutDirection", layout.direction().name());
        }

        // 1. Reproducible ChartConfig
        ChartConfig cfg = graph.config();
        JsonObject cfgObj = new JsonObject();
        cfgObj.addProperty("rootResource", cfg.rootResource().canonicalId());
        cfgObj.addProperty("rootDisplayName", cfg.rootResource().displayName());
        cfgObj.addProperty("targetQuantity", cfg.targetQuantity().toExactString());
        cfgObj.addProperty("calculationMode", cfg.calculationMode().name());
        cfgObj.addProperty("direction", cfg.direction().name());
        cfgObj.addProperty("graphMode", cfg.graphMode().name());
        cfgObj.addProperty("maxDepth", cfg.maxDepth());
        cfgObj.addProperty("maxDownstreamPerNode", cfg.maxDownstreamPerNode());
        cfgObj.addProperty("stockDiffEnabled", cfg.stockDiffEnabled());
        cfgObj.addProperty("offsetByproducts", cfg.offsetByproducts());
        cfgObj.addProperty("recipeTierPolicy", cfg.recipeTierPolicy().name());
        if (cfg.globalTierPreset() != null) {
            cfgObj.addProperty("globalTierPreset", cfg.globalTierPreset());
        }

        JsonArray stops = new JsonArray();
        for (ResourceKey stop : cfg.stopResources()) {
            stops.add(stop.canonicalId());
        }
        cfgObj.add("stopResources", stops);

        JsonObject recipeOvr = new JsonObject();
        for (Map.Entry<ResourceKey, String> e : cfg.recipeOverrides().entrySet()) {
            recipeOvr.addProperty(e.getKey().canonicalId(), e.getValue());
        }
        cfgObj.add("recipeOverrides", recipeOvr);

        JsonObject globalUpg = new JsonObject();
        for (Map.Entry<String, Integer> e : cfg.globalUpgradePreset().entrySet()) {
            globalUpg.addProperty(e.getKey(), e.getValue());
        }
        cfgObj.add("globalUpgradePreset", globalUpg);

        JsonObject nodeOvr = new JsonObject();
        for (Map.Entry<String, NodeOverride> e : cfg.nodeOverrides().entrySet()) {
            NodeOverride ov = e.getValue();
            JsonObject o = new JsonObject();
            if (ov.tierId() != null) {
                o.addProperty("tierId", ov.tierId());
            }
            o.addProperty("collapsed", ov.collapsed());
            if (ov.manualBaseTicks() != null) {
                o.addProperty("manualBaseTicks", ov.manualBaseTicks().toExactString());
            }
            if (ov.manualBaseFePerTick() != null) {
                o.addProperty("manualBaseFePerTick", ov.manualBaseFePerTick().toExactString());
            }
            JsonObject up = new JsonObject();
            for (Map.Entry<String, Integer> ue : ov.upgradeCounts().entrySet()) {
                up.addProperty(ue.getKey(), ue.getValue());
            }
            o.add("upgradeCounts", up);
            nodeOvr.add(e.getKey(), o);
        }
        cfgObj.add("nodeOverrides", nodeOvr);
        root.add("config", cfgObj);

        // 2. Node snapshots
        JsonArray nodesArr = new JsonArray();
        for (FlowNode node : graph.nodes().values()) {
            JsonObject nObj = new JsonObject();
            nObj.addProperty("nodeId", node.nodeId());
            nObj.addProperty("resource", node.primaryResource().canonicalId());
            nObj.addProperty("displayName", node.primaryResource().displayName());
            nObj.addProperty("kind", node.kind().name());
            if (node.recipe() != null) {
                nObj.addProperty("recipeId", node.recipe().recipeId());
                nObj.addProperty("categoryId", node.recipe().categoryId());
                nObj.addProperty("machineDisplayName", node.recipe().machineDisplayName());
            }
            nObj.addProperty("depth", node.depth());
            nObj.addProperty("grossRequired", node.grossRequired().toExactString());
            nObj.addProperty("stockAllocated", node.stockAllocated().toExactString());
            nObj.addProperty("byproductOffset", node.byproductOffset().toExactString());
            nObj.addProperty("netRequired", node.netRequired().toExactString());
            nObj.addProperty("craftCount", node.craftCount().toExactString());
            nObj.addProperty("machinesExact", node.machinesExact().toExactString());
            nObj.addProperty("machinesCeiling", node.machinesCeiling().toString());
            nObj.addProperty("totalFe", node.totalFe().toExactString());
            nObj.addProperty("activeFePerTick", node.activeFePerTick().toExactString());
            nObj.addProperty("durationTicks", node.nodeDurationTicks().toExactString());
            nObj.addProperty("criticalPathTicks", node.criticalPathTicks().toExactString());
            if (node.appliedTier() != null) {
                nObj.addProperty("appliedTier", node.appliedTier().id());
            }
            NodeLayout nl = layout != null ? layout.nodes().get(node.nodeId()) : null;
            if (nl != null) {
                nObj.addProperty("x", nl.x());
                nObj.addProperty("y", nl.y());
            }
            nodesArr.add(nObj);
        }
        root.add("nodes", nodesArr);

        // 3. Edge snapshots
        JsonArray edgesArr = new JsonArray();
        for (FlowEdge edge : graph.edges()) {
            JsonObject eObj = new JsonObject();
            eObj.addProperty("from", edge.fromNodeId());
            eObj.addProperty("to", edge.toNodeId());
            eObj.addProperty("resource", edge.resource().canonicalId());
            eObj.addProperty("flowAmount", edge.flowAmount().toExactString());
            eObj.addProperty("kind", edge.kind().name());
            edgesArr.add(eObj);
        }
        root.add("edges", edgesArr);

        // 4. Summary snapshot
        GraphSummary s = graph.summary();
        JsonObject sumObj = new JsonObject();
        sumObj.add("netRawMaterials", encodeResourceMap(s.netRawMaterials()));
        sumObj.add("consumedStock", encodeResourceMap(s.consumedStock()));
        sumObj.add("catalystsRequired", encodeResourceMap(s.catalystsRequired()));
        sumObj.add("surplusByproducts", encodeResourceMap(s.surplusByproducts()));
        sumObj.add("recycledLoopFlows", encodeResourceMap(s.recycledLoopFlows()));
        sumObj.addProperty("totalFe", s.totalFe().toExactString());
        sumObj.addProperty("peakFePerTick", s.peakFePerTick().toExactString());
        sumObj.addProperty("criticalPathTicks", s.criticalPathTicks().toExactString());
        sumObj.addProperty("totalWorkTicks", s.totalWorkTicks().toExactString());
        sumObj.addProperty("unknownProcessNodeCount", s.unknownProcessNodeCount());

        JsonArray machArr = new JsonArray();
        for (MachineRequirement mr : s.requiredMachines()) {
            JsonObject mObj = new JsonObject();
            mObj.addProperty("categoryId", mr.categoryId());
            mObj.addProperty("machineDisplayName", mr.machineDisplayName());
            mObj.addProperty("tierId", mr.tier().id());
            mObj.addProperty("exactMachines", mr.exactMachines().toExactString());
            mObj.addProperty("ceilingMachines", mr.ceilingMachines().toString());
            mObj.addProperty("activeFePerTick", mr.activeFePerTick().toExactString());
            machArr.add(mObj);
        }
        sumObj.add("requiredMachines", machArr);
        root.add("summary", sumObj);

        return GSON.toJson(root);
    }

    public static ImportedChart importFromJson(String json, RecipeGraphIndex optionalIndex) {
        Objects.requireNonNull(json, "json");
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("MekaFlow JSON root must be an object");
        }
        JsonObject root = parsed.getAsJsonObject();
        int schemaVersion = hasNonNull(root, "schemaVersion") ? root.get("schemaVersion").getAsInt() : 0;
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported MekaFlow JSON schemaVersion: " + schemaVersion);
        }

        LayoutDirection layoutDirection = hasNonNull(root, "layoutDirection")
                ? LayoutDirection.valueOf(root.get("layoutDirection").getAsString())
                : LayoutDirection.LEFT_TO_RIGHT;

        if (!hasNonNull(root, "config") || !root.get("config").isJsonObject()) {
            throw new IllegalArgumentException("MekaFlow JSON is missing required 'config' object");
        }
        JsonObject cfgObj = root.getAsJsonObject("config");
        if (!hasNonNull(cfgObj, "rootResource")) {
            throw new IllegalArgumentException("MekaFlow JSON config is missing required 'rootResource'");
        }
        String rootCanonical = cfgObj.get("rootResource").getAsString();
        String rootDisplay = hasNonNull(cfgObj, "rootDisplayName")
                ? cfgObj.get("rootDisplayName").getAsString()
                : rootCanonical;
        ResourceKey rootKey = resolveKey(rootCanonical, rootDisplay, optionalIndex);

        ChartConfig.Builder cb = ChartConfig.builder(rootKey)
                .targetQuantity(BigRational.parse(cfgObj.get("targetQuantity").getAsString()))
                .calculationMode(CalculationMode.valueOf(cfgObj.get("calculationMode").getAsString()))
                .direction(ChartDirection.valueOf(cfgObj.get("direction").getAsString()))
                .graphMode(GraphMode.valueOf(cfgObj.get("graphMode").getAsString()))
                .maxDepth(cfgObj.get("maxDepth").getAsInt())
                .maxDownstreamPerNode(cfgObj.get("maxDownstreamPerNode").getAsInt())
                .stockDiffEnabled(cfgObj.get("stockDiffEnabled").getAsBoolean())
                .offsetByproducts(cfgObj.get("offsetByproducts").getAsBoolean());

        if (hasNonNull(cfgObj, "globalTierPreset")) {
            cb.globalTierPreset(cfgObj.get("globalTierPreset").getAsString());
        }
        if (hasNonNull(cfgObj, "recipeTierPolicy")) {
            String policyName = cfgObj.get("recipeTierPolicy").getAsString();
            for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
                if (policy.name().equals(policyName)) {
                    cb.recipeTierPolicy(policy);
                    break;
                }
            }
        }
        if (hasNonNull(cfgObj, "stopResources") && cfgObj.get("stopResources").isJsonArray()) {
            Set<ResourceKey> stops = new LinkedHashSet<>();
            for (JsonElement el : cfgObj.getAsJsonArray("stopResources")) {
                if (el != null && !el.isJsonNull()) {
                    stops.add(resolveKey(el.getAsString(), el.getAsString(), optionalIndex));
                }
            }
            cb.stopResources(stops);
        }
        Set<String> missingRecipes = new LinkedHashSet<>();
        if (hasNonNull(cfgObj, "recipeOverrides") && cfgObj.get("recipeOverrides").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : cfgObj.getAsJsonObject("recipeOverrides").entrySet()) {
                if (e.getValue() == null || e.getValue().isJsonNull()) {
                    continue;
                }
                ResourceKey rk = resolveKey(e.getKey(), e.getKey(), optionalIndex);
                String recipeId = e.getValue().getAsString();
                cb.recipeOverride(rk, recipeId);
                if (optionalIndex != null && optionalIndex.findRecipeById(recipeId).isEmpty()) {
                    missingRecipes.add(recipeId);
                }
            }
        }
        if (hasNonNull(cfgObj, "globalUpgradePreset") && cfgObj.get("globalUpgradePreset").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : cfgObj.getAsJsonObject("globalUpgradePreset").entrySet()) {
                if (e.getValue() != null && !e.getValue().isJsonNull()) {
                    cb.globalUpgrade(e.getKey(), e.getValue().getAsInt());
                }
            }
        }
        if (hasNonNull(cfgObj, "nodeOverrides") && cfgObj.get("nodeOverrides").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : cfgObj.getAsJsonObject("nodeOverrides").entrySet()) {
                if (e.getValue() == null || !e.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject o = e.getValue().getAsJsonObject();
                String tierId = hasNonNull(o, "tierId") ? o.get("tierId").getAsString() : null;
                boolean collapsed = hasNonNull(o, "collapsed") && o.get("collapsed").getAsBoolean();
                BigRational manualTicks = hasNonNull(o, "manualBaseTicks")
                        ? BigRational.parse(o.get("manualBaseTicks").getAsString()) : null;
                BigRational manualFe = hasNonNull(o, "manualBaseFePerTick")
                        ? BigRational.parse(o.get("manualBaseFePerTick").getAsString()) : null;
                Map<String, Integer> upg = new LinkedHashMap<>();
                if (hasNonNull(o, "upgradeCounts") && o.get("upgradeCounts").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> ue : o.getAsJsonObject("upgradeCounts").entrySet()) {
                        if (ue.getValue() != null && !ue.getValue().isJsonNull()) {
                            upg.put(ue.getKey(), ue.getValue().getAsInt());
                        }
                    }
                }
                cb.nodeOverride(e.getKey(), new NodeOverride(tierId, upg, collapsed, manualTicks, manualFe));
            }
        }

        // Also check snapshot nodes for missing recipes in the current environment
        if (optionalIndex != null && hasNonNull(root, "nodes") && root.get("nodes").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("nodes")) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject nObj = el.getAsJsonObject();
                if (hasNonNull(nObj, "recipeId")) {
                    String rid = nObj.get("recipeId").getAsString();
                    if (optionalIndex.findRecipeById(rid).isEmpty()) {
                        missingRecipes.add(rid);
                    }
                }
            }
        }

        ChartConfig builtConfig = cb.build();
        FlowGraph snapshotGraph = reconstructSnapshotGraph(root, builtConfig, optionalIndex);

        return new ImportedChart(
                schemaVersion,
                builtConfig,
                layoutDirection,
                List.copyOf(missingRecipes),
                hasNonNull(root, "nodes") && root.get("nodes").isJsonArray()
                        ? root.getAsJsonArray("nodes").size() : 0,
                snapshotGraph
        );
    }

    private static FlowGraph reconstructSnapshotGraph(JsonObject root, ChartConfig config,
                                                      RecipeGraphIndex optionalIndex) {
        if (!hasNonNull(root, "nodes") || !root.get("nodes").isJsonArray()) {
            return null;
        }
        JsonArray nodesArr = root.getAsJsonArray("nodes");
        if (nodesArr.isEmpty()) {
            return null;
        }
        Map<String, FlowNode> nodes = new LinkedHashMap<>();
        for (JsonElement el : nodesArr) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject nObj = el.getAsJsonObject();
            if (!hasNonNull(nObj, "nodeId") || !hasNonNull(nObj, "resource")) {
                continue;
            }
            String nodeId = nObj.get("nodeId").getAsString();
            String resCanonical = nObj.get("resource").getAsString();
            String displayName = hasNonNull(nObj, "displayName") ? nObj.get("displayName").getAsString() : resCanonical;
            ResourceKey resKey = resolveKey(resCanonical, displayName, optionalIndex);
            NodeKind kind = parseEnum(nObj, "kind", NodeKind.class, NodeKind.RAW_MATERIAL);
            NormalizedRecipe recipe = null;
            if (hasNonNull(nObj, "recipeId")) {
                String rid = nObj.get("recipeId").getAsString();
                if (optionalIndex != null) {
                    recipe = optionalIndex.findRecipeById(rid).orElse(null);
                }
                if (recipe == null) {
                    String catId = hasNonNull(nObj, "categoryId") ? nObj.get("categoryId").getAsString() : "snapshot:unknown";
                    String machName = hasNonNull(nObj, "machineDisplayName")
                            ? nObj.get("machineDisplayName").getAsString() : catId;
                    recipe = new NormalizedRecipe(rid, catId, machName, null, List.of(), List.of(),
                            ProcessSpec.unknown(), "snapshot", 0);
                }
            }
            int depth = hasNonNull(nObj, "depth") ? nObj.get("depth").getAsInt() : 0;
            BigRational gross = parseRational(nObj, "grossRequired");
            BigRational stockAlloc = parseRational(nObj, "stockAllocated");
            BigRational bypOff = parseRational(nObj, "byproductOffset");
            BigRational net = parseRational(nObj, "netRequired");
            BigRational crafts = parseRational(nObj, "craftCount");
            BigRational machExact = parseRational(nObj, "machinesExact");
            BigInteger machCeil = hasNonNull(nObj, "machinesCeiling")
                    ? new BigInteger(nObj.get("machinesCeiling").getAsString()) : BigInteger.ZERO;
            BigRational totalFe = parseRational(nObj, "totalFe");
            BigRational activeFe = parseRational(nObj, "activeFePerTick");
            BigRational durTicks = parseRational(nObj, "durationTicks");
            BigRational critTicks = parseRational(nObj, "criticalPathTicks");
            MachineTier tier = hasNonNull(nObj, "appliedTier")
                    ? new MachineTier(nObj.get("appliedTier").getAsString(), nObj.get("appliedTier").getAsString(),
                            1, BigRational.ONE, BigRational.ONE)
                    : null;
            nodes.put(nodeId, new FlowNode(nodeId, resKey, kind, recipe, depth, false, false,
                    gross, stockAlloc, bypOff, net, crafts, machExact, machCeil,
                    totalFe, activeFe, durTicks, critTicks, null, tier, Map.of()));
        }
        if (nodes.isEmpty()) {
            return null;
        }
        String rootNodeId = hasNonNull(root, "rootNodeId")
                ? root.get("rootNodeId").getAsString()
                : nodes.keySet().iterator().next();
        if (!nodes.containsKey(rootNodeId)) {
            rootNodeId = nodes.keySet().iterator().next();
        }
        List<FlowEdge> edges = new ArrayList<>();
        if (hasNonNull(root, "edges") && root.get("edges").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("edges")) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject eObj = el.getAsJsonObject();
                if (!hasNonNull(eObj, "from") || !hasNonNull(eObj, "to") || !hasNonNull(eObj, "resource")) {
                    continue;
                }
                String from = eObj.get("from").getAsString();
                String to = eObj.get("to").getAsString();
                if (!nodes.containsKey(from) || !nodes.containsKey(to)) {
                    continue;
                }
                String resStr = eObj.get("resource").getAsString();
                ResourceKey rk = resolveKey(resStr, resStr, optionalIndex);
                BigRational flow = parseRational(eObj, "flowAmount");
                EdgeKind kind = parseEnum(eObj, "kind", EdgeKind.class, EdgeKind.MATERIAL_FLOW);
                edges.add(new FlowEdge(from, to, rk, flow, kind));
            }
        }
        GraphSummary summary;
        if (hasNonNull(root, "summary") && root.get("summary").isJsonObject()) {
            JsonObject sObj = root.getAsJsonObject("summary");
            List<MachineRequirement> machines = new ArrayList<>();
            if (hasNonNull(sObj, "requiredMachines") && sObj.get("requiredMachines").isJsonArray()) {
                for (JsonElement mel : sObj.getAsJsonArray("requiredMachines")) {
                    if (mel == null || !mel.isJsonObject()) {
                        continue;
                    }
                    JsonObject mObj = mel.getAsJsonObject();
                    String catId = hasNonNull(mObj, "categoryId") ? mObj.get("categoryId").getAsString() : "";
                    String machName = hasNonNull(mObj, "machineDisplayName")
                            ? mObj.get("machineDisplayName").getAsString() : catId;
                    String tierId = hasNonNull(mObj, "tierId") ? mObj.get("tierId").getAsString() : MachineTier.NORMAL.id();
                    MachineTier tier = new MachineTier(tierId, tierId, 1, BigRational.ONE, BigRational.ONE);
                    BigRational exact = parseRational(mObj, "exactMachines");
                    BigInteger ceil = hasNonNull(mObj, "ceilingMachines")
                            ? new BigInteger(mObj.get("ceilingMachines").getAsString()) : BigInteger.ZERO;
                    BigRational fe = parseRational(mObj, "activeFePerTick");
                    machines.add(new MachineRequirement(catId, machName, tier, Map.of(), exact, ceil, fe));
                }
            }
            summary = new GraphSummary(
                    decodeResourceMap(sObj, "netRawMaterials", optionalIndex),
                    decodeResourceMap(sObj, "consumedStock", optionalIndex),
                    decodeResourceMap(sObj, "catalystsRequired", optionalIndex),
                    decodeResourceMap(sObj, "surplusByproducts", optionalIndex),
                    decodeResourceMap(sObj, "recycledLoopFlows", optionalIndex),
                    machines,
                    parseRational(sObj, "totalFe"),
                    parseRational(sObj, "peakFePerTick"),
                    parseRational(sObj, "criticalPathTicks"),
                    parseRational(sObj, "totalWorkTicks"),
                    hasNonNull(sObj, "unknownProcessNodeCount") ? sObj.get("unknownProcessNodeCount").getAsInt() : 0,
                    List.of("Viewing imported snapshot (some recipes are missing in this environment).")
            );
        } else {
            summary = new GraphSummary(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of(),
                    BigRational.ZERO, BigRational.ZERO, BigRational.ZERO, BigRational.ZERO, 0,
                    List.of("Viewing imported snapshot."));
        }
        return new FlowGraph(config, rootNodeId, nodes, edges, summary);
    }

    private static Map<ResourceKey, BigRational> decodeResourceMap(JsonObject parent, String field,
                                                                   RecipeGraphIndex optionalIndex) {
        if (!hasNonNull(parent, field) || !parent.get(field).isJsonObject()) {
            return Map.of();
        }
        Map<ResourceKey, BigRational> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : parent.getAsJsonObject(field).entrySet()) {
            if (e.getValue() != null && !e.getValue().isJsonNull()) {
                ResourceKey k = resolveKey(e.getKey(), e.getKey(), optionalIndex);
                out.put(k, BigRational.parse(e.getValue().getAsString()));
            }
        }
        return out;
    }

    private static BigRational parseRational(JsonObject obj, String field) {
        return hasNonNull(obj, field) ? BigRational.parse(obj.get(field).getAsString()) : BigRational.ZERO;
    }

    private static <E extends Enum<E>> E parseEnum(JsonObject obj, String field, Class<E> type, E fallback) {
        if (!hasNonNull(obj, field)) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, obj.get(field).getAsString());
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static boolean hasNonNull(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull();
    }

    private static ResourceKey resolveKey(String canonicalId, String displayName, RecipeGraphIndex optionalIndex) {
        if (optionalIndex != null) {
            Optional<ResourceKey> exact = optionalIndex.findResourceByCanonicalId(canonicalId);
            if (exact.isPresent()) {
                return exact.get();
            }
            // Cross-version Mekanism chemical normalization (1.20.1 mek_gas/infuse/pigment/slurry <-> 1.21.1 mek_chemical)
            ResourceKey parsed = ResourceKey.parseCanonical(canonicalId, displayName);
            if (parsed.kind() == ResourceKind.CHEMICAL) {
                for (ResourceKind legacy : List.of(
                        ResourceKind.GAS, ResourceKind.INFUSE_TYPE, ResourceKind.PIGMENT, ResourceKind.SLURRY)) {
                    Optional<ResourceKey> alt = optionalIndex.findResourceByCanonicalId(
                            legacy.prefix() + ":" + parsed.id());
                    if (alt.isPresent()) {
                        return alt.get();
                    }
                }
            } else if (parsed.kind() == ResourceKind.GAS || parsed.kind() == ResourceKind.INFUSE_TYPE
                    || parsed.kind() == ResourceKind.PIGMENT || parsed.kind() == ResourceKind.SLURRY) {
                Optional<ResourceKey> unified = optionalIndex.findResourceByCanonicalId(
                        ResourceKind.CHEMICAL.prefix() + ":" + parsed.id());
                if (unified.isPresent()) {
                    return unified.get();
                }
            }
            return parsed;
        }
        return ResourceKey.parseCanonical(canonicalId, displayName);
    }

    private static JsonObject encodeResourceMap(Map<ResourceKey, BigRational> map) {
        JsonObject obj = new JsonObject();
        for (Map.Entry<ResourceKey, BigRational> e : map.entrySet()) {
            obj.addProperty(e.getKey().canonicalId(), e.getValue().toExactString());
        }
        return obj;
    }

    public record ImportedChart(
            int schemaVersion,
            ChartConfig config,
            LayoutDirection layoutDirection,
            List<String> missingRecipeIds,
            int snapshotNodeCount,
            FlowGraph snapshotGraph
    ) {
        public ImportedChart(int schemaVersion, ChartConfig config, LayoutDirection layoutDirection,
                             List<String> missingRecipeIds, int snapshotNodeCount) {
            this(schemaVersion, config, layoutDirection, missingRecipeIds, snapshotNodeCount, null);
        }

        public boolean requiresSnapshotFallback() {
            return !missingRecipeIds.isEmpty();
        }
    }
}
