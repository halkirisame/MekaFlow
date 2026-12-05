package com.mekaflow.core.model;

import com.mekaflow.core.export.RecipeDumpCodec;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeModelFixesTest {

    private static final ResourceKey IRON = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
    private static final ResourceKey BUCKET = ResourceKey.item("minecraft:bucket", "Bucket");
    private static final ResourceKey MILK = ResourceKey.item("minecraft:milk_bucket", "Milk Bucket");
    private static final ResourceKey WHEAT = ResourceKey.item("minecraft:wheat", "Wheat");
    private static final ResourceKey CAKE = ResourceKey.item("minecraft:cake", "Cake");
    private static final ResourceKey OAK = ResourceKey.item("minecraft:oak_planks", "Oak Planks");
    private static final ResourceKey BIRCH = ResourceKey.item("minecraft:birch_planks", "Birch Planks");
    private static final ResourceKey SPRUCE = ResourceKey.item("minecraft:spruce_planks", "Spruce Planks");
    private static final ResourceKey STICK = ResourceKey.item("minecraft:stick", "Stick");

    private static NormalizedRecipe recipe(String id, String category, List<IngredientSlot> in, List<OutputSlot> out) {
        return new NormalizedRecipe(id, category, category, null, in, out, ProcessSpec.instant(), "jei", 10);
    }

    private static IngredientSlot milkLeavingBucket(long amount) {
        return IngredientSlot.of(MILK, amount).withRemainders(Map.of(MILK, IngredientSlot.Remainder.of(BUCKET)));
    }

    @Test
    void consumedInputLeavesItsRemainderAsByproduct() {
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("r:bucket", "minecraft:crafting",
                        List.of(IngredientSlot.of(IRON, 3)), List.of(OutputSlot.of(BUCKET, 1))))
                .addRecipe(recipe("r:milk", "milking",
                        List.of(IngredientSlot.of(BUCKET, 1)), List.of(OutputSlot.of(MILK, 1))))
                .addRecipe(recipe("r:cake", "minecraft:crafting",
                        List.of(milkLeavingBucket(3), IngredientSlot.of(WHEAT, 3)), List.of(OutputSlot.of(CAKE, 1))))
                .build();

        FlowGraphSolver solver = new FlowGraphSolver(index);
        FlowGraph kept = solver.solve(ChartConfig.builder(CAKE).targetQuantity(1).offsetByproducts(false).build());
        assertEquals(BigRational.of(3), kept.summary().surplusByproducts().get(BUCKET));
        assertEquals(BigRational.of(9), kept.summary().netRawMaterials().get(IRON));

        // Offset on: the returned buckets are refilled, like any byproduct that feeds back
        FlowGraph offset = solver.solve(ChartConfig.builder(CAKE).targetQuantity(1).offsetByproducts(true).build());
        assertEquals(BigRational.of(3), offset.summary().recycledLoopFlows().get(BUCKET));
        assertNull(offset.summary().netRawMaterials().get(IRON));
    }

    @Test
    void remainderFollowsTheConsumedAmountAndSkipsCatalysts() {
        IngredientSlot slot = new IngredientSlot(List.of(MILK), null, BigRational.of(2), BigRational.of(1, 2),
                false, false, Map.of(MILK, new IngredientSlot.Remainder(BUCKET, BigRational.ONE)));
        OutputSlot left = slot.remainderOf(MILK, slot.effectiveAmountPerCraft(null));
        assertEquals(OutputSlot.of(BUCKET, 1), left);
        assertNull(slot.remainderOf(WHEAT, BigRational.ONE));

        IngredientSlot catalyst = new IngredientSlot(List.of(MILK), null, BigRational.ONE, BigRational.ONE,
                true, false, Map.of(MILK, IngredientSlot.Remainder.of(BUCKET)));
        assertNull(catalyst.remainderOf(MILK, BigRational.ONE));
    }

    @Test
    void remaindersOfNonCandidatesAreDropped() {
        IngredientSlot slot = IngredientSlot.of(MILK, 1).withRemainders(Map.of(WHEAT, IngredientSlot.Remainder.of(BUCKET)));
        assertTrue(slot.remainders().isEmpty());
    }

    @Test
    void ioSignatureIgnoresSlotAndCandidateOrder() {
        IngredientSlot planks = IngredientSlot.tag("minecraft:planks", List.of(OAK, BIRCH), BigRational.of(2));
        IngredientSlot planksReversed = IngredientSlot.tag("minecraft:planks", List.of(BIRCH, OAK), BigRational.of(2));
        NormalizedRecipe a = recipe("a", "c", List.of(planks, IngredientSlot.of(IRON, 1)),
                List.of(OutputSlot.of(STICK, 4), OutputSlot.of(BUCKET, 1)));
        NormalizedRecipe b = recipe("b", "c", List.of(IngredientSlot.of(IRON, 1), planksReversed),
                List.of(OutputSlot.of(BUCKET, 1), OutputSlot.of(STICK, 4)));
        assertEquals(a.ioSignature(), b.ioSignature());
    }

    @Test
    void ioSignatureSeesEveryCandidateInputChanceAndRemainder() {
        NormalizedRecipe base = recipe("a", "c",
                List.of(IngredientSlot.tag(null, List.of(OAK, BIRCH), BigRational.ONE)), List.of(OutputSlot.of(STICK, 1)));
        NormalizedRecipe otherSecond = recipe("b", "c",
                List.of(IngredientSlot.tag(null, List.of(OAK, SPRUCE), BigRational.ONE)), List.of(OutputSlot.of(STICK, 1)));
        NormalizedRecipe halfConsumed = recipe("c", "c",
                List.of(new IngredientSlot(List.of(OAK, BIRCH), null, BigRational.ONE, BigRational.of(1, 2), false, false)),
                List.of(OutputSlot.of(STICK, 1)));
        NormalizedRecipe leaving = recipe("d", "c",
                List.of(IngredientSlot.tag(null, List.of(OAK, BIRCH), BigRational.ONE)
                        .withRemainders(Map.of(OAK, IngredientSlot.Remainder.of(BUCKET)))),
                List.of(OutputSlot.of(STICK, 1)));
        assertNotEquals(base.ioSignature(), otherSecond.ioSignature());
        assertNotEquals(base.ioSignature(), halfConsumed.ioSignature());
        assertNotEquals(base.ioSignature(), leaving.ioSignature());
    }

    @Test
    void builderKeepsRecipesThatDifferOnlyInALaterCandidate() {
        NormalizedRecipe a = recipe("a", "c",
                List.of(IngredientSlot.tag(null, List.of(OAK, BIRCH), BigRational.ONE)), List.of(OutputSlot.of(STICK, 1)));
        NormalizedRecipe b = recipe("b", "c",
                List.of(IngredientSlot.tag(null, List.of(OAK, SPRUCE), BigRational.ONE)), List.of(OutputSlot.of(STICK, 1)));
        RecipeGraphIndex index = RecipeGraphIndex.builder().addRecipe(a).addRecipe(b).build();
        assertTrue(index.findRecipeById("a").isPresent());
        assertTrue(index.findRecipeById("b").isPresent());
    }

    @Test
    void hyperSpeedIsIgnoredWhereTheMachineDoesNotTakeIt() {
        ProcessSpec base = ProcessSpec.simple(BigRational.of(200), BigRational.of(50), AccuracyLevel.CONFIG_DERIVED);
        UpgradeFormula without = UpgradeFormulas.exponentialMekanism(10.0d, 8, 8, 8, false, true, false,
                OperationTiming.FRACTIONAL);
        UpgradeFormula with = UpgradeFormulas.exponentialMekanism(10.0d, 8, 8, 8, false, true, true,
                OperationTiming.FRACTIONAL);
        Map<String, Integer> upgrades = Map.of(UpgradeType.AME_HYPER_SPEED.id(), 3);

        ProcessMetrics none = without.evaluate(base, Map.of(), MachineTier.NORMAL);
        assertEquals(none.operationsPerBatch(), without.evaluate(base, upgrades, MachineTier.NORMAL).operationsPerBatch());
        assertEquals(BigRational.of(16), with.evaluate(base, upgrades, MachineTier.NORMAL).operationsPerBatch());
    }

    @Test
    void dumpRoundTripKeepsRemainders() throws IOException {
        NormalizedRecipe cake = recipe("r:cake", "minecraft:crafting",
                List.of(milkLeavingBucket(3), IngredientSlot.of(WHEAT, 3)), List.of(OutputSlot.of(CAKE, 1)));
        StringWriter out = new StringWriter();
        RecipeDumpCodec.write(List.of(cake), out);
        NormalizedRecipe read = RecipeDumpCodec.read(new StringReader(out.toString())).get(0);
        assertEquals(cake.inputs(), read.inputs());
        assertEquals("Bucket", read.inputs().get(0).remainders().get(MILK).resource().displayName());
    }

    @Test
    void energyIsNotAResourceKind() {
        assertEquals(ResourceKind.CUSTOM, ResourceKind.fromPrefix("energy"));
    }
}
