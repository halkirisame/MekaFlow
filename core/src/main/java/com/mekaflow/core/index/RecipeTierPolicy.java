package com.mekaflow.core.index;

/**
 * How automatic recipe selection treats recipes that need a much deeper machine than the alternatives.
 */
public enum RecipeTierPolicy {
    /** Prefer recipes made in the shallowest machines; advanced-machine recipes are used only as a last resort. */
    STANDARD,
    /** Prefer advanced-machine recipes that shorten the chain; advanced recipes that do not shorten it stay last. */
    ALLOW_SHORTCUT
}
