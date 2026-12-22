package com.bakicode.antiespfreecam.util;

/**
 * [PERF / UX] Bộ lấy mẫu đa điểm zero-GC trên Bounding Box của Entity và Block Container.
 *
 * <p>Các cải tiến chính so với bản gốc:</p>
 * <ul>
 *   <li>Dùng mảng nguyên thủy {@code double[]} + {@link ThreadLocal} scratch buffer thay vì cấp
 *       phát {@code new Sample()} + {@code 6 x new Vector()} mỗi lần raytrace (giảm rác GC ~100%).</li>
 *   <li>Tăng lên 12 điểm thông minh theo cạnh silhouette vuông góc với hướng nhìn (sửa lỗi chỉ
 *       lấy 2 góc cố định gây ẩn nhầm khi peek ngang qua góc tường ở trục +X/-Z hoặc -X/+Z).</li>
 *   <li>Bổ sung dự đoán vị trí theo vận tốc + ping (chống pop-in khi PvP nhanh, ném Ender Pearl
 *       hoặc bay Elytra), có giới hạn trần để tránh fake-lag exploit.</li>
 *   <li>Sắp xếp điểm dễ nhìn thấy nhất lên đầu (đầu, thân, 2 mép vai) để raytracer short-circuit
 *       nhanh ở tia 1–2 trong đa số trường hợp nhìn thấy.</li>
 * </ul>
 */
public final class BoundingBoxSampler {

    /** Số điểm tối đa trên buffer (12 cho entity, 7 cho container block). */
    public static final int MAX_SAMPLES = 12;

    /** Scratch buffer tái sử dụng theo từng worker/Netty thread (không cấp phát mỗi tick). */
    private static final ThreadLocal<Sample> THREAD_LOCAL_SAMPLE = ThreadLocal.withInitial(Sample::new);

    /** Đệm nhỏ cho sai số biên hitbox để tránh ẩn nhầm khi mới thò vai/chân sát tường. */
    private static final double BASE_EPSILON = 0.04D;

    private BoundingBoxSampler() {
        throw new AssertionError("Utility class");
    }

    /**
     * Lấy buffer scratch dùng lại theo luồng hiện tại (zero allocation).
     */
    public static Sample threadLocalSample() {
        return THREAD_LOCAL_SAMPLE.get();
    }

    /**
     * Lấy mẫu đa điểm cho Entity có bù dự đoán vận tốc & ping chống pop-in.
     *
     * @param minX,minY,minZ,maxX,maxY,maxZ hộp va chạm hiện tại
     * @param headY tọa độ Y mắt/đầu thực của entity
     * @param vx,vy,vz vận tốc hiện tại của entity (blocks/tick)
     * @param leadTicks số tick dự đoán phía trước (đã clamp theo max ping & multiplier)
     * @param maxPadding trần mở rộng theo vận tốc (blocks, chống fake-lag / packet abuse)
     * @param sample buffer đích tái sử dụng
     */
    public static int sampleEntity(double minX, double minY, double minZ,
                                   double maxX, double maxY, double maxZ,
                                   double headY,
                                   double vx, double vy, double vz,
                                   double leadTicks, double maxPadding,
                                   Sample sample) {
        if (sample == null) {
            return 0;
        }

        // [UX] Dự đoán độ dời theo vận tốc (mở rộng bất đối xứng về hướng di chuyển, có clamp trần).
        double shiftX = clamp(vx * leadTicks, -maxPadding, maxPadding);
        double shiftY = clamp(vy * leadTicks, -maxPadding * 0.5D, maxPadding * 0.5D);
        double shiftZ = clamp(vz * leadTicks, -maxPadding, maxPadding);

        // Giữ nguyên phía gốc + mở rộng theo hướng vận tốc để không bị trễ khi strafe hoặc peek nhanh.
        double pMinX = minX - BASE_EPSILON + Math.min(0.0D, shiftX);
        double pMaxX = maxX + BASE_EPSILON + Math.max(0.0D, shiftX);
        double pMinY = minY - BASE_EPSILON + Math.min(0.0D, shiftY);
        double pMaxY = maxY + BASE_EPSILON + Math.max(0.0D, shiftY);
        double pMinZ = minZ - BASE_EPSILON + Math.min(0.0D, shiftZ);
        double pMaxZ = maxZ + BASE_EPSILON + Math.max(0.0D, shiftZ);

        double centerX = (minX + maxX) * 0.5D;
        double centerY = (minY + maxY) * 0.5D;
        double centerZ = (minZ + maxZ) * 0.5D;

        double effectiveHeadY = headY;
        if (!Double.isFinite(effectiveHeadY) || effectiveHeadY <= minY || effectiveHeadY > maxY + 0.5D) {
            effectiveHeadY = maxY - 0.1D;
        }
        double feetY = minY + 0.08D;

        // [FIX] Tính vector ngang (rightX, rightZ) vuông góc với hướng observer -> target
        // để luôn lấy mẫu đúng 2 mép vai trái/phải thực tế dù đứng ở góc nào.
        double toTargetX = centerX - sample.observerX;
        double toTargetZ = centerZ - sample.observerZ;
        double horizLenSq = (toTargetX * toTargetX) + (toTargetZ * toTargetZ);
        double halfWidth = Math.max(0.2D, Math.max(maxX - minX, maxZ - minZ) * 0.5D) + BASE_EPSILON;
        double rightX;
        double rightZ;
        if (horizLenSq > 1.0E-8D) {
            double invLen = 1.0D / Math.sqrt(horizLenSq);
            rightX = -toTargetZ * invLen * halfWidth;
            rightZ = toTargetX * invLen * halfWidth;
        } else {
            rightX = halfWidth;
            rightZ = 0.0D;
        }

        // [FIX] Sửa lỗi điểm FRONT vượt quá lưng mục tiêu khi đứng quá gần (clamp <= 40% khoảng cách).
        double frontX = centerX;
        double frontZ = centerZ;
        if (horizLenSq > 1.0E-8D) {
            double horizLen = Math.sqrt(horizLenSq);
            double pull = Math.min(0.32D, horizLen * 0.4D);
            frontX = centerX - (toTargetX / horizLen) * pull;
            frontZ = centerZ - (toTargetZ / horizLen) * pull;
        }

        int n = 0;
        // Thứ tự tối ưu cho short-circuit: điểm dễ thấy nhất kiểm tra trước.
        n = sample.set(n, centerX, effectiveHeadY, centerZ);                // 0: Đầu
        n = sample.set(n, centerX, centerY, centerZ);                       // 1: Ngực/Tâm
        n = sample.set(n, centerX + rightX, effectiveHeadY, centerZ + rightZ); // 2: Mép vai phải
        n = sample.set(n, centerX - rightX, effectiveHeadY, centerZ - rightZ); // 3: Mép vai trái
        n = sample.set(n, frontX, effectiveHeadY, frontZ);                  // 4: Trước mặt (cạnh mép tường)
        n = sample.set(n, centerX, feetY, centerZ);                         // 5: Chân giữa
        n = sample.set(n, centerX + rightX, centerY, centerZ + rightZ);     // 6: Ngực phải
        n = sample.set(n, centerX - rightX, centerY, centerZ - rightZ);     // 7: Ngực trái
        n = sample.set(n, centerX + rightX, feetY, centerZ + rightZ);       // 8: Chân phải
        n = sample.set(n, centerX - rightX, feetY, centerZ - rightZ);       // 9: Chân trái
        // 10: Vị trí đầu dự đoán theo vận tốc (chống pop-in khi lao ra khỏi góc / ném Pearl / Elytra).
        n = sample.set(n, centerX + shiftX, effectiveHeadY + shiftY, centerZ + shiftZ);
        // 11: Góc hộp dự đoán xa phía hướng về observer để xử lý chênh độ cao lớn / slab / cầu thang.
        double cornerX = (sample.observerX >= centerX) ? pMaxX : pMinX;
        double cornerZ = (sample.observerZ >= centerZ) ? pMaxZ : pMinZ;
        n = sample.set(n, cornerX, pMaxY, cornerZ);

        sample.count = n;
        return n;
    }

    /**
     * [FIX] Lấy mẫu 7 điểm cho Block Container (tâm + 6 tâm mặt inset 0.05 block) để rương cạnh
     * cầu thang/nửa block không bị ẩn nhầm khi tia tới tâm bị che nhưng vẫn thấy mặt trước.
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
     * Buffer tọa độ nguyên thủy không cấp phát object phụ khi chạy trong hot loop.
     */
    public static final class Sample {
        private final double[] xs = new double[MAX_SAMPLES];
        private final double[] ys = new double[MAX_SAMPLES];
        private final double[] zs = new double[MAX_SAMPLES];
        private int count;

        private double observerX;
        private double observerY;
        private double observerZ;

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
    }
}
