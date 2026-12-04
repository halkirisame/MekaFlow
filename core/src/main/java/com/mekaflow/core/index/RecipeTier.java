package com.mekaflow.core.index;

/**
 * Machine-depth class of a recipe among the producers of the same resource.
 */
public enum RecipeTier {
    /** Machine depth is within the threshold of the shallowest alternative (or unknown). */
    STANDARD,
    /** Needs a machine at least the threshold deeper than the shallowest alternative, without shortening the chain. */
    ADVANCED,
    /** Needs an advanced machine and has fewer steps to raw materials than every standard alternative. */
    SHORTCUT
}
