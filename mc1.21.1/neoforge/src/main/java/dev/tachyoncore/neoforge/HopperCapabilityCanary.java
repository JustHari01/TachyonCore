package dev.tachyoncore.neoforge;

import dev.tachyoncore.mc.TachyonMassMultiplayerCertifier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.items.ItemStackHandler;

/** Dedicated, post-timing proof of NeoForge hopper extraction from a block without a block entity. */
final class HopperCapabilityCanary {
    private static final BlockPos HOPPER_POS = new BlockPos(12, 220, 12);
    private static final BlockPos SOURCE_POS = HOPPER_POS.above();
    private static final int UPDATE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static volatile Probe active;

    private HopperCapabilityCanary() {}

    private static final class Probe {
        final ServerLevel level;
        final ItemStackHandler items = new ItemStackHandler(1);
        int lookups;

        Probe(ServerLevel level) {
            this.level = level;
            items.setStackInSlot(0, new ItemStack(Items.QUARTZ, 2));
        }
    }

    static void register(IEventBus bus) {
        if (!enabled()) return;
        bus.addListener(HopperCapabilityCanary::registerCapabilities);
        TachyonMassMultiplayerCertifier.registerHopperCanary(HopperCapabilityCanary::run);
    }

    private static boolean enabled() {
        return Boolean.getBoolean("tachyon.mmo.bench") && Boolean.getBoolean("tachyon.mmo.lightCanary")
            && Boolean.getBoolean("tachyon.mmo.interactions");
    }

    private static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlock(Capabilities.ItemHandler.BLOCK, (level, pos, state, blockEntity, side) -> {
            Probe probe = active;
            if (probe == null || level != probe.level || !SOURCE_POS.equals(pos) || !state.is(Blocks.STONE)
                || state.hasBlockEntity() || blockEntity != null || side != Direction.DOWN
                || !probe.level.getServer().isSameThread()) {
                return null;
            }
            probe.lookups++;
            return probe.items;
        }, Blocks.STONE);
    }

    private static void run(MinecraftServer server) {
        if (!enabled() || !server.isDedicatedServer() || !server.isSameThread()
            || !"127.0.0.1".equals(server.getLocalIp()) || !server.getPlayerList().getPlayers().isEmpty() || active != null) {
            throw new IllegalStateException("Hopper capability canary requires a loopback-only dedicated server with no players");
        }
        ServerLevel world = server.overworld();
        BlockState originalHopper = world.getBlockState(HOPPER_POS);
        BlockState originalSource = world.getBlockState(SOURCE_POS);
        if (!originalHopper.isAir() || !originalSource.isAir() || world.getBlockEntity(HOPPER_POS) != null
            || world.getBlockEntity(SOURCE_POS) != null) {
            throw new IllegalStateException("Hopper capability canary requires untouched air at its isolated fixture");
        }

        Probe probe = new Probe(world);
        HopperBlockEntity placed = null;
        try {
            setBlock(world, HOPPER_POS, Blocks.HOPPER.defaultBlockState());
            if (!(world.getBlockEntity(HOPPER_POS) instanceof HopperBlockEntity hopper)) {
                throw new IllegalStateException("Could not create diagnostic hopper");
            }
            placed = hopper;
            setBlock(world, SOURCE_POS, Blocks.STONE.defaultBlockState());
            if (world.getBlockState(SOURCE_POS).hasBlockEntity() || world.getBlockEntity(SOURCE_POS) != null
                || !hopper.isEmpty()) {
                throw new IllegalStateException("Invalid no-block-entity source or nonempty hopper");
            }

            // Negative control: the same ordinary stone has no source inventory while inactive.
            if (HopperBlockEntity.suckInItems(world, hopper) || !hopper.isEmpty() || probe.lookups != 0) {
                throw new IllegalStateException("Inactive provider unexpectedly supplied an item");
            }

            active = probe;
            world.invalidateCapabilities(SOURCE_POS);
            boolean extracted = HopperBlockEntity.suckInItems(world, hopper);
            ItemStack remaining = probe.items.getStackInSlot(0);
            int received = 0;
            for (int slot = 0; slot < hopper.getContainerSize(); slot++) {
                ItemStack stack = hopper.getItem(slot);
                if (!stack.isEmpty()) {
                    if (!stack.is(Items.QUARTZ)) throw new IllegalStateException("Unexpected item in diagnostic hopper");
                    received += stack.getCount();
                }
            }
            if (!extracted || probe.lookups <= 0 || received != 1 || !remaining.is(Items.QUARTZ)
                || remaining.getCount() != 1 || world.getBlockEntity(SOURCE_POS) != null) {
                throw new IllegalStateException("No-BE capability transfer failed: received=" + received
                    + ", remaining=" + remaining.getCount() + ", providerLookups=" + probe.lookups);
            }
        } finally {
            active = null;
            try {
                // Empty diagnostics before removing the hopper, so its onRemove drops no items.
                if (placed != null) placed.clearContent();
                world.invalidateCapabilities(SOURCE_POS);
            } finally {
                try {
                    setBlock(world, SOURCE_POS, originalSource);
                } finally {
                    setBlock(world, HOPPER_POS, originalHopper);
                }
            }
        }
        if (world.getBlockEntity(HOPPER_POS) != null || world.getBlockEntity(SOURCE_POS) != null) {
            throw new IllegalStateException("Diagnostic block entities survived hopper capability cleanup");
        }
        System.out.println("[TachyonHopperCapabilityCanary] noBlockEntity=true inactiveTransfer=0 sourceBefore=2 sourceAfter=1 hopperReceived=1 cleanup=true");
    }

    private static void setBlock(ServerLevel world, BlockPos pos, BlockState desired) {
        if (world.getBlockState(pos) != desired
            && (!world.setBlock(pos, desired, UPDATE_FLAGS) || world.getBlockState(pos) != desired)) {
            throw new IllegalStateException("Could not set/restore diagnostic block at " + pos);
        }
    }
}
