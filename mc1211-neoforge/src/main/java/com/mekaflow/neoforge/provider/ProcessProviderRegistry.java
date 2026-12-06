package com.mekaflow.neoforge.provider;

import com.mekaflow.neoforge.ModIntegrations;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Evaluates Stage B providers in descending priority order and applies the first one that
 * recognizes a recipe.
 *
 * <p>Providers are never allowed to break recipe extraction: if {@link ModProcessProvider#supports}
 * or {@link ModProcessProvider#enrich} throws, the failure is logged and evaluation continues with
 * the next candidate. If no provider matches, the original {@code ProcessSpec.unknown()} result is
 * used. {@link RecipeInputAugmenter}s are then applied to whichever result won.</p>
 */
public final class ProcessProviderRegistry {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object PROVIDERS_LOCK = new Object();
    private static final List<ModProcessProvider> PROVIDERS = new ArrayList<>();
    private static volatile List<ModProcessProvider> orderedProviders = List.of();
    private static final CopyOnWriteArrayList<RecipeInputAugmenter> AUGMENTERS = new CopyOnWriteArrayList<>();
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
                "com.mekaflow.neoforge.provider.MekanismProcessProvider");
        registerOptionalProvider(ModIntegrations.AE2,
                "com.mekaflow.neoforge.provider.Ae2ProcessProvider");
        registerOptionalProvider(ModIntegrations.ASTRAL_MEKANISM,
                "com.mekaflow.neoforge.provider.AmeProcessProvider");
        RecipeInputAugmenter arsSource = instantiateOptional(ModIntegrations.ARS_NOUVEAU,
                "com.mekaflow.neoforge.provider.ArsNouveauSourceAugmenter", RecipeInputAugmenter.class);
        if (arsSource != null) {
            registerAugmenter(arsSource);
        }
        List<ModProcessProvider> registered = orderedProviders;
        LOGGER.info("Registered {} Stage B process provider(s): {}; input augmenter(s): {}",
                registered.size(),
                registered.stream()
                        .map(provider -> provider.providerId() + "@" + provider.priority())
                        .collect(Collectors.joining(", ")),
                AUGMENTERS.isEmpty()
                        ? "none"
                        : AUGMENTERS.stream()
                                .map(RecipeInputAugmenter::augmenterId)
                                .collect(Collectors.joining(", ")));
    }

    private static void registerOptionalProvider(String modId, String className) {
        ModProcessProvider provider = instantiateOptional(modId, className, ModProcessProvider.class);
        if (provider != null) {
            register(provider);
        }
    }

    /**
     * Instantiates an optional integration class only after its mod is confirmed present.
     *
     * <p>The class name is resolved reflectively so {@link ProcessProviderRegistry} itself never
     * links against optional mod classes. On a client without those mods the class is never
     * loaded, and a broken integration is contained to a warning.</p>
     */
    private static <T> T instantiateOptional(String modId, String className, Class<T> type) {
        if (!ModIntegrations.isLoaded(modId)) {
            return null;
        }
        try {
            Class<?> integrationClass = Class.forName(className);
            if (!type.isAssignableFrom(integrationClass)) {
                LOGGER.warn("Optional integration {} does not implement {}", className, type.getSimpleName());
                return null;
            }
            return type.cast(integrationClass.getDeclaredConstructor().newInstance());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            LOGGER.warn("Unable to register optional Stage B integration {} for mod {}: {}",
                    className, modId, exception.getMessage());
            return null;
        }
    }

    public static void registerAugmenter(RecipeInputAugmenter augmenter) {
        Objects.requireNonNull(augmenter, "augmenter");
        Objects.requireNonNull(augmenter.augmenterId(), "augmenterId");
        AUGMENTERS.removeIf(existing -> existing.augmenterId().equals(augmenter.augmenterId()));
        AUGMENTERS.add(augmenter);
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
     * Finds the highest-priority provider that supports the recipe, then applies every supporting
     * input augmenter to its result in registration order.
     */
    public static EnrichedRecipe enrich(RecipeContext context) {
        Objects.requireNonNull(context, "context");
        if (isAppearanceOnly(context)) {
            return EnrichedRecipe.dropped(context);
        }
        EnrichedRecipe enriched = enrichWithProvider(context);
        for (RecipeInputAugmenter augmenter : AUGMENTERS) {
            try {
                if (!augmenter.supports(context)) {
                    continue;
                }
                EnrichedRecipe augmented = augmenter.augment(context, enriched);
                if (augmented != null) {
                    enriched = augmented;
                } else {
                    LOGGER.warn("Augmenter {} returned null for recipe {}; keeping the previous result",
                            augmenter.augmenterId(), context.recipeId());
                }
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.warn("Augmenter {} failed for recipe {} ({}); keeping the previous result",
                        augmenter.augmenterId(), context.recipeId(), exception.getMessage());
            }
        }
        return enriched;
    }

    private static EnrichedRecipe enrichWithProvider(RecipeContext context) {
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
     * read as a shortcut to that armor. The source adapters unwrap {@code RecipeHolder} first.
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
