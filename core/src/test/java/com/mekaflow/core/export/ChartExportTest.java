package com.mekaflow.core.export;

import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowGraphSolver;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.index.RecipeTierPolicy;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.LayoutDirection;
import com.mekaflow.core.layout.SugiyamaLayoutEngine;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChartExportTest {

    @Test
    void jsonRoundTripAndSvgExportWorkCleanly() {
        ResourceKey iron = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey redstone = ResourceKey.item("minecraft:redstone", "Redstone");
        ResourceKey alloy = ResourceKey.item("mekanism:alloy_infused", "Infused Alloy");
        ResourceKey reinforced = ResourceKey.item("mekanism:alloy_reinforced", "Reinforced Alloy");

        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("mekanism:infused", "mekanism:infuser", "Metallurgic Infuser", null,
                        List.of(IngredientSlot.of(iron, 1), IngredientSlot.of(redstone, 1)),
                        List.of(OutputSlot.of(alloy, 1)),
                        ProcessSpec.simple(BigRational.of(200), BigRational.of(20), AccuracyLevel.EXACT),
                        "mekanism", 10))
                .addRecipe(new NormalizedRecipe("mekanism:reinforced", "mekanism:infuser", "Metallurgic Infuser", null,
                        List.of(IngredientSlot.of(alloy, 1)),
                        List.of(OutputSlot.of(reinforced, 1)),
                        ProcessSpec.simple(BigRational.of(200), BigRational.of(40), AccuracyLevel.EXACT),
                        "mekanism", 10))
                .build();

        FlowGraphSolver solver = new FlowGraphSolver(index);
        FlowGraph graph = solver.solve(ChartConfig.builder(alloy)
                .targetQuantity(16)
                .direction(ChartDirection.BIDIRECTIONAL)
                .recipeTierPolicy(RecipeTierPolicy.ALLOW_SHORTCUT)
                .build());
        ChartLayout layout = new SugiyamaLayoutEngine().layout(graph, LayoutDirection.LEFT_TO_RIGHT);

        // 1. JSON export & import against matching index
        String json = ChartJsonCodec.exportToJson(graph, layout);
        ChartJsonCodec.ImportedChart imported = ChartJsonCodec.importFromJson(json, index);
        assertEquals(ChartJsonCodec.SCHEMA_VERSION, imported.schemaVersion());
        assertEquals(alloy, imported.config().rootResource());
        assertEquals(BigRational.of(16), imported.config().targetQuantity());
        assertEquals(RecipeTierPolicy.ALLOW_SHORTCUT, imported.config().recipeTierPolicy());
        assertFalse(imported.requiresSnapshotFallback());

        // 2. Import against empty index signals snapshot fallback cleanly
        ChartJsonCodec.ImportedChart missingEnv = ChartJsonCodec.importFromJson(json, RecipeGraphIndex.empty());
        assertTrue(missingEnv.requiresSnapshotFallback());

        // 3. SVG export produces valid vector markup with nodes, edges, and summary footer
        String svg = SvgChartExporter.exportToSvg(graph, layout);
        assertTrue(svg.startsWith("<?xml version=\"1.0\""));
        assertTrue(svg.contains("<svg "));
        assertTrue(svg.contains("Infused Alloy"));
        assertTrue(svg.contains("Total FE:"));
        assertTrue(svg.contains("</svg>"));
    }

    @Test
    void jsonImportHandlesExplicitNullsAndMissingConfigGracefully() {
        String withNulls = """
                {
                  "schemaVersion": 1,
                  "layoutDirection": null,
                  "config": {
                    "rootResource": "item:minecraft:iron_ingot",
                    "rootDisplayName": null,
                    "targetQuantity": "1",
                    "calculationMode": "BATCH",
                    "direction": "UPSTREAM",
                    "graphMode": "DAG_MERGED",
                    "maxDepth": 5,
                    "maxDownstreamPerNode": 12,
                    "stockDiffEnabled": false,
                    "offsetByproducts": true,
                    "globalTierPreset": null,
                    "nodeOverrides": {
                      "item:minecraft:iron_ingot": {
                        "tierId": null,
                        "collapsed": false,
                        "manualBaseTicks": null,
                        "manualBaseFePerTick": null,
                        "upgradeCounts": {}
                      }
                    }
                  }
                }
                """;
        ChartJsonCodec.ImportedChart imported = ChartJsonCodec.importFromJson(withNulls, RecipeGraphIndex.empty());
        assertEquals(LayoutDirection.LEFT_TO_RIGHT, imported.layoutDirection());
        assertEquals("item:minecraft:iron_ingot", imported.config().rootResource().canonicalId());
        // Files written before the tier policy existed open with the standard policy
        assertEquals(RecipeTierPolicy.STANDARD, imported.config().recipeTierPolicy());
    }

    @Test
    void importNormalizesCrossVersionChemicalsAndBuildsSnapshotFallback() {
        ResourceKey gasH2 = ResourceKey.gas("mekanism:hydrogen", "Hydrogen");
        ResourceKey water = ResourceKey.fluid("minecraft:water", "Water");
        RecipeGraphIndex v1201Index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("mekanism:sep/water", "mekanism:separator", "Separator", null,
                        List.of(IngredientSlot.of(water, 2)), List.of(OutputSlot.of(gasH2, 2)),
                        ProcessSpec.simple(BigRational.ONE, BigRational.of(10), AccuracyLevel.EXACT), "mekanism", 10))
                .build();
        FlowGraph exported = new FlowGraphSolver(v1201Index)
                .solve(ChartConfig.builder(gasH2).targetQuantity(10).build());
        String json = ChartJsonCodec.exportToJson(exported, null);

        // Import into a 1.21.1-style index that has mek_chemical:mekanism:hydrogen but lacks the recipe
        ResourceKey chemH2 = ResourceKey.chemical("mekanism:hydrogen", "Hydrogen");
        ResourceKey other = ResourceKey.item("test:other", "Other");
        RecipeGraphIndex v1211Index = RecipeGraphIndex.builder()
                .addRecipe(new NormalizedRecipe("test:use_h2", "test:cat", "Cat", null,
                        List.of(IngredientSlot.of(chemH2, 1)), List.of(OutputSlot.of(other, 1)),
                        ProcessSpec.unknown(), "jei", 10))
                .build();

        ChartJsonCodec.ImportedChart imported = ChartJsonCodec.importFromJson(json, v1211Index);
        assertEquals(chemH2, imported.config().rootResource());
        assertTrue(imported.requiresSnapshotFallback());
        org.junit.jupiter.api.Assertions.assertNotNull(imported.snapshotGraph());
        assertEquals(2, imported.snapshotGraph().nodes().size());
        assertEquals(1, imported.snapshotGraph().edges().size());
        assertEquals(BigRational.of(10), imported.snapshotGraph().summary().netRawMaterials().get(water));
    }
}
