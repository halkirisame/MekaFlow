package com.mekaflow.core.math;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;

/**
 * Human-readable formatting for arbitrary-scale quantities, fluids/chemicals, energy (FE), and durations.
 */
public final class QuantityFormatter {

    private static final String[] SI_SUFFIXES = {"", "k", "M", "G", "T", "P", "E", "Z", "Y"};
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1000L);
    private static final BigRational TWENTY = BigRational.of(20L);
    private static final BigRational SIXTY = BigRational.of(60L);
    private static final BigInteger TEN_BI = BigInteger.TEN;
    private static final BigInteger SIXTY_BI = BigInteger.valueOf(60L);
    private static final BigInteger TENTHS_PER_HOUR = BigInteger.valueOf(36_000L);
    private static final BigInteger TENTHS_PER_MINUTE = BigInteger.valueOf(600L);

    private QuantityFormatter() {
    }

    public static String formatCount(BigRational value) {
        if (value.isZero()) {
            return "0";
        }
        BigDecimal dec = value.toBigDecimal(3).stripTrailingZeros();
        if (dec.abs().compareTo(THOUSAND) < 0) {
            return dec.toPlainString();
        }
        return formatScaled(dec, "");
    }

    public static String formatFluidMb(BigRational milliBuckets) {
        if (milliBuckets.isZero()) {
            return "0 mB";
        }
        BigDecimal dec = milliBuckets.toBigDecimal(2).stripTrailingZeros();
        if (dec.abs().compareTo(THOUSAND) < 0) {
            return dec.toPlainString() + " mB";
        }
        BigDecimal buckets = dec.divide(THOUSAND, 3, RoundingMode.HALF_UP).stripTrailingZeros();
        if (buckets.abs().compareTo(THOUSAND) < 0) {
            return buckets.toPlainString() + " B";
        }
        return formatScaled(buckets, "B");
    }

    public static String formatEnergy(BigRational fe) {
        if (fe.isZero()) {
            return "0 FE";
        }
        BigDecimal dec = fe.toBigDecimal(2).stripTrailingZeros();
        if (dec.abs().compareTo(THOUSAND) < 0) {
            return dec.toPlainString() + " FE";
        }
        return formatScaled(dec, "FE");
    }

    public static String formatEnergyPerTick(BigRational fePerTick) {
        return formatEnergy(fePerTick) + "/t";
    }

    public static String formatDurationTicks(BigRational ticks) {
        if (ticks.isZero()) {
            return "0t";
        }
        if (ticks.compareTo(TWENTY) < 0) {
            return ticks.toBigDecimal(2).stripTrailingZeros().toPlainString() + "t";
        }
        BigRational seconds = ticks.divide(TWENTY);
        if (seconds.compareTo(SIXTY) < 0) {
            BigDecimal secDec = seconds.toBigDecimal(2).stripTrailingZeros();
            if (secDec.compareTo(BigDecimal.valueOf(60L)) < 0) {
                return secDec.toPlainString() + "s";
            }
        }
        // Round to tenths of a second first so seconds never round up to 60s.
        BigDecimal roundedTenths = seconds.multiply(BigRational.TEN).toBigDecimal(0);
        BigInteger totalTenths = roundedTenths.toBigInteger();
        boolean negative = totalTenths.signum() < 0;
        BigInteger absTenths = totalTenths.abs();

        BigInteger[] hRem = absTenths.divideAndRemainder(TENTHS_PER_HOUR);
        BigInteger hours = hRem[0];
        BigInteger[] mRem = hRem[1].divideAndRemainder(TENTHS_PER_MINUTE);
        BigInteger minutes = mRem[0];
        BigInteger[] sRem = mRem[1].divideAndRemainder(TEN_BI);
        BigInteger wholeSec = sRem[0];
        BigInteger tenths = sRem[1];

        StringBuilder sb = new StringBuilder();
        if (negative) {
            sb.append('-');
        }
        if (hours.signum() > 0) {
            sb.append(hours).append("h ");
        }
        if (minutes.signum() > 0 || hours.signum() > 0) {
            sb.append(minutes).append("m ");
        }
        sb.append(wholeSec);
        if (tenths.signum() > 0) {
            sb.append('.').append(tenths);
        }
        sb.append('s');
        return sb.toString();
    }

    private static String formatScaled(BigDecimal value, String unit) {
        BigDecimal scaled = value;
        int idx = 0;
        while (scaled.abs().compareTo(THOUSAND) >= 0 && idx < SI_SUFFIXES.length - 1) {
            scaled = scaled.divide(THOUSAND, 3, RoundingMode.HALF_UP);
            idx++;
        }
        BigDecimal rounded = scaled.setScale(2, RoundingMode.HALF_UP);
        if (rounded.abs().compareTo(THOUSAND) >= 0 && idx < SI_SUFFIXES.length - 1) {
            rounded = rounded.divide(THOUSAND, 2, RoundingMode.HALF_UP);
            idx++;
        }
        String number = rounded.stripTrailingZeros().toPlainString();
        String suffix = SI_SUFFIXES[idx];
        if (unit.isEmpty()) {
            return number + suffix;
        }
        return number + " " + suffix + unit;
    }
}
