package dev.tachyoncore.engine;

import static org.junit.jupiter.api.Assertions.*;

import dev.tachyoncore.engine.client.ClientFpsEngine;
import dev.tachyoncore.engine.client.FramePacingGovernor;
import dev.tachyoncore.engine.client.SectionOpacityBitCache;
import dev.tachyoncore.engine.compat.CompanionModMatrix;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import dev.tachyoncore.engine.nativeaccel.NativeBridge;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

final class ClientFpsAndCompatMatrixTest {

    @Test
    void testNativeVsJavaFrustumAndParticleCullExactParity() {
        float[] planes = new float[]{
             1.0f,  0.0f,  0.0f,  24.0f,
            -1.0f,  0.0f,  0.0f,  24.0f,
             0.0f,  1.0f,  0.0f,  16.0f,
             0.0f, -1.0f,  0.0f,  16.0f,
             0.0f,  0.0f,  1.0f,  -1.0f,
             0.0f,  0.0f, -1.0f, 120.0f
        };
        int n = 523;
        float[] minX = new float[n], minY = new float[n], minZ = new float[n];
        float[] maxX = new float[n], maxY = new float[n], maxZ = new float[n];
        float[] rad = new float[n];
        for (int i = 0; i < n; i++) {
            float x = ((i % 65) - 32);
            float y = ((i % 43) - 21);
            float z = ((i % 140) - 12);
            minX[i] = x - 0.5f; minY[i] = y - 0.5f; minZ[i] = z - 0.5f;
            maxX[i] = x + 0.5f; maxY[i] = y + 0.5f; maxZ[i] = z + 0.5f;
            rad[i] = 0.04f + (i % 9) * 0.03f;
        }
        byte[] outNative = new byte[n];
        byte[] outJava = new byte[n];
        int vn = NativeBridge.batchFrustumCull(planes, minX, minY, minZ, maxX, maxY, maxZ, outNative, n);
        int vj = NativeBridge.batchFrustumCullJava(planes, minX, minY, minZ, maxX, maxY, maxZ, outJava, n);
        assertEquals(vj, vn, "Native AVX2 frustum count must match Java scalar");
        assertArrayEquals(outJava, outNative, "Native AVX2 frustum visibility bits must match Java scalar");

        byte[] pNative = new byte[n];
        byte[] pJava = new byte[n];
        int pvn = NativeBridge.batchParticleCull(planes, 0f, 0f, 0f, minX, minY, minZ, rad, 1.0e-5f, 96f * 96f, pNative, n);
        int pvj = NativeBridge.batchParticleCullJava(planes, 0f, 0f, 0f, minX, minY, minZ, rad, 1.0e-5f, 96f * 96f, pJava, n);
        assertEquals(pvj, pvn, "Native AVX2 particle cull count must match Java scalar");
        assertArrayEquals(pJava, pNative, "Native AVX2 particle visibility bits must match Java scalar");
    }

    @Test
    void testSectionOpacityBitCacheAndDdaOcclusionWindowAndDoorMutation() {
        ClientFpsEngine engine = ClientFpsEngine.get();
        engine.onWorldReset();
        engine.resetTelemetry();
        SectionOpacityBitCache cache = engine.getOpacityCache();

        long[] wallWords = new long[64];
        for (int bx = 0; bx < 16; bx++) {
            for (int by = 0; by < 16; by++) {
                int bitIdx = (by << 8) | (6 << 4) | bx;
                wallWords[bitIdx >>> 6] |= 1L << (bitIdx & 63);
            }
        }
        assertTrue(cache.putSectionBits(0, 4, 0, wallWords));
        assertTrue(cache.isBlockOpaque(4, 68, 6));
        assertFalse(cache.isBlockOpaque(4, 68, 5));

        engine.beginRenderFrame(4.5f, 68.5f, 1.5f, 0.0f, 0.0f);
        // Behind solid wall -> occluded immediately on first observation
        boolean visBehindWall = engine.isAabbVisibleFromCamera(1001L, true, 4.0f, 68.0f, 10.0f, 5.0f, 69.0f, 11.0f);
        assertFalse(visBehindWall, "Chest behind solid wall must be occluded");

        // Open a 1x1 door at (4, 68, 6) -> O(1) opacity update invalidates cache generation immediately!
        cache.updateBlockOpacity(4, 68, 6, false);
        assertFalse(cache.isBlockOpaque(4, 68, 6));
        boolean visAfterDoorOpens = engine.isAabbVisibleFromCamera(1001L, true, 4.0f, 68.0f, 10.0f, 5.0f, 69.0f, 11.0f);
        assertTrue(visAfterDoorOpens, "Chest must become visible immediately on the exact frame the door opens");

        // Close door again: 3-frame hysteresis grace keeps chest visible briefly (0 flicker), then occludes cleanly
        cache.updateBlockOpacity(4, 68, 6, true);
        engine.beginRenderFrame(4.5f, 68.5f, 1.5f, 0.0f, 0.0f);
        assertTrue(engine.isAabbVisibleFromCamera(1001L, true, 4.0f, 68.0f, 10.0f, 5.0f, 69.0f, 11.0f));
        for (int f = 0; f < 4; f++) {
            engine.beginRenderFrame(4.5f, 68.5f, 1.5f, 0.0f, 0.0f);
        }
        assertFalse(engine.isAabbVisibleFromCamera(1001L, true, 4.0f, 68.0f, 10.0f, 5.0f, 69.0f, 11.0f));
    }

    @Test
    void testFramePacingGovernorMetrics() {
        FramePacingGovernor gov = FramePacingGovernor.get();
        gov.reset();
        for (int i = 0; i < 100; i++) {
            gov.recordFrameDurationNs(i == 99 ? 20_000_000L : 5_000_000L);
        }
        assertTrue(gov.getAvgFps() > 180.0 && gov.getAvgFps() < 200.0);
        assertEquals(50.0, gov.getOnePercentLowFps(), 1.0);
        assertTrue(gov.isRenderThreadUnderPressure());
    }

    @Test
    void testCompanionMatrixAdrenalineAndSodiumNegotiation() {
        EcosystemCompatController standalone = new EcosystemCompatController(new CompanionModMatrix(EnumSet.noneOf(CompanionModMatrix.Companion.class)));
        assertTrue(standalone.shouldApplyClientEntityOcclusionMixin());
        assertTrue(standalone.shouldApplyClientBlockFaceOcclusionMixin());
        assertTrue(standalone.shouldApplyRegionFileMixin());

        EcosystemCompatController withSodium = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(CompanionModMatrix.Companion.SODIUM_OR_EMBEDDIUM))
        );
        assertTrue(withSodium.shouldApplyClientEntityOcclusionMixin(), "TachyonCore Entity Occlusion MUST stack with Sodium!");
        assertTrue(withSodium.shouldApplyClientBlockEntityOcclusionMixin(), "TachyonCore BlockEntity Occlusion MUST stack with Sodium!");
        assertFalse(withSodium.shouldApplyClientBlockFaceOcclusionMixin(), "Block face culling MUST yield to Sodium");

        EcosystemCompatController withAdrenaline = new EcosystemCompatController(
            new CompanionModMatrix(EnumSet.of(CompanionModMatrix.Companion.ADRENALINE))
        );
        assertFalse(withAdrenaline.shouldApplyRegionFileMixin(), "ChunkSerializer/RegionFile MUST yield to Adrenaline");
        assertFalse(withAdrenaline.shouldApplyParallelWorldgenMixin(), "Worldgen MUST yield to Adrenaline");
        assertTrue(withAdrenaline.shouldEnableParallelEntityEngine(), "Entity multithreading stays ACTIVE alongside Adrenaline");
    }
}
