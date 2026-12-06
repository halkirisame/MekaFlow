package com.mekaflow.neoforge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.ModIntegrations;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Reflection boundary around the Mekanism chemical mapper.
 *
 * <p>{@link MekanismChemicalMapper} imports Mekanism API classes, so this always-loaded bridge
 * never links against it directly. The mapper class is resolved only after
 * {@link com.mekaflow.neoforge.ModIntegrations#MEKANISM} has been confirmed present, keeping a
 * Mekanism-less installation free of {@code NoClassDefFoundError} risks.</p>
 */
public final class MekanismChemicalBridge {

    private static final String MAPPER_CLASS =
            "com.mekaflow.neoforge.extract.MekanismChemicalMapper";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object LOCK = new Object();

    private static volatile boolean initialized;
    private static volatile boolean unavailable;
    private static volatile Method mapMethod;
    private static volatile Method iconMethod;

    private MekanismChemicalBridge() {
    }

    /**
     * Maps a Mekanism chemical stack or chemical type to a canonical resource.
     */
    public static Optional<IngredientKeyMapper.Conversion> map(Object ingredient) {
        if (ingredient == null || !ensureMapper()) {
            return Optional.empty();
        }
        try {
            Object result = mapMethod.invoke(null, ingredient);
            if (result instanceof Optional<?> optional && optional.isPresent()
                    && optional.get() instanceof IngredientKeyMapper.Conversion conversion) {
                return Optional.of(conversion);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to map a Mekanism chemical: {}", exception.getMessage());
        }
        return Optional.empty();
    }

    /**
     * Resolves the icon of a chemical resource.
     */
    public static Optional<ChemicalIcon> iconFor(ResourceKey key) {
        if (key == null || !ensureMapper()) {
            return Optional.empty();
        }
        try {
            Object result = iconMethod.invoke(null, key);
            if (result instanceof Optional<?> optional && optional.isPresent()
                    && optional.get() instanceof ChemicalIcon icon) {
                return Optional.of(icon);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to resolve a Mekanism chemical icon: {}", exception.getMessage());
        }
        return Optional.empty();
    }

    private static boolean ensureMapper() {
        if (!ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            unavailable = true;
            return false;
        }
        if (initialized) {
            return true;
        }
        if (unavailable) {
            return false;
        }

        synchronized (LOCK) {
            if (initialized) {
                return true;
            }
            if (unavailable) {
                return false;
            }
            try {
                Class<?> mapperClass = Class.forName(
                        MAPPER_CLASS,
                        false,
                        MekanismChemicalBridge.class.getClassLoader()
                );
                Method resolvedMap = mapperClass.getMethod("map", Object.class);
                Method resolvedIcon = mapperClass.getMethod("iconFor", ResourceKey.class);
                mapMethod = resolvedMap;
                iconMethod = resolvedIcon;
                initialized = true;
                return true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                unavailable = true;
                LOGGER.warn("Mekanism chemical mapper is unavailable: {}", exception.getMessage());
                return false;
            }
        }
    }
}
