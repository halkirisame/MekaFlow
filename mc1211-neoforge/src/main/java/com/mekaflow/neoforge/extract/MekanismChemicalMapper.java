package com.mekaflow.neoforge.extract;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;

/**
 * Mekanism 1.21.1 chemical conversion.
 *
 * <p>Mekanism 10.7 exposes a single {@link ChemicalStack} type, so every Mekanism chemical maps
 * to {@link ResourceKind#CHEMICAL}. This class is loaded only after
 * {@link com.mekaflow.neoforge.ModIntegrations#MEKANISM} has been confirmed present. No other
 * class in MekaFlow may reference Mekanism types directly.</p>
 */
public final class MekanismChemicalMapper {

    private MekanismChemicalMapper() {
    }

    public static Optional<ChemicalIcon> iconFor(ResourceKey key) {
        if (key == null) {
            return Optional.empty();
        }
        ResourceLocation id = ResourceLocation.tryParse(key.id());
        if (id == null) {
            return Optional.empty();
        }
        if (!MekanismAPI.CHEMICAL_REGISTRY.containsKey(id)) {
            return Optional.empty();
        }
        Chemical chemical = MekanismAPI.CHEMICAL_REGISTRY.get(id);
        if (chemical == null || MekanismAPI.EMPTY_CHEMICAL.equals(chemical) || chemical.getIcon() == null) {
            return Optional.empty();
        }
        return Optional.of(new ChemicalIcon(chemical.getIcon(), chemical.getTint()));
    }

    public static Optional<IngredientKeyMapper.Conversion> map(Object ingredient) {
        if (ingredient instanceof ChemicalStack stack) {
            return convertStack(stack);
        }
        if (ingredient instanceof Chemical chemical) {
            return convertType(chemical);
        }
        return Optional.empty();
    }

    private static Optional<IngredientKeyMapper.Conversion> convertStack(ChemicalStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ResourceLocation id = MekanismAPI.CHEMICAL_REGISTRY.getKey(stack.getChemical());
        if (id == null) {
            return Optional.empty();
        }
        String displayName = stack.getTextComponent().getString();
        return Optional.of(new IngredientKeyMapper.Conversion(
                new ResourceKey(ResourceKind.CHEMICAL, id.toString(), "", displayName),
                BigRational.of(Math.max(1L, stack.getAmount()))
        ));
    }

    private static Optional<IngredientKeyMapper.Conversion> convertType(Chemical chemical) {
        if (chemical == null || MekanismAPI.EMPTY_CHEMICAL.equals(chemical)) {
            return Optional.empty();
        }
        ResourceLocation id = MekanismAPI.CHEMICAL_REGISTRY.getKey(chemical);
        if (id == null || chemical.getIcon() == null) {
            return Optional.empty();
        }
        String displayName = chemical.getTextComponent().getString();
        return Optional.of(new IngredientKeyMapper.Conversion(
                new ResourceKey(ResourceKind.CHEMICAL, id.toString(), "", displayName),
                BigRational.ONE
        ));
    }
}
