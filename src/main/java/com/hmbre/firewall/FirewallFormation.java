package com.hmbre.firewall;

import java.util.ArrayList;
import java.util.List;

/** Exact twelve-point, thirty-degree circular formation used by stationary FIREWALL cores. */
public final class FirewallFormation {
    private static final List<Point> CIRCLE = createCircle();

    public static List<Point> circle() {
        return CIRCLE;
    }

    private static List<Point> createCircle() {
        List<Point> points = new ArrayList<>(12);
        for (int index = 0; index < 12; index++) {
            double angle = Math.toRadians(index * 30.0D);
            points.add(new Point((float) Math.cos(angle), (float) Math.sin(angle), 0.0F));
        }
        return List.copyOf(points);
    }

    public record Point(float x, float y, float z) {}

    private FirewallFormation() {}
}
