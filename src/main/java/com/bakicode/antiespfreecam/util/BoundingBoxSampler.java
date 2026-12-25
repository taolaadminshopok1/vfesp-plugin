package com.bakicode.antiespfreecam.util;

/**
 * Zero-GC multi-point AABB sampler backed by a {@link ThreadLocal} primitive coordinate buffer.
 *
 * <p>Generates center, eye/head, feet, all 8 AABB corners, silhouette shoulder points, and
 * velocity-predicted peek samples so legitimate corner peeks never suffer pop-in while keeping
 * allocation rate at strictly zero on worker and Netty threads.</p>
 */
public final class BoundingBoxSampler {

    public static final int MAX_SAMPLES = 16;

    private static final ThreadLocal<Sample> THREAD_LOCAL_SAMPLE = ThreadLocal.withInitial(Sample::new);

    /** Small margin to avoid clipping edge peeks right next to a corner block. */
    private static final double EDGE_EPSILON = 0.03D;

    private BoundingBoxSampler() {
        throw new AssertionError("Utility class");
    }

    public static Sample threadLocalSample() {
        return THREAD_LOCAL_SAMPLE.get();
    }

    /**
     * Populates {@code sample} with entity AABB points (center, eye, feet, all 8 corners,
     * silhouette shoulders, and velocity-predicted lead).
     *
     * @param minX,minY,minZ,maxX,maxY,maxZ target AABB bounds
     * @param headY                         exact world eye/head Y coordinate
     * @param vx,vy,vz                      target velocity in blocks per tick
     * @param leadTicks                     velocity lead time in ticks (e.g., 175ms -> 3.5 ticks)
     * @param maxLeadBlocks                 hard clamp on velocity lead distance (blocks)
     * @param sample                        reusable scratch buffer
     * @return number of points populated
     */
    public static int sampleEntity(double minX, double minY, double minZ,
                                   double maxX, double maxY, double maxZ,
                                   double headY,
                                   double vx, double vy, double vz,
                                   double leadTicks, double maxLeadBlocks,
                                   Sample sample) {
        if (sample == null) {
            return 0;
        }

        double centerX = (minX + maxX) * 0.5D;
        double centerY = (minY + maxY) * 0.5D;
        double centerZ = (minZ + maxZ) * 0.5D;

        double effectiveHeadY = headY;
        if (!Double.isFinite(effectiveHeadY) || effectiveHeadY <= minY || effectiveHeadY > maxY + 0.5D) {
            effectiveHeadY = maxY - 0.08D;
        }
        double feetY = minY + 0.08D;

        double shiftX = clamp(vx * leadTicks, -maxLeadBlocks, maxLeadBlocks);
        double shiftY = clamp(vy * leadTicks, -maxLeadBlocks * 0.5D, maxLeadBlocks * 0.5D);
        double shiftZ = clamp(vz * leadTicks, -maxLeadBlocks, maxLeadBlocks);

        // Raw AABB corners with subtle epsilon padding
        double cMinX = minX - EDGE_EPSILON;
        double cMaxX = maxX + EDGE_EPSILON;
        double cMinY = minY + 0.05D;
        double cMaxY = maxY - 0.05D;
        if (cMaxY < cMinY) {
            cMinY = minY;
            cMaxY = maxY;
        }
        double cMinZ = minZ - EDGE_EPSILON;
        double cMaxZ = maxZ + EDGE_EPSILON;

        // Order corners facing the observer first for faster raytrace short-circuiting.
        double nearX = (sample.observerX >= centerX) ? cMaxX : cMinX;
        double farX = (sample.observerX >= centerX) ? cMinX : cMaxX;
        double nearZ = (sample.observerZ >= centerZ) ? cMaxZ : cMinZ;
        double farZ = (sample.observerZ >= centerZ) ? cMinZ : cMaxZ;

        // Horizontal perpendicular shoulder vector for diagonal wall peeks
        double toX = centerX - sample.observerX;
        double toZ = centerZ - sample.observerZ;
        double horizLenSq = (toX * toX) + (toZ * toZ);
        double halfWidth = Math.max(0.2D, Math.max(maxX - minX, maxZ - minZ) * 0.5D) + EDGE_EPSILON;
        double rightX;
        double rightZ;
        if (horizLenSq > 1.0E-8D) {
            double invLen = 1.0D / Math.sqrt(horizLenSq);
            rightX = -toZ * invLen * halfWidth;
            rightZ = toX * invLen * halfWidth;
        } else {
            rightX = halfWidth;
            rightZ = 0.0D;
        }

        int n = 0;
        // Priority core points: eye, center, feet
        n = sample.set(n, centerX, effectiveHeadY, centerZ);
        n = sample.set(n, centerX, centerY, centerZ);
        n = sample.set(n, centerX, feetY, centerZ);

        // Silhouette shoulders at eye height
        n = sample.set(n, centerX + rightX, effectiveHeadY, centerZ + rightZ);
        n = sample.set(n, centerX - rightX, effectiveHeadY, centerZ - rightZ);

        // All 8 AABB corners (top 4 then bottom 4, near-side first)
        n = sample.set(n, nearX, cMaxY, nearZ);
        n = sample.set(n, nearX, cMaxY, farZ);
        n = sample.set(n, farX, cMaxY, nearZ);
        n = sample.set(n, farX, cMaxY, farZ);

        n = sample.set(n, nearX, cMinY, nearZ);
        n = sample.set(n, nearX, cMinY, farZ);
        n = sample.set(n, farX, cMinY, nearZ);
        n = sample.set(n, farX, cMinY, farZ);

        // Record predicted target shift separately so VoxelDDA can validate against wall clipping
        sample.predictedShiftX = shiftX;
        sample.predictedShiftY = shiftY;
        sample.predictedShiftZ = shiftZ;
        sample.baseCenterX = centerX;
        sample.baseCenterY = centerY;
        sample.baseCenterZ = centerZ;
        sample.baseHeadY = effectiveHeadY;
        sample.count = n;
        return n;
    }

    /**
     * Samples 7 points on a 1x1x1 block (center + 6 face centers inset by 0.05) for container
     * and block-interaction line-of-sight checks.
     */
    public static int sampleBlock(int blockX, int blockY, int blockZ, Sample sample) {
        if (sample == null) {
            return 0;
        }
        double cx = blockX + 0.5D;
        double cy = blockY + 0.5D;
        double cz = blockZ + 0.5D;
        double off = 0.45D;

        int n = 0;
        n = sample.set(n, cx, cy, cz);
        n = sample.set(n, cx + off, cy, cz);
        n = sample.set(n, cx - off, cy, cz);
        n = sample.set(n, cx, cy + off, cz);
        n = sample.set(n, cx, cy - off, cz);
        n = sample.set(n, cx, cy, cz + off);
        n = sample.set(n, cx, cy, cz - off);
        sample.predictedShiftX = 0.0D;
        sample.predictedShiftY = 0.0D;
        sample.predictedShiftZ = 0.0D;
        sample.count = n;
        return n;
    }

    private static double clamp(double value, double min, double max) {
        if (value < min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }

    /**
     * Reusable primitive coordinate buffer (zero heap allocation in hot loops).
     */
    public static final class Sample {
        private final double[] xs = new double[MAX_SAMPLES];
        private final double[] ys = new double[MAX_SAMPLES];
        private final double[] zs = new double[MAX_SAMPLES];
        private int count;

        private double observerX;
        private double observerY;
        private double observerZ;

        private double baseCenterX;
        private double baseCenterY;
        private double baseCenterZ;
        private double baseHeadY;
        private double predictedShiftX;
        private double predictedShiftY;
        private double predictedShiftZ;

        public void setObserver(double x, double y, double z) {
            this.observerX = x;
            this.observerY = y;
            this.observerZ = z;
        }

        private int set(int idx, double x, double y, double z) {
            xs[idx] = x;
            ys[idx] = y;
            zs[idx] = z;
            return idx + 1;
        }

        public int count() {
            return count;
        }

        public double x(int index) {
            return xs[index];
        }

        public double y(int index) {
            return ys[index];
        }

        public double z(int index) {
            return zs[index];
        }

        public double observerX() {
            return observerX;
        }

        public double observerY() {
            return observerY;
        }

        public double observerZ() {
            return observerZ;
        }

        public double baseCenterX() {
            return baseCenterX;
        }

        public double baseCenterY() {
            return baseCenterY;
        }

        public double baseCenterZ() {
            return baseCenterZ;
        }

        public double baseHeadY() {
            return baseHeadY;
        }

        public double predictedShiftX() {
            return predictedShiftX;
        }

        public double predictedShiftY() {
            return predictedShiftY;
        }

        public double predictedShiftZ() {
            return predictedShiftZ;
        }

        public boolean hasPredictedShift() {
            return (predictedShiftX * predictedShiftX)
                    + (predictedShiftY * predictedShiftY)
                    + (predictedShiftZ * predictedShiftZ) > 0.0025D;
        }
    }
}
