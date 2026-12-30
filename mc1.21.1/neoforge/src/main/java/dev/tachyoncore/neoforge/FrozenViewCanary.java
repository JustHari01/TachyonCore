package dev.tachyoncore.neoforge;

import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

/** A separate protocol fixture, never a benchmark. Freeze before the first world tick;
 * Minecraft continues to process player/network actions under its own tick manager. */
final class FrozenViewCanary {
    private static final String TEMPLATE="fcfdcfe0976436a869ded6bf542491d7d39efe33c15ec3d0160267efeccc25f0";
    private static MinecraftServer fixture;
    private static long initialTime;
    private FrozenViewCanary() {}

    static void register() {
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
            MinecraftServer server=event.getServer();
            if (!owned(server)) return;
            fixture=server;
            initialTime=server.overworld().getGameTime();
            server.tickRateManager().setFrozen(true);
            receipt("start",server);
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> {
            MinecraftServer server=event.getServer();
            if (server!=fixture) return;
            receipt("stop",server);
            fixture=null;
        });
    }

    private static boolean owned(MinecraftServer server) {
        if (!server.isDedicatedServer() || !server.isSameThread() || !"127.0.0.1".equals(server.getLocalIp())
            || !server.getPlayerList().getPlayers().isEmpty() || server.overworld().getSeed()!=20261216999L
            || server.getTickCount()!=0 || !Boolean.getBoolean("tachyon.forceVanillaWorldgen")
            || !TEMPLATE.equals(System.getProperty("tachyon.tcp.frozenView"))) return false;
        try {
            Path root=Path.of("").toRealPath();
            return root.getFileName().toString().matches("tcp-smoke-[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}")
                && root.getParent().endsWith("runs") && root.getParent().getParent().endsWith("bench")
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(root.resolve("generated-tcp-world"));
        } catch(IOException ex) {
            return false;
        }
    }

    private static void receipt(String edge,MinecraftServer server) {
        System.out.println("[TachyonFrozenView] "+edge+" serverTick="+server.getTickCount()+" worldTime="
            +server.overworld().getGameTime()+" frozen="+server.tickRateManager().isFrozen()
            +" initialTime="+initialTime);
    }
}
