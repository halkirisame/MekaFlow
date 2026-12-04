package com.mekaflow.core.math;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Exact arbitrary-precision rational number (numerator / denominator) with canonical reduction.
 * Prevents 32-bit/64-bit integer overflows and floating-point drift at AME-scale processing chains.
 */
public final class BigRational implements Comparable<BigRational> {

    public static final BigRational ZERO = new BigRational(BigInteger.ZERO, BigInteger.ONE);
    public static final BigRational ONE = new BigRational(BigInteger.ONE, BigInteger.ONE);
    public static final BigRational TEN = new BigRational(BigInteger.TEN, BigInteger.ONE);

    private final BigInteger numerator;
    private final BigInteger denominator;

    private BigRational(BigInteger numerator, BigInteger denominator) {
        this.numerator = numerator;
        this.denominator = denominator;
    }

    public static BigRational of(long value) {
        if (value == 0L) {
            return ZERO;
        }
        if (value == 1L) {
            return ONE;
        }
        return new BigRational(BigInteger.valueOf(value), BigInteger.ONE);
    }

    public static BigRational of(BigInteger value) {
        Objects.requireNonNull(value, "value");
        if (value.signum() == 0) {
            return ZERO;
        }
        if (BigInteger.ONE.equals(value)) {
            return ONE;
        }
        return new BigRational(value, BigInteger.ONE);
    }

    public static BigRational of(long numerator, long denominator) {
        return of(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator));
    }

    public static BigRational of(BigInteger numerator, BigInteger denominator) {
        Objects.requireNonNull(numerator, "numerator");
        Objects.requireNonNull(denominator, "denominator");
        if (denominator.signum() == 0) {
            throw new ArithmeticException("Division by zero in BigRational");
        }
        if (numerator.signum() == 0) {
            return ZERO;
        }
        if (denominator.signum() < 0) {
            numerator = numerator.negate();
            denominator = denominator.negate();
        }
        BigInteger gcd = numerator.gcd(denominator);
        if (!BigInteger.ONE.equals(gcd)) {
            numerator = numerator.divide(gcd);
            denominator = denominator.divide(gcd);
        }
        if (BigInteger.ONE.equals(numerator) && BigInteger.ONE.equals(denominator)) {
            return ONE;
        }
        return new BigRational(numerator, denominator);
    }

    public static BigRational ofDecimal(BigDecimal decimal) {
        Objects.requireNonNull(decimal, "decimal");
        if (decimal.signum() == 0) {
            return ZERO;
        }
        int scale = decimal.scale();
        if (scale <= 0) {
            return of(decimal.toBigIntegerExact());
        }
        return of(decimal.unscaledValue(), BigInteger.TEN.pow(scale));
    }

    public static BigRational ofDouble(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Non-finite double: " + value);
        }
        if (value == 0.0d) {
            return ZERO;
        }
        return ofDecimal(BigDecimal.valueOf(value));
    }

    public static BigRational parse(String text) {
        Objects.requireNonNull(text, "text");
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Empty BigRational string");
        }
        int slash = trimmed.indexOf('/');
        if (slash >= 0) {
            BigInteger num = new BigInteger(trimmed.substring(0, slash).trim());
            BigInteger den = new BigInteger(trimmed.substring(slash + 1).trim());
            return of(num, den);
        }
        return ofDecimal(new BigDecimal(trimmed));
    }

    public BigInteger numerator() {
        return numerator;
    }

    public BigInteger denominator() {
        return denominator;
    }

    public boolean isZero() {
        return numerator.signum() == 0;
    }

    public boolean isPositive() {
        return numerator.signum() > 0;
    }

    public boolean isNegative() {
        return numerator.signum() < 0;
    }

    public boolean isIntegral() {
        return BigInteger.ONE.equals(denominator);
    }

    public BigRational add(BigRational other) {
        if (this.isZero()) {
            return other;
        }
        if (other.isZero()) {
            return this;
        }
        if (this.denominator.equals(other.denominator)) {
            return of(this.numerator.add(other.numerator), this.denominator);
        }
        BigInteger num = this.numerator.multiply(other.denominator)
                .add(other.numerator.multiply(this.denominator));
        BigInteger den = this.denominator.multiply(other.denominator);
        return of(num, den);
    }

    public BigRational subtract(BigRational other) {
        if (other.isZero()) {
            return this;
        }
        if (this.isZero()) {
            return other.negate();
        }
        if (this.denominator.equals(other.denominator)) {
            return of(this.numerator.subtract(other.numerator), this.denominator);
        }
        BigInteger num = this.numerator.multiply(other.denominator)
                .subtract(other.numerator.multiply(this.denominator));
        BigInteger den = this.denominator.multiply(other.denominator);
        return of(num, den);
    }

    public BigRational multiply(BigRational other) {
        if (this.isZero() || other.isZero()) {
            return ZERO;
        }
        if (this.equals(ONE)) {
            return other;
        }
        if (other.equals(ONE)) {
            return this;
        }
        return of(this.numerator.multiply(other.numerator), this.denominator.multiply(other.denominator));
    }

    public BigRational divide(BigRational other) {
        if (other.isZero()) {
            throw new ArithmeticException("Division by zero");
        }
        if (this.isZero()) {
            return ZERO;
        }
        if (other.equals(ONE)) {
            return this;
        }
        return of(this.numerator.multiply(other.denominator), this.denominator.multiply(other.numerator));
    }

    public BigRational negate() {
        if (isZero()) {
            return ZERO;
        }
        return new BigRational(numerator.negate(), denominator);
    }

    public BigRational abs() {
        return isNegative() ? negate() : this;
    }

    public BigRational min(BigRational other) {
        return compareTo(other) <= 0 ? this : other;
    }

    public BigRational max(BigRational other) {
        return compareTo(other) >= 0 ? this : other;
    }

    public BigInteger ceil() {
        BigInteger[] divRem = numerator.divideAndRemainder(denominator);
        if (divRem[1].signum() > 0) {
            return divRem[0].add(BigInteger.ONE);
        }
        return divRem[0];
    }

    public BigInteger floor() {
        BigInteger[] divRem = numerator.divideAndRemainder(denominator);
        if (divRem[1].signum() < 0) {
            return divRem[0].subtract(BigInteger.ONE);
        }
        return divRem[0];
    }

    public BigDecimal toBigDecimal(int scale) {
        return new BigDecimal(numerator).divide(new BigDecimal(denominator), scale, RoundingMode.HALF_UP);
    }

    public double toDouble() {
        if (isZero()) {
            return 0.0d;
        }
        return new BigDecimal(numerator)
                .divide(new BigDecimal(denominator), MathContext.DECIMAL64)
                .doubleValue();
    }

    public String toExactString() {
        if (isIntegral()) {
            return numerator.toString();
        }
        return numerator + "/" + denominator;
    }

    @Override
    public int compareTo(BigRational other) {
        if (this == other) {
            return 0;
        }
        return this.numerator.multiply(other.denominator)
                .compareTo(other.numerator.multiply(this.denominator));
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof BigRational other)) {
            return false;
        }
        return numerator.equals(other.numerator) && denominator.equals(other.denominator);
    }

    @Override
    public int hashCode() {
        return Objects.hash(numerator, denominator);
    }

    @Override
    public String toString() {
        return toExactString();
    }
}
