package com.mekaflow.core.model;

/**
 * Indicates how reliable a recipe's FE and processing-time metadata is.
 */
public enum AccuracyLevel {
    EXACT,
    CONFIG_DERIVED,
    USER_DEFINED,
    ESTIMATED,
    UNKNOWN
}
