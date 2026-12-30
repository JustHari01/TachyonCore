package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.ai.EpochLongObjectTable;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.NodeEvaluator;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces boxed 32-bit Int2ObjectMap.computeIfAbsent + capturing lambda + O(N) clear() +
 * Mixin {@code CallbackInfoReturnable} with collision-free 64-bit EpochLongObjectTable (O(1) 1-cycle clear!).
 * Automatically yielded by TachyonMixinPlugin when Lithium 1.21.1+ or Harium 1.20.1 is present.
 */
@Mixin(NodeEvaluator.class)
public abstract class NodeEvaluatorMixin {
    @Shadow
    @Final
    protected Int2ObjectMap<Node> nodes;

    @Unique
    private final EpochLongObjectTable<Node> tachyon$fastNodes = new EpochLongObjectTable<>(256);

    @Unique
    private static final EpochLongObjectTable.NodeCreator<Node> TACHYON_NODE_CREATOR = Node::new;

    @Inject(method = "prepare", at = @At("RETURN"))
    private void tachyon$resetEpoch(PathNavigationRegion region, Mob mob, CallbackInfo ci) {
        this.tachyon$fastNodes.resetEpoch();
    }

    /**
     * @author TachyonCore
     * @reason Zero-allocation O(1) epoch node cache eliminating computeIfAbsent lambda &amp; CallbackInfoReturnable.
     */
    @Overwrite
    public Node getNode(int x, int y, int z) {
        if (!TachyonConfig.get().fastPathNodeCacheEnabled) {
            return this.nodes.computeIfAbsent(Node.createHash(x, y, z), hash -> new Node(x, y, z));
        }
        Node existing = this.tachyon$fastNodes.get(x, y, z);
        if (existing != null) {
            TickTelemetry.get().recordPathNodeHit();
            return existing;
        }
        TickTelemetry.get().recordPathNodeMiss();
        return this.tachyon$fastNodes.getOrCreate(x, y, z, TACHYON_NODE_CREATOR);
    }
}
