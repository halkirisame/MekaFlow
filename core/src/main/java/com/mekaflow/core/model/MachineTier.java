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
