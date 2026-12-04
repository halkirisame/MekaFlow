package com.mekaflow.core.index;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeGraphIndexTest {

    @Test
    void equalScoresPreferInputsClosestToRawIncludingCatalysts() {
        ResourceKey chip = ResourceKey.item("test:chip", "Chip");
        ResourceKey wip = ResourceKey.item("test:wip", "WIP");
        ResourceKey part = ResourceKey.item("test:part", "Part");
        ResourceKey dust = ResourceKey.item("test:dust", "Dust");
        ResourceKey press = ResourceKey.item("test:press", "Press");
        ResourceKey deepPress = ResourceKey.item("test:deep_press", "Deep Press");
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                // "a:" sorts first, so ID order alone would pick the deep route
                .addRecipe(recipe("a:chip_from_wip", null,
                        List.of(IngredientSlot.catalystOf(deepPress), IngredientSlot.of(wip, 1)), List.of(OutputSlot.of(chip, 1))))
                .addRecipe(recipe("b:chip_from_dust", null,
                        List.of(IngredientSlot.catalystOf(press), IngredientSlot.of(dust, 1)), List.of(OutputSlot.of(chip, 1))))
                .addRecipe(recipe("r:wip", null, List.of(IngredientSlot.of(part, 1)), List.of(OutputSlot.of(wip, 1))))
                .addRecipe(recipe("r:part", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(part, 1))))
                .addRecipe(recipe("r:press", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(press, 1))))
                .addRecipe(recipe("r:deep_press", null, List.of(IngredientSlot.of(wip, 1)), List.of(OutputSlot.of(deepPress, 1))))
                .build();
        assertEquals("b:chip_from_dust", index.selectRecipe(chip, Set.of(), Map.of(), RecipeTierPolicy.STANDARD)
                .recipe().orElseThrow().recipeId());
    }

    @Test
    void deduplicatesJeiAndEmiKeepingHigherAccuracyMetadata() {
        ResourceKey iron = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey redstone = ResourceKey.item("minecraft:redstone", "Redstone");
        ResourceKey alloy = ResourceKey.item("mekanism:alloy_infused", "Infused Alloy");

        NormalizedRecipe jeiGeneric = new NormalizedRecipe(
                "jei:infuse_alloy",
                "mekanism:metallurgic_infusing",
                "Metallurgic Infuser",
                null,
                List.of(IngredientSlot.of(iron, 1), IngredientSlot.of(redstone, 1)),
                List.of(OutputSlot.of(alloy, 1)),
                ProcessSpec.unknown(),
                "jei",
                0
        );
        NormalizedRecipe emiEnriched = new NormalizedRecipe(
                "mekanism:metallurgic_infusing/alloy/infused",
                "mekanism:metallurgic_infusing",
                "Metallurgic Infuser",
                null,
                List.of(IngredientSlot.of(iron, 1), IngredientSlot.of(redstone, 1)),
                List.of(OutputSlot.of(alloy, 1)),
                ProcessSpec.simple(BigRational.of(200), BigRational.of(20), AccuracyLevel.EXACT),
                "emi",
                10
        );

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(jeiGeneric)
                .addRecipe(emiEnriched)
                .build();

        assertEquals(1, index.recipeCount());
        NormalizedRecipe stored = index.producersOf(alloy).get(0);
        assertEquals(AccuracyLevel.EXACT, stored.processSpec().accuracy());
        assertEquals("mekanism:metallurgic_infusing/alloy/infused", stored.recipeId());
    }

    @Test
    void avoidsUnpackagingCyclesAndRespectsUserOverrides() {
        ResourceKey ingot = ResourceKey.item("mekanism:ingot_osmium", "Osmium Ingot");
        ResourceKey block = ResourceKey.item("mekanism:block_osmium", "Osmium Block");
        ResourceKey ore = ResourceKey.item("mekanism:raw_osmium", "Raw Osmium");

        NormalizedRecipe smelt = new NormalizedRecipe(
                "mekanism:smelt_osmium",
                "minecraft:smelting",
                "Furnace",
                null,
                List.of(IngredientSlot.of(ore, 1)),
                List.of(OutputSlot.of(ingot, 1)),
                ProcessSpec.simple(BigRational.of(200), BigRational.ZERO, AccuracyLevel.EXACT),
                "jei",
                0
        );
        NormalizedRecipe unpack = new NormalizedRecipe(
                "mekanism:unpack_osmium",
                "minecraft:crafting",
                "Crafting Table",
                null,
                List.of(IngredientSlot.of(block, 1)),
                List.of(OutputSlot.of(ingot, 9)),
                ProcessSpec.craftingInstant(),
                "jei",
                0
        );
        NormalizedRecipe pack = new NormalizedRecipe(
                "mekanism:pack_osmium",
                "minecraft:crafting",
                "Crafting Table",
                null,
                List.of(IngredientSlot.of(ingot, 9)),
                List.of(OutputSlot.of(block, 1)),
                ProcessSpec.craftingInstant(),
                "jei",
                0
        );

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addAll(List.of(smelt, unpack, pack))
                .build();

        // Default selection prefers smelting over unpackaging from block
        assertEquals("mekanism:smelt_osmium",
                index.selectBestRecipe(ingot, Set.of(), Map.of()).orElseThrow().recipeId());
        // Override forces unpack
        assertEquals("mekanism:unpack_osmium",
                index.selectBestRecipe(ingot, Set.of(), Map.of(ingot, "mekanism:unpack_osmium")).orElseThrow().recipeId());
        // Downstream lookup finds packing
        assertTrue(index.consumersOf(ingot).stream().anyMatch(r -> r.recipeId().equals("mekanism:pack_osmium")));
    }

    @Test
    void prefersEnrichedChemicalConversionAndAvoidsNuggetRepacking() {
        ResourceKey redstone = ResourceKey.item("minecraft:redstone", "Redstone");
        ResourceKey redstoneBlock = ResourceKey.item("minecraft:redstone_block", "Block of Redstone");
        ResourceKey enrichedRedstone = ResourceKey.item("mekanism:enriched_redstone", "Enriched Redstone");
        ResourceKey redstoneChem = ResourceKey.chemical("mekanism:redstone", "Redstone");

        NormalizedRecipe fromDust = new NormalizedRecipe(
                "mekanism:chemical_conversion/redstone/from_dust",
                "mekanism:chemical_conversion",
                "Chemical Conversion",
                null,
                List.of(IngredientSlot.of(redstone, 1)),
                List.of(OutputSlot.of(redstoneChem, 10)),
                ProcessSpec.unknown(),
                "jei",
                10
        );
        NormalizedRecipe fromEnriched = new NormalizedRecipe(
                "mekanism:chemical_conversion/redstone/from_enriched",
                "mekanism:chemical_conversion",
                "Chemical Conversion",
                null,
                List.of(IngredientSlot.of(enrichedRedstone, 1)),
                List.of(OutputSlot.of(redstoneChem, 80)),
                ProcessSpec.unknown(),
                "jei",
                10
        );
        NormalizedRecipe fromBlock = new NormalizedRecipe(
                "mekanism:chemical_conversion/redstone/from_block",
                "mekanism:chemical_conversion",
                "Chemical Conversion",
                null,
                List.of(IngredientSlot.of(redstoneBlock, 1)),
                List.of(OutputSlot.of(redstoneChem, 90)),
                ProcessSpec.unknown(),
                "jei",
                10
        );

        ResourceKey dustObs = ResourceKey.item("mekanism:dust_refined_obsidian", "Refined Obsidian Dust");
        ResourceKey ingotObs = ResourceKey.item("mekanism:ingot_refined_obsidian", "Refined Obsidian Ingot");
        ResourceKey rawObsDust = ResourceKey.item("mekanism:dust_obsidian", "Obsidian Dust");
        ResourceKey diamondChem = ResourceKey.chemical("mekanism:diamond", "Diamond");

        NormalizedRecipe crushIngotToDust = new NormalizedRecipe(
                "mekanism:crushing/refined_obsidian_dust",
                "mekanism:crushing",
                "Crusher",
                null,
                List.of(IngredientSlot.of(ingotObs, 1)),
                List.of(OutputSlot.of(dustObs, 1)),
                ProcessSpec.simple(BigRational.of(200), BigRational.of(20), AccuracyLevel.CONFIG_DERIVED),
                "jei",
                10
        );
        NormalizedRecipe infuseObsDust = new NormalizedRecipe(
                "mekanism:metallurgic_infusing/refined_obsidian_dust",
                "mekanism:metallurgic_infusing",
                "Metallurgic Infuser",
                null,
                List.of(IngredientSlot.of(rawObsDust, 1), IngredientSlot.of(diamondChem, 10)),
                List.of(OutputSlot.of(dustObs, 1)),
                ProcessSpec.simple(BigRational.of(200), BigRational.of(20), AccuracyLevel.CONFIG_DERIVED),
                "jei",
                10
        );

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addAll(List.of(fromDust, fromEnriched, fromBlock, crushIngotToDust, infuseObsDust))
                .build();

        assertEquals("mekanism:chemical_conversion/redstone/from_enriched",
                index.selectBestRecipe(redstoneChem, Set.of(), Map.of()).orElseThrow().recipeId());
        assertEquals("mekanism:metallurgic_infusing/refined_obsidian_dust",
                index.selectBestRecipe(dustObs, Set.of(), Map.of()).orElseThrow().recipeId());
    }

    // --- tag / multi-candidate slot selection -------------------------------------------------------

    @Test
    void tagSlotPrefersCandidateClosestToRawOverIdOrder() {
        ResourceKey sand = ResourceKey.item("minecraft:sand", "Sand");
        ResourceKey redSand = ResourceKey.item("minecraft:red_sand", "Red Sand");
        ResourceKey pattern = ResourceKey.item("test:pattern", "Pattern");
        IngredientSlot slot = IngredientSlot.tag("minecraft:sand", List.of(redSand, sand), BigRational.ONE);
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("test:red_sand", null, List.of(IngredientSlot.of(pattern, 1)),
                        List.of(OutputSlot.of(redSand, 1))))
                .build();

        // "red_sand" sorts before "sand", but "sand" is raw while "red_sand" takes a recipe step
        assertEquals(sand, index.selectPreferredCandidate(slot));
    }

    // --- loop pruning -------------------------------------------------------------------------------

    private static final ResourceKey IRON = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
    private static final ResourceKey REDSTONE = ResourceKey.item("minecraft:redstone", "Redstone");
    private static final ResourceKey ABSOLUTE = ResourceKey.item(
            "mekanism_extras:absolute_universal_cable", "Absolute Universal Cable");
    private static final ResourceKey OVERCLOCKED = ResourceKey.item(
            "evolvedmekanism:overclocked_universal_cable", "Overclocked Universal Cable");

    private static NormalizedRecipe recipe(String id, ResourceKey machine, List<IngredientSlot> inputs,
                                           List<OutputSlot> outputs) {
        return new NormalizedRecipe(id, "minecraft:crafting", "Crafting", machine, inputs, outputs,
                ProcessSpec.unknown(), "jei", 10);
    }

    /** The Extraordinary Energy cable_convert.js shape: 1:1 shapeless conversions both ways, iron + redstone for absolute. */
    static List<NormalizedRecipe> cableConversionRecipes(String conversionNamespace) {
        return List.of(
                recipe("mekanism_extras:absolute_universal_cable", null,
                        List.of(IngredientSlot.of(IRON, 8), IngredientSlot.of(REDSTONE, 1)),
                        List.of(OutputSlot.of(ABSOLUTE, 8))),
                recipe(conversionNamespace + ":cable_convert/overclocked_to_absolute", null,
                        List.of(IngredientSlot.of(OVERCLOCKED, 1)),
                        List.of(OutputSlot.of(ABSOLUTE, 1))),
                recipe(conversionNamespace + ":cable_convert/absolute_to_overclocked", null,
                        List.of(IngredientSlot.of(ABSOLUTE, 1)),
                        List.of(OutputSlot.of(OVERCLOCKED, 1)))
        );
    }

    @Test
    void mutualCableConversionPrefersIronAndRedstoneWhicheverRecipeIdSortsFirst() {
        for (String namespace : List.of("aaa", "zzz")) {
            RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(cableConversionRecipes(namespace)).build();

            assertEquals(1, index.minimumSteps(ABSOLUTE).orElseThrow());
            assertEquals(2, index.minimumSteps(OVERCLOCKED).orElseThrow());

            RecipeSelection absolute = index.selectRecipe(ABSOLUTE, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
            assertEquals("mekanism_extras:absolute_universal_cable", absolute.recipe().orElseThrow().recipeId(),
                    "namespace " + namespace);
            assertEquals(RecipeSelection.Outcome.ACYCLIC, absolute.outcome());

            List<RecipeCandidate> candidates = index.assessCandidates(ABSOLUTE, Set.of());
            RecipeCandidate conversion = candidates.stream()
                    .filter(c -> c.recipe().recipeId().endsWith("overclocked_to_absolute"))
                    .findFirst().orElseThrow();
            assertEquals(RecipeCandidate.LoopStatus.CONVERSION, conversion.loop());
            assertTrue(candidates.stream()
                    .filter(c -> c.recipe().recipeId().equals("mekanism_extras:absolute_universal_cable"))
                    .noneMatch(RecipeCandidate::loops));

            // Charting the overclocked cable goes through absolute, which is made from iron and redstone
            RecipeSelection overclocked = index.selectRecipe(OVERCLOCKED, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
            assertEquals(RecipeSelection.Outcome.ACYCLIC, overclocked.outcome());
            assertEquals("mekanism_extras:absolute_universal_cable",
                    index.selectBestRecipe(ABSOLUTE, Set.of(OVERCLOCKED), Map.of()).orElseThrow().recipeId());
        }
    }

    @Test
    void pinnedConversionStillWinsOverLoopAvoidance() {
        RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(cableConversionRecipes("zzz")).build();
        RecipeSelection pinned = index.selectRecipe(ABSOLUTE, Set.of(),
                Map.of(ABSOLUTE, "zzz:cable_convert/overclocked_to_absolute"), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.OVERRIDE, pinned.outcome());
        assertEquals("zzz:cable_convert/overclocked_to_absolute", pinned.recipe().orElseThrow().recipeId());
    }

    @Test
    void ingotBlockOnlyLoopIsTreatedAsRawMaterial() {
        ResourceKey ingot = ResourceKey.item("test:ingot", "Ingot");
        ResourceKey block = ResourceKey.item("test:block", "Block");
        ResourceKey stick = ResourceKey.item("minecraft:stick", "Stick");
        ResourceKey tool = ResourceKey.item("test:tool", "Tool");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("test:unpack", null, List.of(IngredientSlot.of(block, 1)),
                        List.of(OutputSlot.of(ingot, 9))))
                .addRecipe(recipe("test:pack", null, List.of(IngredientSlot.of(ingot, 9)),
                        List.of(OutputSlot.of(block, 1))))
                .addRecipe(recipe("test:tool", null,
                        List.of(IngredientSlot.of(ingot, 2), IngredientSlot.of(stick, 1)),
                        List.of(OutputSlot.of(tool, 1))))
                .build();

        assertTrue(index.minimumSteps(ingot).isEmpty());
        assertTrue(index.minimumSteps(block).isEmpty());

        // The tool's recipe is not a loop: the ingot's own loop does not reach the tool
        RecipeSelection toolSel = index.selectRecipe(tool, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.ACYCLIC, toolSel.outcome());

        RecipeSelection ingotSel = index.selectRecipe(ingot, Set.of(tool), Map.of(), RecipeTierPolicy.STANDARD);
        assertTrue(ingotSel.recipe().isEmpty());
        assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP, ingotSel.outcome());
        assertTrue(index.selectBestRecipe(block, Set.of(), Map.of()).isEmpty());
    }

    @Test
    void productiveLoopWithOutsideInputStaysSelectable() {
        ResourceKey target = ResourceKey.item("test:target", "Target");
        ResourceKey seed = ResourceKey.item("test:seed", "Seed");
        ResourceKey water = ResourceKey.fluid("minecraft:water", "Water");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("test:grow", null,
                        List.of(IngredientSlot.of(seed, 1), IngredientSlot.of(water, 100)),
                        List.of(OutputSlot.of(target, 1))))
                .addRecipe(recipe("test:split", null, List.of(IngredientSlot.of(target, 1)),
                        List.of(OutputSlot.of(seed, 2))))
                .build();

        RecipeSelection root = index.selectRecipe(target, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.FEEDBACK_LOOP, root.outcome());
        assertEquals("test:grow", root.recipe().orElseThrow().recipeId());
        // Below the target, the seed's loop closes at an ancestor that already accepted it
        RecipeSelection below = index.selectRecipe(seed, Set.of(target), Map.of(), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.FEEDBACK_LOOP, below.outcome());
        assertEquals("test:split", below.recipe().orElseThrow().recipeId());
    }

    @Test
    void enrichedConversionAtTheTargetsStepCountIsSafeWithoutSearch() {
        ResourceKey redstoneBlock = ResourceKey.item("minecraft:redstone_block", "Block of Redstone");
        ResourceKey enriched = ResourceKey.item("mekanism:enriched_redstone", "Enriched Redstone");
        ResourceKey redstoneChem = ResourceKey.chemical("mekanism:redstone", "Redstone");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("mekanism:enriching/enriched/redstone", "mekanism:enriching",
                        "Enrichment Chamber", null, List.of(IngredientSlot.of(REDSTONE, 1)),
                        List.of(OutputSlot.of(enriched, 1)), ProcessSpec.unknown(), "jei", 10))
                .addRecipe(new NormalizedRecipe("minecraft:redstone_block", "minecraft:crafting",
                        "Crafting", null, List.of(IngredientSlot.of(REDSTONE, 9)),
                        List.of(OutputSlot.of(redstoneBlock, 1)), ProcessSpec.unknown(), "jei", 10))
                .addRecipe(new NormalizedRecipe("mekanism:chemical_conversion/redstone/from_dust",
                        "mekanism:chemical_conversion", "Chemical Conversion", null,
                        List.of(IngredientSlot.of(REDSTONE, 1)), List.of(OutputSlot.of(redstoneChem, 10)),
                        ProcessSpec.unknown(), "jei", 10))
                .addRecipe(new NormalizedRecipe("mekanism:chemical_conversion/redstone/from_enriched",
                        "mekanism:chemical_conversion", "Chemical Conversion", null,
                        List.of(IngredientSlot.of(enriched, 1)), List.of(OutputSlot.of(redstoneChem, 80)),
                        ProcessSpec.unknown(), "jei", 10))
                .addRecipe(new NormalizedRecipe("mekanism:chemical_conversion/redstone/from_block",
                        "mekanism:chemical_conversion", "Chemical Conversion", null,
                        List.of(IngredientSlot.of(redstoneBlock, 1)), List.of(OutputSlot.of(redstoneChem, 90)),
                        ProcessSpec.unknown(), "jei", 10))
                .build();

        assertEquals(1, index.minimumSteps(redstoneChem).orElseThrow());
        assertEquals(1, index.minimumSteps(enriched).orElseThrow());
        assertTrue(index.assessCandidates(redstoneChem, Set.of()).stream().noneMatch(RecipeCandidate::loops));
        assertEquals("mekanism:chemical_conversion/redstone/from_enriched",
                index.selectBestRecipe(redstoneChem, Set.of(), Map.of()).orElseThrow().recipeId());
    }

    // --- standard vs advanced-machine recipes --------------------------------------------------------

    @Test
    void classifiesAdvancedMachineShortcutsAndAppliesTierPolicy() {
        ResourceKey iron = IRON;
        ResourceKey ore = ResourceKey.item("test:raw_ore", "Raw Ore");
        ResourceKey dust = ResourceKey.item("test:dust", "Dust");
        ResourceKey target = ResourceKey.item("test:crystal", "Crystal");
        ResourceKey basicMachine = ResourceKey.item("test:basic_machine", "Basic Machine");
        ResourceKey part1 = ResourceKey.item("test:part1", "Part 1");
        ResourceKey part2 = ResourceKey.item("test:part2", "Part 2");
        ResourceKey part3 = ResourceKey.item("test:part3", "Part 3");
        ResourceKey part4 = ResourceKey.item("test:part4", "Part 4");
        ResourceKey astralMachine = ResourceKey.item("astral_mekanism:astral_machine", "Astral Machine");

        List<NormalizedRecipe> recipes = List.of(
                recipe("test:basic_machine", null, List.of(IngredientSlot.of(iron, 4)),
                        List.of(OutputSlot.of(basicMachine, 1))),
                recipe("test:part1", null, List.of(IngredientSlot.of(iron, 1)), List.of(OutputSlot.of(part1, 1))),
                recipe("test:part2", null, List.of(IngredientSlot.of(part1, 1)), List.of(OutputSlot.of(part2, 1))),
                recipe("test:part3", null, List.of(IngredientSlot.of(part2, 1)), List.of(OutputSlot.of(part3, 1))),
                recipe("test:part4", null, List.of(IngredientSlot.of(part3, 1)), List.of(OutputSlot.of(part4, 1))),
                recipe("test:astral_machine", null, List.of(IngredientSlot.of(part4, 1)),
                        List.of(OutputSlot.of(astralMachine, 1))),
                recipe("test:dust", basicMachine, List.of(IngredientSlot.of(ore, 1)), List.of(OutputSlot.of(dust, 2))),
                recipe("test:crystal_standard", basicMachine, List.of(IngredientSlot.of(dust, 1)),
                        List.of(OutputSlot.of(target, 1))),
                new NormalizedRecipe("test:crystal_astral_from_ore", "astral:infuse", "Astral", astralMachine,
                        List.of(IngredientSlot.of(ore, 1)), List.of(OutputSlot.of(target, 3)),
                        ProcessSpec.unknown(), "jei", 20),
                new NormalizedRecipe("test:crystal_astral_from_dust", "astral:infuse", "Astral", astralMachine,
                        List.of(IngredientSlot.of(dust, 1)), List.of(OutputSlot.of(target, 2)),
                        ProcessSpec.unknown(), "jei", 30)
        );
        RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(recipes).build();

        Map<String, RecipeCandidate> byId = new java.util.HashMap<>();
        for (RecipeCandidate c : index.assessCandidates(target, Set.of())) {
            byId.put(c.recipe().recipeId(), c);
        }
        assertEquals(1, byId.get("test:crystal_standard").machineLevel().orElseThrow());
        assertEquals(5, byId.get("test:crystal_astral_from_ore").machineLevel().orElseThrow());
        assertEquals(RecipeTier.STANDARD, byId.get("test:crystal_standard").tier());
        assertEquals(RecipeTier.SHORTCUT, byId.get("test:crystal_astral_from_ore").tier());
        assertEquals(RecipeTier.ADVANCED, byId.get("test:crystal_astral_from_dust").tier());
        assertEquals(1, byId.get("test:crystal_astral_from_ore").recipeSteps().orElseThrow());
        assertEquals(2, byId.get("test:crystal_standard").recipeSteps().orElseThrow());

        // The astral recipes score higher, but the standard policy keeps the shallow machine
        assertEquals("test:crystal_standard",
                index.selectRecipe(target, Set.of(), Map.of(), RecipeTierPolicy.STANDARD).recipe().orElseThrow().recipeId());
        assertEquals("test:crystal_standard", index.selectBestRecipe(target, Set.of(), Map.of()).orElseThrow().recipeId());
        // Allowing shortcuts picks the shorter astral recipe, never the advanced one that saves no step
        assertEquals("test:crystal_astral_from_ore",
                index.selectRecipe(target, Set.of(), Map.of(), RecipeTierPolicy.ALLOW_SHORTCUT)
                        .recipe().orElseThrow().recipeId());

        // A larger threshold makes every recipe standard; the score then decides
        RecipeGraphIndex lenient = RecipeGraphIndex.builder().advancedMachineThreshold(5).addAll(recipes).build();
        assertTrue(lenient.assessCandidates(target, Set.of()).stream().allMatch(c -> c.tier() == RecipeTier.STANDARD));
        assertEquals("test:crystal_astral_from_dust",
                lenient.selectBestRecipe(target, Set.of(), Map.of()).orElseThrow().recipeId());
    }

    // --- world materials that a mod also lets you craft (Mekanism 10.4 shapes) -----------------------

    static final ResourceKey COBBLESTONE = ResourceKey.item("minecraft:cobblestone", "Cobblestone");
    static final ResourceKey STONE = ResourceKey.item("minecraft:stone", "Stone");
    static final ResourceKey RAW_IRON = ResourceKey.item("minecraft:raw_iron", "Raw Iron");
    static final ResourceKey RAW_IRON_BLOCK = ResourceKey.item("minecraft:raw_iron_block", "Block of Raw Iron");
    static final ResourceKey IRON_ORE = ResourceKey.item("minecraft:iron_ore", "Iron Ore");
    static final ResourceKey REDSTONE_ORE = ResourceKey.item("minecraft:redstone_ore", "Redstone Ore");
    static final ResourceKey REDSTONE_BLOCK = ResourceKey.item("minecraft:redstone_block", "Block of Redstone");

    /** Cobblestone/stone, raw iron/its block and redstone/its block only convert into each other. */
    static List<NormalizedRecipe> worldLoopRecipes() {
        return List.of(
                recipe("mekanism:crushing/stone/to_cobblestone", null, List.of(IngredientSlot.of(STONE, 1)),
                        List.of(OutputSlot.of(COBBLESTONE, 1))),
                recipe("minecraft:stone", null, List.of(IngredientSlot.of(COBBLESTONE, 1)),
                        List.of(OutputSlot.of(STONE, 1))),
                recipe("minecraft:raw_iron_block", null, List.of(IngredientSlot.of(RAW_IRON, 9)),
                        List.of(OutputSlot.of(RAW_IRON_BLOCK, 1))),
                recipe("minecraft:raw_iron", null, List.of(IngredientSlot.of(RAW_IRON_BLOCK, 1)),
                        List.of(OutputSlot.of(RAW_IRON, 9))),
                // Mekanism turns materials back into ore with cobblestone, and the ore back into the material
                recipe("mekanism:processing/iron/ore/from_raw", null,
                        List.of(IngredientSlot.of(RAW_IRON, 8), IngredientSlot.of(COBBLESTONE, 1)),
                        List.of(OutputSlot.of(IRON_ORE, 1))),
                recipe("mekanism:processing/redstone/to_ore", null,
                        List.of(IngredientSlot.of(REDSTONE, 16), IngredientSlot.of(COBBLESTONE, 1)),
                        List.of(OutputSlot.of(REDSTONE_ORE, 1))),
                recipe("mekanism:processing/redstone/from_ore", null, List.of(IngredientSlot.of(REDSTONE_ORE, 1)),
                        List.of(OutputSlot.of(REDSTONE, 12))),
                recipe("minecraft:redstone_block", null, List.of(IngredientSlot.of(REDSTONE, 9)),
                        List.of(OutputSlot.of(REDSTONE_BLOCK, 1))),
                recipe("minecraft:redstone", null, List.of(IngredientSlot.of(REDSTONE_BLOCK, 1)),
                        List.of(OutputSlot.of(REDSTONE, 9))),
                // Recipe IDs sort the ore route first; only the step count can prefer the raw route
                recipe("minecraft:iron_ingot_from_blasting_iron_ore", null, List.of(IngredientSlot.of(IRON_ORE, 1)),
                        List.of(OutputSlot.of(IRON, 1))),
                recipe("minecraft:iron_ingot_from_smelting_raw_iron", null, List.of(IngredientSlot.of(RAW_IRON, 1)),
                        List.of(OutputSlot.of(IRON, 1)))
        );
    }

    @Test
    void closedLoopsRankAsRawMaterialSoTheRawRouteWins() {
        RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(worldLoopRecipes()).build();

        // Loop detection keeps the strict count; ranking counts the closed loops as raw material
        assertTrue(index.minimumSteps(RAW_IRON).isEmpty());
        assertEquals(0, index.rankSteps(RAW_IRON).orElseThrow());
        assertEquals(0, index.rankSteps(COBBLESTONE).orElseThrow());
        assertEquals(1, index.rankSteps(IRON_ORE).orElseThrow());
        assertEquals(1, index.rankSteps(IRON).orElseThrow());

        assertEquals("minecraft:iron_ingot_from_smelting_raw_iron",
                index.selectBestRecipe(IRON, Set.of(), Map.of()).orElseThrow().recipeId());
        // A tag of ore and raw iron picks the raw iron, which is fewer steps from raw material
        IngredientSlot ironSource = IngredientSlot.tag("test:iron_sources", List.of(IRON_ORE, RAW_IRON), BigRational.ONE);
        assertEquals(RAW_IRON, index.selectPreferredCandidate(ironSource));
    }

    @Test
    void lossyOreLoopIsNotAFeedbackLoop() {
        RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(worldLoopRecipes()).build();

        // 16 redstone + cobblestone -> 1 ore -> 12 redstone loses redstone: redstone is a raw material
        RecipeSelection redstone = index.selectRecipe(REDSTONE, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
        assertTrue(redstone.recipe().isEmpty());
        assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP, redstone.outcome());
        assertTrue(index.assessCandidates(REDSTONE, Set.of()).stream()
                .noneMatch(c -> c.loop() == RecipeCandidate.LoopStatus.FEEDBACK));
        // Charting the ore itself does not loop through redstone either
        RecipeSelection ore = index.selectRecipe(REDSTONE_ORE, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP, ore.outcome());
    }

    @Test
    void oreLoopThatGainsMaterialStaysAFeedbackLoop() {
        ResourceKey gem = ResourceKey.item("test:gem", "Gem");
        ResourceKey gemOre = ResourceKey.item("test:gem_ore", "Gem Ore");
        List<NormalizedRecipe> recipes = new java.util.ArrayList<>(worldLoopRecipes());
        recipes.add(recipe("test:gem_to_ore", null,
                List.of(IngredientSlot.of(gem, 2), IngredientSlot.of(COBBLESTONE, 1)), List.of(OutputSlot.of(gemOre, 1))));
        recipes.add(recipe("test:gem_from_ore", null, List.of(IngredientSlot.of(gemOre, 1)),
                List.of(OutputSlot.of(gem, 3))));
        RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(recipes).build();

        RecipeSelection gemSel = index.selectRecipe(gem, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.FEEDBACK_LOOP, gemSel.outcome());
        assertEquals("test:gem_from_ore", gemSel.recipe().orElseThrow().recipeId());
    }

    // --- end-game machines that also make a looped material (A1) ------------------------------------

    static final ResourceKey LOG = ResourceKey.item("minecraft:oak_log", "Oak Log");
    static final ResourceKey CRAFTING_TABLE = ResourceKey.item("minecraft:crafting_table", "Crafting Table");
    static final ResourceKey COMPRESSOR = ResourceKey.item("mekanism:osmium_compressor", "Osmium Compressor");
    static final ResourceKey NUCLEOSYNTHESIZER = ResourceKey.item(
            "mekanism:antiprotonic_nucleosynthesizer", "Antiprotonic Nucleosynthesizer");
    static final ResourceKey RED_WOOL = ResourceKey.item("minecraft:red_wool", "Red Wool");
    static final ResourceKey ANTIMATTER = ResourceKey.gas("mekanism:antimatter", "Antimatter");
    static final ResourceKey NUCLEAR_WASTE = ResourceKey.gas("mekanism:nuclear_waste", "Nuclear Waste");
    static final ResourceKey REFINED_OBSIDIAN = ResourceKey.item("mekanism:ingot_refined_obsidian", "Refined Obsidian Ingot");
    static final ResourceKey REFINED_OBSIDIAN_BLOCK = ResourceKey.item("mekanism:block_refined_obsidian", "Refined Obsidian Block");
    static final ResourceKey REFINED_OBSIDIAN_DUST = ResourceKey.item("mekanism:dust_refined_obsidian", "Refined Obsidian Dust");
    static final ResourceKey OSMIUM_GAS = ResourceKey.gas("mekanism:osmium", "Osmium");
    static final ResourceKey CIRCUIT = ResourceKey.item("mekanism:basic_control_circuit", "Basic Control Circuit");

    /**
     * {@link #worldLoopRecipes} plus machines: crafting table at level 1, osmium compressor at 4 and nucleosynthesizer
     * at 5 (threshold 3). The redstone block and diamond come from 9 redstone / the block at the crafting table or from
     * the nucleosynthesizer; refined obsidian comes from its dust in the compressor or from its block at the table.
     */
    static List<NormalizedRecipe> endGameMachineRecipes() {
        ResourceKey part1 = ResourceKey.item("test:part1", "Part 1");
        ResourceKey part2 = ResourceKey.item("test:part2", "Part 2");
        ResourceKey part3 = ResourceKey.item("test:part3", "Part 3");
        ResourceKey part4 = ResourceKey.item("test:part4", "Part 4");
        List<NormalizedRecipe> recipes = new java.util.ArrayList<>();
        for (NormalizedRecipe r : worldLoopRecipes()) {
            boolean storage = r.recipeId().equals("minecraft:redstone_block") || r.recipeId().equals("minecraft:redstone");
            recipes.add(storage ? recipe(r.recipeId(), CRAFTING_TABLE, r.inputs(), r.outputs()) : r);
        }
        recipes.add(recipe("minecraft:crafting_table", null, List.of(IngredientSlot.of(LOG, 1)),
                List.of(OutputSlot.of(CRAFTING_TABLE, 1))));
        recipes.add(recipe("test:part1", null, List.of(IngredientSlot.of(LOG, 1)), List.of(OutputSlot.of(part1, 1))));
        recipes.add(recipe("test:part2", null, List.of(IngredientSlot.of(part1, 1)), List.of(OutputSlot.of(part2, 1))));
        recipes.add(recipe("test:part3", null, List.of(IngredientSlot.of(part2, 1)), List.of(OutputSlot.of(part3, 1))));
        recipes.add(recipe("test:part4", null, List.of(IngredientSlot.of(part3, 1)), List.of(OutputSlot.of(part4, 1))));
        recipes.add(recipe("mekanism:osmium_compressor", null, List.of(IngredientSlot.of(part3, 1)),
                List.of(OutputSlot.of(COMPRESSOR, 1))));
        recipes.add(recipe("mekanism:antiprotonic_nucleosynthesizer", null, List.of(IngredientSlot.of(part4, 1)),
                List.of(OutputSlot.of(NUCLEOSYNTHESIZER, 1))));
        // Antimatter comes from nuclear waste (polonium and the SPS folded into one step)
        recipes.add(recipe("mekanism:sps/antimatter", null, List.of(IngredientSlot.of(NUCLEAR_WASTE, 20000)),
                List.of(OutputSlot.of(ANTIMATTER, 1))));
        recipes.add(recipe("mekanism:nucleosynthesizing/redstone_block", NUCLEOSYNTHESIZER,
                List.of(IngredientSlot.of(RED_WOOL, 1), IngredientSlot.of(ANTIMATTER, 2)),
                List.of(OutputSlot.of(REDSTONE_BLOCK, 1))));
        recipes.add(recipe("mekanism:processing/refined_obsidian/ingot/from_dust", COMPRESSOR,
                List.of(IngredientSlot.of(REFINED_OBSIDIAN_DUST, 1), IngredientSlot.of(OSMIUM_GAS, 1)),
                List.of(OutputSlot.of(REFINED_OBSIDIAN, 1))));
        recipes.add(recipe("mekanism:storage_blocks/refined_obsidian", CRAFTING_TABLE,
                List.of(IngredientSlot.of(REFINED_OBSIDIAN, 9)), List.of(OutputSlot.of(REFINED_OBSIDIAN_BLOCK, 1))));
        recipes.add(recipe("mekanism:processing/refined_obsidian/ingot/from_block", CRAFTING_TABLE,
                List.of(IngredientSlot.of(REFINED_OBSIDIAN_BLOCK, 1)), List.of(OutputSlot.of(REFINED_OBSIDIAN, 9))));
        recipes.add(recipe("mekanism:control_circuit/basic", null,
                List.of(IngredientSlot.of(IRON, 1), IngredientSlot.of(REDSTONE, 2), IngredientSlot.of(REFINED_OBSIDIAN, 1)),
                List.of(OutputSlot.of(CIRCUIT, 1))));
        return recipes;
    }

    @Test
    void standardPolicyIgnoresTheNucleosynthesizerSoRedstoneIsRaw() {
        RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(endGameMachineRecipes()).build();
        NormalizedRecipe nucleo = index.findRecipeById("mekanism:nucleosynthesizing/redstone_block").orElseThrow();
        assertEquals(1, index.machineLevel(index.findRecipeById("minecraft:redstone_block").orElseThrow()).orElseThrow());
        assertEquals(5, index.machineLevel(nucleo).orElseThrow());

        // Standard: the block only converts back to redstone, and the ore route loses redstone
        RecipeSelection redstone = index.selectRecipe(REDSTONE, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP, redstone.outcome());
        assertTrue(index.assessCandidates(REDSTONE, Set.of(), RecipeTierPolicy.STANDARD).stream()
                .allMatch(c -> c.loop() == RecipeCandidate.LoopStatus.CONVERSION));
        // Charting the block itself does not pick the nucleosynthesizer either; a pin still can
        RecipeSelection block = index.selectRecipe(REDSTONE_BLOCK, Set.of(), Map.of(), RecipeTierPolicy.STANDARD);
        assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP, block.outcome());
        RecipeCandidate nucleoCandidate = index.assessCandidates(REDSTONE_BLOCK, Set.of(), RecipeTierPolicy.STANDARD)
                .stream().filter(c -> c.recipe() == nucleo).findFirst().orElseThrow();
        assertEquals(RecipeCandidate.LoopStatus.NONE, nucleoCandidate.loop());
        assertEquals(RecipeTier.ADVANCED, nucleoCandidate.tier());
        assertEquals(RecipeSelection.Outcome.OVERRIDE, index.selectRecipe(REDSTONE_BLOCK, Set.of(),
                Map.of(REDSTONE_BLOCK, nucleo.recipeId()), RecipeTierPolicy.STANDARD).outcome());
        // The two-argument form judges loops as the standard policy does
        assertEquals(index.assessCandidates(REDSTONE, Set.of(), RecipeTierPolicy.STANDARD),
                index.assessCandidates(REDSTONE, Set.of()));

        // Allowing shortcuts keeps the old route: redstone from the block, the block from the nucleosynthesizer
        RecipeSelection shortRedstone = index.selectRecipe(REDSTONE, Set.of(), Map.of(), RecipeTierPolicy.ALLOW_SHORTCUT);
        assertEquals(RecipeSelection.Outcome.ACYCLIC, shortRedstone.outcome());
        assertEquals("minecraft:redstone", shortRedstone.recipe().orElseThrow().recipeId());
        RecipeSelection shortBlock = index.selectRecipe(REDSTONE_BLOCK, Set.of(REDSTONE), Map.of(),
                RecipeTierPolicy.ALLOW_SHORTCUT);
        assertEquals(nucleo, shortBlock.recipe().orElseThrow());
    }

    @Test
    void standardChartDrawsRedstoneAndRefinedObsidianAsRawMaterials() {
        RecipeGraphIndex index = RecipeGraphIndex.builder().addAll(endGameMachineRecipes()).build();
        com.mekaflow.core.graph.FlowGraphSolver solver = new com.mekaflow.core.graph.FlowGraphSolver(index);

        Map<ResourceKey, BigRational> standard = solver.solve(com.mekaflow.core.graph.ChartConfig.builder(CIRCUIT)
                .targetQuantity(1).maxDepth(8).recipeTierPolicy(RecipeTierPolicy.STANDARD).build())
                .summary().netRawMaterials();
        assertEquals(BigRational.of(2), standard.get(REDSTONE));
        assertTrue(!standard.containsKey(NUCLEAR_WASTE) && !standard.containsKey(RED_WOOL), standard.toString());
        // Refined obsidian has the same shape (compressor vs. block at the table): raw too, not its dust
        assertEquals(BigRational.ONE, standard.get(REFINED_OBSIDIAN));
        assertTrue(!standard.containsKey(REFINED_OBSIDIAN_DUST), standard.toString());
        assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP,
                index.selectRecipe(REFINED_OBSIDIAN, Set.of(), Map.of(), RecipeTierPolicy.STANDARD).outcome());

        Map<ResourceKey, BigRational> shortcut = solver.solve(com.mekaflow.core.graph.ChartConfig.builder(CIRCUIT)
                .targetQuantity(1).maxDepth(8).recipeTierPolicy(RecipeTierPolicy.ALLOW_SHORTCUT).build())
                .summary().netRawMaterials();
        assertTrue(!shortcut.containsKey(REDSTONE), shortcut.toString());
        assertTrue(shortcut.containsKey(NUCLEAR_WASTE) && shortcut.containsKey(RED_WOOL), shortcut.toString());
        assertTrue(shortcut.containsKey(REFINED_OBSIDIAN_DUST), shortcut.toString());
    }

    @Test
    void loopThroughAnAncestorIsJudgedByThePathDemandWhenKnown() {
        ResourceKey wool = ResourceKey.item("minecraft:white_wool", "White Wool");
        ResourceKey string = ResourceKey.item("minecraft:string", "String");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:white_wool_from_string", null,
                        List.of(IngredientSlot.of(string, 4)), List.of(OutputSlot.of(wool, 1))))
                .addRecipe(recipe("integrateddynamics:squeezer/wool", null,
                        List.of(IngredientSlot.of(wool, 1)), List.of(OutputSlot.of(string, 2))))
                .build();

        // Demand unknown (the Set overload): a loop closing at an ancestor stays a feedback loop
        assertEquals(RecipeSelection.Outcome.FEEDBACK_LOOP,
                index.selectRecipe(string, Set.of(wool), Map.of(), RecipeTierPolicy.STANDARD).outcome());
        // The chart takes 4 string per wool and the squeezer returns 2: it only loses wool
        assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP,
                index.selectRecipe(string, Map.of(wool, BigRational.of(4)), Map.of(), RecipeTierPolicy.STANDARD).outcome());
        // A path that needs only 1 string per wool makes the same squeezer a gain
        assertEquals(RecipeSelection.Outcome.FEEDBACK_LOOP,
                index.selectRecipe(string, Map.of(wool, BigRational.ONE), Map.of(), RecipeTierPolicy.STANDARD).outcome());
    }
}
