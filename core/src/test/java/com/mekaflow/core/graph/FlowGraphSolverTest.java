package com.mekaflow.core.graph;

import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.index.RecipeTierPolicy;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.LayoutDirection;
import com.mekaflow.core.layout.SugiyamaLayoutEngine;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.OperationTiming;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessMetrics;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.UpgradeFormulas;
import com.mekaflow.core.model.UpgradeType;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlowGraphSolverTest {

    private static final MachineTier AME_ASTRAL_128 = new MachineTier(
            "ame:astral_128", "Astral Factory (128x)", 128, BigRational.of(16), BigRational.of(4)
    );

    private static ProcessSpec mekanismSpec(long baseTicks, long baseFePerTick, boolean supportsGasUpgrade) {
        return new ProcessSpec(
                BigRational.of(baseTicks),
                BigRational.of(baseFePerTick),
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL, MachineTier.MEK_BASIC, MachineTier.MEK_ULTIMATE, AME_ASTRAL_128),
                List.of(UpgradeType.MEKANISM_SPEED, UpgradeType.MEKANISM_ENERGY, UpgradeType.MEKANISM_GAS,
                        UpgradeType.AME_STACK, UpgradeType.AME_HYPER_SPEED),
                "mekanism_exp",
                UpgradeFormulas.exponentialMekanism(10.0d, 8, 8, 8, supportsGasUpgrade, true, true,
                        OperationTiming.FRACTIONAL),
                AccuracyLevel.CONFIG_DERIVED
        );
    }

    @Test
    void mekanismGasUpgradeMatchesPrimarySourceFormula() {
        ProcessSpec injection = mekanismSpec(200, 160, true);

        // Speed=8, Gas=0 -> 10^((8-0)/8) = 10x secondary gas consumption!
        ProcessMetrics speedOnly = injection.evaluate(Map.of(UpgradeType.MEKANISM_SPEED.id(), 8), MachineTier.NORMAL);
        assertEquals(BigRational.of(10), speedOnly.secondaryInputMultiplier());

        // Speed=8, Gas=8 -> 10^((8-8)/8) = 1x
        ProcessMetrics speedAndGas = injection.evaluate(
                Map.of(UpgradeType.MEKANISM_SPEED.id(), 8, UpgradeType.MEKANISM_GAS.id(), 8), MachineTier.NORMAL);
        assertEquals(BigRational.ONE, speedAndGas.secondaryInputMultiplier());

        // Speed=0, Gas=8 -> 10^((0-8)/8) = 0.1x
        ProcessMetrics gasOnly = injection.evaluate(Map.of(UpgradeType.MEKANISM_GAS.id(), 8), MachineTier.NORMAL);
        assertEquals(BigRational.of(1, 10), gasOnly.secondaryInputMultiplier());

        // Non-gas-upgrade machine ignores gas multiplier (always 1x)
        ProcessSpec infuser = mekanismSpec(200, 20, false);
        assertEquals(BigRational.ONE,
                infuser.evaluate(Map.of(UpgradeType.MEKANISM_SPEED.id(), 8), MachineTier.NORMAL).secondaryInputMultiplier());
    }

    @Test
    void ae2InscriberAndAssemblerMatchPrimarySourceLookupTables() {
        ProcessSpec inscriber = new ProcessSpec(
                BigRational.of(116), BigRational.of(40), MachineTier.NORMAL,
                List.of(MachineTier.NORMAL), List.of(UpgradeType.AE2_ACCELERATION),
                "ae2_inscriber", UpgradeFormulas.ae2Inscriber(2.0d), AccuracyLevel.EXACT
        );
        assertEquals(BigRational.of(116), inscriber.evaluate(Map.of(), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(83), inscriber.evaluate(Map.of(UpgradeType.AE2_ACCELERATION.id(), 1), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(56), inscriber.evaluate(Map.of(UpgradeType.AE2_ACCELERATION.id(), 2), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(36), inscriber.evaluate(Map.of(UpgradeType.AE2_ACCELERATION.id(), 3), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(20), inscriber.evaluate(Map.of(UpgradeType.AE2_ACCELERATION.id(), 4), MachineTier.NORMAL).ticksPerBatch());

        ProcessSpec assembler = new ProcessSpec(
                BigRational.of(10), BigRational.of(20), MachineTier.NORMAL,
                List.of(MachineTier.NORMAL), List.of(UpgradeType.AE2_ACCELERATION_5),
                "ae2_assembler", UpgradeFormulas.ae2MolecularAssembler(2.0d), AccuracyLevel.EXACT
        );
        assertEquals(BigRational.of(10), assembler.evaluate(Map.of(), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(8), assembler.evaluate(Map.of(UpgradeType.AE2_ACCELERATION_5.id(), 1), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(6), assembler.evaluate(Map.of(UpgradeType.AE2_ACCELERATION_5.id(), 2), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(5), assembler.evaluate(Map.of(UpgradeType.AE2_ACCELERATION_5.id(), 3), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(4), assembler.evaluate(Map.of(UpgradeType.AE2_ACCELERATION_5.id(), 4), MachineTier.NORMAL).ticksPerBatch());
        assertEquals(BigRational.of(2), assembler.evaluate(Map.of(UpgradeType.AE2_ACCELERATION_5.id(), 5), MachineTier.NORMAL).ticksPerBatch());
    }

    @Test
    void meStockDiffPrunesIntermediateBranchWithoutDoubleCounting() {
        ResourceKey iron = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey redstone = ResourceKey.item("minecraft:redstone", "Redstone");
        ResourceKey osmium = ResourceKey.item("mekanism:ingot_osmium", "Osmium Ingot");
        ResourceKey alloy = ResourceKey.item("mekanism:alloy_infused", "Infused Alloy");
        ResourceKey basicCircuit = ResourceKey.item("mekanism:basic_control_circuit", "Basic Circuit");
        ResourceKey advCircuit = ResourceKey.item("mekanism:advanced_control_circuit", "Advanced Circuit");
        ResourceKey eliteCircuit = ResourceKey.item("mekanism:elite_control_circuit", "Elite Circuit");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("r:alloy", "mekanism:infuser", "Metallurgic Infuser", null,
                        List.of(IngredientSlot.of(iron, 1), IngredientSlot.of(redstone, 1)),
                        List.of(OutputSlot.of(alloy, 1)), mekanismSpec(200, 20, false), "mekanism", 10))
                .addRecipe(new NormalizedRecipe("r:basic", "mekanism:infuser", "Metallurgic Infuser", null,
                        List.of(IngredientSlot.of(osmium, 1), IngredientSlot.of(redstone, 2)),
                        List.of(OutputSlot.of(basicCircuit, 1)), mekanismSpec(200, 20, false), "mekanism", 10))
                .addRecipe(new NormalizedRecipe("r:adv", "minecraft:crafting", "Crafting", null,
                        List.of(IngredientSlot.of(basicCircuit, 1), IngredientSlot.of(alloy, 2)),
                        List.of(OutputSlot.of(advCircuit, 1)), ProcessSpec.instant(), "jei", 10))
                .addRecipe(new NormalizedRecipe("r:elite", "minecraft:crafting", "Crafting", null,
                        List.of(IngredientSlot.of(advCircuit, 2), IngredientSlot.of(alloy, 2)),
                        List.of(OutputSlot.of(eliteCircuit, 1)), ProcessSpec.instant(), "jei", 10))
                .build();

        FlowGraphSolver solver = new FlowGraphSolver(index);

        FlowGraph baseline = solver.solve(ChartConfig.builder(eliteCircuit).targetQuantity(1).build());
        assertEquals(BigRational.of(6), baseline.summary().netRawMaterials().get(iron));
        assertEquals(BigRational.of(2), baseline.summary().netRawMaterials().get(osmium));
        assertEquals(BigRational.of(10), baseline.summary().netRawMaterials().get(redstone));
        assertEquals(BigRational.of(32000), baseline.summary().totalFe());

        Map<ResourceKey, BigRational> meStock = Map.of(
                advCircuit, BigRational.of(2),
                alloy, BigRational.of(1)
        );
        FlowGraph withStock = solver.solve(
                ChartConfig.builder(eliteCircuit).targetQuantity(1).stockDiffEnabled(true).build(),
                meStock
        );

        assertEquals(NodeKind.STOCK_SATISFIED, withStock.nodes().get(advCircuit.canonicalId()).kind());
        assertFalse(withStock.summary().netRawMaterials().containsKey(osmium));
        assertEquals(BigRational.of(1), withStock.summary().netRawMaterials().get(iron));
        assertEquals(BigRational.of(1), withStock.summary().netRawMaterials().get(redstone));
        assertEquals(BigRational.of(4000), withStock.summary().totalFe());
        assertEquals(BigRational.of(2), withStock.summary().consumedStock().get(advCircuit));
        assertEquals(BigRational.of(1), withStock.summary().consumedStock().get(alloy));
    }

    @Test
    void productiveByproductRecyclingReducesNetExternalInputsAndTracksLoopFlow() {
        ResourceKey rawOre = ResourceKey.item("mekanism:raw_osmium", "Raw Osmium");
        ResourceKey hcl = ResourceKey.gas("mekanism:hydrogen_chloride", "HCl");
        ResourceKey chlorine = ResourceKey.gas("mekanism:chlorine", "Chlorine");
        ResourceKey hydrogen = ResourceKey.gas("mekanism:hydrogen", "Hydrogen");
        ResourceKey slurry = ResourceKey.chemical("mekanism:dirty_osmium", "Dirty Osmium Slurry");
        ResourceKey cleanOre = ResourceKey.item("mekanism:crystal_osmium", "Osmium Crystal");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("r:hcl", "mekanism:infusing_chem", "Chemical Infuser", null,
                        List.of(IngredientSlot.of(chlorine, 100), IngredientSlot.of(hydrogen, 100)),
                        List.of(OutputSlot.of(hcl, 100)), mekanismSpec(1, 50, false), "mekanism", 10))
                .addRecipe(new NormalizedRecipe("r:dissolve", "mekanism:dissolution", "Dissolution Chamber", null,
                        List.of(IngredientSlot.of(rawOre, 1), IngredientSlot.of(hcl, 1000)),
                        List.of(OutputSlot.of(slurry, 1000)), mekanismSpec(100, 100, false), "mekanism", 10))
                .addRecipe(new NormalizedRecipe("r:refine", "mekanism:crystallizing", "Refining Stage", null,
                        List.of(IngredientSlot.of(slurry, 1000)),
                        List.of(OutputSlot.of(cleanOre, 5), OutputSlot.of(hcl, 800)),
                        mekanismSpec(100, 100, false), "mekanism", 10))
                .build();

        FlowGraphSolver solver = new FlowGraphSolver(index);
        FlowGraph graph = solver.solve(ChartConfig.builder(cleanOre).targetQuantity(5).offsetByproducts(true).build());

        assertEquals(BigRational.of(200), graph.summary().netRawMaterials().get(chlorine));
        assertEquals(BigRational.of(200), graph.summary().netRawMaterials().get(hydrogen));
        assertEquals(BigRational.of(800), graph.summary().recycledLoopFlows().get(hcl));
        assertFalse(graph.summary().surplusByproducts().containsKey(hcl));
        assertTrue(graph.edges().stream().anyMatch(e -> e.kind() == EdgeKind.BYPRODUCT_REUSE));
    }

    @Test
    void ae2CatalystIsNeverMultipliedIntoRawMaterials() {
        ResourceKey silicon = ResourceKey.item("ae2:silicon", "Silicon");
        ResourceKey press = ResourceKey.item("ae2:silicon_press", "Inscriber Silicon Press");
        ResourceKey printed = ResourceKey.item("ae2:printed_silicon", "Printed Silicon");

        ProcessSpec inscriber = new ProcessSpec(
                BigRational.of(116),
                BigRational.of(40),
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(UpgradeType.AE2_ACCELERATION),
                "ae2_inscriber",
                UpgradeFormulas.ae2Inscriber(2.0d),
                AccuracyLevel.EXACT
        );

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("ae2:inscriber_silicon", "ae2:inscriber", "Inscriber", null,
                        List.of(IngredientSlot.of(silicon, 1), IngredientSlot.catalystOf(press)),
                        List.of(OutputSlot.of(printed, 1)), inscriber, "ae2", 10))
                .build();

        FlowGraph graph = new FlowGraphSolver(index).solve(
                ChartConfig.builder(printed)
                        .targetQuantity(64)
                        .globalUpgrade(UpgradeType.AE2_ACCELERATION.id(), 4)
                        .build()
        );

        assertEquals(BigRational.of(64), graph.summary().netRawMaterials().get(silicon));
        assertFalse(graph.summary().netRawMaterials().containsKey(press));
        assertEquals(BigRational.ONE, graph.summary().catalystsRequired().get(press));
        // 4 accel cards -> 20 ticks per op (16 smash + 4 active) -> 64 ops = 1280 ticks
        assertEquals(BigRational.of(1280), graph.summary().criticalPathTicks());
    }

    @Test
    void throughputModeCalculatesExactAndCeilingMachineCountsWithAmeUpgrades() {
        ResourceKey raw = ResourceKey.item("minecraft:iron_ingot", "Iron");
        ResourceKey out = ResourceKey.item("ame:astral_alloy", "Astral Alloy");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("ame:make_alloy", "ame:astral_infuser", "Astral Infuser", null,
                        List.of(IngredientSlot.of(raw, 1)),
                        List.of(OutputSlot.of(out, 1)), mekanismSpec(200, 100, false), "astral_mekanism", 10))
                .build();

        FlowGraph ult = new FlowGraphSolver(index).solve(ChartConfig.builder(out)
                .targetQuantity(1000)
                .calculationMode(CalculationMode.THROUGHPUT_PER_SECOND)
                .globalTierPreset(MachineTier.MEK_ULTIMATE.id())
                .globalUpgrade(UpgradeType.MEKANISM_SPEED.id(), 8)
                .globalUpgrade(UpgradeType.MEKANISM_ENERGY.id(), 8)
                .build());
        assertEquals(BigInteger.valueOf(112), ult.rootNode().machinesCeiling());

        FlowGraph astral = new FlowGraphSolver(index).solve(ChartConfig.builder(out)
                .targetQuantity(1000)
                .calculationMode(CalculationMode.THROUGHPUT_PER_SECOND)
                .globalTierPreset(AME_ASTRAL_128.id())
                .globalUpgrade(UpgradeType.MEKANISM_SPEED.id(), 8)
                .globalUpgrade(UpgradeType.MEKANISM_ENERGY.id(), 8)
                .globalUpgrade(UpgradeType.AME_STACK.id(), 4)
                .build());
        assertEquals(BigInteger.ONE, astral.rootNode().machinesCeiling());
    }

    @Test
    void handlesLargeAmeScaleGraphAndSugiyamaLayoutFast() {
        RecipeGraphIndex.Builder idx = RecipeGraphIndex.builder();
        int tiers = 20;
        int width = 8;
        for (int t = 1; t <= tiers; t++) {
            for (int w = 0; w < width; w++) {
                ResourceKey out = ResourceKey.item("ame:tier" + t + "_part" + w, "T" + t + " Part " + w);
                ResourceKey inA = ResourceKey.item("ame:tier" + (t - 1) + "_part" + w, "T" + (t - 1) + " Part " + w);
                ResourceKey inB = ResourceKey.item("ame:tier" + (t - 1) + "_part" + ((w + 1) % width),
                        "T" + (t - 1) + " Part " + ((w + 1) % width));
                idx.addRecipe(new NormalizedRecipe(
                        "ame:r_" + t + "_" + w,
                        "ame:assembler",
                        "Astral Assembler",
                        null,
                        List.of(IngredientSlot.of(inA, 2), IngredientSlot.of(inB, 1)),
                        List.of(OutputSlot.of(out, 1)),
                        mekanismSpec(40, 250, false),
                        "astral_mekanism",
                        10
                ));
            }
        }
        ResourceKey finalTarget = ResourceKey.item("ame:tier20_part0", "Astral Core");
        FlowGraphSolver solver = new FlowGraphSolver(idx.build());
        FlowGraph graph = solver.solve(ChartConfig.builder(finalTarget)
                .targetQuantity(1)
                .maxDepth(25)
                .graphMode(GraphMode.DAG_MERGED)
                .build());

        assertTrue(graph.nodes().size() > 100);
        assertTrue(graph.summary().totalFe().isPositive());

        ChartLayout layout = new SugiyamaLayoutEngine().layout(graph, LayoutDirection.LEFT_TO_RIGHT);
        assertEquals(graph.nodes().size(), layout.nodes().size());
        assertNotNull(layout.nodes().get(graph.rootNodeId()));
        assertTrue(layout.totalWidth() > 1000.0d);
    }

    @Test
    void upgradeTypesHaveDistinctIdsAndSubTickMekanismFePerOpIsContinuous() {
        assertFalse(UpgradeType.AE2_ACCELERATION.id().equals(UpgradeType.AE2_ACCELERATION_5.id()));
        ProcessSpec fast = mekanismSpec(5, 50, false);
        ProcessMetrics base = fast.evaluate(Map.of(), MachineTier.NORMAL);
        ProcessMetrics maxUp = fast.evaluate(
                Map.of(UpgradeType.MEKANISM_SPEED.id(), 8, UpgradeType.MEKANISM_ENERGY.id(), 8),
                MachineTier.NORMAL
        );
        assertEquals(base.fePerOperation(), maxUp.fePerOperation());
        assertEquals(BigRational.of(500), maxUp.fePerTick());
    }

    @Test
    void selfCoupledByproductRecyclingConvergesWithMassBalance() {
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey y = ResourceKey.item("test:y", "Y");
        ResourceKey x = ResourceKey.item("test:x", "X");
        ResourceKey root = ResourceKey.item("test:root", "Root");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("r:root", "test:m", "M", null,
                        List.of(IngredientSlot.of(x, 10)),
                        List.of(OutputSlot.of(root, 1)),
                        ProcessSpec.simple(BigRational.of(10), BigRational.of(10), AccuracyLevel.EXACT), "test", 10))
                .addRecipe(new NormalizedRecipe("r:x", "test:m", "M", null,
                        List.of(IngredientSlot.of(y, 10)),
                        List.of(OutputSlot.of(x, 10)),
                        ProcessSpec.simple(BigRational.of(10), BigRational.of(10), AccuracyLevel.EXACT), "test", 10))
                .addRecipe(new NormalizedRecipe("r:y", "test:m", "M", null,
                        List.of(IngredientSlot.of(raw, 10)),
                        List.of(OutputSlot.of(y, 10), OutputSlot.of(x, 10)),
                        ProcessSpec.simple(BigRational.of(10), BigRational.of(10), AccuracyLevel.EXACT), "test", 10))
                .build();

        // Steady rates may run half a craft: 5 X crafted from 5 Y, which yields 5 X as byproduct -> 10 X total
        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(root).targetQuantity(1)
                .offsetByproducts(true).calculationMode(CalculationMode.THROUGHPUT_PER_SECOND).build());
        assertEquals(BigRational.of(5), graph.summary().netRawMaterials().get(raw));
        assertEquals(BigRational.of(5), graph.summary().recycledLoopFlows().get(x));
        assertFalse(graph.summary().surplusByproducts().containsKey(x));

        // A batch runs whole crafts: one Y craft (10 raw) is the least, and whole amounts are reused
        FlowGraph batch = new FlowGraphSolver(index).solve(
                ChartConfig.builder(root).targetQuantity(1).offsetByproducts(true).build()
        );
        assertEquals(BigRational.of(10), batch.summary().netRawMaterials().get(raw));
        BigRational reused = batch.summary().recycledLoopFlows().get(x);
        assertEquals(BigRational.of(reused.floor()), reused);
        BigRational producedX = BigRational.ZERO;
        for (FlowNode node : batch.nodes().values()) {
            assertEquals(BigRational.of(node.craftCount().ceil()), node.craftCount(), node.nodeId());
            if (node.recipe() != null) {
                producedX = producedX.add(node.craftCount().multiply(node.recipe().expectedOutputOf(x)));
            }
        }
        // Mass balance: what X is made covers the 10 consumed plus the listed surplus
        assertEquals(producedX, BigRational.of(10).add(batch.summary().surplusByproducts().get(x)));
    }

    @Test
    void batchRoundsCraftsUpAndListsTheRemainder() {
        ResourceKey target = ResourceKey.item("test:target", "Target");
        ResourceKey mix = ResourceKey.item("test:mix", "Mix");
        ResourceKey bucket = ResourceKey.item("minecraft:bucket", "Bucket");
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey rare = ResourceKey.item("test:rare", "Rare");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(craft("r:target", null, List.of(IngredientSlot.of(mix, 3), IngredientSlot.of(rare, 1)),
                        List.of(OutputSlot.of(target, 1)), 10))
                .addRecipe(craft("r:mix", null, List.of(IngredientSlot.of(bucket, 1), IngredientSlot.of(raw, 1)),
                        List.of(OutputSlot.of(mix, 4)), 10))
                .addRecipe(new NormalizedRecipe("r:rare", "test:m", "M", null, List.of(IngredientSlot.of(raw, 1)),
                        List.of(OutputSlot.withChance(rare, BigRational.ONE, BigRational.of(1, 4))),
                        ProcessSpec.simple(BigRational.of(200), BigRational.of(20), AccuracyLevel.EXACT), "test", 10))
                .build();
        FlowGraphSolver solver = new FlowGraphSolver(index);

        FlowGraph batch = solver.solve(ChartConfig.builder(target).targetQuantity(1).build());
        assertEquals(BigRational.ONE, batch.nodes().get(mix.canonicalId()).craftCount());
        assertEquals(BigRational.ONE, batch.summary().netRawMaterials().get(bucket));
        // 1 raw for the one Mix craft + 4 expected Rare crafts
        assertEquals(BigRational.of(5), batch.summary().netRawMaterials().get(raw));
        assertEquals(BigRational.ONE, batch.summary().surplusByproducts().get(mix));

        FlowGraph rate = solver.solve(ChartConfig.builder(target).targetQuantity(1)
                .calculationMode(CalculationMode.THROUGHPUT_PER_SECOND).build());
        assertEquals(BigRational.of(3, 4), rate.nodes().get(mix.canonicalId()).craftCount());
        assertEquals(BigRational.of(3, 4), rate.summary().netRawMaterials().get(bucket));
        assertFalse(rate.summary().surplusByproducts().containsKey(mix));
    }

    @Test
    void treeExpandedMergesDuplicateIngredientSlotsWithoutQuadraticBlowup() {
        ResourceKey iron = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey chestplate = ResourceKey.item("minecraft:iron_chestplate", "Iron Chestplate");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("r:chest", "minecraft:crafting", "Crafting", null,
                        List.of(
                                IngredientSlot.of(iron, 1), IngredientSlot.of(iron, 1),
                                IngredientSlot.of(iron, 1), IngredientSlot.of(iron, 1),
                                IngredientSlot.of(iron, 1), IngredientSlot.of(iron, 1),
                                IngredientSlot.of(iron, 1), IngredientSlot.of(iron, 1)
                        ),
                        List.of(OutputSlot.of(chestplate, 1)),
                        ProcessSpec.instant(), "jei", 10))
                .build();

        FlowGraph graph = new FlowGraphSolver(index).solve(
                ChartConfig.builder(chestplate).targetQuantity(1).graphMode(GraphMode.TREE_EXPANDED).build()
        );
        assertEquals(BigRational.of(8), graph.summary().netRawMaterials().get(iron));
    }

    @Test
    void catalystDoesNotConsumeStockAndThroughputInscriberUsesFePerOperation() {
        ResourceKey silicon = ResourceKey.item("ae2:silicon", "Silicon");
        ResourceKey press = ResourceKey.item("ae2:silicon_press", "Press");
        ResourceKey printed = ResourceKey.item("ae2:printed_silicon", "Printed Silicon");

        ProcessSpec inscriber = new ProcessSpec(
                BigRational.of(116), BigRational.of(40), MachineTier.NORMAL,
                List.of(MachineTier.NORMAL), List.of(UpgradeType.AE2_ACCELERATION),
                "ae2:inscriber", UpgradeFormulas.ae2Inscriber(2.0d), AccuracyLevel.EXACT
        );
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("ae2:inscriber_silicon", "ae2:inscriber", "Inscriber", null,
                        List.of(IngredientSlot.of(silicon, 1), IngredientSlot.catalystOf(press)),
                        List.of(OutputSlot.of(printed, 1)), inscriber, "ae2", 10))
                .build();

        // Batch with press in ME stock: press must NOT be consumed from stock
        FlowGraph batch = new FlowGraphSolver(index).solve(
                ChartConfig.builder(printed).targetQuantity(4).stockDiffEnabled(true).build(),
                Map.of(press, BigRational.of(5))
        );
        assertFalse(batch.summary().consumedStock().containsKey(press));
        assertEquals(BigRational.ONE, batch.summary().catalystsRequired().get(press));

        // Throughput (1 craft/sec, 4 cards): 4 active ticks * 1000 FE/t = 4000 FE per craft, not 20000 FE
        FlowGraph tput = new FlowGraphSolver(index).solve(
                ChartConfig.builder(printed)
                        .targetQuantity(1)
                        .calculationMode(CalculationMode.THROUGHPUT_PER_SECOND)
                        .globalUpgrade(UpgradeType.AE2_ACCELERATION.id(), 4)
                        .build()
        );
        assertEquals(BigRational.of(4000), tput.summary().totalFe());
    }

    private static NormalizedRecipe craft(String id, ResourceKey machine, List<IngredientSlot> inputs,
                                          List<OutputSlot> outputs, int priority) {
        return new NormalizedRecipe(id, "minecraft:crafting", "Crafting", machine, inputs, outputs,
                ProcessSpec.instant(), "jei", priority);
    }

    private static boolean hasFeedback(FlowGraph graph) {
        return graph.edges().stream().anyMatch(e -> e.kind() == EdgeKind.FEEDBACK_CYCLE);
    }

    private static FlowNode nodeOf(FlowGraph graph, ResourceKey resource) {
        return graph.nodes().values().stream()
                .filter(n -> n.primaryResource().equals(resource))
                .findFirst().orElseThrow();
    }

    @Test
    void mutualCableConversionChartsIronAndRedstoneInsteadOfALoop() {
        ResourceKey iron = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey redstone = ResourceKey.item("minecraft:redstone", "Redstone");
        ResourceKey absolute = ResourceKey.item("mekanism_extras:absolute_universal_cable", "Absolute Cable");
        ResourceKey overclocked = ResourceKey.item("evolvedmekanism:overclocked_universal_cable", "Overclocked Cable");
        for (String namespace : List.of("aaa", "zzz")) {
            RecipeGraphIndex index = RecipeGraphIndex.builder()
                    .addRecipe(craft("mekanism_extras:absolute_universal_cable", null,
                            List.of(IngredientSlot.of(iron, 8), IngredientSlot.of(redstone, 1)),
                            List.of(OutputSlot.of(absolute, 8)), 10))
                    .addRecipe(craft(namespace + ":cable_convert/overclocked_to_absolute", null,
                            List.of(IngredientSlot.of(overclocked, 1)), List.of(OutputSlot.of(absolute, 1)), 10))
                    .addRecipe(craft(namespace + ":cable_convert/absolute_to_overclocked", null,
                            List.of(IngredientSlot.of(absolute, 1)), List.of(OutputSlot.of(overclocked, 1)), 10))
                    .build();
            FlowGraphSolver solver = new FlowGraphSolver(index);

            for (ResourceKey root : List.of(absolute, overclocked)) {
                FlowGraph graph = solver.solve(ChartConfig.builder(root).targetQuantity(8).build());
                assertFalse(hasFeedback(graph), namespace + " / " + root.id());
                assertEquals(BigRational.of(8), graph.summary().netRawMaterials().get(iron));
                assertEquals(BigRational.ONE, graph.summary().netRawMaterials().get(redstone));
                assertEquals("mekanism_extras:absolute_universal_cable", nodeOf(graph, absolute).recipe().recipeId());
            }
        }
    }

    @Test
    void ingotBlockOnlyLoopBecomesRawMaterialWithWarning() {
        ResourceKey ingot = ResourceKey.item("test:ingot", "Test Ingot");
        ResourceKey block = ResourceKey.item("test:block", "Test Block");
        ResourceKey stick = ResourceKey.item("minecraft:stick", "Stick");
        ResourceKey tool = ResourceKey.item("test:tool", "Tool");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(craft("test:unpack", null, List.of(IngredientSlot.of(block, 1)),
                        List.of(OutputSlot.of(ingot, 9)), 10))
                .addRecipe(craft("test:pack", null, List.of(IngredientSlot.of(ingot, 9)),
                        List.of(OutputSlot.of(block, 1)), 10))
                .addRecipe(craft("test:tool", null, List.of(IngredientSlot.of(ingot, 2), IngredientSlot.of(stick, 1)),
                        List.of(OutputSlot.of(tool, 1)), 10))
                .build();

        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(tool).targetQuantity(1).build());
        assertFalse(hasFeedback(graph));
        assertEquals(NodeKind.RAW_MATERIAL, nodeOf(graph, ingot).kind());
        assertTrue(graph.nodes().values().stream().noneMatch(n -> n.primaryResource().equals(block)));
        assertEquals(BigRational.of(2), graph.summary().netRawMaterials().get(ingot));
        assertTrue(graph.summary().warnings().stream().anyMatch(w -> w.contains("Test Ingot")
                && w.contains("conversion loop")));
    }

    @Test
    void productiveLoopIsStillDrawnAsFeedbackCycle() {
        ResourceKey target = ResourceKey.item("test:target", "Target");
        ResourceKey seed = ResourceKey.item("test:seed", "Seed");
        ResourceKey water = ResourceKey.fluid("minecraft:water", "Water");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(craft("test:grow", null, List.of(IngredientSlot.of(seed, 1), IngredientSlot.of(water, 100)),
                        List.of(OutputSlot.of(target, 1)), 10))
                .addRecipe(craft("test:split", null, List.of(IngredientSlot.of(target, 1)),
                        List.of(OutputSlot.of(seed, 2)), 10))
                .build();

        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(target).targetQuantity(1).build());
        assertTrue(hasFeedback(graph));
        assertEquals(NodeKind.PRODUCTION, nodeOf(graph, target).kind());
        assertEquals(NodeKind.PRODUCTION, nodeOf(graph, seed).kind());
        assertTrue(graph.summary().warnings().stream().noneMatch(w -> w.contains("conversion loop")));
    }

    @Test
    void tierPolicyInChartConfigSwitchesBetweenStandardAndShortcutRecipes() {
        ResourceKey iron = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey ore = ResourceKey.item("test:raw_ore", "Raw Ore");
        ResourceKey dust = ResourceKey.item("test:dust", "Dust");
        ResourceKey target = ResourceKey.item("test:crystal", "Crystal");
        ResourceKey basicMachine = ResourceKey.item("test:basic_machine", "Basic Machine");
        ResourceKey astralMachine = ResourceKey.item("astral_mekanism:astral_machine", "Astral Machine");
        RecipeGraphIndex.Builder builder = RecipeGraphIndex.builder()
                .addRecipe(craft("test:basic_machine", null, List.of(IngredientSlot.of(iron, 4)),
                        List.of(OutputSlot.of(basicMachine, 1)), 10));
        ResourceKey previous = iron;
        for (int i = 1; i <= 4; i++) {
            ResourceKey part = ResourceKey.item("test:part" + i, "Part " + i);
            builder.addRecipe(craft("test:part" + i, null, List.of(IngredientSlot.of(previous, 1)),
                    List.of(OutputSlot.of(part, 1)), 10));
            previous = part;
        }
        RecipeGraphIndex index = builder
                .addRecipe(craft("test:astral_machine", null, List.of(IngredientSlot.of(previous, 1)),
                        List.of(OutputSlot.of(astralMachine, 1)), 10))
                .addRecipe(craft("test:dust", basicMachine, List.of(IngredientSlot.of(ore, 1)),
                        List.of(OutputSlot.of(dust, 2)), 10))
                .addRecipe(craft("test:crystal_standard", basicMachine, List.of(IngredientSlot.of(dust, 1)),
                        List.of(OutputSlot.of(target, 1)), 10))
                .addRecipe(craft("test:crystal_astral", astralMachine, List.of(IngredientSlot.of(ore, 1)),
                        List.of(OutputSlot.of(target, 3)), 20))
                .build();
        FlowGraphSolver solver = new FlowGraphSolver(index);

        FlowGraph standard = solver.solve(ChartConfig.builder(target).targetQuantity(2).build());
        assertEquals(RecipeTierPolicy.STANDARD, standard.config().recipeTierPolicy());
        assertEquals("test:crystal_standard", standard.rootNode().recipe().recipeId());
        assertEquals(BigRational.ONE, standard.summary().netRawMaterials().get(ore));

        FlowGraph shortcut = solver.solve(ChartConfig.builder(target).targetQuantity(3)
                .recipeTierPolicy(RecipeTierPolicy.ALLOW_SHORTCUT).build());
        assertEquals("test:crystal_astral", shortcut.rootNode().recipe().recipeId());
        assertEquals(BigRational.ONE, shortcut.summary().netRawMaterials().get(ore));
    }

    @Test
    void depthTruncatedNodeExpandedLaterDoesNotZeroTheChart() {
        // root <- a <- b <- c <- d <- t (t truncated at maxDepth 5), t also needs b; root <- e <- t reaches t
        // again at depth 2, which expands it and would close the material cycle t -> d -> c -> b -> t.
        ResourceKey root = ResourceKey.item("test:root", "Root");
        ResourceKey a = ResourceKey.item("test:a", "A");
        ResourceKey b = ResourceKey.item("test:b", "B");
        ResourceKey c = ResourceKey.item("test:c", "C");
        ResourceKey d = ResourceKey.item("test:d", "D");
        ResourceKey t = ResourceKey.item("test:t", "T");
        ResourceKey e = ResourceKey.item("test:e", "E");
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(craft("r:root", null, List.of(IngredientSlot.of(a, 1), IngredientSlot.of(e, 1)),
                        List.of(OutputSlot.of(root, 1)), 10))
                .addRecipe(craft("r:a", null, List.of(IngredientSlot.of(b, 1)), List.of(OutputSlot.of(a, 1)), 10))
                .addRecipe(craft("r:b", null, List.of(IngredientSlot.of(c, 1)), List.of(OutputSlot.of(b, 1)), 10))
                .addRecipe(craft("r:c", null, List.of(IngredientSlot.of(d, 1)), List.of(OutputSlot.of(c, 1)), 10))
                .addRecipe(craft("r:d", null, List.of(IngredientSlot.of(t, 1)), List.of(OutputSlot.of(d, 1)), 10))
                .addRecipe(craft("r:t", null, List.of(IngredientSlot.of(raw, 1), IngredientSlot.of(b, 1)),
                        List.of(OutputSlot.of(t, 2)), 10))
                .addRecipe(craft("r:e", null, List.of(IngredientSlot.of(t, 1)), List.of(OutputSlot.of(e, 1)), 10))
                .build();
        FlowGraphSolver solver = new FlowGraphSolver(index);

        FlowGraph truncated = solver.solve(ChartConfig.builder(root).targetQuantity(1).maxDepth(5).build());
        FlowGraph full = solver.solve(ChartConfig.builder(root).targetQuantity(1).maxDepth(8).build());

        for (FlowGraph graph : List.of(truncated, full)) {
            for (ResourceKey key : List.of(a, b, c, d, e)) {
                assertEquals(BigRational.ONE, graph.nodes().get(key.canonicalId()).netRequired(), key.id());
            }
            assertEquals(BigRational.of(2), graph.nodes().get(t.canonicalId()).netRequired());
            assertEquals(BigRational.ONE, graph.summary().netRawMaterials().get(raw));
            assertTrue(graph.edges().stream().anyMatch(edge -> edge.kind() == EdgeKind.FEEDBACK_CYCLE
                    && edge.fromNodeId().equals(b.canonicalId()) && edge.toNodeId().equals(t.canonicalId())));
            assertFalse(graph.edges().stream().anyMatch(edge -> edge.kind() == EdgeKind.MATERIAL_FLOW
                    && edge.fromNodeId().equals(b.canonicalId()) && edge.toNodeId().equals(t.canonicalId())));
        }
        assertTrue(truncated.summary().warnings().stream().anyMatch(w -> w.contains("involving B")));
    }

    private static NormalizedRecipe atTable(String id, ResourceKey table, ResourceKey input, long inputCount,
                                            ResourceKey output, long outputCount) {
        return craft(id, table, List.of(IngredientSlot.of(input, inputCount)), List.of(OutputSlot.of(output, outputCount)), 10);
    }

    private static NormalizedRecipe crafting(String id, List<IngredientSlot> inputs, ResourceKey output, long count) {
        return new NormalizedRecipe(id, "minecraft:crafting", "Crafting", null, inputs,
                List.of(OutputSlot.of(output, count)), ProcessSpec.instant(), "jei", 10);
    }

    @Test
    void lossyOreLoopLeavesRedstoneRawInsteadOfAFreeFeedbackLoop() {
        ResourceKey cobblestone = ResourceKey.item("minecraft:cobblestone", "Cobblestone");
        ResourceKey stone = ResourceKey.item("minecraft:stone", "Stone");
        ResourceKey redstone = ResourceKey.item("minecraft:redstone", "Redstone");
        ResourceKey ore = ResourceKey.item("minecraft:redstone_ore", "Redstone Ore");
        ResourceKey osmium = ResourceKey.item("mekanism:ingot_osmium", "Osmium Ingot");
        ResourceKey circuit = ResourceKey.item("mekanism:basic_control_circuit", "Basic Control Circuit");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(crafting("mekanism:crushing/stone/to_cobblestone", List.of(IngredientSlot.of(stone, 1)), cobblestone, 1))
                .addRecipe(crafting("minecraft:stone", List.of(IngredientSlot.of(cobblestone, 1)), stone, 1))
                .addRecipe(crafting("mekanism:processing/redstone/to_ore",
                        List.of(IngredientSlot.of(redstone, 16), IngredientSlot.of(cobblestone, 1)), ore, 1))
                .addRecipe(crafting("mekanism:processing/redstone/from_ore", List.of(IngredientSlot.of(ore, 1)), redstone, 12))
                .addRecipe(crafting("mekanism:control_circuit/basic",
                        List.of(IngredientSlot.of(osmium, 1), IngredientSlot.of(redstone, 2)), circuit, 1))
                .build();

        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(circuit).targetQuantity(1).maxDepth(8).build());

        // Before: redstone came from an ore made of 16 redstone (a feedback edge), so no redstone was listed
        assertTrue(graph.edges().stream().noneMatch(e -> e.kind() == EdgeKind.FEEDBACK_CYCLE));
        assertEquals(BigRational.of(2), graph.summary().netRawMaterials().get(redstone));
        assertEquals(BigRational.ONE, graph.summary().netRawMaterials().get(osmium));
    }

    @Test
    void lossyLoopThroughAnAncestorLeavesTheInputRawInsteadOfAFeedbackLoop() {
        // The pack's shape: string's only standard producer squeezes #wool, whose preferred candidate is the white
        // wool being charted; enriching cobwebs is a far deeper machine (A1); black wool keeps string reachable
        ResourceKey log = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey table = ResourceKey.item("minecraft:crafting_table", "Crafting Table");
        ResourceKey enricher = ResourceKey.item("mekanism:enrichment_chamber", "Enrichment Chamber");
        ResourceKey cobweb = ResourceKey.item("minecraft:cobweb", "Cobweb");
        ResourceKey white = ResourceKey.item("minecraft:white_wool", "White Wool");
        ResourceKey black = ResourceKey.item("minecraft:black_wool", "Black Wool");
        ResourceKey string = ResourceKey.item("minecraft:string", "String");
        ResourceKey part1 = ResourceKey.item("test:part1", "Part 1");
        ResourceKey part2 = ResourceKey.item("test:part2", "Part 2");
        ResourceKey part3 = ResourceKey.item("test:part3", "Part 3");
        for (long stringPerWool : new long[] {2, 8}) {
            RecipeGraphIndex index = RecipeGraphIndex.builder()
                    .addRecipe(crafting("minecraft:crafting_table", List.of(IngredientSlot.of(log, 1)), table, 1))
                    .addRecipe(crafting("test:part1", List.of(IngredientSlot.of(log, 1)), part1, 1))
                    .addRecipe(crafting("test:part2", List.of(IngredientSlot.of(part1, 1)), part2, 1))
                    .addRecipe(crafting("test:part3", List.of(IngredientSlot.of(part2, 1)), part3, 1))
                    .addRecipe(crafting("mekanism:enrichment_chamber", List.of(IngredientSlot.of(part3, 1)), enricher, 1))
                    .addRecipe(crafting("test:black_wool", List.of(IngredientSlot.of(part3, 1)), black, 1))
                    .addRecipe(craft("minecraft:white_wool_from_string", table,
                            List.of(IngredientSlot.of(string, 4)), List.of(OutputSlot.of(white, 1)), 10))
                    .addRecipe(craft("integrateddynamics:squeezer/wool", table,
                            List.of(IngredientSlot.tag("minecraft:wool", List.of(white, black), BigRational.ONE)),
                            List.of(OutputSlot.of(string, stringPerWool)), 10))
                    .addRecipe(craft("mekanism:enriching/string", enricher,
                            List.of(IngredientSlot.of(cobweb, 1)), List.of(OutputSlot.of(string, 1)), 10))
                    .build();

            FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(white).targetQuantity(1).maxDepth(8).build());

            assertEquals("minecraft:white_wool_from_string", nodeOf(graph, white).recipe().recipeId());
            if (stringPerWool == 2) {
                // Before: string <- squeezer <- the white wool above (a feedback edge) and no raw material at all.
                // One wool squeezes to 2 string but takes 4: the loop only loses wool, so string is the raw material
                assertFalse(hasFeedback(graph));
                assertEquals(BigRational.of(4), graph.summary().netRawMaterials().get(string));
            } else {
                // 8 string per wool multiplies wool: a real feedback loop
                assertTrue(hasFeedback(graph));
            }
        }
    }

    @Test
    void rootOfAClosedConversionLoopExpandsOneStepUnlessThatOnlySplitsOrModifiesIt() {
        // Refined obsidian in the pack once A1 drops the compressor entry: ingot, block, nuggets and armor convert
        // into each other with no way in from outside. Wheat and hay are the same shape one level down.
        ResourceKey ingot = ResourceKey.item("mekanism:ingot_refined_obsidian", "Refined Obsidian Ingot");
        ResourceKey block = ResourceKey.item("mekanism:block_refined_obsidian", "Block of Refined Obsidian");
        ResourceKey nugget = ResourceKey.item("mekanism:nugget_refined_obsidian", "Refined Obsidian Nugget");
        ResourceKey chestplate = ResourceKey.item("mekanismtools:refined_obsidian_chestplate", "Chestplate");
        ResourceKey book = ResourceKey.item("minecraft:enchanted_book", "Enchanted Book");
        ResourceKey wheat = ResourceKey.item("minecraft:wheat", "Wheat");
        ResourceKey hay = ResourceKey.item("minecraft:hay_block", "Hay Bale");
        // The real way in: dust in a compressor, a far deeper machine than the crafting table (left out by A1)
        ResourceKey log = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey table = ResourceKey.item("minecraft:crafting_table", "Crafting Table");
        ResourceKey part1 = ResourceKey.item("test:part1", "Part 1");
        ResourceKey part2 = ResourceKey.item("test:part2", "Part 2");
        ResourceKey part3 = ResourceKey.item("test:part3", "Part 3");
        ResourceKey compressor = ResourceKey.item("mekanism:osmium_compressor", "Osmium Compressor");
        ResourceKey dust = ResourceKey.item("mekanism:dust_refined_obsidian", "Refined Obsidian Dust");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(crafting("minecraft:crafting_table", List.of(IngredientSlot.of(log, 1)), table, 1))
                .addRecipe(crafting("test:part1", List.of(IngredientSlot.of(log, 1)), part1, 1))
                .addRecipe(crafting("test:part2", List.of(IngredientSlot.of(part1, 1)), part2, 1))
                .addRecipe(crafting("test:part3", List.of(IngredientSlot.of(part2, 1)), part3, 1))
                .addRecipe(crafting("test:compressor", List.of(IngredientSlot.of(part3, 1)), compressor, 1))
                .addRecipe(craft("test:ingot_from_dust", compressor,
                        List.of(IngredientSlot.of(dust, 1)), List.of(OutputSlot.of(ingot, 1)), 10))
                .addRecipe(atTable("test:block", table, ingot, 9, block, 1))
                .addRecipe(atTable("test:ingot_from_block", table, block, 1, ingot, 9))
                .addRecipe(atTable("test:ingot_from_nuggets", table, nugget, 9, ingot, 1))
                .addRecipe(atTable("test:nugget_from_ingot", table, ingot, 1, nugget, 9))
                .addRecipe(atTable("test:chestplate", table, ingot, 8, chestplate, 1))
                .addRecipe(atTable("test:nugget_from_blasting", table, chestplate, 1, nugget, 1))
                .addRecipe(craft("test:anvil", table, List.of(IngredientSlot.of(chestplate, 1), IngredientSlot.of(book, 1)),
                        List.of(OutputSlot.of(chestplate, 1)), 10))
                .addRecipe(atTable("test:hay", table, wheat, 9, hay, 1))
                .addRecipe(atTable("test:wheat", table, hay, 1, wheat, 9))
                .build();
        FlowGraphSolver solver = new FlowGraphSolver(index);

        // Before: "how is the chestplate made?" answered "chestplate", raw
        FlowGraph armor = solver.solve(ChartConfig.builder(chestplate).targetQuantity(1).maxDepth(8).build());
        assertEquals("test:chestplate", nodeOf(armor, chestplate).recipe().recipeId());
        assertEquals(Map.of(ingot, BigRational.of(8)), armor.summary().netRawMaterials());
        assertFalse(hasFeedback(armor));

        FlowGraph storage = solver.solve(ChartConfig.builder(block).targetQuantity(1).maxDepth(8).build());
        assertEquals(Map.of(ingot, BigRational.of(9)), storage.summary().netRawMaterials());

        // A nugget comes from splitting an ingot (made from dust outside the loop), not from smelting the armor
        FlowGraph piece = solver.solve(ChartConfig.builder(nugget).targetQuantity(9).maxDepth(8).build());
        assertEquals("test:nugget_from_ingot", nodeOf(piece, nugget).recipe().recipeId());
        assertEquals(Map.of(ingot, BigRational.ONE), piece.summary().netRawMaterials());

        // Wheat from a hay bale made only from wheat walks the loop backwards: wheat stays raw as before
        FlowGraph grain = solver.solve(ChartConfig.builder(wheat).targetQuantity(1).maxDepth(8).build());
        assertEquals(Map.of(wheat, BigRational.ONE), grain.summary().netRawMaterials());
    }

    @Test
    void anvilRepairDoesNotPushTheOnlyRealRecipeOutAsFarDeeper() {
        // A modded bow made only in a deep machine; JEI/EMI also list anvil repairs that take the bow itself.
        // The anvil is shallow, so A1 once measured the apparatus against it and left the bow raw at the root
        ResourceKey log = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey anvil = ResourceKey.item("minecraft:anvil", "Anvil");
        ResourceKey part1 = ResourceKey.item("test:part1", "Part 1");
        ResourceKey part2 = ResourceKey.item("test:part2", "Part 2");
        ResourceKey part3 = ResourceKey.item("test:part3", "Part 3");
        ResourceKey apparatus = ResourceKey.item("test:apparatus", "Apparatus");
        ResourceKey string = ResourceKey.item("minecraft:string", "String");
        ResourceKey stick = ResourceKey.item("minecraft:stick", "Stick");
        ResourceKey bow = ResourceKey.item("test:dream_bow", "Dream Bow");
        List<NormalizedRecipe> repairs = List.of(
                craft("minecraft:anvil.self_repair.dream_bow", anvil,
                        List.of(IngredientSlot.of(bow, 2)), List.of(OutputSlot.of(bow, 1)), 10),
                craft("minecraft:anvil.repair.dream_bow", anvil,
                        List.of(IngredientSlot.of(bow, 1), IngredientSlot.of(string, 1)),
                        List.of(OutputSlot.of(bow, 1)), 10));
        for (NormalizedRecipe repair : repairs) {
            RecipeGraphIndex index = RecipeGraphIndex.builder()
                    .addRecipe(crafting("minecraft:anvil", List.of(IngredientSlot.of(log, 1)), anvil, 1))
                    .addRecipe(crafting("test:part1", List.of(IngredientSlot.of(log, 1)), part1, 1))
                    .addRecipe(crafting("test:part2", List.of(IngredientSlot.of(part1, 1)), part2, 1))
                    .addRecipe(crafting("test:part3", List.of(IngredientSlot.of(part2, 1)), part3, 1))
                    .addRecipe(crafting("test:apparatus", List.of(IngredientSlot.of(part3, 1)), apparatus, 1))
                    .addRecipe(craft("test:dream_bow", apparatus,
                            List.of(IngredientSlot.of(string, 3), IngredientSlot.of(stick, 3)),
                            List.of(OutputSlot.of(bow, 1)), 10))
                    .addRecipe(repair)
                    .build();

            FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(bow).targetQuantity(1).maxDepth(8).build());

            // Before: the root was a raw material with no recipe at all
            assertEquals(NodeKind.PRODUCTION, nodeOf(graph, bow).kind(), repair.recipeId());
            assertEquals("test:dream_bow", nodeOf(graph, bow).recipe().recipeId(), repair.recipeId());
            assertEquals(Map.of(string, BigRational.of(3), stick, BigRational.of(3)),
                    graph.summary().netRawMaterials(), repair.recipeId());
        }
    }

    @Test
    void nuggetComesFromItsIngotRatherThanFromSmeltingGearBack() {
        // Vanilla's shape: one blasting recipe takes any iron tool or armor, chainmail included. Chainmail is only
        // repaired on an anvil (never crafted) and horse armor has no recipe, so both look like raw materials one
        // step away, closer than the ingot two steps away
        ResourceKey table = ResourceKey.item("minecraft:crafting_table", "Crafting Table");
        ResourceKey furnace = ResourceKey.item("minecraft:blast_furnace", "Blast Furnace");
        ResourceKey ore = ResourceKey.item("minecraft:raw_iron", "Raw Iron");
        ResourceKey ingot = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey nugget = ResourceKey.item("minecraft:iron_nugget", "Iron Nugget");
        ResourceKey pickaxe = ResourceKey.item("minecraft:iron_pickaxe", "Iron Pickaxe");
        ResourceKey chainmail = ResourceKey.item("minecraft:chainmail_boots", "Chainmail Boots");
        ResourceKey horseArmor = ResourceKey.item("minecraft:iron_horse_armor", "Iron Horse Armor");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(atTable("minecraft:iron_ingot_from_blasting", furnace, ore, 1, ingot, 1))
                .addRecipe(atTable("minecraft:iron_nugget", table, ingot, 1, nugget, 9))
                .addRecipe(atTable("minecraft:iron_ingot_from_nuggets", table, nugget, 9, ingot, 1))
                .addRecipe(atTable("minecraft:iron_pickaxe", table, ingot, 3, pickaxe, 1))
                .addRecipe(craft("minecraft:anvil.self_repair.chainmail_boots", table,
                        List.of(IngredientSlot.of(chainmail, 2)), List.of(OutputSlot.of(chainmail, 1)), 10))
                .addRecipe(craft("minecraft:iron_nugget_from_blasting", furnace,
                        List.of(IngredientSlot.tag("test:iron_gear", List.of(pickaxe, horseArmor, chainmail), BigRational.ONE)),
                        List.of(OutputSlot.of(nugget, 1)), 10))
                .build();

        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(nugget).targetQuantity(9).maxDepth(8).build());

        // Before: nugget <= blasting 9 chainmail boots, raw
        assertEquals("minecraft:iron_nugget", nodeOf(graph, nugget).recipe().recipeId());
        assertEquals(Map.of(ore, BigRational.ONE), graph.summary().netRawMaterials());
    }

    @Test
    void pinnedLossyFeedbackCycleReportsExternalMakeupInsteadOfFreeResources() {
        ResourceKey cobble = ResourceKey.item("minecraft:cobblestone", "Cobblestone");
        ResourceKey redstone = ResourceKey.item("minecraft:redstone", "Redstone");
        ResourceKey ore = ResourceKey.item("minecraft:redstone_ore", "Redstone Ore");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(crafting("mekanism:processing/redstone/to_ore",
                        List.of(IngredientSlot.of(redstone, 16), IngredientSlot.of(cobble, 1)), ore, 1))
                .addRecipe(crafting("mekanism:processing/redstone/from_ore",
                        List.of(IngredientSlot.of(ore, 1)), redstone, 12))
                .build();

        // Pinning both ends of the lossy ore<->redstone loop forces a FEEDBACK_CYCLE and must not fabricate redstone for free
        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(redstone)
                .targetQuantity(1)
                .recipeOverride(redstone, "mekanism:processing/redstone/from_ore")
                .recipeOverride(ore, "mekanism:processing/redstone/to_ore")
                .build());
        assertTrue(hasFeedback(graph));
        // 1 craft makes 12 redstone while consuming 16 -> need 16 - (12 - 1) = 5 external redstone
        assertEquals(BigRational.of(5), graph.summary().netRawMaterials().get(redstone));
        assertTrue(graph.summary().warnings().stream().anyMatch(w -> w.contains("external supply required")));
    }

    @Test
    void batchFluidsProcessContinuouslyWhileItemsRoundUp() {
        ResourceKey water = ResourceKey.fluid("minecraft:water", "Water");
        ResourceKey brine = ResourceKey.fluid("mekanism:brine", "Brine");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("mekanism:evap", "mekanism:evap", "Evap", null,
                        List.of(IngredientSlot.of(water, 1000)), List.of(OutputSlot.of(brine, 1000)),
                        mekanismSpec(100, 10, false), "mekanism", 10))
                .build();

        FlowGraph batch = new FlowGraphSolver(index).solve(ChartConfig.builder(brine).targetQuantity(1500).build());
        assertEquals(BigRational.of(3, 2), batch.rootNode().craftCount());
        assertEquals(BigRational.of(1500), batch.summary().netRawMaterials().get(water));
        assertFalse(batch.summary().surplusByproducts().containsKey(brine));
    }

    @Test
    void batchFluidRecipeWithItemInputRoundsUpToWholeItemCrafts() {
        ResourceKey berry = ResourceKey.item("test:berry", "Berry");
        ResourceKey paste = ResourceKey.fluid("test:paste", "Paste");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("test:liquify", "mekanism:liquifier", "Liquifier", null,
                        List.of(IngredientSlot.of(berry, 1)), List.of(OutputSlot.of(paste, 200)),
                        mekanismSpec(100, 10, false), "mekanism", 10))
                .build();

        FlowGraph batch = new FlowGraphSolver(index).solve(ChartConfig.builder(paste).targetQuantity(25).build());
        assertEquals(BigRational.ONE, batch.rootNode().craftCount());
        assertEquals(BigRational.ONE, batch.summary().netRawMaterials().get(berry));
        assertEquals(BigRational.of(175), batch.summary().surplusByproducts().get(paste));
    }

    @Test
    void instantProcessRequiresZeroMachinesInBatchMode() {
        ResourceKey log = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey planks = ResourceKey.item("minecraft:oak_planks", "Oak Planks");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(crafting("minecraft:oak_planks", List.of(IngredientSlot.of(log, 1)), planks, 4))
                .build();

        FlowGraph batch = new FlowGraphSolver(index).solve(ChartConfig.builder(planks).targetQuantity(4).build());
        assertEquals(BigRational.ZERO, batch.rootNode().machinesExact());
        assertTrue(batch.summary().requiredMachines().isEmpty());
    }

    @Test
    void stockDiffPrefersInStockTagCandidateOverZeroStockDefault() {
        ResourceKey oak = ResourceKey.item("minecraft:oak_planks", "Oak Planks");
        ResourceKey birch = ResourceKey.item("minecraft:birch_planks", "Birch Planks");
        ResourceKey stick = ResourceKey.item("minecraft:stick", "Stick");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(crafting("minecraft:stick",
                        List.of(IngredientSlot.tag("minecraft:planks", List.of(oak, birch), BigRational.of(2))),
                        stick, 4))
                .build();

        FlowGraph withStock = new FlowGraphSolver(index).solve(
                ChartConfig.builder(stick).targetQuantity(4).stockDiffEnabled(true).build(),
                Map.of(birch, BigRational.of(10)));
        assertEquals(BigRational.of(2), withStock.summary().consumedStock().get(birch));
        assertTrue(withStock.summary().netRawMaterials().isEmpty());
    }

    @Test
    void treeExpandedUsesPathBasedStableNodeIdsForOverrides() {
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey mid = ResourceKey.item("test:mid", "Mid");
        ResourceKey root = ResourceKey.item("test:root", "Root");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("r:mid", "mekanism:enriching", "Enricher", null,
                        List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(mid, 1)),
                        mekanismSpec(200, 20, false), "mekanism", 10))
                .addRecipe(crafting("r:root", List.of(IngredientSlot.of(mid, 1)), root, 1))
                .build();

        String expectedMidId = root.canonicalId() + ">" + mid.canonicalId();
        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(root)
                .graphMode(GraphMode.TREE_EXPANDED)
                .nodeOverride(expectedMidId, new NodeOverride(MachineTier.MEK_ULTIMATE.id(), Map.of(), false, null, null))
                .build());
        assertNotNull(graph.nodes().get(expectedMidId));
        assertEquals(MachineTier.MEK_ULTIMATE, graph.nodes().get(expectedMidId).appliedTier());
    }

    @Test
    void consumerChainDemandMatchesSolverX1LoopClassification() {
        ResourceKey log = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey table = ResourceKey.item("minecraft:crafting_table", "Crafting Table");
        ResourceKey white = ResourceKey.item("minecraft:white_wool", "White Wool");
        ResourceKey string = ResourceKey.item("minecraft:string", "String");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(crafting("minecraft:crafting_table", List.of(IngredientSlot.of(log, 1)), table, 1))
                .addRecipe(craft("minecraft:white_wool", table,
                        List.of(IngredientSlot.of(string, 4)), List.of(OutputSlot.of(white, 1)), 10))
                .addRecipe(craft("test:squeeze", table,
                        List.of(IngredientSlot.of(white, 1)), List.of(OutputSlot.of(string, 2)), 10))
                .build();

        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(white).targetQuantity(1).build());
        Map<ResourceKey, BigRational> demand = graph.consumerChainDemand(string.canonicalId());
        assertEquals(BigRational.of(4), demand.get(white));
        var ranked = index.rankCandidates(string, demand, RecipeTierPolicy.STANDARD);
        assertEquals(com.mekaflow.core.index.RecipeCandidate.LoopStatus.CONVERSION, ranked.get(0).loop());
    }
}
