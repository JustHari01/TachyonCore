package dev.tachyoncore.neoforge;

import dev.tachyoncore.mc.TachyonCoreMod;
import dev.tachyoncore.mc.TachyonHopperHelper;
import dev.tachyoncore.mc.TachyonMassMultiplayerCertifier;
import dev.tachyoncore.mc.TachyonPacketMemoHooks;
import dev.tachyoncore.mc.TachyonRecipeIndex;
import dev.tachyoncore.mc.TachyonTargetingHelper;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.crafting.Ingredient;
import net.neoforged.bus.EventBus;
import net.neoforged.bus.ListenerList;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.entity.living.LivingEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.payload.AuxiliaryLightDataPayload;
import net.neoforged.neoforge.network.registration.ChannelAttributes;
import net.neoforged.neoforge.network.registration.NetworkPayloadSetup;

@Mod(TachyonCoreMod.MOD_ID)
public final class TachyonNeoForgeMod {
    public TachyonNeoForgeMod(net.neoforged.bus.api.IEventBus modBus) {
        TachyonCoreMod.init("neoforge");
        TachyonPacketMemoHooks.registerVanillaChannelPredicate(channel -> {
            if (channel.attr(ChannelAttributes.CONNECTION_TYPE).get() == ConnectionType.NEOFORGE) return false;
            NetworkPayloadSetup setup = channel.attr(ChannelAttributes.PAYLOAD_SETUP).get();
            if (setup == null || setup.channels().isEmpty()) return true;
            for (var protoChannels : setup.channels().values()) {
                if (!protoChannels.isEmpty()) return false;
            }
            return true;
        });
        TachyonHopperHelper.registerNoPartEntitiesCheck(level -> level.getPartEntities().isEmpty());
        modBus.addListener(EventPriority.LOWEST, (RegisterCapabilitiesEvent event) -> {
            for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
                ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                if (key == null || !"minecraft".equals(key.getNamespace())) {
                    continue;
                }
                if (type == EntityType.CHEST_MINECART
                    || type == EntityType.HOPPER_MINECART
                    || type == EntityType.CHEST_BOAT
                    || type == EntityType.HORSE
                    || type == EntityType.DONKEY
                    || type == EntityType.MULE
                    || type == EntityType.LLAMA
                    || type == EntityType.TRADER_LLAMA
                    || type == EntityType.CAMEL
                    || type == EntityType.SKELETON_HORSE
                    || type == EntityType.ZOMBIE_HORSE) {
                    continue;
                }
                if (event.isEntityRegistered(Capabilities.ItemHandler.ENTITY_AUTOMATION, type)) {
                    TachyonHopperHelper.markCustomVanillaEntityAutomationRegistered();
                    break;
                }
            }
        });
        TachyonRecipeIndex.registerCustomIngredientPredicate(Ingredient::isCustom);
        NeoForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> TachyonRecipeIndex.invalidateGlobal());
        registerVisibilityListenerCheck();
        if (System.getProperty("tachyon.tcp.frozenView")!=null) FrozenViewCanary.register();
        if (Boolean.getBoolean("tachyon.mmo.bench")) {
            AtomicLong sent = new AtomicLong();
            NeoForge.EVENT_BUS.addListener((ChunkWatchEvent.Sent event) -> {
                sent.incrementAndGet();
                TachyonMassMultiplayerCertifier.checkDispatch(event.getPlayer(),event.getLevel(),event.getChunk());
            });
            if (Boolean.getBoolean("tachyon.mmo.lightCanary")) {
                ChunkDispatchCanary.register();
                if (Boolean.getBoolean("tachyon.mmo.interactions")) {
                    BlastCanary.register();
                    HopperCapabilityCanary.register(modBus);
                }
            }
            TachyonMassMultiplayerCertifier.registerChunkWatchProbe(sent::get,
                (chunk, sidecar) -> sidecar.payload() instanceof AuxiliaryLightDataPayload aux
                    && chunk.getX()==aux.pos().x && chunk.getZ()==aux.pos().z);
            TachyonMassMultiplayerCertifier.registerEmbeddedTransportSetup(connection -> {
                ChannelAttributes.setConnectionType(connection, ConnectionType.OTHER);
                ChannelAttributes.setPayloadSetup(connection, NetworkPayloadSetup.empty());
            });
        }
    }

    private static void registerVisibilityListenerCheck() {
        try {
            if (NeoForge.EVENT_BUS instanceof EventBus bus) {
                Method getList = EventBus.class.getDeclaredMethod("getListenerList", Class.class);
                getList.setAccessible(true);
                ListenerList list = (ListenerList) getList.invoke(bus, LivingEvent.LivingVisibilityEvent.class);
                if (list != null) {
                    TachyonTargetingHelper.registerVisibilityBoundedCheck(() -> list.getListeners().length == 0);
                    return;
                }
            }
        } catch (Throwable ignored) {
            // Fall back conservatively when EventBus internals are inaccessible
        }
        TachyonTargetingHelper.registerVisibilityBoundedCheck(() -> false);
    }
}
