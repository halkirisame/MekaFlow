package com.mekaflow.core.model;

import java.util.Objects;

/**
 * Canonical identity of any resource (item, fluid, chemical, custom JEI/EMI ingredient).
 * Equality is strictly determined by (kind, id, variantHash); displayName is presentation metadata only.
 */
public final class ResourceKey implements Comparable<ResourceKey> {

    private final ResourceKind kind;
    private final String id;
    private final String variantHash;
    private final String displayName;

    public ResourceKey(ResourceKind kind, String id, String variantHash, String displayName) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.id = Objects.requireNonNull(id, "id").trim();
        if (this.id.isEmpty()) {
            throw new IllegalArgumentException("ResourceKey id must not be blank");
        }
        this.variantHash = variantHash == null ? "" : variantHash.trim();
        this.displayName = (displayName == null || displayName.isBlank()) ? this.id : displayName;
    }

    public static ResourceKey of(ResourceKind kind, String id) {
        return new ResourceKey(kind, id, "", id);
    }

    public static ResourceKey of(ResourceKind kind, String id, String displayName) {
        return new ResourceKey(kind, id, "", displayName);
    }

    public static ResourceKey item(String id, String displayName) {
        return new ResourceKey(ResourceKind.ITEM, id, "", displayName);
    }

    public static ResourceKey fluid(String id, String displayName) {
        return new ResourceKey(ResourceKind.FLUID, id, "", displayName);
    }

    public static ResourceKey chemical(String id, String displayName) {
        return new ResourceKey(ResourceKind.CHEMICAL, id, "", displayName);
    }

    public static ResourceKey gas(String id, String displayName) {
        return new ResourceKey(ResourceKind.GAS, id, "", displayName);
    }

    public static ResourceKey parseCanonical(String canonical, String displayName) {
        Objects.requireNonNull(canonical, "canonical");
        int firstColon = canonical.indexOf(':');
        if (firstColon <= 0) {
            throw new IllegalArgumentException("Invalid canonical ResourceKey: " + canonical);
        }
        String prefix = canonical.substring(0, firstColon);
        String rest = canonical.substring(firstColon + 1);
        String id;
        String hash = "";
        int hashIdx = rest.indexOf('#');
        if (hashIdx >= 0) {
            id = rest.substring(0, hashIdx);
            hash = rest.substring(hashIdx + 1);
        } else {
            id = rest;
        }
        return new ResourceKey(ResourceKind.fromPrefix(prefix), id, hash, displayName);
    }

    public ResourceKind kind() {
        return kind;
    }

    public String id() {
        return id;
    }

    public String variantHash() {
        return variantHash;
    }

    public String displayName() {
        return displayName;
    }

    public String namespace() {
        int idx = id.indexOf(':');
        return idx > 0 ? id.substring(0, idx) : "minecraft";
    }

    public String canonicalId() {
        String base = kind.prefix() + ":" + id;
        return variantHash.isEmpty() ? base : base + "#" + variantHash;
    }

    @Override
    public int compareTo(ResourceKey other) {
        int cmp = this.kind.compareTo(other.kind);
        if (cmp != 0) {
            return cmp;
        }
        cmp = this.id.compareTo(other.id);
        if (cmp != 0) {
            return cmp;
        }
        return this.variantHash.compareTo(other.variantHash);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ResourceKey other)) {
            return false;
        }
        return kind == other.kind
                && id.equals(other.id)
                && variantHash.equals(other.variantHash);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, id, variantHash);
    }

    @Override
    public String toString() {
        return canonicalId();
    }
}
