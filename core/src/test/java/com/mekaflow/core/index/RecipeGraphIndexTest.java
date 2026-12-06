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
    void rankCandidatesListsEveryProducerWithTheAutoSelectionFirst() {
        ResourceKey stick = ResourceKey.item("minecraft:stick", "Stick");
        ResourceKey planks = ResourceKey.item("minecraft:oak_planks", "Oak Planks");
        ResourceKey log = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey table = ResourceKey.item("minecraft:crafting_table", "Crafting Table");
        RecipeGraphIndex.Builder builder = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:oak_planks", null,
                        List.of(IngredientSlot.of(log, 1)), List.of(OutputSlot.of(planks, 4))))
                .addRecipe(recipe("minecraft:crafting_table", null,
                        List.of(IngredientSlot.of(planks, 4)), List.of(OutputSlot.of(table, 1))))
                // "z" sorts after every "a" recipe below, as minecraft:stick sorts after many mods' recipes
                .addRecipe(recipe("z:stick", table,
                        List.of(IngredientSlot.of(planks, 2)), List.of(OutputSlot.of(stick, 4))));
        // Far more producers than the inspector used to show, each from a raw material through a far deeper machine
        ResourceKey machine = ResourceKey.item("a:machine", "Machine");
        ResourceKey previous = log;
        for (int i = 0; i < 4; i++) {
            ResourceKey part = ResourceKey.item("a:part_" + i, "Part " + i);
            builder.addRecipe(recipe("a:part_" + i, null, List.of(IngredientSlot.of(previous, 1)),
                    List.of(OutputSlot.of(part, 1))));
            previous = part;
        }
        builder.addRecipe(recipe("a:machine", null, List.of(IngredientSlot.of(previous, 1)),
                List.of(OutputSlot.of(machine, 1))));
        for (int i = 0; i < 40; i++) {
            ResourceKey scrap = ResourceKey.item("a:scrap_" + i, "Scrap " + i);
            builder.addRecipe(recipe(String.format("a:stick_from_scrap_%02d", i), machine,
                    List.of(IngredientSlot.of(scrap, 1)), List.of(OutputSlot.of(stick, 1))));
        }
        RecipeGraphIndex index = builder.build();

        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            List<RecipeCandidate> ranked = index.rankCandidates(stick, Set.of(), policy);
            assertEquals(index.producersOf(stick).size(), ranked.size(), policy.name());
            assertEquals(Set.copyOf(index.producersOf(stick)),
                    Set.copyOf(ranked.stream().map(RecipeCandidate::recipe).toList()), policy.name());
            assertEquals(index.selectRecipe(stick, Set.of(), Map.of(), policy).recipe().orElseThrow(),
                    ranked.get(0).recipe(), policy.name());
        }
        assertEquals("z:stick", index.rankCandidates(stick, Set.of(), RecipeTierPolicy.STANDARD)
                .get(0).recipe().recipeId());
    }

    @Test
    void equalScoresPreferVanillaRecipesOverAModdedRecipeFromARawDrop() {
        ResourceKey stick = ResourceKey.item("minecraft:stick", "Stick");
        ResourceKey oak = ResourceKey.item("minecraft:oak_planks", "Oak Planks");
        ResourceKey birch = ResourceKey.item("minecraft:birch_planks", "Birch Planks");
        ResourceKey oakLog = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey birchLog = ResourceKey.item("minecraft:birch_log", "Birch Log");
        ResourceKey table = ResourceKey.item("minecraft:crafting_table", "Crafting Table");
        // Dropped by breaking blocks: no recipe makes it, so it is a raw material one step from sticks
        ResourceKey strand = ResourceKey.item("twilightforest:root_strand", "Root Strand");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:oak_planks", table,
                        List.of(IngredientSlot.of(oakLog, 1)), List.of(OutputSlot.of(oak, 4))))
                .addRecipe(recipe("minecraft:birch_planks", table,
                        List.of(IngredientSlot.of(birchLog, 1)), List.of(OutputSlot.of(birch, 4))))
                .addRecipe(recipe("minecraft:crafting_table", table,
                        List.of(IngredientSlot.of(oak, 4)), List.of(OutputSlot.of(table, 1))))
                .addRecipe(recipe("minecraft:stick", table,
                        List.of(IngredientSlot.tag("minecraft:planks", List.of(oak, birch), BigRational.of(2))),
                        List.of(OutputSlot.of(stick, 4))))
                .addRecipe(recipe("twilightforest:stick_from_root", table,
                        List.of(IngredientSlot.of(strand, 1)), List.of(OutputSlot.of(stick, 1))))
                .build();

        assertEquals(1, index.recipeSteps(index.findRecipeById("twilightforest:stick_from_root").orElseThrow())
                .orElseThrow());
        assertEquals(2, index.recipeSteps(index.findRecipeById("minecraft:stick").orElseThrow()).orElseThrow());
        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("minecraft:stick", index.selectRecipe(stick, Set.of(), Map.of(), policy)
                    .recipe().orElseThrow().recipeId(), policy.name());
            assertEquals("minecraft:stick", index.rankCandidates(stick, Set.of(), policy)
                    .get(0).recipe().recipeId(), policy.name());
        }
    }

    @Test
    void oneOfALootRollsManyOutcomesIsALastResort() {
        ResourceKey diamond = ResourceKey.item("minecraft:diamond", "Diamond");
        ResourceKey block = ResourceKey.item("minecraft:diamond_block", "Block of Diamond");
        ResourceKey crystal = ResourceKey.item("test:crystal", "Crystal");
        ResourceKey sand = ResourceKey.item("minecraft:sand", "Sand");
        ResourceKey sherd = ResourceKey.item("minecraft:prize_pottery_sherd", "Prize Pottery Sherd");
        ResourceKey tnt = ResourceKey.item("minecraft:tnt", "TNT");
        ResourceKey emerald = ResourceKey.item("minecraft:emerald", "Emerald");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                // A viewer lists every outcome of the roll as a sure output: one step from raw sand
                .addRecipe(recipe("ars_nouveau:alakarkinos/desert_pyramid", null, List.of(IngredientSlot.of(sand, 1)),
                        List.of(OutputSlot.of(sherd, 1), OutputSlot.of(tnt, 1), OutputSlot.of(diamond, 1),
                                OutputSlot.of(emerald, 1))))
                // Unpacking a block scores lower and is further from raw materials, but makes diamonds for sure
                .addRecipe(recipe("minecraft:diamond", null, List.of(IngredientSlot.of(block, 1)),
                        List.of(OutputSlot.of(diamond, 9))))
                .addRecipe(recipe("test:diamond_block", null, List.of(IngredientSlot.of(crystal, 1)),
                        List.of(OutputSlot.of(block, 1))))
                .build();

        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("minecraft:diamond", index.selectRecipe(diamond, Set.of(), Map.of(), policy)
                    .recipe().orElseThrow().recipeId(), policy.name());
            assertEquals("minecraft:diamond", index.rankCandidates(diamond, Set.of(), policy)
                    .get(0).recipe().recipeId(), policy.name());
        }
        // The roll is still the only way to its first outcome
        assertEquals("ars_nouveau:alakarkinos/desert_pyramid", index.selectRecipe(sherd, Set.of(), Map.of(),
                RecipeTierPolicy.STANDARD).recipe().orElseThrow().recipeId());
    }

    @Test
    void drainingATankThatComesBackIsALastResort() {
        ResourceKey acid = ResourceKey.fluid("test:acid", "Acid");
        ResourceKey tank = ResourceKey.item("test:creative_tank", "Creative Tank");
        ResourceKey dust = ResourceKey.item("test:sulfur_dust", "Sulfur Dust");
        ResourceKey ore = ResourceKey.item("test:sulfur_ore", "Sulfur Ore");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                // The viewer drops the tank's contents: the same tank comes back, and acid appears from nothing
                .addRecipe(recipe("create:empty_creative_tank_of_acid", null, List.of(IngredientSlot.of(tank, 1)),
                        List.of(OutputSlot.of(acid, 1000), OutputSlot.of(tank, 1))))
                // The real way is two steps deeper
                .addRecipe(recipe("test:acid_from_dust", null, List.of(IngredientSlot.of(dust, 1)),
                        List.of(OutputSlot.of(acid, 100))))
                .addRecipe(recipe("test:dust_from_ore", null, List.of(IngredientSlot.of(ore, 1)),
                        List.of(OutputSlot.of(dust, 2))))
                .build();

        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("test:acid_from_dust", index.selectRecipe(acid, Set.of(), Map.of(), policy)
                    .recipe().orElseThrow().recipeId(), policy.name());
            assertEquals("test:acid_from_dust", index.rankCandidates(acid, Set.of(), policy)
                    .get(0).recipe().recipeId(), policy.name());
        }
        // Pinned, it is still used
        assertEquals("create:empty_creative_tank_of_acid", index.selectRecipe(acid, Set.of(),
                Map.of(acid, "create:empty_creative_tank_of_acid"), RecipeTierPolicy.STANDARD)
                .recipe().orElseThrow().recipeId());
    }

    /**
     * The Iron's Spells alchemist cauldron: melting a scroll makes ink of any rarity from the very same materials
     * (the viewer drops the scroll's rarity), so it is a last resort next to upgrading the ink one rarity up.
     */
    @Test
    void recipesMakingDifferentThingsFromTheSameMaterialsAreALastResort() {
        String category = "irons_spellbooks:alchemist_cauldron";
        ResourceKey scroll = ResourceKey.item("irons_spellbooks:scroll", "Scroll");
        ResourceKey water = ResourceKey.fluid("minecraft:water", "Water");
        ResourceKey tank = ResourceKey.item("mekanism:creative_fluid_tank", "Creative Fluid Tank");
        String[] rarities = {"common", "uncommon", "rare", "epic", "legendary"};
        String[] scrollIds = {"#b569508a", "#aab60816", "#86b662c2", "#21c26470", "#0d1a5cc2"};
        String[] upgradeIds = {null, "#7162c2a9", "#32a752c3", "#ecb5f3da", "#33bcc5fd"};
        ResourceKey[] metals = {null, ResourceKey.item("minecraft:copper_ingot", "Copper Ingot"), IRON,
                ResourceKey.item("minecraft:gold_ingot", "Gold Ingot"),
                ResourceKey.item("minecraft:amethyst_shard", "Amethyst Shard")};
        ResourceKey[] inks = new ResourceKey[rarities.length];
        RecipeGraphIndex.Builder builder = RecipeGraphIndex.builder();
        for (int i = 0; i < rarities.length; i++) {
            inks[i] = ResourceKey.fluid("irons_spellbooks:" + rarities[i] + "_ink", rarities[i] + " Ink");
            builder.addRecipe(new NormalizedRecipe("jei:" + category + scrollIds[i], category, "Cauldron", null,
                    List.of(IngredientSlot.of(scroll, 1), IngredientSlot.of(water, 250)),
                    List.of(OutputSlot.of(inks[i], 250)), ProcessSpec.unknown(), "jei", 10));
            // The viewer drops the creative tank's contents: ink from nothing
            builder.addRecipe(new NormalizedRecipe("create:empty_creative_fluid_tank_of_" + rarities[i] + "_ink",
                    "create:draining", "Draining", null, List.of(IngredientSlot.of(tank, 1)),
                    List.of(OutputSlot.of(inks[i], 1000), OutputSlot.of(tank, 1)), ProcessSpec.unknown(), "jei", 10));
        }
        for (int i = 1; i < rarities.length; i++) {
            builder.addRecipe(new NormalizedRecipe("jei:" + category + upgradeIds[i], category, "Cauldron", null,
                    List.of(IngredientSlot.of(metals[i], 1), IngredientSlot.of(inks[i - 1], 1000)),
                    List.of(OutputSlot.of(inks[i], 250)), ProcessSpec.unknown(), "jei", 10));
        }
        RecipeGraphIndex index = builder.build();

        for (int i = 1; i < rarities.length; i++) {
            for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
                String label = rarities[i] + " " + policy.name();
                assertEquals("jei:" + category + upgradeIds[i], index.selectRecipe(inks[i], Set.of(), Map.of(),
                        policy).recipe().orElseThrow().recipeId(), label);
                assertEquals("jei:" + category + upgradeIds[i], index.rankCandidates(inks[i], Set.of(), policy)
                        .get(0).recipe().recipeId(), label);
            }
            // Pinned, melting a scroll is still used
            assertEquals("jei:" + category + scrollIds[i], index.selectRecipe(inks[i], Set.of(),
                    Map.of(inks[i], "jei:" + category + scrollIds[i]), RecipeTierPolicy.STANDARD)
                    .recipe().orElseThrow().recipeId(), rarities[i]);
        }
        // Common ink has no upgrade: melting a scroll still beats draining a creative tank, which makes it from nothing
        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("jei:" + category + scrollIds[0], index.selectRecipe(inks[0], Set.of(), Map.of(),
                    policy).recipe().orElseThrow().recipeId(), policy.name());
        }
    }

    /** Crafting drops the pattern, so stairs and a wall from six blocks are not ambiguous materials. */
    @Test
    void craftingFromTheSameMaterialsIsNotALastResort() {
        ResourceKey mossy = ResourceKey.item("minecraft:mossy_cobblestone", "Mossy Cobblestone");
        ResourceKey stairs = ResourceKey.item("minecraft:mossy_cobblestone_stairs", "Mossy Cobblestone Stairs");
        ResourceKey wall = ResourceKey.item("minecraft:mossy_cobblestone_wall", "Mossy Cobblestone Wall");
        ResourceKey plainStairs = ResourceKey.item("minecraft:cobblestone_stairs", "Cobblestone Stairs");
        ResourceKey moss = ResourceKey.item("minecraft:moss_block", "Moss Block");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:mossy_cobblestone_stairs", null, List.of(IngredientSlot.of(mossy, 6)),
                        List.of(OutputSlot.of(stairs, 4))))
                .addRecipe(recipe("minecraft:mossy_cobblestone_wall", null, List.of(IngredientSlot.of(mossy, 6)),
                        List.of(OutputSlot.of(wall, 6))))
                .addRecipe(new NormalizedRecipe("mekanism:metallurgic_infusing/mossy/cobblestone_stairs",
                        "mekanism:metallurgic_infusing", "Infuser", null,
                        List.of(IngredientSlot.of(plainStairs, 1), IngredientSlot.of(moss, 1)),
                        List.of(OutputSlot.of(stairs, 1)), ProcessSpec.unknown(), "jei", 10))
                .build();

        assertEquals("minecraft:mossy_cobblestone_stairs", index.selectRecipe(stairs, Set.of(), Map.of(),
                RecipeTierPolicy.STANDARD).recipe().orElseThrow().recipeId());
    }

    /**
     * The sulfuric acid shape: the liquid comes only from condensing the gas back and from draining a creative tank,
     * so evaporating it is a round trip, however close the drain makes it look. The gas is made by infusing.
     */
    @Test
    void evaporatingALiquidThatOnlyComesFromItsGasIsLeftOut() {
        ResourceKey gas = ResourceKey.chemical("mekanism:sulfuric_acid", "Sulfuric Acid");
        ResourceKey liquid = ResourceKey.fluid("mekanism:sulfuric_acid", "Liquid Sulfuric Acid");
        ResourceKey tank = ResourceKey.item("mekanism:creative_fluid_tank", "Creative Fluid Tank");
        ResourceKey trioxide = ResourceKey.chemical("mekanism:sulfur_trioxide", "Sulfur Trioxide");
        ResourceKey dioxide = ResourceKey.chemical("mekanism:sulfur_dioxide", "Sulfur Dioxide");
        ResourceKey vapor = ResourceKey.chemical("mekanism:water_vapor", "Water Vapor");
        ResourceKey water = ResourceKey.fluid("minecraft:water", "Water");
        ResourceKey sulfur = ResourceKey.item("mekanism:dust_sulfur", "Sulfur Dust");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("mekanism:/condensentrating/rotary/sulfuric_acid", null,
                        List.of(IngredientSlot.of(gas, 1)), List.of(OutputSlot.of(liquid, 1))))
                .addRecipe(recipe("mekanism:/decondensentrating/rotary/sulfuric_acid", null,
                        List.of(IngredientSlot.of(liquid, 1)), List.of(OutputSlot.of(gas, 1))))
                .addRecipe(recipe("create:empty_mekanism_creative_fluid_tank_of_mekanism_sulfuric_acid", null,
                        List.of(IngredientSlot.of(tank, 1)),
                        List.of(OutputSlot.of(liquid, 1000), OutputSlot.of(tank, 1))))
                .addRecipe(recipe("mekanism:chemical_infusing/sulfuric_acid", null,
                        List.of(IngredientSlot.of(trioxide, 1), IngredientSlot.of(vapor, 1)),
                        List.of(OutputSlot.of(gas, 1))))
                .addRecipe(recipe("mekanism:chemical_infusing/sulfur_trioxide", null,
                        List.of(IngredientSlot.of(dioxide, 1)), List.of(OutputSlot.of(trioxide, 1))))
                .addRecipe(recipe("mekanism:oxidizing/sulfur_dioxide", null,
                        List.of(IngredientSlot.of(sulfur, 1)), List.of(OutputSlot.of(dioxide, 100))))
                // Water is really made, so evaporating it into vapor stays
                .addRecipe(recipe("minecraft:water_from_ice", null,
                        List.of(IngredientSlot.of(ResourceKey.item("minecraft:ice", "Ice"), 1)),
                        List.of(OutputSlot.of(water, 1000))))
                .addRecipe(recipe("mekanism:/condensentrating/rotary/water_vapor", null,
                        List.of(IngredientSlot.of(vapor, 1)), List.of(OutputSlot.of(water, 1))))
                .addRecipe(recipe("mekanism:/decondensentrating/rotary/water_vapor", null,
                        List.of(IngredientSlot.of(water, 1)), List.of(OutputSlot.of(vapor, 1))))
                .build();

        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("mekanism:chemical_infusing/sulfuric_acid", index.selectRecipe(gas, Set.of(), Map.of(),
                    policy).recipe().orElseThrow().recipeId(), policy.name());
            List<RecipeCandidate> ranked = index.rankCandidates(gas, Set.of(), policy);
            assertEquals("mekanism:chemical_infusing/sulfuric_acid", ranked.get(0).recipe().recipeId(), policy.name());
            assertEquals("mekanism:/decondensentrating/rotary/sulfuric_acid",
                    ranked.get(ranked.size() - 1).recipe().recipeId(), policy.name());
            // The gas is really made, so condensing it is how to get the liquid
            assertEquals("mekanism:/condensentrating/rotary/sulfuric_acid", index.selectRecipe(liquid, Set.of(),
                    Map.of(), policy).recipe().orElseThrow().recipeId(), policy.name());
            assertEquals("mekanism:/decondensentrating/rotary/water_vapor", index.selectRecipe(vapor, Set.of(),
                    Map.of(), policy).recipe().orElseThrow().recipeId(), policy.name());
        }
        // Pinned, the round trip is still used
        assertEquals("mekanism:/decondensentrating/rotary/sulfuric_acid", index.selectRecipe(gas, Set.of(),
                Map.of(gas, "mekanism:/decondensentrating/rotary/sulfuric_acid"), RecipeTierPolicy.STANDARD)
                .recipe().orElseThrow().recipeId());
    }

    /**
     * Not only phase changes: any cycle that makes no more than it takes is a conversion. Polished gems only come from
     * gems (1 for 1) and from draining a creative crate, so polishing them back is no way to make gems, for the steps
     * as for the selection.
     */
    @Test
    void anyCycleThatMakesNoMoreThanItTakesIsAConversion() {
        ResourceKey gem = ResourceKey.item("test:gem", "Gem");
        ResourceKey polished = ResourceKey.item("test:polished_gem", "Polished Gem");
        ResourceKey crate = ResourceKey.item("test:creative_crate", "Creative Crate");
        ResourceKey ore = ResourceKey.item("test:gem_ore", "Gem Ore");
        ResourceKey rock = ResourceKey.item("test:rock", "Rock");
        ResourceKey gravel = ResourceKey.item("test:gravel", "Gravel");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("a:gem_from_polished", null,
                        List.of(IngredientSlot.of(polished, 1)), List.of(OutputSlot.of(gem, 1))))
                .addRecipe(recipe("a:polished_gem", null,
                        List.of(IngredientSlot.of(gem, 1)), List.of(OutputSlot.of(polished, 1))))
                .addRecipe(recipe("a:empty_creative_crate_of_polished_gem", null, List.of(IngredientSlot.of(crate, 1)),
                        List.of(OutputSlot.of(polished, 64), OutputSlot.of(crate, 1))))
                // The real way is a step deeper
                .addRecipe(recipe("b:gem_from_ore", null,
                        List.of(IngredientSlot.of(ore, 1)), List.of(OutputSlot.of(gem, 2))))
                .addRecipe(recipe("b:gem_ore", null,
                        List.of(IngredientSlot.of(gravel, 1)), List.of(OutputSlot.of(ore, 1))))
                .addRecipe(recipe("b:gravel", null,
                        List.of(IngredientSlot.of(rock, 1)), List.of(OutputSlot.of(gravel, 1))))
                .build();

        assertEquals(3, index.rankSteps(gem).orElseThrow());
        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("b:gem_from_ore", index.selectRecipe(gem, Set.of(), Map.of(), policy)
                    .recipe().orElseThrow().recipeId(), policy.name());
        }
        // Polishing the gems really made is how to get polished gems
        assertEquals("a:polished_gem", index.selectRecipe(polished, Set.of(), Map.of(), RecipeTierPolicy.STANDARD)
                .recipe().orElseThrow().recipeId());
    }

    @Test
    void tagCandidatesPreferVanillaOverAModdedWorldGenBlockThenTheViewersFirst() {
        ResourceKey oak = ResourceKey.item("minecraft:oak_planks", "Oak Planks");
        ResourceKey acacia = ResourceKey.item("minecraft:acacia_planks", "Acacia Planks");
        ResourceKey infested = ResourceKey.item("twilightforest:infested_towerwood", "Infested Towerwood");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:oak_planks", null,
                        List.of(IngredientSlot.of(ResourceKey.item("minecraft:oak_log", "Oak Log"), 1)),
                        List.of(OutputSlot.of(oak, 4))))
                .addRecipe(recipe("minecraft:acacia_planks", null,
                        List.of(IngredientSlot.of(ResourceKey.item("minecraft:acacia_log", "Acacia Log"), 1)),
                        List.of(OutputSlot.of(acacia, 4))))
                .build();
        // Only found in world generation: no recipe makes it, so it is raw and one step shallower than oak
        IngredientSlot planks = IngredientSlot.tag("minecraft:planks", List.of(oak, acacia, infested), BigRational.of(2));

        // Vanilla first; "acacia" sorts before "oak", but oak is the viewer's first candidate
        assertEquals(oak, index.selectPreferredCandidate(planks));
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
                ProcessSpec.instant(),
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
                ProcessSpec.instant(),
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

    @Test
    void multipleOutputSlotsForSameResourceDoNotDuplicateProducer() {
        ResourceKey ore = ResourceKey.item("minecraft:raw_iron", "Raw Iron");
        ResourceKey dust = ResourceKey.item("mekanism:dust_iron", "Iron Dust");
        NormalizedRecipe bonusRecipe = recipe("test:double_output", null,
                List.of(IngredientSlot.of(ore, 1)),
                List.of(OutputSlot.of(dust, 1), OutputSlot.withChance(dust, BigRational.ONE, BigRational.of(1, 2))));

        RecipeGraphIndex index = RecipeGraphIndex.builder().addRecipe(bonusRecipe).build();
        assertEquals(1, index.producersOf(dust).size());
        assertEquals(1, index.assessCandidates(dust, Set.of()).size());
    }

    @Test
    void unwrappingStaysBehindAdvancedByproductUnderBothPolicies() {
        ResourceKey target = ResourceKey.item("test:fluid_item", "Essence");
        ResourceKey tank = ResourceKey.item("test:tank", "Tank");
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey other1 = ResourceKey.item("test:other1", "Other 1");
        ResourceKey other2 = ResourceKey.item("test:other2", "Other 2");
        ResourceKey deepMachine = ResourceKey.item("test:deep_machine", "Deep Machine");
        ResourceKey s1 = ResourceKey.item("test:s1", "Step 1");
        ResourceKey s2 = ResourceKey.item("test:s2", "Step 2");
        ResourceKey s3 = ResourceKey.item("test:s3", "Step 3");
        ResourceKey s4 = ResourceKey.item("test:s4", "Step 4");

        // Make deepMachine require 5 steps so byproduct recipe is classified ADVANCED vs shallow unwrapping
        NormalizedRecipe unwrap = recipe("test:unwrap", null,
                List.of(IngredientSlot.of(tank, 1)),
                List.of(OutputSlot.of(target, 1), OutputSlot.of(tank, 1)));
        NormalizedRecipe byproduct = recipe("test:deep_byproduct", deepMachine,
                List.of(IngredientSlot.of(raw, 1)),
                List.of(OutputSlot.of(other1, 1), OutputSlot.of(other2, 1), OutputSlot.of(target, 1)));

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("test:m1", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(s1, 1))))
                .addRecipe(recipe("test:m2", null, List.of(IngredientSlot.of(s1, 1)), List.of(OutputSlot.of(s2, 1))))
                .addRecipe(recipe("test:m3", null, List.of(IngredientSlot.of(s2, 1)), List.of(OutputSlot.of(s3, 1))))
                .addRecipe(recipe("test:m4", null, List.of(IngredientSlot.of(s3, 1)), List.of(OutputSlot.of(s4, 1))))
                .addRecipe(recipe("test:m5", null, List.of(IngredientSlot.of(s4, 1)), List.of(OutputSlot.of(deepMachine, 1))))
                .addRecipe(unwrap)
                .addRecipe(byproduct)
                .build();

        assertEquals("test:deep_byproduct",
                index.selectRecipe(target, Set.of(), Map.of(), RecipeTierPolicy.ALLOW_SHORTCUT)
                        .recipe().orElseThrow().recipeId());
    }

    @Test
    void trivialSelfLoopIgnoresCatalystsAndRespectsPreferredTagCandidate() {
        ResourceKey mold = ResourceKey.item("test:mold", "Mold");
        ResourceKey gem = ResourceKey.item("test:gem", "Gem");
        ResourceKey rawGem = ResourceKey.item("minecraft:diamond", "Diamond");
        NormalizedRecipe catalystLoop = recipe("test:catalyst_loop", null,
                List.of(IngredientSlot.of(gem, 1), IngredientSlot.catalystOf(mold)),
                List.of(OutputSlot.of(gem, 1)));
        NormalizedRecipe tagRecipe = recipe("test:tag_recipe", null,
                List.of(IngredientSlot.tag("test:gems", List.of(rawGem, gem), BigRational.ONE)),
                List.of(OutputSlot.of(gem, 1)));

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(catalystLoop)
                .addRecipe(tagRecipe)
                .build();
        assertEquals("test:tag_recipe", index.selectBestRecipe(gem, Set.of(), Map.of()).orElseThrow().recipeId());
    }

    /**
     * The ethene shape: rotary condensentrator (level 3) converts gas <-> liquid, Create drains creative tanks
     * and buckets (level 2), while the only real synthesis is the pressurized reaction chamber (level 6, three
     * steps deeper than the rotary condensentrator). Both STANDARD and ALLOW_SHORTCUT must select the PRC for
     * ethene and condensation for liquid ethene, never falling into the creative fluid tank drain.
     */
    @Test
    void etheneSelectsPressurizedReactionChamberOverRotaryAndCreativeTank() {
        ResourceKey ethene = ResourceKey.chemical("mekanism:ethene", "Ethene");
        ResourceKey liquidEthene = ResourceKey.fluid("mekanism:ethene", "Liquid Ethene");
        ResourceKey etheneBucket = ResourceKey.item("mekanism:ethene_bucket", "Ethene Bucket");
        ResourceKey bucket = ResourceKey.item("minecraft:bucket", "Bucket");
        ResourceKey creativeTank = ResourceKey.item("mekanism:creative_fluid_tank", "Creative Fluid Tank");
        ResourceKey water = ResourceKey.fluid("minecraft:water", "Water");
        ResourceKey hydrogen = ResourceKey.chemical("mekanism:hydrogen", "Hydrogen");
        ResourceKey bioFuel = ResourceKey.item("mekanism:bio_fuel", "Bio Fuel");
        ResourceKey substrate = ResourceKey.item("mekanism:substrate", "Substrate");

        // Machine depth ladder: raw (0) -> m1 (1) -> itemDrain (2) -> rotary (3) -> m4 (4) -> m5 (5) -> prc (6)
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey m1 = ResourceKey.item("test:m1", "Step 1");
        ResourceKey itemDrain = ResourceKey.item("create:item_drain", "Item Drain");
        ResourceKey spout = ResourceKey.item("create:spout", "Spout");
        ResourceKey rotary = ResourceKey.item("mekanism:rotary_condensentrator", "Rotary Condensentrator");
        ResourceKey m4 = ResourceKey.item("test:m4", "Step 4");
        ResourceKey m5 = ResourceKey.item("test:m5", "Step 5");
        ResourceKey prc = ResourceKey.item("mekanism:pressurized_reaction_chamber", "Pressurized Reaction Chamber");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:bucket", null, List.of(IngredientSlot.of(IRON, 3)), List.of(OutputSlot.of(bucket, 1))))
                .addRecipe(recipe("test:m1", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(m1, 1))))
                .addRecipe(recipe("create:item_drain", null, List.of(IngredientSlot.of(m1, 1)), List.of(OutputSlot.of(itemDrain, 1))))
                .addRecipe(recipe("create:spout", null, List.of(IngredientSlot.of(m1, 1)), List.of(OutputSlot.of(spout, 1))))
                .addRecipe(recipe("mekanism:rotary_condensentrator", null, List.of(IngredientSlot.of(itemDrain, 1)), List.of(OutputSlot.of(rotary, 1))))
                .addRecipe(recipe("test:m4", null, List.of(IngredientSlot.of(rotary, 1)), List.of(OutputSlot.of(m4, 1))))
                .addRecipe(recipe("test:m5", null, List.of(IngredientSlot.of(m4, 1)), List.of(OutputSlot.of(m5, 1))))
                .addRecipe(recipe("mekanism:pressurized_reaction_chamber", null, List.of(IngredientSlot.of(m5, 1)), List.of(OutputSlot.of(prc, 1))))
                .addRecipe(recipe("mekanism:/condensentrating/rotary/ethene", rotary,
                        List.of(IngredientSlot.of(ethene, 1)), List.of(OutputSlot.of(liquidEthene, 1))))
                .addRecipe(recipe("mekanism:/decondensentrating/rotary/ethene", rotary,
                        List.of(IngredientSlot.of(liquidEthene, 1)), List.of(OutputSlot.of(ethene, 1))))
                .addRecipe(recipe("create:empty_mekanism_creative_fluid_tank_of_mekanism_ethene", itemDrain,
                        List.of(IngredientSlot.of(creativeTank, 1)),
                        List.of(OutputSlot.of(liquidEthene, 1000), OutputSlot.of(creativeTank, 1))))
                .addRecipe(recipe("create:empty_mekanism_ethene_bucket_of_mekanism_ethene", itemDrain,
                        List.of(IngredientSlot.of(etheneBucket, 1)),
                        List.of(OutputSlot.of(liquidEthene, 1000), OutputSlot.of(bucket, 1))))
                .addRecipe(recipe("create:fill_minecraft_bucket_with_mekanism_ethene", spout,
                        List.of(IngredientSlot.of(bucket, 1), IngredientSlot.of(liquidEthene, 1000)),
                        List.of(OutputSlot.of(etheneBucket, 1))))
                .addRecipe(recipe("mekanism:reaction/substrate/water_hydrogen", prc,
                        List.of(IngredientSlot.of(water, 10), IngredientSlot.of(hydrogen, 100), IngredientSlot.of(bioFuel, 2)),
                        List.of(OutputSlot.of(substrate, 1), OutputSlot.of(ethene, 100))))
                .build();

        assertEquals(3, index.machineLevel(index.findRecipeById("mekanism:/decondensentrating/rotary/ethene").orElseThrow()).orElseThrow());
        assertEquals(6, index.machineLevel(index.findRecipeById("mekanism:reaction/substrate/water_hydrogen").orElseThrow()).orElseThrow());

        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("mekanism:reaction/substrate/water_hydrogen",
                    index.selectRecipe(ethene, Set.of(), Map.of(), policy).recipe().orElseThrow().recipeId(),
                    policy.name());
            assertEquals("mekanism:/condensentrating/rotary/ethene",
                    index.selectRecipe(liquidEthene, Set.of(), Map.of(), policy).recipe().orElseThrow().recipeId(),
                    policy.name());
        }
        // Pinned creative tank or rotary evaporation still works if explicitly requested
        assertEquals("mekanism:/decondensentrating/rotary/ethene",
                index.selectRecipe(ethene, Set.of(),
                        Map.of(ethene, "mekanism:/decondensentrating/rotary/ethene"), RecipeTierPolicy.STANDARD)
                        .recipe().orElseThrow().recipeId());
    }

    @Test
    void rawFluidWithCreativeTankDrainIsTreatedAsRawNotCreativeTank() {
        ResourceKey heavyWater = ResourceKey.fluid("mekanism:heavy_water", "Heavy Water");
        ResourceKey heavyBucket = ResourceKey.item("mekanism:heavy_water_bucket", "Heavy Water Bucket");
        ResourceKey bucket = ResourceKey.item("minecraft:bucket", "Bucket");
        ResourceKey milk = ResourceKey.fluid("minecraft:milk", "Milk");
        ResourceKey creativeTank = ResourceKey.item("mekanism:creative_fluid_tank", "Creative Fluid Tank");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:bucket", null, List.of(IngredientSlot.of(IRON, 3)), List.of(OutputSlot.of(bucket, 1))))
                .addRecipe(recipe("create:empty_creative_tank_of_heavy_water", null,
                        List.of(IngredientSlot.of(creativeTank, 1)),
                        List.of(OutputSlot.of(heavyWater, 1000), OutputSlot.of(creativeTank, 1))))
                .addRecipe(recipe("create:empty_heavy_water_bucket", null,
                        List.of(IngredientSlot.of(heavyBucket, 1)),
                        List.of(OutputSlot.of(heavyWater, 1000), OutputSlot.of(bucket, 1))))
                .addRecipe(recipe("create:fill_heavy_water_bucket", null,
                        List.of(IngredientSlot.of(bucket, 1), IngredientSlot.of(heavyWater, 1000)),
                        List.of(OutputSlot.of(heavyBucket, 1))))
                .addRecipe(recipe("create:empty_creative_tank_of_milk", null,
                        List.of(IngredientSlot.of(creativeTank, 1)),
                        List.of(OutputSlot.of(milk, 1000), OutputSlot.of(creativeTank, 1))))
                .build();

        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals(RecipeSelection.Outcome.CONVERSION_LOOP,
                    index.selectRecipe(heavyWater, Set.of(), Map.of(), policy).outcome(), policy.name());
            assertEquals(RecipeSelection.Outcome.NO_PRODUCER,
                    index.selectRecipe(milk, Set.of(), Map.of(), policy).outcome(), policy.name());
        }
        // Sole creative tank drain can still be pinned explicitly
        assertEquals("create:empty_creative_tank_of_milk",
                index.selectRecipe(milk, Set.of(),
                        Map.of(milk, "create:empty_creative_tank_of_milk"), RecipeTierPolicy.STANDARD)
                        .recipe().orElseThrow().recipeId());
    }

    @Test
    void fluidWithShallowBucketDrainStillSelectsDeepRealProducer() {
        ResourceKey fuel = ResourceKey.fluid("test:fuel", "Fuel");
        ResourceKey fuelBucket = ResourceKey.item("test:fuel_bucket", "Fuel Bucket");
        ResourceKey bucket = ResourceKey.item("minecraft:bucket", "Bucket");
        ResourceKey crude = ResourceKey.fluid("test:crude", "Crude");
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey s1 = ResourceKey.item("test:s1", "Step 1");
        ResourceKey drain = ResourceKey.item("create:item_drain", "Item Drain");
        ResourceKey s3 = ResourceKey.item("test:s3", "Step 3");
        ResourceKey s4 = ResourceKey.item("test:s4", "Step 4");
        ResourceKey refinery = ResourceKey.item("test:refinery", "Refinery");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("minecraft:bucket", null, List.of(IngredientSlot.of(IRON, 3)), List.of(OutputSlot.of(bucket, 1))))
                .addRecipe(recipe("test:s1", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(s1, 1))))
                .addRecipe(recipe("create:item_drain", null, List.of(IngredientSlot.of(s1, 1)), List.of(OutputSlot.of(drain, 1))))
                .addRecipe(recipe("test:s3", null, List.of(IngredientSlot.of(drain, 1)), List.of(OutputSlot.of(s3, 1))))
                .addRecipe(recipe("test:s4", null, List.of(IngredientSlot.of(s3, 1)), List.of(OutputSlot.of(s4, 1))))
                .addRecipe(recipe("test:refinery", null, List.of(IngredientSlot.of(s4, 1)), List.of(OutputSlot.of(refinery, 1))))
                .addRecipe(recipe("create:drain_fuel_bucket", drain,
                        List.of(IngredientSlot.of(fuelBucket, 1)),
                        List.of(OutputSlot.of(fuel, 1000), OutputSlot.of(bucket, 1))))
                .addRecipe(recipe("create:fill_fuel_bucket", drain,
                        List.of(IngredientSlot.of(bucket, 1), IngredientSlot.of(fuel, 1000)),
                        List.of(OutputSlot.of(fuelBucket, 1))))
                .addRecipe(recipe("test:refine_fuel", refinery,
                        List.of(IngredientSlot.of(crude, 100)),
                        List.of(OutputSlot.of(fuel, 100))))
                .build();

        for (RecipeTierPolicy policy : RecipeTierPolicy.values()) {
            assertEquals("test:refine_fuel",
                    index.selectRecipe(fuel, Set.of(), Map.of(), policy).recipe().orElseThrow().recipeId(),
                    policy.name());
        }
    }

    @Test
    void soleNonAmbiguousItemUnwrappingRecipeIsKept() {
        ResourceKey obsidian = ResourceKey.item("minecraft:obsidian", "Obsidian");
        ResourceKey powdered = ResourceKey.item("create:powdered_obsidian", "Powdered Obsidian");
        // Simulates JEI dropping the 75% secondary chance on Create's obsidian crushing recipe
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("create:crushing/obsidian", null,
                        List.of(IngredientSlot.of(obsidian, 1)),
                        List.of(OutputSlot.of(powdered, 1), OutputSlot.of(obsidian, 1))))
                .build();

        assertEquals("create:crushing/obsidian",
                index.selectRecipe(powdered, Set.of(), Map.of(), RecipeTierPolicy.STANDARD)
                        .recipe().orElseThrow().recipeId());
    }

    @Test
    void differentCategoriesSharingRecipeIdKeepBothDeterministically() {
        ResourceKey log = ResourceKey.item("minecraft:oak_log", "Oak Log");
        ResourceKey charcoal = ResourceKey.item("minecraft:charcoal", "Charcoal");
        ResourceKey furnace = ResourceKey.item("minecraft:furnace", "Furnace");
        ResourceKey ameSmelter = ResourceKey.item("astral_mekanism:essential_energized_smelter", "Essential Smelter");

        NormalizedRecipe ameFirst = new NormalizedRecipe(
                "minecraft:charcoal", "astral_mekanism:essential_smelter", "Essential Smelter", ameSmelter,
                List.of(IngredientSlot.of(log, 1)), List.of(OutputSlot.of(charcoal, 1)),
                ProcessSpec.simple(BigRational.of(100), BigRational.of(20), AccuracyLevel.CONFIG_DERIVED),
                "jei", 10);
        NormalizedRecipe vanillaSecond = new NormalizedRecipe(
                "minecraft:charcoal", "minecraft:furnace", "Furnace", furnace,
                List.of(IngredientSlot.of(log, 1)), List.of(OutputSlot.of(charcoal, 1)),
                ProcessSpec.simple(BigRational.of(200), BigRational.ZERO, AccuracyLevel.EXACT),
                "jei", 10);

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(ameFirst)
                .addRecipe(vanillaSecond)
                .build();

        assertEquals(2, index.producersOf(charcoal).size());
        assertEquals("minecraft:furnace", index.findRecipeById("minecraft:charcoal").orElseThrow().categoryId());
        assertEquals("astral_mekanism:essential_smelter",
                index.findRecipeById("minecraft:charcoal@astral_mekanism:essential_smelter").orElseThrow().categoryId());
    }

    @Test
    void selectPreferredMachineIconPrefersNativeBaseMachineOverAddonUpgrade() {
        ResourceKey enchanted = ResourceKey.item("astral_mekanism:enchanted_enrichment_chamber", "Enchanted Enricher");
        ResourceKey nativeBase = ResourceKey.item("mekanism:enrichment_chamber", "Enrichment Chamber");
        ResourceKey ultimate = ResourceKey.item("mekanism:ultimate_enriching_factory", "Ultimate Enriching Factory");
        assertEquals(nativeBase, RecipeGraphIndex.selectPreferredMachineIcon(
                "mekanism:enrichment_chamber", List.of(enchanted, ultimate, nativeBase)));

        ResourceKey bpUpgrade = ResourceKey.item("sophisticatedbackpacks:chipped/botanist_workbench_upgrade", "Upgrade");
        ResourceKey chippedBench = ResourceKey.item("chipped:botanist_workbench", "Botanist Workbench");
        assertEquals(chippedBench, RecipeGraphIndex.selectPreferredMachineIcon(
                "chipped:workbench", List.of(bpUpgrade, chippedBench)));
    }

    @Test
    void selectableMultiOutputConversionSplitsIntoOneToOneWithoutZeroRawMaterials() {
        ResourceKey barrel = ResourceKey.item("minecraft:barrel", "Barrel");
        ResourceKey acaciaBarrel = ResourceKey.item("chipped:acacia_barrel", "Acacia Barrel");
        ResourceKey birchBarrel = ResourceKey.item("chipped:birch_barrel", "Birch Barrel");
        ResourceKey plank = ResourceKey.item("minecraft:oak_planks", "Oak Planks");

        NormalizedRecipe chippedBench = new NormalizedRecipe(
                "jei:chipped:workbench#deadbeef", "chipped:workbench", "Workbench", null,
                List.of(IngredientSlot.tag("chipped:barrel", List.of(barrel, acaciaBarrel, birchBarrel), BigRational.ONE)),
                List.of(OutputSlot.of(barrel, 1), OutputSlot.of(acaciaBarrel, 1), OutputSlot.of(birchBarrel, 1)),
                ProcessSpec.unknown(), "jei", 10);
        NormalizedRecipe craftBarrel = new NormalizedRecipe(
                "minecraft:barrel", "minecraft:crafting", "Crafting", null,
                List.of(IngredientSlot.of(plank, 6)), List.of(OutputSlot.of(barrel, 1)),
                ProcessSpec.instant(), "jei", 10);

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(chippedBench)
                .addRecipe(craftBarrel)
                .build();

        com.mekaflow.core.graph.FlowGraph graph = new com.mekaflow.core.graph.FlowGraphSolver(index)
                .solve(com.mekaflow.core.graph.ChartConfig.builder(acaciaBarrel).targetQuantity(1).build());
        assertEquals(BigRational.of(6), graph.summary().netRawMaterials().get(plank));
        assertTrue(graph.summary().surplusByproducts().isEmpty());
    }

    @Test
    void shallowAmbiguousOrByproductDoesNotPushDeepRealRecipeToFarDeeper() {
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey scroll = ResourceKey.item("test:scroll", "Scroll");
        ResourceKey inkA = ResourceKey.item("test:ink_a", "Ink A");
        ResourceKey inkB = ResourceKey.item("test:ink_b", "Ink B");
        ResourceKey cauldron = ResourceKey.item("test:cauldron", "Cauldron");
        ResourceKey s1 = ResourceKey.item("test:s1", "S1");
        ResourceKey s2 = ResourceKey.item("test:s2", "S2");
        ResourceKey s3 = ResourceKey.item("test:s3", "S3");
        ResourceKey deepLab = ResourceKey.item("test:deep_lab", "Deep Lab");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("test:cauldron", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(cauldron, 1))))
                .addRecipe(recipe("test:s1", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(s1, 1))))
                .addRecipe(recipe("test:s2", null, List.of(IngredientSlot.of(s1, 1)), List.of(OutputSlot.of(s2, 1))))
                .addRecipe(recipe("test:s3", null, List.of(IngredientSlot.of(s2, 1)), List.of(OutputSlot.of(s3, 1))))
                .addRecipe(recipe("test:deep_lab", null, List.of(IngredientSlot.of(s3, 1)), List.of(OutputSlot.of(deepLab, 1))))
                // Two ambiguous scroll-melting recipes in shallow cauldron (level 1)
                .addRecipe(new NormalizedRecipe("test:melt_a", "test:cauldron_cat", "Cauldron", cauldron,
                        List.of(IngredientSlot.of(scroll, 1)), List.of(OutputSlot.of(inkA, 1)),
                        ProcessSpec.unknown(), "jei", 10))
                .addRecipe(new NormalizedRecipe("test:melt_b", "test:cauldron_cat", "Cauldron", cauldron,
                        List.of(IngredientSlot.of(scroll, 1)), List.of(OutputSlot.of(inkB, 1)),
                        ProcessSpec.unknown(), "jei", 10))
                // Real synthesis in deep lab (level 4, gap 3 vs cauldron)
                .addRecipe(new NormalizedRecipe("test:synth_a", "test:lab_cat", "Deep Lab", deepLab,
                        List.of(IngredientSlot.of(raw, 2)), List.of(OutputSlot.of(inkA, 1)),
                        ProcessSpec.unknown(), "jei", 10))
                .build();

        assertEquals("test:synth_a",
                index.selectRecipe(inkA, Set.of(), Map.of(), RecipeTierPolicy.STANDARD)
                        .recipe().orElseThrow().recipeId());
    }

    @Test
    void crossAdapterDedupMergesJeiAndEmiPreservingRealMachineIcon() {
        ResourceKey in = ResourceKey.item("test:in", "In");
        ResourceKey out = ResourceKey.item("test:out", "Out");
        ResourceKey realMach = ResourceKey.item("test:crusher", "Crusher");
        ResourceKey fallbackMach = new ResourceKey(com.mekaflow.core.model.ResourceKind.CUSTOM, "test:crush", "", "Crush");

        NormalizedRecipe jei = new NormalizedRecipe(
                "jei:test:crush#11111111", "test:crush", "Crusher", realMach,
                List.of(IngredientSlot.of(in, 1)), List.of(OutputSlot.of(out, 1)),
                ProcessSpec.unknown(), "jei", 10);
        NormalizedRecipe emi = new NormalizedRecipe(
                "emi:test:crush#22222222", "test:crush", "Crusher", fallbackMach,
                List.of(IngredientSlot.of(in, 1)),
                List.of(OutputSlot.withChance(out, BigRational.ONE, BigRational.of(1, 2))),
                ProcessSpec.simple(BigRational.of(100), BigRational.of(10), AccuracyLevel.CONFIG_DERIVED),
                "emi", 20);

        RecipeGraphIndex index = RecipeGraphIndex.builder().addRecipe(jei).addRecipe(emi).build();
        assertEquals(1, index.producersOf(out).size());
        NormalizedRecipe kept = index.producersOf(out).get(0);
        assertEquals(AccuracyLevel.CONFIG_DERIVED, kept.processSpec().accuracy());
        assertEquals(realMach, kept.machineIconKey());
    }

    @Test
    void shallowRecyclingRecipeDoesNotPushRegularProducerIntoFarDeeper() {
        ResourceKey raw = ResourceKey.item("test:raw", "Raw");
        ResourceKey ore = ResourceKey.item("test:iron_ore", "Iron Ore");
        ResourceKey ingot = ResourceKey.item("test:iron_ingot", "Iron Ingot");
        ResourceKey nugget = ResourceKey.item("test:iron_nugget", "Iron Nugget");
        ResourceKey pickaxe = ResourceKey.item("test:iron_pickaxe", "Iron Pickaxe");
        ResourceKey smelter = ResourceKey.item("test:smelter", "Smelter");
        ResourceKey m2 = ResourceKey.item("test:m2", "M2");
        ResourceKey m3 = ResourceKey.item("test:m3", "M3");
        ResourceKey enricher = ResourceKey.item("test:enricher", "Enricher");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("test:smelter", null, List.of(IngredientSlot.of(raw, 1)), List.of(OutputSlot.of(smelter, 1))))
                .addRecipe(recipe("test:m2", null, List.of(IngredientSlot.of(smelter, 1)), List.of(OutputSlot.of(m2, 1))))
                .addRecipe(recipe("test:m3", null, List.of(IngredientSlot.of(m2, 1)), List.of(OutputSlot.of(m3, 1))))
                .addRecipe(recipe("test:enricher", null, List.of(IngredientSlot.of(m3, 1)), List.of(OutputSlot.of(enricher, 1))))
                // Pair ingot <-> nugget (9 nuggets = 1 ingot), plus lossy recycling 3 ingots -> pickaxe -> 1 nugget
                .addRecipe(recipe("test:ingot_from_nuggets", null, List.of(IngredientSlot.of(nugget, 9)), List.of(OutputSlot.of(ingot, 1))))
                .addRecipe(recipe("test:nuggets_from_ingot", enricher, List.of(IngredientSlot.of(ingot, 1)), List.of(OutputSlot.of(nugget, 9))))
                .addRecipe(recipe("test:pickaxe", null, List.of(IngredientSlot.of(ingot, 3)), List.of(OutputSlot.of(pickaxe, 1))))
                .addRecipe(recipe("test:smelt_pickaxe", smelter, List.of(IngredientSlot.of(pickaxe, 1)), List.of(OutputSlot.of(nugget, 1))))
                // Direct ore -> 9 nuggets at deeper machine level 4 (gap 3 >= threshold vs smelter level 1)
                .addRecipe(recipe("test:enrich_nuggets", enricher, List.of(IngredientSlot.of(ore, 1)), List.of(OutputSlot.of(nugget, 9))))
                .build();

        assertEquals("test:enrich_nuggets",
                index.selectRecipe(nugget, Set.of(), Map.of(), RecipeTierPolicy.STANDARD)
                        .recipe().orElseThrow().recipeId());
    }
}
