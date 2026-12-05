package com.mekaflow.core.model;

/**
 * Unified resource type covering items, fluids, Mekanism 1.20.1/1.21.1 chemicals, and custom types.
 * Energy is not a resource: it is carried as FE/t on {@link ProcessSpec} and {@link ProcessMetrics}.
 */
public enum ResourceKind {
    ITEM("item", false),
    FLUID("fluid", true),
    GAS("mek_gas", true),
    INFUSE_TYPE("mek_infuse", true),
    PIGMENT("mek_pigment", true),
    SLURRY("mek_slurry", true),
    CHEMICAL("mek_chemical", true),
    CUSTOM("custom", false);

    private final String prefix;
    private final boolean fluidLike;

    ResourceKind(String prefix, boolean fluidLike) {
        this.prefix = prefix;
        this.fluidLike = fluidLike;
    }

    public String prefix() {
        return prefix;
    }

    public boolean isFluidLike() {
        return fluidLike;
    }

    public static ResourceKind fromPrefix(String prefix) {
        for (ResourceKind kind : values()) {
            if (kind.prefix.equals(prefix)) {
                return kind;
            }
        }
        return CUSTOM;
    }
}
