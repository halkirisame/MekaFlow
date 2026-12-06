package com.mekaflow.neoforge.client;

import com.mekaflow.core.export.RecipeDumpCodec;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.ModIntegrations;
import com.mekaflow.neoforge.extract.JeiSourceAdapter;
import com.mekaflow.neoforge.extract.UnifiedRecipeCollector;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * Client command {@code /mekaflow dump}: writes the live recipe index to {@code <game dir>/mekaflow/recipe_dump.jsonl}
 * (see {@link RecipeDumpCodec}) for offline audits.
 */
public final class RecipeDumpCommand {

    private static final Logger LOGGER = LogUtils.getLogger();

    private RecipeDumpCommand() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(RecipeDumpCommand::onRegisterClientCommands);
    }

    private static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal(MekaFlowNeoForge.MOD_ID)
                .then(Commands.literal("dump").executes(context -> dump()))
                .then(Commands.literal("reload").executes(context -> reload()))
                .then(Commands.literal("status").executes(context -> status())));
    }

    private static int reload() {
        if (ModIntegrations.isLoaded(ModIntegrations.JEI) && JeiSourceAdapter.isDeferredLoading()) {
            tell(Component.translatable("command.mekaflow.reload.deferred"));
            return 0;
        }
        UnifiedRecipeCollector.triggerRebuildAsync();
        tell(Component.translatable("command.mekaflow.reload.started"));
        return 1;
    }

    private static int status() {
        RecipeGraphIndex index = MekaFlowNeoForge.liveIndex();
        int recipes = index == null ? 0 : index.recipeCount();
        int resources = index == null ? 0 : index.resourceCount();
        String stateLabel = UnifiedRecipeCollector.isBuilding()
                ? UnifiedRecipeCollector.BuildState.BUILDING.name()
                : UnifiedRecipeCollector.state().name();
        tell(Component.translatable("command.mekaflow.status.summary", stateLabel, recipes, resources));
        UnifiedRecipeCollector.BuildStats stats = UnifiedRecipeCollector.lastBuildStats();
        if (stats != null) {
            tell(Component.translatable("command.mekaflow.status.timing",
                    stats.snapshotMs(), stats.indexBuildMs(),
                    stats.skippedCategories(), stats.skippedRecipes()));
        }
        if (ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            long current = JeiSourceAdapter.countRecipes();
            long collected = JeiSourceAdapter.lastCollectedRawCount();
            Component deferred = JeiSourceAdapter.isDeferredLoading()
                    ? Component.translatable("command.mekaflow.status.jei_deferred")
                    : Component.empty();
            tell(Component.translatable("command.mekaflow.status.jei",
                    current >= 0L ? String.valueOf(current) : "?",
                    collected >= 0L ? String.valueOf(collected) : "-",
                    deferred));
        }
        return 1;
    }

    private static int dump() {
        RecipeGraphIndex index = MekaFlowNeoForge.liveIndex();
        if (index == null
                || UnifiedRecipeCollector.isBuilding()
                || UnifiedRecipeCollector.state() != UnifiedRecipeCollector.BuildState.READY) {
            tell(Component.translatable("command.mekaflow.dump.not_ready"));
            return 0;
        }
        List<NormalizedRecipe> recipes = List.copyOf(index.recipes());
        Path target = FMLPaths.GAMEDIR.get().resolve(MekaFlowNeoForge.MOD_ID).resolve("recipe_dump.jsonl");
        tell(Component.translatable("command.mekaflow.dump.started", recipes.size()));
        Thread writer = new Thread(() -> write(recipes, target), "mekaflow-recipe-dump");
        writer.setDaemon(true);
        writer.start();
        return recipes.size();
    }

    private static void write(List<NormalizedRecipe> recipes, Path target) {
        Path temp = null;
        try {
            Files.createDirectories(target.getParent());
            temp = Files.createTempFile(target.getParent(), "recipe_dump_", ".tmp");
            try (Writer out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                RecipeDumpCodec.write(recipes, out);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            temp = null;
            LOGGER.info("MekaFlow recipe dump: {} recipe(s) written to {}", recipes.size(), target);
            tellLater(Component.translatable("command.mekaflow.dump.done", recipes.size(), target.toString()));
        } catch (IOException | RuntimeException exception) {
            LOGGER.error("MekaFlow recipe dump failed", exception);
            tellLater(Component.translatable("command.mekaflow.dump.failed", String.valueOf(exception.getMessage())));
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best-effort cleanup of failed temp dump
                }
            }
        }
    }

    private static void tellLater(Component message) {
        Minecraft.getInstance().execute(() -> tell(message));
    }

    private static void tell(Component message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.displayClientMessage(message, false);
        }
    }
}
