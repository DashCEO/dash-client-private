package com.dash.client.client.render.fourd;

import java.util.ArrayList;
import java.util.List;

/** Projects regular 4D polytopes for upload to the Dash 3D pipeline. */
public final class Dash4DRenderer {
    private static final Plane[] ROTATION_PLANES = Plane.values();
    private static final float EDGE_TOLERANCE = 1.0e-5F;
    private final DashMatrix4D transform = new DashMatrix4D();
    private final float[] rotated = new float[4];

    public record Vertex4D(float x, float y, float z, float w) {}

    public enum Plane {
        XY(0, 1),
        XZ(0, 2),
        XW(0, 3),
        YZ(1, 2),
        YW(1, 3),
        ZW(2, 3);

        private final int firstAxis;
        private final int secondAxis;

        Plane(int firstAxis, int secondAxis) {
            this.firstAxis = firstAxis;
            this.secondAxis = secondAxis;
        }

        int firstAxis() {
            return firstAxis;
        }

        int secondAxis() {
            return secondAxis;
        }
    }

    public enum Shape {
        TESSERACT("Tesseract", tesseractVertices(), true),
        FIVE_CELL("5-cell", simplexVertices(), false),
        SIXTEEN_CELL("16-cell", crossPolytopeVertices(), false),
        TWENTY_FOUR_CELL("24-cell", twentyFourCellVertices(), false);

        private final String label;
        private final Vertex4D[] vertices;
        private final int[] edges;
        private final int[] triangles;
        private final int faces;

        Shape(String label, Vertex4D[] vertices, boolean squareFaces) {
            this.label = label;
            this.vertices = vertices;
            boolean[][] adjacency = edgeGraph(vertices);
            this.edges = makeEdges(adjacency);
            this.triangles = squareFaces ? triangulateTesseract() : triangulateCliques(adjacency);
            this.faces = triangles.length / (squareFaces ? 6 : 3);
        }

        public String label() {
            return label;
        }

        public int vertexCount() {
            return vertices.length;
        }

        public int edgeCount() {
            return edges.length / 2;
        }

        public int faceCount() {
            return faces;
        }

        public int triangleCount() {
            return triangles.length / 3;
        }

        public int[] edgeIndices() {
            return edges.clone();
        }

        public int[] triangleIndices() {
            return triangles.clone();
        }
    }

    /**
     * Projects onto W=0 from a viewpoint at (0, 0, 0, distance4D). All input vertices are
     * on the unit hypersphere, so a viewpoint with W greater than 1 cannot hit a singularity.
     * Angles follow the order of Plane values. Destination stores a contiguous XYZ triple per vertex.
     */
    public void project(Shape shape, float[] anglesRadians, float distance4D, float[] xyz) {
        if (anglesRadians.length != ROTATION_PLANES.length || xyz.length < shape.vertexCount() * 3
                || !Float.isFinite(distance4D) || distance4D <= 1.0F) {
            throw new IllegalArgumentException("Projection requires six angles, XYZ storage, and W distance above 1.");
        }

        transform.identity();
        for (int index = 0; index < ROTATION_PLANES.length; index++) {
            transform.rotate(ROTATION_PLANES[index], anglesRadians[index]);
        }
        for (int vertex = 0; vertex < shape.vertices.length; vertex++) {
            transform.transform(shape.vertices[vertex], rotated);
            // Float roundoff in a sequence of rotations can overshoot the unit hypersphere.
            float w = Math.clamp(rotated[3], -1.0F, 1.0F);
            float perspective = distance4D / (distance4D - w);
            int offset = vertex * 3;
            xyz[offset] = rotated[0] * perspective;
            xyz[offset + 1] = rotated[1] * perspective;
            xyz[offset + 2] = rotated[2] * perspective;
        }
    }

    /**
     * Expands the indexed 2-faces for flat normals in the projected 3D mesh. Each emitted
     * triangle has three distinct vertices and uses a local (0,0), (1,0), (0,1) UV chart.
     */
    public static void writeSolid(Shape shape, float[] xyz, float[] positions, float[] normals,
                                  float[] uvs, int[] indices) {
        int vertices = shape.triangles.length;
        if (xyz.length < shape.vertexCount() * 3 || positions.length < vertices * 3
                || normals.length < vertices * 3 || uvs.length < vertices * 2 || indices.length < vertices) {
            throw new IllegalArgumentException("Insufficient storage for the projected 4D solid.");
        }
        for (int triangle = 0; triangle < vertices; triangle += 3) {
            for (int corner = 0; corner < 3; corner++) {
                int destination = triangle + corner;
                System.arraycopy(xyz, shape.triangles[destination] * 3, positions, destination * 3, 3);
                indices[destination] = destination;
                uvs[destination * 2] = corner == 1 ? 1.0F : 0.0F;
                uvs[destination * 2 + 1] = corner == 2 ? 1.0F : 0.0F;
            }

            int a = triangle * 3;
            int b = a + 3;
            int c = a + 6;
            float abX = positions[b] - positions[a];
            float abY = positions[b + 1] - positions[a + 1];
            float abZ = positions[b + 2] - positions[a + 2];
            float acX = positions[c] - positions[a];
            float acY = positions[c + 1] - positions[a + 1];
            float acZ = positions[c + 2] - positions[a + 2];
            float normalX = abY * acZ - abZ * acY;
            float normalY = abZ * acX - abX * acZ;
            float normalZ = abX * acY - abY * acX;
            float lengthSquared = normalX * normalX + normalY * normalY + normalZ * normalZ;
            if (lengthSquared > 1.0e-12F) {
                float inverseLength = 1.0F / (float) Math.sqrt(lengthSquared);
                normalX *= inverseLength;
                normalY *= inverseLength;
                normalZ *= inverseLength;
            } else {
                // A face seen edge-on contributes no rasterized area.
                normalX = 0.0F;
                normalY = 0.0F;
                normalZ = 1.0F;
            }
            for (int offset = a; offset <= c; offset += 3) {
                normals[offset] = normalX;
                normals[offset + 1] = normalY;
                normals[offset + 2] = normalZ;
            }
        }
    }

    private static Vertex4D[] tesseractVertices() {
        Vertex4D[] vertices = new Vertex4D[16];
        for (int index = 0; index < vertices.length; index++) {
            vertices[index] = new Vertex4D(bitSign(index, 1), bitSign(index, 2),
                    bitSign(index, 4), bitSign(index, 8));
        }
        return vertices;
    }

    private static float bitSign(int index, int bit) {
        return (index & bit) == 0 ? -0.5F : 0.5F;
    }

    private static Vertex4D[] simplexVertices() {
        // The standard basis vectors in R5, centered and expressed in an orthonormal
        // Helmert basis for the sum-zero hyperplane. This yields a regular unit 4-simplex.
        Vertex4D[] vertices = new Vertex4D[5];
        for (int index = 0; index < vertices.length; index++) {
            float[] coordinates = new float[4];
            for (int axis = 0; axis < 4; axis++) {
                float scale = (float) Math.sqrt(1.25 / ((axis + 1) * (axis + 2)));
                if (index <= axis) {
                    coordinates[axis] = scale;
                } else if (index == axis + 1) {
                    coordinates[axis] = -(axis + 1) * scale;
                }
            }
            vertices[index] = vertex(coordinates);
        }
        return vertices;
    }

    private static Vertex4D[] crossPolytopeVertices() {
        Vertex4D[] vertices = new Vertex4D[8];
        for (int axis = 0; axis < 4; axis++) {
            float[] coordinates = new float[4];
            coordinates[axis] = -1.0F;
            vertices[axis * 2] = vertex(coordinates);
            coordinates[axis] = 1.0F;
            vertices[axis * 2 + 1] = vertex(coordinates);
        }
        return vertices;
    }

    private static Vertex4D[] twentyFourCellVertices() {
        Vertex4D[] vertices = new Vertex4D[24];
        float value = (float) (1.0 / Math.sqrt(2.0));
        int index = 0;
        for (int first = 0; first < 4; first++) {
            for (int second = first + 1; second < 4; second++) {
                float[] coordinates = new float[4];
                for (int signs = 0; signs < 4; signs++) {
                    coordinates[first] = (signs & 1) == 0 ? -value : value;
                    coordinates[second] = (signs & 2) == 0 ? -value : value;
                    vertices[index++] = vertex(coordinates);
                }
            }
        }
        return vertices;
    }

    private static Vertex4D vertex(float[] coordinates) {
        return new Vertex4D(coordinates[0], coordinates[1], coordinates[2], coordinates[3]);
    }

    private static boolean[][] edgeGraph(Vertex4D[] vertices) {
        float shortest = Float.POSITIVE_INFINITY;
        for (int a = 0; a < vertices.length; a++) {
            for (int b = a + 1; b < vertices.length; b++) {
                shortest = Math.min(shortest, distanceSquared(vertices[a], vertices[b]));
            }
        }
        boolean[][] adjacency = new boolean[vertices.length][vertices.length];
        for (int a = 0; a < vertices.length; a++) {
            for (int b = a + 1; b < vertices.length; b++) {
                boolean edge = Math.abs(distanceSquared(vertices[a], vertices[b]) - shortest) < EDGE_TOLERANCE;
                adjacency[a][b] = edge;
                adjacency[b][a] = edge;
            }
        }
        return adjacency;
    }

    private static float distanceSquared(Vertex4D a, Vertex4D b) {
        float dx = a.x() - b.x();
        float dy = a.y() - b.y();
        float dz = a.z() - b.z();
        float dw = a.w() - b.w();
        return dx * dx + dy * dy + dz * dz + dw * dw;
    }

    private static int[] makeEdges(boolean[][] adjacency) {
        List<Integer> indices = new ArrayList<>();
        for (int a = 0; a < adjacency.length; a++) {
            for (int b = a + 1; b < adjacency.length; b++) {
                if (adjacency[a][b]) {
                    indices.add(a);
                    indices.add(b);
                }
            }
        }
        return indices.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int[] triangulateTesseract() {
        int[] indices = new int[24 * 6];
        int offset = 0;
        for (Plane plane : ROTATION_PLANES) {
            int first = 1 << plane.firstAxis();
            int second = 1 << plane.secondAxis();
            for (int index = 0; index < 16; index++) {
                if ((index & (first | second)) != 0) {
                    continue;
                }
                int opposite = index | first | second;
                indices[offset++] = index;
                indices[offset++] = index | first;
                indices[offset++] = opposite;
                indices[offset++] = index;
                indices[offset++] = opposite;
                indices[offset++] = index | second;
            }
        }
        return indices;
    }

    private static int[] triangulateCliques(boolean[][] adjacency) {
        List<Integer> indices = new ArrayList<>();
        for (int a = 0; a < adjacency.length; a++) {
            for (int b = a + 1; b < adjacency.length; b++) {
                if (!adjacency[a][b]) {
                    continue;
                }
                for (int c = b + 1; c < adjacency.length; c++) {
                    if (adjacency[a][c] && adjacency[b][c]) {
                        indices.add(a);
                        indices.add(b);
                        indices.add(c);
                    }
                }
            }
        }
        return indices.stream().mapToInt(Integer::intValue).toArray();
    }
}
