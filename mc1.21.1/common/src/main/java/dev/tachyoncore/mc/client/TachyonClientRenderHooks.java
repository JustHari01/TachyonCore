package dev.tachyoncore.mc.client;

import dev.tachyoncore.engine.client.ClientFpsEngine;
import dev.tachyoncore.engine.client.FramePacingGovernor;
import dev.tachyoncore.engine.client.SectionOpacityBitCache;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.block.entity.TheEndPortalBlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * Client-side FPS &amp; Native Rust SIMD Culling bridge (lives outside {@code .mixin} per BL-07/BL-35).
 * Coordinates {@link ClientFpsEngine}, {@link SectionOpacityBitCache}, and {@link FramePacingGovernor}
 * with conservative safety exemptions for Iris/Oculus shadow passes, Create, Valkyrien Skies, and bosses.
 */
public final class TachyonClientRenderHooks {
    private static final double SHADOW_MAX_DIST_SQ_NORMAL = 24.0 * 24.0;
    private static final double SHADOW_MAX_DIST_SQ_PRESSURE = 16.0 * 16.0;
    private static final float PARTICLE_MAX_DIST_SQ = 96.0f * 96.0f;
    private static final float PARTICLE_MIN_TAN_SQ = 1.5e-5f;
    private static final int SECTIONS_SCANNED_PER_FRAME = 4;
    private static final int CACHE_RADIUS_CHUNKS = 5;

    private static final long[] SECTION_SCRATCH = new long[64];
    private static final BlockPos.MutableBlockPos MUT_POS = new BlockPos.MutableBlockPos();

    private static ClientLevel lastLevel = null;
    private static int scanCursor = 0;

    // Optional Iris / Oculus shadow-pass detector (zero hard dependency, cached MethodHandle)
    private static volatile boolean irisChecked = false;
    private static Object irisApiInstance = null;
    private static MethodHandle irisShadowPassHandle = null;

    private TachyonClientRenderHooks() {}

    public static void onClientFrameBegin(Minecraft mc) {
        FramePacingGovernor.get().beginFrame(System.nanoTime());
        ClientLevel level = mc.level;
        if (level != lastLevel) {
            lastLevel = level;
            scanCursor = 0;
            ClientFpsEngine.get().onWorldReset();
        }
        if (level == null || !ClientFpsEngine.get().isEnabled()) {
            return;
        }
        Camera cam = mc.gameRenderer != null ? mc.gameRenderer.getMainCamera() : null;
        if (cam == null) {
            return;
        }
        Vec3 pos = cam.getPosition();
        float cx = (float) pos.x;
        float cy = (float) pos.y;
        float cz = (float) pos.z;
        ClientFpsEngine.get().beginRenderFrame(cx, cy, cz, cam.getYRot(), cam.getXRot());
        populateNearbyOpacitySectionsIncremental(level, (int) Math.floor(cx) >> 4, (int) Math.floor(cy) >> 4, (int) Math.floor(cz) >> 4);
    }

    public static void onBlockStateChanged(ClientLevel level, BlockPos pos, BlockState newState) {
        if (level != lastLevel || !ClientFpsEngine.get().isEnabled() || pos == null || newState == null) {
            return;
        }
        boolean opaque = newState.canOcclude() && !newState.useShapeForLightOcclusion()
            && newState.isSolidRender(level, pos);
        ClientFpsEngine.get().getOpacityCache().updateBlockOpacity(pos.getX(), pos.getY(), pos.getZ(), opaque);
    }

    public static boolean isEntityVisible(Entity entity, double camX, double camY, double camZ) {
        if (entity == null || !ClientFpsEngine.get().isEnabled()) {
            return true;
        }
        if (isRenderingShaderShadowPass()) {
            return true;
        }
        if (entity instanceof Player || entity instanceof EnderDragon || entity instanceof WitherBoss) {
            return true;
        }
        if (entity.isCurrentlyGlowing() || entity.isVehicle() || entity.isPassenger() || entity.noCulling) {
            return true;
        }
        if (entity instanceof Mob mob && mob.isLeashed()) {
            return true;
        }
        String cls = entity.getClass().getName();
        if (cls.startsWith("com.simibubi.create.") || cls.startsWith("org.valkyrienskies.") || cls.startsWith("qouteall.imm_ptl.")) {
            return true;
        }
        AABB box = entity.getBoundingBoxForCulling();
        if (box == null) {
            return true;
        }
        return ClientFpsEngine.get().isAabbVisibleFromCamera(
            entity.getId(),
            false,
            (float) box.minX,
            (float) box.minY,
            (float) box.minZ,
            (float) box.maxX,
            (float) box.maxY,
            (float) box.maxZ
        );
    }

    public static boolean shouldSkipEntityShadow(Entity entity) {
        if (entity == null || !ClientFpsEngine.get().isEnabled() || isRenderingShaderShadowPass()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        Camera cam = mc != null && mc.gameRenderer != null ? mc.gameRenderer.getMainCamera() : null;
        if (cam == null) {
            return false;
        }
        Vec3 pos = cam.getPosition();
        double dx = entity.getX() - pos.x;
        double dy = entity.getY() - pos.y;
        double dz = entity.getZ() - pos.z;
        double distSq = dx * dx + dy * dy + dz * dz;
        double maxDistSq = FramePacingGovernor.get().isRenderThreadUnderPressure()
            ? SHADOW_MAX_DIST_SQ_PRESSURE
            : SHADOW_MAX_DIST_SQ_NORMAL;
        if (distSq > maxDistSq) {
            ClientFpsEngine.get().recordShadowCulled();
            return true;
        }
        return false;
    }

    public static boolean isBlockEntityVisible(BlockEntity be, Camera cam) {
        if (be == null || cam == null || !ClientFpsEngine.get().isEnabled()) {
            return true;
        }
        if (isRenderingShaderShadowPass()) {
            return true;
        }
        if (be instanceof BeaconBlockEntity
            || be instanceof StructureBlockEntity
            || be instanceof TheEndGatewayBlockEntity
            || be instanceof TheEndPortalBlockEntity
            || be instanceof PistonMovingBlockEntity) {
            return true;
        }
        String cls = be.getClass().getName();
        if (cls.startsWith("com.simibubi.create.") || cls.startsWith("org.valkyrienskies.")) {
            return true;
        }
        BlockPos pos = be.getBlockPos();
        int bx = pos.getX();
        int by = pos.getY();
        int bz = pos.getZ();
        return ClientFpsEngine.get().isAabbVisibleFromCamera(
            pos.asLong() ^ 0x517CC1B727220A95L,
            true,
            bx,
            by,
            bz,
            bx + 1.0f,
            by + 1.0f,
            bz + 1.0f
        );
    }

    public static boolean shouldCullParticle(double x, double y, double z, float quadSize, Camera camera) {
        if (camera == null || !ClientFpsEngine.get().isEnabled() || isRenderingShaderShadowPass()) {
            return false;
        }
        Vec3 pos = camera.getPosition();
        float rx = (float) (x - pos.x);
        float ry = (float) (y - pos.y);
        float rz = (float) (z - pos.z);
        float distSq = rx * rx + ry * ry + rz * rz;
        if (distSq > PARTICLE_MAX_DIST_SQ) {
            ClientFpsEngine.get().recordParticleTested(true);
            return true;
        }
        if (distSq > 16.0f && (quadSize * quadSize) < PARTICLE_MIN_TAN_SQ * distSq) {
            ClientFpsEngine.get().recordParticleTested(true);
            return true;
        }
        if (distSq > 4.0f) {
            Vector3f look = camera.getLookVector();
            float fwdDot = rx * look.x() + ry * look.y() + rz * look.z();
            if (fwdDot < -quadSize - 0.5f) {
                ClientFpsEngine.get().recordParticleTested(true);
                return true;
            }
        }
        ClientFpsEngine.get().recordParticleTested(false);
        return false;
    }

    private static void populateNearbyOpacitySectionsIncremental(ClientLevel level, int camSx, int camSy, int camSz) {
        SectionOpacityBitCache cache = ClientFpsEngine.get().getOpacityCache();
        int span = CACHE_RADIUS_CHUNKS * 2 + 1;
        int totalChunks = span * span;
        int scanned = 0;

        for (int tries = 0; tries < totalChunks && scanned < SECTIONS_SCANNED_PER_FRAME; tries++) {
            int idx = (scanCursor++) % totalChunks;
            int dx = (idx % span) - CACHE_RADIUS_CHUNKS;
            int dz = (idx / span) - CACHE_RADIUS_CHUNKS;
            int cx = camSx + dx;
            int cz = camSz + dz;
            LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) {
                continue;
            }
            LevelChunkSection[] sections = chunk.getSections();
            int minSecY = chunk.getMinSection();
            for (int syOff = -2; syOff <= 2 && scanned < SECTIONS_SCANNED_PER_FRAME; syOff++) {
                int sy = camSy + syOff;
                int sIdx = sy - minSecY;
                if (sIdx < 0 || sIdx >= sections.length) {
                    continue;
                }
                if (cache.hasSection(cx, sy, cz)) {
                    continue;
                }
                LevelChunkSection sec = sections[sIdx];
                java.util.Arrays.fill(SECTION_SCRATCH, 0L);
                if (sec != null && !sec.hasOnlyAir()) {
                    int baseX = cx << 4;
                    int baseY = sy << 4;
                    int baseZ = cz << 4;
                    for (int ly = 0; ly < 16; ly++) {
                        int wy = baseY + ly;
                        for (int lz = 0; lz < 16; lz++) {
                            int wz = baseZ + lz;
                            for (int lx = 0; lx < 16; lx++) {
                                BlockState st = sec.getBlockState(lx, ly, lz);
                                if (st.canOcclude() && !st.useShapeForLightOcclusion()) {
                                    MUT_POS.set(baseX + lx, wy, wz);
                                    if (st.isSolidRender(level, MUT_POS)) {
                                        int bitIdx = (ly << 8) | (lz << 4) | lx;
                                        SECTION_SCRATCH[bitIdx >>> 6] |= 1L << (bitIdx & 63);
                                    }
                                }
                            }
                        }
                    }
                }
                cache.putSectionBits(cx, sy, cz, SECTION_SCRATCH);
                scanned++;
            }
        }
    }

    private static boolean isRenderingShaderShadowPass() {
        if (!irisChecked) {
            irisChecked = true;
            try {
                Class<?> apiCls = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                MethodHandle getInst = lookup.findStatic(apiCls, "getInstance", MethodType.methodType(apiCls));
                Object inst = getInst.invoke();
                MethodHandle shadow = lookup.findVirtual(apiCls, "isRenderingShadowPass", MethodType.methodType(boolean.class));
                irisApiInstance = inst;
                irisShadowPassHandle = shadow;
            } catch (Throwable ignored) {
                irisApiInstance = null;
                irisShadowPassHandle = null;
            }
        }
        if (irisShadowPassHandle != null && irisApiInstance != null) {
            try {
                return (boolean) irisShadowPassHandle.invoke(irisApiInstance);
            } catch (Throwable ignored) {
            }
        }
        return false;
    }
}
