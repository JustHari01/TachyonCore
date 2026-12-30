package dev.tachyoncore.neoforge;

import dev.tachyoncore.mc.TachyonMassMultiplayerCertifier;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.ExplosionKnockbackEvent;

/** Test-only NeoForge TNT fuse, loader event, motion and block finalization receipt. */
final class BlastCanary {
    private static final long SEED = 20261217230L;
    private static final BlockPos CENTER = new BlockPos(16, 230, 16);
    private static final BlockPos DESTROYED = CENTER.west();
    private static final BlockPos RETAINED = CENTER.north();
    private static final Vec3 OVERRIDE_PUSH = new Vec3(0.125D, 0.25D, -0.375D);
    private static BlastCanary active;

    private final ServerLevel world;
    private final PrimedTnt tnt;
    private final Cow target;
    private Explosion explosion;
    private int starts;
    private int detonations;
    private int knockbacks;
    private int proposedBlocks;

    private BlastCanary(ServerLevel world, PrimedTnt tnt, Cow target) {
        this.world = world;
        this.tnt = tnt;
        this.target = target;
    }

    static void register() {
        if (!enabled()) return;
        NeoForge.EVENT_BUS.addListener((ExplosionEvent.Start event) -> {
            BlastCanary proof = matching(event);
            if (proof == null) return;
            require(proof.starts == 0 && proof.detonations == 0 && proof.knockbacks == 0, "duplicate or late Start");
            proof.explosion = event.getExplosion();
            proof.starts++;
        });
        NeoForge.EVENT_BUS.addListener((ExplosionEvent.Detonate event) -> {
            BlastCanary proof = matching(event);
            if (proof == null) return;
            require(proof.starts == 1 && proof.detonations == 0 && proof.knockbacks == 0
                && proof.explosion == event.getExplosion(), "Detonate out of order or different explosion");
            List<Entity> affected = event.getAffectedEntities();
            require(affected.size() == 1 && affected.getFirst() == proof.target, "unexpected blast target list");
            List<BlockPos> blocks = event.getAffectedBlocks();
            require(blocks.contains(DESTROYED) && blocks.contains(RETAINED), "blast did not naturally reach both blocks");
            proof.proposedBlocks = blocks.size(); // Includes air; not a count of broken blocks.
            blocks.removeIf(pos -> !DESTROYED.equals(pos));
            require(blocks.size() == 1, "duplicate or missing target block");
            proof.detonations++;
        });
        NeoForge.EVENT_BUS.addListener((ExplosionKnockbackEvent event) -> {
            BlastCanary proof = matching(event);
            if (proof == null) return;
            require(proof.starts == 1 && proof.detonations == 1 && proof.knockbacks == 0
                && proof.explosion == event.getExplosion() && event.getAffectedEntity() == proof.target,
                "Knockback out of order or different explosion/target");
            require(event.getAffectedBlocks().equals(List.of(DESTROYED)), "Detonate block edit not visible to Knockback");
            double vanillaPushSquared = event.getKnockbackVelocity().lengthSqr();
            require(Double.isFinite(vanillaPushSquared) && vanillaPushSquared > 0.0D
                && !OVERRIDE_PUSH.equals(event.getKnockbackVelocity()), "missing nonzero original knockback");
            event.setKnockbackVelocity(OVERRIDE_PUSH);
            proof.knockbacks++;
        });
        TachyonMassMultiplayerCertifier.registerBlastCanary(BlastCanary::run);
    }

    private static boolean enabled() {
        return Boolean.getBoolean("tachyon.mmo.bench") && Boolean.getBoolean("tachyon.mmo.lightCanary")
            && Boolean.getBoolean("tachyon.mmo.interactions");
    }

    private static BlastCanary matching(ExplosionEvent event) {
        BlastCanary proof = active;
        return proof != null && event.getLevel() == proof.world
            && event.getExplosion().getDirectSourceEntity() == proof.tnt ? proof : null;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("NeoForge blast canary: " + reason);
    }

    private static void verifyIsolatedServer(MinecraftServer server) {
        require(enabled() && server.isDedicatedServer() && server.isSameThread() && active == null
            && server.getPlayerList().getPlayers().isEmpty(), "must be a dedicated, empty test server on its own thread");
        require("127.0.0.1".equals(server.getLocalIp()) || "::1".equals(server.getLocalIp()),
            "test server is not explicitly bound to loopback");
        try {
            Path home = server.getServerDirectory().toRealPath();
            Path root = server.getWorldPath(LevelResource.ROOT).toRealPath();
            Path run = home.getParent();
            Path runs = run == null ? null : run.getParent();
            Path bench = runs == null ? null : runs.getParent();
            require(root.equals(home.resolve("generated-world")) && runs != null && bench != null
                && "runs".equals(runs.getFileName().toString()) && "bench".equals(bench.getFileName().toString()),
                "world is not the disposable bench/runs fixture");
        } catch (IOException ex) {
            throw new IllegalStateException("NeoForge blast canary could not verify its world path", ex);
        }
    }

    private static void run(MinecraftServer server) {
        verifyIsolatedServer(server);
        ServerLevel world = server.overworld();
        BlockPos min = CENTER.offset(-8, -8, -8);
        BlockPos max = CENTER.offset(8, 8, 8);
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            require(world.getBlockState(pos).isAir(), "pre-existing block in isolated blast volume");
        }
        AABB volume = new AABB(min.getX(), min.getY(), min.getZ(), max.getX() + 1, max.getY() + 1, max.getZ() + 1);
        require(world.getEntities((Entity) null, volume).isEmpty(), "pre-existing entity near blast volume");
        BlockState destroyedBefore = world.getBlockState(DESTROYED);
        BlockState retainedBefore = world.getBlockState(RETAINED);
        double x = CENTER.getX() + 0.5D;
        double y = CENTER.getY() + 0.25D;
        double z = CENTER.getZ() + 0.5D;
        PrimedTnt tnt = new PrimedTnt(world, x, y, z, null);
        Cow target = EntityType.COW.create(world);
        require(target != null, "could not construct test cow");
        BlastCanary proof = new BlastCanary(world, tnt, target);
        try {
            require(world.setBlock(DESTROYED, Blocks.GLASS.defaultBlockState(), Block.UPDATE_CLIENTS)
                && world.setBlock(RETAINED, Blocks.GLASS.defaultBlockState(), Block.UPDATE_CLIENTS),
                "could not place test blocks");
            tnt.setNoGravity(true);
            tnt.setDeltaMovement(Vec3.ZERO);
            tnt.setFuse(1);
            target.moveTo(x + 2.0D, y, z, 0.0F, 0.0F);
            target.setInvulnerable(true);
            target.setDeltaMovement(Vec3.ZERO);
            require(world.addFreshEntity(target) && world.addFreshEntity(tnt), "could not register test actors");
            require(target.getDeltaMovement().equals(Vec3.ZERO), "target was already moving");
            float health = target.getHealth();
            int ticks = tnt.tickCount;
            // This is a disposable dedicated loopback world, after all timed windows.
            world.random.setSeed(SEED);
            active = proof;
            world.tickNonPassenger(tnt);
            require(tnt.tickCount == ticks + 1 && tnt.getFuse() == 0 && tnt.isRemoved(), "TNT fuse did not expire in server entity tick");
            require(proof.starts == 1 && proof.detonations == 1 && proof.knockbacks == 1,
                "incomplete Start, Detonate, or Knockback receipt");
            require(target.isAlive() && target.getHealth() == health && target.getDeltaMovement().equals(OVERRIDE_PUSH),
                "listener knockback override not realized on living protected target");
            require(world.getBlockState(DESTROYED).isAir() && world.getBlockState(RETAINED).is(Blocks.GLASS),
                "finalized blocks did not honor Detonate list");
        } finally {
            active = null;
            try {
                if (!tnt.isRemoved()) tnt.discard();
                if (!target.isRemoved()) target.discard();
            } finally {
                world.setBlock(DESTROYED, destroyedBefore, Block.UPDATE_CLIENTS);
                world.setBlock(RETAINED, retainedBefore, Block.UPDATE_CLIENTS);
            }
        }
        require(tnt.isRemoved() && target.isRemoved() && world.getBlockState(DESTROYED) == destroyedBefore
            && world.getBlockState(RETAINED) == retainedBefore, "fixture cleanup did not restore prior block states");
        System.out.println("[TachyonBlastCanary] seed=" + SEED + " tntTicks=1 start=1 detonate=1 knockback=1 proposed="
            + proof.proposedBlocks + " fixture=2 destroyed=1 retained=1 push=0.125,0.25,-0.375 restored=true");
    }
}
