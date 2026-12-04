package com.mekaflow.core.model;

import com.mekaflow.core.math.BigRational;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProcessSpecTest {

    @Test
    void onlyTheCraftingPlaceholderIsInstantCrafting() {
        assertTrue(ProcessSpec.craftingInstant().isInstantCrafting());
        assertFalse(ProcessSpec.simple(BigRational.of(200L), BigRational.ZERO, AccuracyLevel.EXACT).isInstantCrafting());
        assertFalse(ProcessSpec.unknown().isInstantCrafting());
        assertFalse(ProcessSpec.craftingInstant().withManualOverride(BigRational.ONE, null).isInstantCrafting());
    }
}
