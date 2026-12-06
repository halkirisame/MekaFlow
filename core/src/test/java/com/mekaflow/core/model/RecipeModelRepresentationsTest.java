package com.mekaflow.core.model;

import com.mekaflow.core.export.RecipeDumpCodec;
import com.mekaflow.core.graph.CalculationMode;
import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowGraphSolver;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.math.BigRational;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies single canonical representations for instant processes, formula names, and catalysts. */
class RecipeModelRepresentationsTest {

    private static final ResourceKey PLANKS = ResourceKey.item("minecraft:oak_planks", "Oak Planks");
    private static final ResourceKey STICK = ResourceKey.item("minecraft:stick", "Stick");
    private static final ResourceKey PRESS = ResourceKey.item("ae2:silicon_press", "Silicon Press");

    @Test
    void instantTakesNoTimeNoEnergyAndNoMachines() {
        ProcessSpec instant = ProcessSpec.instant();
        assertTrue(instant.isInstant());
        ProcessMetrics metrics = instant.evaluate(Map.of(), MachineTier.NORMAL);
        assertEquals(BigRational.ZERO, metrics.ticksPerBatch());
        assertEquals(BigRational.ZERO, metrics.operationsPerTick());
        assertEquals(BigRational.ZERO, metrics.fePerOperation());

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("r:stick", "minecraft:crafting", "Crafting", null,
                        List.of(IngredientSlot.of(PLANKS, 2)), List.of(OutputSlot.of(STICK, 4)), instant, "jei", 10))
                .build();
        FlowGraphSolver solver = new FlowGraphSolver(index);
        FlowGraph batch = solver.solve(ChartConfig.builder(STICK).targetQuantity(8).build());
        assertEquals(BigRational.ZERO, batch.summary().criticalPathTicks());
        FlowGraph rate = solver.solve(ChartConfig.builder(STICK).targetQuantity(8)
                .calculationMode(CalculationMode.THROUGHPUT_PER_SECOND).build());
        assertEquals(BigRational.ZERO, rate.nodes().get(STICK.canonicalId()).machinesExact());
    }

    @Test
    void manualTimeIsNotInstant() {
        ProcessSpec timed = ProcessSpec.instant().withManualOverride(BigRational.of(20), null);
        assertFalse(timed.isInstant());
        assertEquals(BigRational.of(20), timed.evaluate(Map.of(), MachineTier.NORMAL).ticksPerBatch());
    }

    @Test
    void formulaCarriesItsName() {
        ProcessSpec spec = new ProcessSpec(BigRational.of(200), BigRational.of(50), MachineTier.NORMAL, null, null,
                "mekanism_exp", UpgradeFormulas.passthrough(), AccuracyLevel.CONFIG_DERIVED);
        assertEquals("mekanism_exp", spec.formulaId());
        assertEquals("mekanism_exp", spec.formula().id());
        assertEquals(ProcessSpec.PASSTHROUGH_ID, ProcessSpec.unknown().formulaId());
        assertEquals("b", UpgradeFormula.named("b", UpgradeFormula.named("a", UpgradeFormulas.passthrough())).id());
    }

    @Test
    void dumpReadsBackWhatItCanComputeUnderThatName() throws IOException {
        ProcessSpec spec = new ProcessSpec(BigRational.of(200), BigRational.of(50), MachineTier.NORMAL, null, null,
                "mekanism_exp", UpgradeFormulas.passthrough(), AccuracyLevel.CONFIG_DERIVED);
        NormalizedRecipe timed = new NormalizedRecipe("r:a", "mekanism:crushing", "Crusher", null,
                List.of(IngredientSlot.of(PLANKS, 1)), List.of(OutputSlot.of(STICK, 1)), spec, "jei", 10);
        NormalizedRecipe crafted = new NormalizedRecipe("r:b", "minecraft:crafting", "Crafting", null,
                List.of(IngredientSlot.of(PLANKS, 2)), List.of(OutputSlot.of(STICK, 4)), ProcessSpec.instant(),
                "jei", 10);
        StringWriter out = new StringWriter();
        RecipeDumpCodec.write(List.of(timed, crafted), out);
        assertTrue(out.toString().contains("\"formula\":\"mekanism_exp\""));

        List<NormalizedRecipe> read = RecipeDumpCodec.read(new StringReader(out.toString()));
        assertEquals(ProcessSpec.PASSTHROUGH_ID, read.get(0).processSpec().formulaId());
        assertEquals(BigRational.of(200), read.get(0).processSpec().baseTicks());
        assertTrue(read.get(1).processSpec().isInstant());
    }

    @Test
    void zeroConsumptionChanceIsACatalyst() {
        IngredientSlot slot = new IngredientSlot(List.of(PRESS), null, BigRational.ONE, BigRational.ZERO, false, false);
        assertTrue(slot.catalyst());
        assertEquals(BigRational.ONE, slot.chance());
        assertEquals(IngredientSlot.catalystOf(PRESS), slot);
    }
}
