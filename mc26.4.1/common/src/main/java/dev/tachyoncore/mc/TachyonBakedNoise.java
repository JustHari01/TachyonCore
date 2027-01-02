package dev.tachyoncore.mc;

/**
 * Immutable baked octave structs living outside the `dev.tachyoncore.mc.mixin` package
 * (required by Sponge Mixin classloader rules so target classes can safely reference them).
 */
public final class TachyonBakedNoise {
    private TachyonBakedNoise() {}

    public static final class BakedPerlin {
        public final int count;
        public final int[] flatPerm512;
        public final double[] xos;
        public final double[] yos;
        public final double[] zos;
        public final double[] inputFactors;
        public final double[] amps;
        public final double[] valueFactors;

        public BakedPerlin(
            int count, int[] flatPerm512,
            double[] xos, double[] yos, double[] zos,
            double[] inputFactors, double[] amps, double[] valueFactors
        ) {
            this.count = count;
            this.flatPerm512 = flatPerm512;
            this.xos = xos;
            this.yos = yos;
            this.zos = zos;
            this.inputFactors = inputFactors;
            this.amps = amps;
            this.valueFactors = valueFactors;
        }
    }

    public static final class BakedBlended {
        public final int mainMask;
        public final byte[] mainPerm;
        public final double[] mainXo, mainYo, mainZo;
        public final int minMask;
        public final byte[] minPerm;
        public final double[] minXo, minYo, minZo;
        public final int maxMask;
        public final byte[] maxPerm;
        public final double[] maxXo, maxYo, maxZo;

        public BakedBlended(
            int mainMask, byte[] mainPerm, double[] mainXo, double[] mainYo, double[] mainZo,
            int minMask, byte[] minPerm, double[] minXo, double[] minYo, double[] minZo,
            int maxMask, byte[] maxPerm, double[] maxXo, double[] maxYo, double[] maxZo
        ) {
            this.mainMask = mainMask;
            this.mainPerm = mainPerm;
            this.mainXo = mainXo;
            this.mainYo = mainYo;
            this.mainZo = mainZo;
            this.minMask = minMask;
            this.minPerm = minPerm;
            this.minXo = minXo;
            this.minYo = minYo;
            this.minZo = minZo;
            this.maxMask = maxMask;
            this.maxPerm = maxPerm;
            this.maxXo = maxXo;
            this.maxYo = maxYo;
            this.maxZo = maxZo;
        }
    }
}
