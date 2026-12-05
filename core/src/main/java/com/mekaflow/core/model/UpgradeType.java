package com.mekaflow.core.model;

import java.util.Objects;

/**
 * Descriptor of an installable machine upgrade (Speed, Energy, Gas/Chemical, Stack, HyperSpeed, AE2 Acceleration).
 */
public record UpgradeType(
        String id,
        String displayName,
        int maxCount,
        int defaultCount
) {
    public static final UpgradeType MEKANISM_SPEED = new UpgradeType("mekanism:speed", "Speed Upgrade", 8, 0);
    public static final UpgradeType MEKANISM_ENERGY = new UpgradeType("mekanism:energy", "Energy Upgrade", 8, 0);
    public static final UpgradeType MEKANISM_GAS = new UpgradeType("mekanism:gas", "Gas/Chemical Upgrade", 8, 0);
    public static final UpgradeType AME_STACK = new UpgradeType("ame:stack", "Stack Upgrade", 8, 0);
    public static final UpgradeType AME_HYPER_SPEED = new UpgradeType("ame:hyper_speed", "Hyper Speed Upgrade", 8, 0);
    public static final UpgradeType AME_STARDUST_SPEED =
            new UpgradeType("ame:stardust_speed", "Stardust Speed Upgrade", 16, 0);
    public static final UpgradeType EMPOWERED_SPEED =
            new UpgradeType("mekanism_empowered:empowered_speed", "Empowered Speed Upgrade", 8, 0);
    public static final UpgradeType EMPOWERED_ENERGY =
            new UpgradeType("mekanism_empowered:empowered_energy", "Empowered Energy Upgrade", 8, 0);
    public static final UpgradeType AE2_ACCELERATION = new UpgradeType("ae2:acceleration", "Acceleration Card", 4, 0);
    public static final UpgradeType AE2_ACCELERATION_5 = new UpgradeType("ae2:acceleration_5", "Acceleration Card", 5, 0);

    public UpgradeType {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        if (maxCount < 0) {
            throw new IllegalArgumentException("maxCount must be >= 0");
        }
        if (defaultCount < 0 || defaultCount > maxCount) {
            throw new IllegalArgumentException("defaultCount must be in [0, maxCount]");
        }
    }
}
