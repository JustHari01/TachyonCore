package dev.tachyoncore.mc;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.util.BitStorage;
import net.minecraft.util.CrudeIncrementalIntIdentityHashBiMap;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * JPMS-proof, mapping-agnostic MethodHandle bridge for accessing package-private
 * {@code PalettedContainer$Data}, {@link LinearPalette}, and {@link HashMapPalette} fields
 * across Fabric, NeoForge, and Forge without failing on JPMS {@code setAccessible} ({@code BL-74a}).
 */
public final class TachyonPaletteDataBridge {
    private static final class Handles {
        final MethodHandle dataGetter;
        final MethodHandle paletteGetter;
        final MethodHandle storageGetter;
        final MethodHandle linearValuesGetter;
        final MethodHandle hashBiMapGetter;
        final MethodHandle biMapByIdGetter;

        Handles(
            MethodHandle dataGetter,
            MethodHandle paletteGetter,
            MethodHandle storageGetter,
            MethodHandle linearValuesGetter,
            MethodHandle hashBiMapGetter,
            MethodHandle biMapByIdGetter
        ) {
            this.dataGetter = dataGetter;
            this.paletteGetter = paletteGetter;
            this.storageGetter = storageGetter;
            this.linearValuesGetter = linearValuesGetter;
            this.hashBiMapGetter = hashBiMapGetter;
            this.biMapByIdGetter = biMapByIdGetter;
        }
    }

    private static volatile Handles HANDLES = tryInit(MethodHandles.lookup(), true);

    private TachyonPaletteDataBridge() {}

    /**
     * Called once from {@code PalettedContainerMixin} (inside module {@code minecraft}, package
     * {@code net.minecraft.world.level.chunk}) so {@link MethodHandles#privateLookupIn} obtains
     * full same-module private field access on NeoForge &amp; Forge without {@code setAccessible}.
     */
    public static void bootstrapFromMinecraftLookup(MethodHandles.Lookup mcLookup) {
        if (HANDLES != null || mcLookup == null) {
            return;
        }
        synchronized (TachyonPaletteDataBridge.class) {
            if (HANDLES != null) {
                return;
            }
            Handles h = tryInit(mcLookup, false);
            if (h == null) {
                h = tryInit(mcLookup, true);
            }
            if (h != null) {
                HANDLES = h;
            }
        }
    }

    private static Handles tryInit(MethodHandles.Lookup baseLookup, boolean useSetAccessible) {
        try {
            MethodHandles.Lookup pcLookup = useSetAccessible
                ? baseLookup
                : MethodHandles.privateLookupIn(PalettedContainer.class, baseLookup);
            MethodHandle dg = null;
            MethodHandle pg = null;
            MethodHandle sg = null;

            for (Field f : PalettedContainer.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> dataCls = f.getType();
                Field pField = null;
                Field sField = null;
                for (Field df : dataCls.getDeclaredFields()) {
                    if (Modifier.isStatic(df.getModifiers())) {
                        continue;
                    }
                    if (Palette.class.isAssignableFrom(df.getType())) {
                        pField = df;
                    } else if (BitStorage.class.isAssignableFrom(df.getType())) {
                        sField = df;
                    }
                }
                if (pField != null && sField != null) {
                    MethodHandles.Lookup dataLookup;
                    if (useSetAccessible) {
                        f.setAccessible(true);
                        pField.setAccessible(true);
                        sField.setAccessible(true);
                        dataLookup = baseLookup;
                    } else {
                        dataLookup = MethodHandles.privateLookupIn(dataCls, baseLookup);
                    }
                    dg = pcLookup.unreflectGetter(f).asType(MethodType.methodType(Object.class, PalettedContainer.class));
                    pg = dataLookup.unreflectGetter(pField).asType(MethodType.methodType(Palette.class, Object.class));
                    sg = dataLookup.unreflectGetter(sField).asType(MethodType.methodType(BitStorage.class, Object.class));
                    break;
                }
            }
            if (dg == null || pg == null || sg == null) {
                return null;
            }

            MethodHandle lvg = null;
            try {
                MethodHandles.Lookup linLookup = useSetAccessible
                    ? baseLookup
                    : MethodHandles.privateLookupIn(LinearPalette.class, baseLookup);
                for (Field lf : LinearPalette.class.getDeclaredFields()) {
                    if (!Modifier.isStatic(lf.getModifiers()) && lf.getType() == Object[].class) {
                        if (useSetAccessible) {
                            lf.setAccessible(true);
                        }
                        lvg = linLookup.unreflectGetter(lf).asType(MethodType.methodType(Object[].class, LinearPalette.class));
                        break;
                    }
                }
            } catch (Throwable ignored) {
                lvg = null;
            }

            MethodHandle hbg = null;
            try {
                MethodHandles.Lookup hashLookup = useSetAccessible
                    ? baseLookup
                    : MethodHandles.privateLookupIn(HashMapPalette.class, baseLookup);
                for (Field hf : HashMapPalette.class.getDeclaredFields()) {
                    if (!Modifier.isStatic(hf.getModifiers())
                        && CrudeIncrementalIntIdentityHashBiMap.class.isAssignableFrom(hf.getType())) {
                        if (useSetAccessible) {
                            hf.setAccessible(true);
                        }
                        hbg = hashLookup.unreflectGetter(hf)
                            .asType(MethodType.methodType(CrudeIncrementalIntIdentityHashBiMap.class, HashMapPalette.class));
                        break;
                    }
                }
            } catch (Throwable ignored) {
                hbg = null;
            }

            MethodHandle bmig = null;
            if (hbg != null) {
                try {
                    MethodHandles.Lookup bmLookup = useSetAccessible
                        ? baseLookup
                        : MethodHandles.privateLookupIn(CrudeIncrementalIntIdentityHashBiMap.class, baseLookup);
                    CrudeIncrementalIntIdentityHashBiMap<Object> probe = CrudeIncrementalIntIdentityHashBiMap.create(32);
                    Object s0 = new Object();
                    Object s1 = new Object();
                    Object s2 = new Object();
                    probe.addMapping(s0, 5);
                    probe.addMapping(s1, 11);
                    probe.addMapping(s2, 19);
                    MethodHandle matched = null;
                    int matchCount = 0;
                    for (Field bf : CrudeIncrementalIntIdentityHashBiMap.class.getDeclaredFields()) {
                        if (!Modifier.isStatic(bf.getModifiers()) && bf.getType() == Object[].class) {
                            if (useSetAccessible) {
                                bf.setAccessible(true);
                            }
                            MethodHandle cand = bmLookup.unreflectGetter(bf)
                                .asType(MethodType.methodType(Object[].class, CrudeIncrementalIntIdentityHashBiMap.class));
                            Object[] arr = (Object[]) cand.invokeExact(probe);
                            if (arr != null && arr.length > 19
                                && arr[5] == s0 && arr[11] == s1 && arr[19] == s2 && arr[0] == null) {
                                matched = cand;
                                matchCount++;
                            }
                        }
                    }
                    if (matchCount == 1) {
                        bmig = matched;
                    }
                } catch (Throwable ignored) {
                    bmig = null;
                }
            }

            return new Handles(dg, pg, sg, lvg, hbg, bmig);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isAvailable() {
        return HANDLES != null;
    }

    public static Object getData(PalettedContainer<?> container) {
        Handles h = HANDLES;
        if (h == null) {
            return null;
        }
        try {
            return h.dataGetter.invokeExact(container);
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> Palette<T> getPalette(Object data) {
        Handles h = HANDLES;
        if (h == null) {
            return null;
        }
        try {
            return (Palette<T>) (Palette<?>) h.paletteGetter.invokeExact(data);
        } catch (Throwable t) {
            return null;
        }
    }

    public static BitStorage getStorage(Object data) {
        Handles h = HANDLES;
        if (h == null) {
            return null;
        }
        try {
            return (BitStorage) h.storageGetter.invokeExact(data);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Immutable JMM-safe snapshot of a {@code PalettedContainer$Data} record for lock-free
     * concurrent reads from TachyonCore workers &amp; Distant Horizons ({@code BL-74a}).
     */
    public static final class BoundData<T> {
        public final Object data;
        public final int epoch;
        public final Palette<T> palette;
        public final BitStorage storage;
        public final T id0;
        public final boolean zeroBit;
        public final long[] rawWords;
        public final int storageSize;
        public final int bits;
        public final int vpl;
        public final long magic32;
        public final long mask;
        public final T[] directValues;
        public final CrudeIncrementalIntIdentityHashBiMap<T> hashBiMap;

        public BoundData(
            Object data,
            int epoch,
            Palette<T> palette,
            BitStorage storage,
            T id0,
            boolean zeroBit,
            long[] rawWords,
            int storageSize,
            int bits,
            int vpl,
            long magic32,
            long mask,
            T[] directValues,
            CrudeIncrementalIntIdentityHashBiMap<T> hashBiMap
        ) {
            this.data = data;
            this.epoch = epoch;
            this.palette = palette;
            this.storage = storage;
            this.id0 = id0;
            this.zeroBit = zeroBit;
            this.rawWords = rawWords;
            this.storageSize = storageSize;
            this.bits = bits;
            this.vpl = vpl;
            this.magic32 = magic32;
            this.mask = mask;
            this.directValues = directValues;
            this.hashBiMap = hashBiMap;
        }

        public T getAt(int index) {
            int id;
            long[] words = this.rawWords;
            if (words != null && (index & ~4095) == 0 && index < this.storageSize) {
                int cell = (int) (((long) index * this.magic32) >>> 32);
                id = (int) ((words[cell] >>> ((index - cell * this.vpl) * this.bits)) & this.mask);
            } else {
                id = this.storage.get(index);
            }
            T[] vals = this.directValues;
            if (vals != null && id >= 0 && id < vals.length) {
                T val = vals[id];
                if (val != null) {
                    return val;
                }
            }
            return this.resolveSlow(id);
        }

        private T resolveSlow(int id) {
            if (id == 0 && this.id0 != null) {
                return this.id0;
            }
            CrudeIncrementalIntIdentityHashBiMap<T> bm = this.hashBiMap;
            if (bm != null) {
                T val = bm.byId(id);
                if (val != null) {
                    return val;
                }
            }
            return this.palette.valueFor(id);
        }
    }

    public static <T> BoundData<T> bind(Object data) {
        return bind(data, 0);
    }

    @SuppressWarnings("unchecked")
    public static <T> BoundData<T> bind(Object data, int epoch) {
        Handles h = HANDLES;
        if (h == null) {
            return null;
        }
        Palette<T> pal = getPalette(data);
        BitStorage stor = getStorage(data);
        if (pal == null || stor == null || pal.getSize() <= 0) {
            return null;
        }
        T id0 = pal.valueFor(0);
        int storBits = stor.getBits();
        boolean isZeroBit = (storBits == 0 && id0 != null);
        long[] rawWords = null;
        int storageSize = 0;
        int vpl = 0;
        long magic32 = 0L;
        long mask = 0L;
        if (stor instanceof SimpleBitStorage sbs && storBits >= 1 && storBits <= 15) {
            rawWords = sbs.getRaw();
            storageSize = sbs.getSize();
            vpl = 64 / storBits;
            magic32 = ((1L << 32) + vpl - 1L) / vpl;
            mask = (1L << storBits) - 1L;
        }
        T[] directValues = null;
        CrudeIncrementalIntIdentityHashBiMap<T> hashBiMap = null;
        if (h.linearValuesGetter != null && pal instanceof LinearPalette<T> lp) {
            try {
                directValues = (T[]) (Object[]) h.linearValuesGetter.invokeExact(lp);
            } catch (Throwable ignored) {
                directValues = null;
            }
        } else if (h.hashBiMapGetter != null && pal instanceof HashMapPalette<T> hp) {
            try {
                hashBiMap = (CrudeIncrementalIntIdentityHashBiMap<T>) h.hashBiMapGetter.invokeExact(hp);
                if (hashBiMap != null && h.biMapByIdGetter != null) {
                    directValues = (T[]) (Object[]) h.biMapByIdGetter.invokeExact(hashBiMap);
                }
            } catch (Throwable ignored) {
                directValues = null;
            }
        }
        return new BoundData<>(
            data, epoch, pal, stor, id0, isZeroBit,
            rawWords, storageSize, storBits, vpl, magic32, mask, directValues, hashBiMap
        );
    }
}
