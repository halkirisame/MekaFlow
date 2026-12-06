package com.mekaflow.core.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.UpgradeFormulas;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecipeDumpCodecTest {

    private static final ResourceKey SAND = ResourceKey.item("minecraft:sand", "Sand");
    private static final ResourceKey RED_SAND = ResourceKey.item("minecraft:red_sand", "Red Sand");
    private static final ResourceKey GLASS = ResourceKey.item("minecraft:glass", "Glass");
    private static final ResourceKey FURNACE = ResourceKey.item("minecraft:furnace", "Furnace");
    private static final ResourceKey WATER = ResourceKey.fluid("minecraft:water", "Water");
    private static final ResourceKey CHIP = new ResourceKey(
            com.mekaflow.core.model.ResourceKind.ITEM, "mod:chip", "a1b2", "Chip, \"tier|2\"");

    private static List<NormalizedRecipe> sample() {
        NormalizedRecipe glass = new NormalizedRecipe(
                "minecraft:glass", "minecraft:smelting", "Smelting", FURNACE,
                List.of(IngredientSlot.tag("minecraft:smelts_to_glass", List.of(SAND, RED_SAND), BigRational.ONE)),
                List.of(OutputSlot.of(GLASS, 1)),
                new ProcessSpec(BigRational.of(200), BigRational.ZERO, MachineTier.NORMAL, List.of(MachineTier.NORMAL),
                        List.of(), "passthrough", UpgradeFormulas.passthrough(), AccuracyLevel.EXACT),
                "jei", 10);
        NormalizedRecipe chip = new NormalizedRecipe(
                "mod:chip", "mod:press", null, null,
                List.of(
                        new IngredientSlot(List.of(GLASS), null, BigRational.parse("3/2"), BigRational.parse("1/4"),
                                false, true),
                        IngredientSlot.catalystOf(CHIP),
                        IngredientSlot.of(WATER, 250)),
                List.of(OutputSlot.withChance(CHIP, BigRational.of(2), BigRational.parse("1/3"))),
                ProcessSpec.unknown(), "emi", 3);
        return List.of(chip, glass);
    }

    private static List<NormalizedRecipe> roundTrip(List<NormalizedRecipe> recipes) throws IOException {
        StringWriter out = new StringWriter();
        RecipeDumpCodec.write(recipes, out);
        return RecipeDumpCodec.read(new StringReader(out.toString()));
    }

    @Test
    void roundTripKeepsWhatSelectionAndQuantitiesUse() throws IOException {
        List<NormalizedRecipe> original = sample().stream()
                .sorted(Comparator.comparing(NormalizedRecipe::recipeId)).toList();
        List<NormalizedRecipe> read = roundTrip(sample());

        assertEquals(original.size(), read.size());
        for (int i = 0; i < original.size(); i++) {
            NormalizedRecipe a = original.get(i);
            NormalizedRecipe b = read.get(i);
            assertEquals(a.recipeId(), b.recipeId());
            assertEquals(a.categoryId(), b.categoryId());
            assertEquals(a.machineDisplayName(), b.machineDisplayName());
            assertEquals(a.machineIconKey(), b.machineIconKey());
            assertEquals(a.inputs(), b.inputs());
            assertEquals(a.outputs(), b.outputs());
            assertEquals(a.sourceAdapter(), b.sourceAdapter());
            assertEquals(a.priorityScore(), b.priorityScore());
            assertEquals(a.processSpec().baseTicks(), b.processSpec().baseTicks());
            assertEquals(a.processSpec().baseFePerTick(), b.processSpec().baseFePerTick());
            assertEquals(a.processSpec().accuracy(), b.processSpec().accuracy());
            assertEquals(a.processSpec().formulaId(), b.processSpec().formulaId());
        }
        NormalizedRecipe glass = read.get(0);
        NormalizedRecipe chip = read.get(1);
        assertEquals(List.of(SAND, RED_SAND), glass.inputs().get(0).candidates(), "candidate order is kept");
        assertEquals("Red Sand", glass.inputs().get(0).candidates().get(1).displayName());
        assertNull(chip.machineIconKey());
        assertEquals("Chip, \"tier|2\"", chip.outputs().get(0).resource().displayName());
    }

    @Test
    void indexFromReadDumpSelectsTheSameRecipes() throws IOException {
        RecipeGraphIndex live = RecipeGraphIndex.builder().addAll(sample()).build();
        List<NormalizedRecipe> read = roundTrip(List.copyOf(live.recipes()));
        RecipeGraphIndex offline = RecipeGraphIndex.builder().addAll(read).build();

        assertEquals(live.recipeCount(), offline.recipeCount());
        assertEquals(live.resourceCount(), offline.resourceCount());
        for (ResourceKey target : List.of(GLASS, CHIP)) {
            assertEquals(
                    live.selectBestRecipe(target, Set.of(), Map.of()).map(NormalizedRecipe::recipeId),
                    offline.selectBestRecipe(target, Set.of(), Map.of()).map(NormalizedRecipe::recipeId));
        }
    }

    @Test
    void truncatedDumpIsRejected() throws IOException {
        StringWriter out = new StringWriter();
        RecipeDumpCodec.write(sample(), out);
        String text = out.toString();
        String truncated = text.substring(0, text.lastIndexOf('\n', text.length() - 2) + 1);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RecipeDumpCodec.read(new StringReader(truncated)));
        assertTrue(e.getMessage().contains("truncated"));
    }

    @Test
    void explicitJsonNullOptionalFieldsAreAccepted() throws IOException {
        String dump = """
                {"schema":1,"recipes":1,"names":{"item:minecraft:sand":"Sand","item:minecraft:glass":"Glass"}}
                {"id":"test:nulls","category":"minecraft:smelting","machine":"Furnace","icon":null,"source":"test","priority":0,"ticks":"200","fe":"0","accuracy":"EXACT","formula":"passthrough","instant":null,"in":[{"c":["item:minecraft:sand"],"tag":null,"n":"1","p":"1","catalyst":null,"secondary":null,"left":null}],"out":[{"r":"item:minecraft:glass","n":"1","p":"1"}]}
                """;
        List<NormalizedRecipe> read = RecipeDumpCodec.read(new StringReader(dump));
        assertEquals(1, read.size());
        assertNull(read.get(0).machineIconKey());
        assertNull(read.get(0).inputs().get(0).tagId());
    }
}
