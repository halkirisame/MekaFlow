package com.mekaflow.core.math;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BigRationalTest {

    @Test
    void exactFractionReductionAndArithmetic() {
        BigRational a = BigRational.of(2, 6);
        BigRational b = BigRational.of(1, 6);
        assertEquals(BigRational.of(1, 2), a.add(b));
        assertEquals(BigRational.of(1, 6), a.subtract(b));
        assertEquals(BigRational.of(1, 18), a.multiply(b));
        assertEquals(BigRational.of(2), a.divide(b));
    }

    @Test
    void handlesAmeScaleNumbersBeyond64BitLong() {
        BigInteger huge = new BigInteger("1000000000000000000000000"); // 10^24 FE
        BigRational total = BigRational.of(huge).multiply(BigRational.of(3, 2));
        assertEquals(new BigInteger("1500000000000000000000000"), total.ceil());
        assertEquals("1.5 YFE", QuantityFormatter.formatEnergy(total));
    }

    @Test
    void ceilAndFloorHandleFractionsCorrectly() {
        assertEquals(BigInteger.valueOf(4), BigRational.of(10, 3).ceil());
        assertEquals(BigInteger.valueOf(3), BigRational.of(10, 3).floor());
        assertEquals(BigInteger.valueOf(3), BigRational.of(9, 3).ceil());
        assertEquals(BigInteger.valueOf(-3), BigRational.of(-10, 3).ceil());
        assertEquals(BigInteger.valueOf(-4), BigRational.of(-10, 3).floor());
    }

    @Test
    void parseAndFormatRoundTrip() {
        assertEquals(BigRational.of(3, 4), BigRational.parse("3/4"));
        assertEquals(BigRational.of(125, 10), BigRational.parse("12.5"));
        assertEquals("2.5 B", QuantityFormatter.formatFluidMb(BigRational.of(2500)));
        assertEquals("15t", QuantityFormatter.formatDurationTicks(BigRational.of(15)));
        assertEquals("1m 5s", QuantityFormatter.formatDurationTicks(BigRational.of(1300)));
        assertThrows(ArithmeticException.class, () -> BigRational.ONE.divide(BigRational.ZERO));
        assertTrue(BigRational.of(1, 1000000).isPositive());
    }

    @Test
    void smallRationalsAndFormatterBoundaryCases() {
        assertTrue(BigRational.of(1, 10_000_000_000_000_000L).toDouble() > 0.0d);
        assertEquals("1M", QuantityFormatter.formatCount(BigRational.of(999_996)));
        assertEquals("2m 0s", QuantityFormatter.formatDurationTicks(BigRational.of(2399)));
        BigRational hugeTicks = BigRational.of(BigInteger.TEN.pow(400));
        assertTrue(QuantityFormatter.formatDurationTicks(hugeTicks).endsWith("s"));
        assertEquals("-1m 5s", QuantityFormatter.formatDurationTicks(BigRational.of(-1300)));
        assertEquals("-2.5s", QuantityFormatter.formatDurationTicks(BigRational.of(-50)));
    }
}
