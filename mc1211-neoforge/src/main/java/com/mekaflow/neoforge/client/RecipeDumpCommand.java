package com.mekaflow.neoforge.client;

import com.mekaflow.core.export.RecipeDumpCodec;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.neoforge.MekaFlowNeoForge;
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
                .then(Commands.literal("dump").executes(context -> dump())));
    }

    private static int dump() {
        RecipeGraphIndex index = MekaFlowNeoForge.liveIndex();
        if (index == null || UnifiedRecipeCollector.state() != UnifiedRecipeCollector.BuildState.READY) {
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
        try {
            Files.createDirectories(target.getParent());
            Path temp = target.resolveSibling(target.getFileName() + ".tmp");
            try (Writer out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                RecipeDumpCodec.write(recipes, out);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.info("MekaFlow recipe dump: {} recipe(s) written to {}", recipes.size(), target);
            tellLater(Component.translatable("command.mekaflow.dump.done", recipes.size(), target.toString()));
        } catch (IOException | RuntimeException exception) {
            LOGGER.error("MekaFlow recipe dump failed", exception);
            tellLater(Component.translatable("command.mekaflow.dump.failed", String.valueOf(exception.getMessage())));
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
