package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;

import java.util.List;
import java.util.Objects;

/**
 * Represents a machine tier (Normal=1, Mekanism Basic..Ultimate=3..9, AME Essential..Astral=12..256).
 */
public record MachineTier(
        String id,
        String displayName,
        int parallelSlots,
        BigRational speedMultiplier,
        BigRational energyMultiplier
) {
    public static final MachineTier NORMAL = new MachineTier("normal", "Normal", 1, BigRational.ONE, BigRational.ONE);
    public static final MachineTier MEK_BASIC = new MachineTier("mekanism:basic", "Basic Factory", 3, BigRational.ONE, BigRational.ONE);
    public static final MachineTier MEK_ADVANCED = new MachineTier("mekanism:advanced", "Advanced Factory", 5, BigRational.ONE, BigRational.ONE);
    public static final MachineTier MEK_ELITE = new MachineTier("mekanism:elite", "Elite Factory", 7, BigRational.ONE, BigRational.ONE);
    public static final MachineTier MEK_ULTIMATE = new MachineTier("mekanism:ultimate", "Ultimate Factory", 9, BigRational.ONE, BigRational.ONE);

    // Verified from Takenokoshi/astral_mekanism AMETier.java
    public static final MachineTier AME_ESSENTIAL = parallel("ame:essential", "Essential Factory", 12);
    public static final MachineTier AME_BASIC = parallel("ame:basic", "AME Basic Factory", 16);
    public static final MachineTier AME_ADVANCED = parallel("ame:advanced", "AME Advanced Factory", 24);
    public static final MachineTier AME_ELITE = parallel("ame:elite", "AME Elite Factory", 32);
    public static final MachineTier AME_ULTIMATE = parallel("ame:ultimate", "Enchanted Ultimate", 48);
    public static final MachineTier AME_ABSOLUTE = parallel("ame:absolute", "Absolute Overclocked", 64);
    public static final MachineTier AME_SUPREME = parallel("ame:supreme", "Supreme Quantum", 96);
    public static final MachineTier AME_COSMIC = parallel("ame:cosmic", "Cosmic Dense", 128);
    public static final MachineTier AME_INFINITE = parallel("ame:infinite", "Infinite Multiversal", 192);
    public static final MachineTier AME_ASTRAL = parallel("ame:astral", "Astronomical Factory", 256);

    // Factories that run Mekanism's own factory recipes, by add-on (parallel slots from each mod's tier enum).
    // Evolved Mekanism adds its tiers to Mekanism's FactoryTier, so they are Mekanism factories and take no stack.
    public static final MachineTier EVOLVED_OVERCLOCKED = parallel("evolvedmekanism:overclocked", "Overclocked Factory", 11);
    public static final MachineTier EVOLVED_QUANTUM = parallel("evolvedmekanism:quantum", "Quantum Factory", 13);
    public static final MachineTier EVOLVED_DENSE = parallel("evolvedmekanism:dense", "Dense Factory", 15);
    public static final MachineTier EVOLVED_MULTIVERSAL = parallel("evolvedmekanism:multiversal", "Multiversal Factory", 17);
    public static final MachineTier EVOLVED_CREATIVE = parallel("evolvedmekanism:creative", "Creative Factory", 19);
    // Mekanism Extras' and Evolved Mekanism Extras' own factories take the stack upgrade: 2^stack operations a slot
    public static final MachineTier EXTRAS_ABSOLUTE = parallel("mekanism_extras:absolute", "Absolute Factory", 11);
    public static final MachineTier EXTRAS_SUPREME = parallel("mekanism_extras:supreme", "Supreme Factory", 13);
    public static final MachineTier EXTRAS_COSMIC = parallel("mekanism_extras:cosmic", "Cosmic Factory", 15);
    public static final MachineTier EXTRAS_INFINITE = parallel("mekanism_extras:infinite", "Infinite Factory", 17);
    public static final MachineTier EMEXTRAS_ABSOLUTE_OVERCLOCKED =
            parallel("emextras:absolute_overclocked", "Absolute Overclocked Factory", 12);
    public static final MachineTier EMEXTRAS_SUPREME_QUANTUM =
            parallel("emextras:supreme_quantum", "Supreme Quantum Factory", 14);
    public static final MachineTier EMEXTRAS_COSMIC_DENSE = parallel("emextras:cosmic_dense", "Cosmic Dense Factory", 16);
    public static final MachineTier EMEXTRAS_INFINITE_MULTIVERSAL =
            parallel("emextras:infinite_multiversal", "Infinite Multiversal Factory", 18);

    public static final List<MachineTier> EVOLVED_FACTORY_TIERS = List.of(
            EVOLVED_OVERCLOCKED, EVOLVED_QUANTUM, EVOLVED_DENSE, EVOLVED_MULTIVERSAL, EVOLVED_CREATIVE
    );
    public static final List<MachineTier> EXTRAS_FACTORY_TIERS = List.of(
            EXTRAS_ABSOLUTE, EXTRAS_SUPREME, EXTRAS_COSMIC, EXTRAS_INFINITE
    );
    public static final List<MachineTier> EMEXTRAS_FACTORY_TIERS = List.of(
            EMEXTRAS_ABSOLUTE_OVERCLOCKED, EMEXTRAS_SUPREME_QUANTUM, EMEXTRAS_COSMIC_DENSE,
            EMEXTRAS_INFINITE_MULTIVERSAL
    );

    public static final List<MachineTier> MEKANISM_FACTORY_TIERS = List.of(
            NORMAL, MEK_BASIC, MEK_ADVANCED, MEK_ELITE, MEK_ULTIMATE
    );

    public static final List<MachineTier> AME_FACTORY_TIERS = List.of(
            NORMAL, MEK_BASIC, MEK_ADVANCED, MEK_ELITE, MEK_ULTIMATE,
            AME_ESSENTIAL, AME_BASIC, AME_ADVANCED, AME_ELITE, AME_ULTIMATE,
            AME_ABSOLUTE, AME_SUPREME, AME_COSMIC, AME_INFINITE, AME_ASTRAL
    );

    public MachineTier {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        if (parallelSlots <= 0) {
            throw new IllegalArgumentException("parallelSlots must be >= 1");
        }
        Objects.requireNonNull(speedMultiplier, "speedMultiplier");
        Objects.requireNonNull(energyMultiplier, "energyMultiplier");
        if (!speedMultiplier.isPositive() || energyMultiplier.isNegative()) {
            throw new IllegalArgumentException("Invalid tier multipliers");
        }
    }

    public static MachineTier parallel(String id, String displayName, int parallelSlots) {
        return new MachineTier(id, displayName, parallelSlots, BigRational.ONE, BigRational.ONE);
    }
}
