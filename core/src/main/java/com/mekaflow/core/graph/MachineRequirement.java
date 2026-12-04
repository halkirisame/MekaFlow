package com.mekaflow.core.graph;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.MachineTier;

import java.math.BigInteger;
import java.util.Map;

/**
 * Aggregated machine count and steady power requirement grouped by machine category, tier, and upgrades.
 */
public record MachineRequirement(
        String categoryId,
        String machineDisplayName,
        MachineTier tier,
        Map<String, Integer> upgrades,
        BigRational exactMachines,
        BigInteger ceilingMachines,
        BigRational activeFePerTick
) {
    public MachineRequirement {
        upgrades = upgrades == null ? Map.of() : Map.copyOf(upgrades);
    }
}
