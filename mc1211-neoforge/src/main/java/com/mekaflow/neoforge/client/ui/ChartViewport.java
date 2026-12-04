package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.NodeLayout;

/**
 * Screen-space viewport for the infinite MekaFlow chart canvas.
 *
 * <p>All layout geometry is expressed in world pixels. The viewport converts to and from screen
 * pixels using {@code screen = world * zoom + offset}. Panning and zooming never mutate the
 * layout, so the same geometry can be reused by the tiled PNG exporter.</p>
 */
public final class ChartViewport {

    /** Low enough to reach the L2 icon tiles and plain squares on charts of several hundred nodes (§4.3). */
    public static final double MIN_ZOOM = 0.05d;
    public static final double MAX_ZOOM = 2.50d;

    private static final double ZOOM_STEP = 1.15d;
    private static final double FIT_PADDING = 24.0d;

    private double offsetX;
    private double offsetY;
    private double zoom = 1.0d;

    public double offsetX() {
        return offsetX;
    }

    public double offsetY() {
        return offsetY;
    }

    public double zoom() {
        return zoom;
    }

    public void setOffset(double offsetX, double offsetY) {
        this.offsetX = finite(offsetX);
        this.offsetY = finite(offsetY);
    }

    public void setOffsetX(double offsetX) {
        this.offsetX = finite(offsetX);
    }

    public void setOffsetY(double offsetY) {
        this.offsetY = finite(offsetY);
    }

    public void setZoom(double zoom) {
        this.zoom = clampZoom(zoom);
    }

    public void reset() {
        offsetX = 0.0d;
        offsetY = 0.0d;
        zoom = 1.0d;
    }

    public double screenToWorldX(double screenX) {
        return (screenX - offsetX) / zoom;
    }

    public double screenToWorldY(double screenY) {
        return (screenY - offsetY) / zoom;
    }

    public double worldToScreenX(double worldX) {
        return worldX * zoom + offsetX;
    }

    public double worldToScreenY(double worldY) {
        return worldY * zoom + offsetY;
    }

    public void panBy(double screenDeltaX, double screenDeltaY) {
        offsetX += finite(screenDeltaX);
        offsetY += finite(screenDeltaY);
    }

    /**
     * Zooms around a fixed screen-space point. A positive {@code wheelDelta} zooms in.
     */
    public void zoomAt(double screenX, double screenY, double wheelDelta) {
        if (!Double.isFinite(screenX) || !Double.isFinite(screenY) || wheelDelta == 0.0d) {
            return;
        }
        double targetZoom = clampZoom(zoom * Math.pow(ZOOM_STEP, wheelDelta));
        if (targetZoom == zoom) {
            return;
        }
        double worldX = screenToWorldX(screenX);
        double worldY = screenToWorldY(screenY);
        zoom = targetZoom;
        offsetX = screenX - worldX * zoom;
        offsetY = screenY - worldY * zoom;
    }

    /**
     * Fits the complete layout into the supplied view with a small visual margin.
     */
    public void fitToBounds(ChartLayout layout, int viewWidth, int viewHeight) {
        fitToBounds(layout, viewWidth, viewHeight, FIT_PADDING);
    }

    public void fitToBounds(ChartLayout layout, int viewWidth, int viewHeight, double padding) {
        if (layout == null || viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        double contentWidth = Math.max(1.0d, layout.totalWidth());
        double contentHeight = Math.max(1.0d, layout.totalHeight());
        double safePadding = Math.max(0.0d, finite(padding));
        double availableWidth = Math.max(1.0d, viewWidth - safePadding * 2.0d);
        double availableHeight = Math.max(1.0d, viewHeight - safePadding * 2.0d);

        zoom = clampZoom(Math.min(1.0d, Math.min(availableWidth / contentWidth, availableHeight / contentHeight)));
        offsetX = (viewWidth - contentWidth * zoom) / 2.0d;
        offsetY = (viewHeight - contentHeight * zoom) / 2.0d;
    }

    /**
     * Centers the supplied node without changing the current zoom level.
     */
    public void centerOn(NodeLayout node, int viewWidth, int viewHeight) {
        if (node == null || viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        offsetX = viewWidth / 2.0d - node.centerX() * zoom;
        offsetY = viewHeight / 2.0d - node.centerY() * zoom;
    }

    /**
     * World-space visibility test used by the canvas renderer for viewport culling.
     */
    public boolean intersects(double worldMinX, double worldMinY, double worldMaxX, double worldMaxY,
                              double clipMinX, double clipMinY, double clipMaxX, double clipMaxY) {
        return worldMaxX >= clipMinX
                && worldMaxY >= clipMinY
                && worldMinX <= clipMaxX
                && worldMinY <= clipMaxY;
    }

    private static double clampZoom(double value) {
        if (!Double.isFinite(value)) {
            return 1.0d;
        }
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, value));
    }

    private static double finite(double value) {
        return Double.isFinite(value) ? value : 0.0d;
    }
}
