package com.mekaflow.forge.extract;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.gas.Gas;
import mekanism.api.chemical.gas.GasStack;
import mekanism.api.chemical.infuse.InfuseType;
import mekanism.api.chemical.infuse.InfusionStack;
import mekanism.api.chemical.pigment.Pigment;
import mekanism.api.chemical.pigment.PigmentStack;
import mekanism.api.chemical.slurry.Slurry;
import mekanism.api.chemical.slurry.SlurryStack;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;

/**
 * Mekanism 1.20.1 chemical conversion.
 *
 * <p>This class is loaded only after {@link com.mekaflow.forge.ModIntegrations#MEKANISM} has
 * been confirmed present. No other class in MekaFlow may reference Mekanism types directly.</p>
 */
public final class MekanismChemicalMapper {

    private MekanismChemicalMapper() {
    }

    /**
     * Visual metadata for a chemical icon. Only texture and tint are exposed so callers never
     * reference Mekanism classes in their own signatures.
     */
    public record ChemicalIcon(ResourceLocation texture, int tint) {
    }

    public static Optional<ChemicalIcon> iconFor(ResourceKey key) {
        if (key == null) {
            return Optional.empty();
        }
        ResourceLocation id = ResourceLocation.tryParse(key.id());
        if (id == null) {
            return Optional.empty();
        }
        return switch (key.kind()) {
            case GAS -> icon(Gas.getFromRegistry(id));
            case INFUSE_TYPE -> icon(InfuseType.getFromRegistry(id));
            case PIGMENT -> icon(Pigment.getFromRegistry(id));
            case SLURRY -> icon(Slurry.getFromRegistry(id));
            default -> Optional.empty();
        };
    }

    private static Optional<ChemicalIcon> icon(Chemical<?> chemical) {
        if (chemical == null || chemical.isEmptyType()) {
            return Optional.empty();
        }
        return Optional.of(new ChemicalIcon(chemical.getIcon(), chemical.getTint()));
    }

    public static Optional<IngredientKeyMapper.Conversion> map(Object ingredient) {
        if (ingredient instanceof GasStack stack) {
            return convertStack(ResourceKind.GAS, stack);
        }
        if (ingredient instanceof InfusionStack stack) {
            return convertStack(ResourceKind.INFUSE_TYPE, stack);
        }
        if (ingredient instanceof PigmentStack stack) {
            return convertStack(ResourceKind.PIGMENT, stack);
        }
        if (ingredient instanceof SlurryStack stack) {
            return convertStack(ResourceKind.SLURRY, stack);
        }

        // EMI integrations sometimes expose the chemical type itself rather than a stack.
        if (ingredient instanceof Gas gas) {
            return convertType(ResourceKind.GAS, gas);
        }
        if (ingredient instanceof InfuseType infuseType) {
            return convertType(ResourceKind.INFUSE_TYPE, infuseType);
        }
        if (ingredient instanceof Pigment pigment) {
            return convertType(ResourceKind.PIGMENT, pigment);
        }
        if (ingredient instanceof Slurry slurry) {
            return convertType(ResourceKind.SLURRY, slurry);
        }
        return Optional.empty();
    }

    private static Optional<IngredientKeyMapper.Conversion> convertStack(ResourceKind kind,
                                                                          ChemicalStack<?> stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ResourceLocation id = stack.getTypeRegistryName();
        if (id == null) {
            return Optional.empty();
        }
        String displayName = stack.getTextComponent().getString();
        return Optional.of(new IngredientKeyMapper.Conversion(
                new ResourceKey(kind, id.toString(), "", displayName),
                BigRational.of(Math.max(1L, stack.getAmount()))
        ));
    }

    private static Optional<IngredientKeyMapper.Conversion> convertType(ResourceKind kind,
                                                                         Chemical<?> chemical) {
        if (chemical == null || chemical.isEmptyType()) {
            return Optional.empty();
        }
        ResourceLocation id = chemical.getRegistryName();
        if (id == null) {
            return Optional.empty();
        }
        String displayName = chemical.getTextComponent().getString();
        return Optional.of(new IngredientKeyMapper.Conversion(
                new ResourceKey(kind, id.toString(), "", displayName),
                BigRational.ONE
        ));
    }
}
