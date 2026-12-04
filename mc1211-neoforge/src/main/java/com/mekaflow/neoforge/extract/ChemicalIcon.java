package com.mekaflow.neoforge.extract;

import net.minecraft.resources.ResourceLocation;

/**
 * Common chemical icon metadata.
 *
 * <p>This record intentionally contains no Mekanism classes so it can be used by always-loaded
 * client code while the actual lookup stays behind the Mekanism reflection bridge.</p>
 */
public record ChemicalIcon(ResourceLocation texture, int tint) {
}
