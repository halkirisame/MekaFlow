package com.mekaflow.core.layout;

public record NodeLayout(
        String nodeId,
        double x,
        double y,
        double width,
        double height,
        int layer,
        int order
) {
    public double centerX() {
        return x + width / 2.0d;
    }

    public double centerY() {
        return y + height / 2.0d;
    }

    public double right() {
        return x + width;
    }

    public double bottom() {
        return y + height;
    }

    public boolean contains(double px, double py) {
        return px >= x && px <= right() && py >= y && py <= bottom();
    }
}
