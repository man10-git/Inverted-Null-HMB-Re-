package com.hmbre.firewall;

import java.util.ArrayList;
import java.util.List;

/** Immutable, unit-radius icosahedron topology shared by all FIREWALL renderers. */
public final class FirewallGeometry {

    private static final int VERTEX_COUNT = 12;
    private static final float EDGE_DISTANCE_EPSILON = 1.0E-5F;

    private static final List<Vertex> VERTICES = createVertices();
    private static final List<Edge> EDGES = createEdges(VERTICES);
    private static final List<Face> FACES = createFaces(VERTICES, EDGES);

    public static List<Vertex> vertices() {
        return VERTICES;
    }

    public static List<Edge> edges() {
        return EDGES;
    }

    public static List<Face> faces() {
        return FACES;
    }

    private static List<Vertex> createVertices() {
        float phi = (1.0F + (float) Math.sqrt(5.0F)) / 2.0F;
        List<Vertex> vertices = new ArrayList<>(VERTEX_COUNT);
        addVertex(vertices, 0.0F, 1.0F, phi);
        addVertex(vertices, 0.0F, -1.0F, phi);
        addVertex(vertices, 0.0F, 1.0F, -phi);
        addVertex(vertices, 0.0F, -1.0F, -phi);

        addVertex(vertices, 1.0F, phi, 0.0F);
        addVertex(vertices, -1.0F, phi, 0.0F);
        addVertex(vertices, 1.0F, -phi, 0.0F);
        addVertex(vertices, -1.0F, -phi, 0.0F);

        addVertex(vertices, phi, 0.0F, 1.0F);
        addVertex(vertices, -phi, 0.0F, 1.0F);
        addVertex(vertices, phi, 0.0F, -1.0F);
        addVertex(vertices, -phi, 0.0F, -1.0F);
        return List.copyOf(vertices);
    }

    private static void addVertex(List<Vertex> vertices, float x, float y, float z) {
        double inverseLength = 1.0D / Math.sqrt((double) x * x + (double) y * y + (double) z * z);
        vertices.add(new Vertex((float) (x * inverseLength),
                (float) (y * inverseLength), (float) (z * inverseLength)));
    }

    private static List<Edge> createEdges(List<Vertex> vertices) {
        float shortestDistanceSqr = Float.MAX_VALUE;
        for (int a = 0; a < vertices.size(); a++) {
            for (int b = a + 1; b < vertices.size(); b++) {
                shortestDistanceSqr = Math.min(shortestDistanceSqr,
                        distanceSqr(vertices.get(a), vertices.get(b)));
            }
        }

        float maximumEdgeDistanceSqr = shortestDistanceSqr + EDGE_DISTANCE_EPSILON;
        List<Edge> edges = new ArrayList<>(30);
        for (int a = 0; a < vertices.size(); a++) {
            for (int b = a + 1; b < vertices.size(); b++) {
                float distanceSqr = distanceSqr(vertices.get(a), vertices.get(b));
                if (distanceSqr <= maximumEdgeDistanceSqr) {
                    edges.add(new Edge(a, b, (float) Math.sqrt(distanceSqr)));
                }
            }
        }
        if (edges.size() != 30) {
            throw new IllegalStateException("Icosahedron must have 30 edges, got " + edges.size());
        }
        return List.copyOf(edges);
    }

    private static List<Face> createFaces(List<Vertex> vertices, List<Edge> edges) {
        boolean[][] connected = new boolean[vertices.size()][vertices.size()];
        for (Edge edge : edges) {
            connected[edge.a()][edge.b()] = true;
            connected[edge.b()][edge.a()] = true;
        }

        List<Face> faces = new ArrayList<>(20);
        for (int a = 0; a < vertices.size(); a++) {
            for (int b = a + 1; b < vertices.size(); b++) {
                if (!connected[a][b]) continue;
                for (int c = b + 1; c < vertices.size(); c++) {
                    if (connected[a][c] && connected[b][c]) {
                        faces.add(outwardFace(vertices, a, b, c));
                    }
                }
            }
        }
        if (faces.size() != 20) {
            throw new IllegalStateException("Icosahedron must have 20 faces, got " + faces.size());
        }
        return List.copyOf(faces);
    }

    /** Uses (b - a) x (c - a); a positive dot with the face centroid points outwards. */
    private static Face outwardFace(List<Vertex> vertices, int a, int b, int c) {
        Vertex va = vertices.get(a);
        Vertex vb = vertices.get(b);
        Vertex vc = vertices.get(c);
        double abX = (double) vb.x() - va.x();
        double abY = (double) vb.y() - va.y();
        double abZ = (double) vb.z() - va.z();
        double acX = (double) vc.x() - va.x();
        double acY = (double) vc.y() - va.y();
        double acZ = (double) vc.z() - va.z();
        double normalX = abY * acZ - abZ * acY;
        double normalY = abZ * acX - abX * acZ;
        double normalZ = abX * acY - abY * acX;
        double centroidX = (double) va.x() + vb.x() + vc.x();
        double centroidY = (double) va.y() + vb.y() + vc.y();
        double centroidZ = (double) va.z() + vb.z() + vc.z();
        double outwardDot = normalX * centroidX + normalY * centroidY + normalZ * centroidZ;
        return outwardDot >= 0.0D ? new Face(a, b, c) : new Face(a, c, b);
    }

    private static float distanceSqr(Vertex a, Vertex b) {
        float dx = b.x() - a.x();
        float dy = b.y() - a.y();
        float dz = b.z() - a.z();
        return dx * dx + dy * dy + dz * dz;
    }

    public record Vertex(float x, float y, float z) {}

    public record Edge(int a, int b, float length) {}

    public record Face(int a, int b, int c) {}

    private FirewallGeometry() {}
}
