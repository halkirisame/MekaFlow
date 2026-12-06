package com.mekaflow.forge.provider;

import com.mekaflow.forge.ModIntegrations;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Evaluates Stage B providers in descending priority order and applies the first one that
 * recognizes a recipe.
 *
 * <p>Providers are never allowed to break recipe extraction: if {@link ModProcessProvider#supports}
 * or {@link ModProcessProvider#enrich} throws, the failure is logged and evaluation continues with
 * the next candidate. If no provider matches, the original {@code ProcessSpec.unknown()} result is
 * returned.</p>
 */
public final class ProcessProviderRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object PROVIDERS_LOCK = new Object();
    private static final List<ModProcessProvider> PROVIDERS = new ArrayList<>();
    private static volatile List<ModProcessProvider> orderedProviders = List.of();
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);

    private ProcessProviderRegistry() {
    }

    /**
     * Registers the built-in vanilla and JSON profile providers. Repeated calls reload JSON
     * profiles instead of registering duplicate providers.
     */
    public static void initialize() {
        if (!INITIALIZED.compareAndSet(false, true)) {
            JsonProfileProvider.reloadProfiles();
            return;
        }
        register(new VanillaProcessProvider());
        for (JsonProfileProvider provider : JsonProfileProvider.createDefaultProviders()) {
            register(provider);
        }
        registerOptionalProvider(ModIntegrations.MEKANISM,
                "com.mekaflow.forge.provider.MekanismProcessProvider");
        registerOptionalProvider(ModIntegrations.AE2,
                "com.mekaflow.forge.provider.Ae2ProcessProvider");
        registerOptionalProvider(ModIntegrations.ASTRAL_MEKANISM,
                "com.mekaflow.forge.provider.AmeProcessProvider");
        List<ModProcessProvider> registered = orderedProviders;
        LOGGER.info("Registered {} Stage B process provider(s): {}",
                registered.size(),
                registered.stream()
                        .map(provider -> provider.providerId() + "@" + provider.priority())
                        .collect(Collectors.joining(", ")));
    }

    /**
     * Instantiates an optional provider only after its mod is confirmed present.
     *
     * <p>The class name is resolved reflectively so {@link ProcessProviderRegistry} itself never
     * links against Mekanism/AE2 classes. On a client without those mods the provider class is
     * never loaded, and a broken integration is contained to a warning.</p>
     */
    private static void registerOptionalProvider(String modId, String className) {
        if (!ModIntegrations.isLoaded(modId)) {
            return;
        }
        try {
            Class<?> providerClass = Class.forName(className);
            if (!ModProcessProvider.class.isAssignableFrom(providerClass)) {
                LOGGER.warn("Optional provider {} does not implement ModProcessProvider", className);
                return;
            }
            ModProcessProvider provider = (ModProcessProvider) providerClass
                    .getDeclaredConstructor()
                    .newInstance();
            register(provider);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            LOGGER.warn("Unable to register optional Stage B provider {} for mod {}: {}",
                    className, modId, exception.getMessage());
        }
    }

    public static void register(ModProcessProvider provider) {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(provider.providerId(), "providerId");
        synchronized (PROVIDERS_LOCK) {
            PROVIDERS.removeIf(existing -> existing.providerId().equals(provider.providerId()));
            PROVIDERS.add(provider);
            List<ModProcessProvider> sorted = new ArrayList<>(PROVIDERS);
            sorted.sort(Comparator
                    .comparingInt(ModProcessProvider::priority)
                    .reversed()
                    .thenComparing(ModProcessProvider::providerId));
            orderedProviders = List.copyOf(sorted);
        }
    }

    /**
     * Finds the highest-priority provider that supports the recipe and returns its enrichment.
     */
    public static EnrichedRecipe enrich(RecipeContext context) {
        Objects.requireNonNull(context, "context");
        if (isAppearanceOnly(context)) {
            return EnrichedRecipe.dropped(context);
        }
        for (ModProcessProvider provider : orderedProviders()) {
            try {
                if (!provider.supports(context)) {
                    continue;
                }
                EnrichedRecipe enriched = provider.enrich(context);
                if (enriched != null) {
                    return enriched;
                }
                LOGGER.warn("Provider {} returned null for recipe {}; trying the next provider",
                        provider.providerId(), context.recipeId());
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.warn("Provider {} failed for recipe {} ({}); trying the next provider",
                        provider.providerId(), context.recipeId(), exception.getMessage());
            }
        }
        return EnrichedRecipe.unknown(context);
    }

    /**
     * Recipes that only change how an item looks, never which item it is. An armor trim keeps the
     * base armor, but viewers show it as "any trimmable armor → one armor", which the index would
     * read as a shortcut to that armor.
     */
    static boolean isAppearanceOnly(RecipeContext context) {
        if (context == null) {
            return false;
        }
        Object rawRecipe = context.rawRecipe();
        if (rawRecipe instanceof net.minecraft.world.item.crafting.SmithingTrimRecipe) {
            return true;
        }
        return rawRecipe == null
                && "minecraft:smithing".equals(context.categoryId())
                && context.recipeId() != null
                && context.recipeId().toLowerCase(java.util.Locale.ROOT).contains("smithing_trim");
    }

    /**
     * Immutable snapshot of the registered providers, ordered by descending priority.
     */
    public static List<ModProcessProvider> providers() {
        return orderedProviders;
    }

    private static List<ModProcessProvider> orderedProviders() {
        return orderedProviders;
    }
}
