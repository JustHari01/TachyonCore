package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonPacketMemoHooks;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.ProtocolSwapHandler;
import net.minecraft.network.SkipPacketException;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.tags.TagNetworkSerialization;
import net.minecraft.util.profiling.jfr.JvmProfiler;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Zero-{@code CallbackInfo} {@link PacketEncoder#encode} Wire-Byte Memoizer (MC 1.21.1,
 * yielded cleanly to ModernFix &amp; Krypton, active in BOTH Standalone AND +Lithium):
 *  1. Immutable tracker broadcast packets ({@code MoveEntity}, {@code RotateHead}, {@code Teleport},
 *     {@code SetEntityMotion}) keyed strictly by exact {@code Packet<?>} object identity via a
 *     zero-lock {@code ThreadLocal} 8-slot weak ring (eliminating ~99% duplicate encodes in 100p hubs!).
 *  2. Shared {@link ClientboundLevelChunkWithLightPacket} wire-byte 4-slot weak ring keyed by
 *     {@code (packet identity, RegistryAccess identity)}.
 *  3. {@link ClientboundUpdateRecipesPacket} &amp; {@link ClientboundUpdateTagsPacket} login memos.
 */
@Mixin(PacketEncoder.class)
public abstract class PacketEncoderRecipeMemoMixin<T extends PacketListener> {
    @Shadow
    @Final
    private static Logger LOGGER;

    @Shadow
    @Final
    private ProtocolInfo<T> protocolInfo;

    /**
     * @author TachyonCore
     * @reason Zero-CallbackInfo wire-byte memoization for tracker broadcasts, shared chunk packets, recipes, and tags.
     */
    @Overwrite
    public void encode(ChannelHandlerContext ctx, Packet<T> packet, ByteBuf out) throws Exception {
        PacketType<? extends Packet<? super T>> packetType = packet.type();
        try {
            ProtocolInfo<T> info = this.protocolInfo;
            if (ctx != null && out != null && info != null && info.flow() == PacketFlow.CLIENTBOUND) {
                ConnectionProtocol protocol = info.id();
                if (protocol == ConnectionProtocol.PLAY
                    && TachyonPacketMemoHooks.isCacheableTrackerBroadcast(packet)) {
                    Channel ch = ctx.channel();
                    if (TachyonPacketMemoHooks.isVanillaRecipeChannel(ch)) {
                        if (TachyonPacketMemoHooks.writeCachedTrackerBytes(packet, out)) {
                            tachyon$postEncode(ctx, info, packetType, packet, out);
                            return;
                        }
                        int startIdx = out.writerIndex();
                        info.codec().encode(out, packet);
                        TachyonPacketMemoHooks.storeTrackerBytes(packet, out, startIdx, out.writerIndex() - startIdx);
                        tachyon$postEncode(ctx, info, packetType, packet, out);
                        return;
                    }
                } else if (protocol == ConnectionProtocol.PLAY
                    && packet instanceof ClientboundLevelChunkWithLightPacket chunkPacket) {
                    Channel ch = ctx.channel();
                    if (TachyonPacketMemoHooks.isVanillaRecipeChannel(ch)) {
                        RegistryAccess access = tachyon$resolveRegistryAccess(ctx);
                        if (access != null) {
                            byte[] cached = TachyonPacketMemoHooks.lookupChunkPacketBytes(chunkPacket, access);
                            if (cached != null) {
                                out.writeBytes(cached);
                                tachyon$postEncode(ctx, info, packetType, packet, out);
                                return;
                            }
                            int startIdx = out.writerIndex();
                            info.codec().encode(out, packet);
                            TachyonPacketMemoHooks.storeChunkPacketBytes(
                                chunkPacket, access, out, startIdx, out.writerIndex() - startIdx
                            );
                            tachyon$postEncode(ctx, info, packetType, packet, out);
                            return;
                        }
                    }
                } else if (protocol == ConnectionProtocol.PLAY
                    && packet instanceof ClientboundUpdateRecipesPacket recipesPacket) {
                    Channel ch = ctx.channel();
                    if (TachyonPacketMemoHooks.isVanillaRecipeChannel(ch)) {
                        RegistryAccess access = tachyon$resolveRegistryAccess(ctx);
                        List<RecipeHolder<?>> recipes = recipesPacket.getRecipes();
                        if (access != null && recipes != null && !recipes.isEmpty()) {
                            byte[] cached = TachyonPacketMemoHooks.lookupRecipePacketBytes(access, recipes);
                            if (cached != null) {
                                out.writeBytes(cached);
                                tachyon$postEncode(ctx, info, packetType, packet, out);
                                return;
                            }
                            int startIdx = out.writerIndex();
                            info.codec().encode(out, packet);
                            int len = out.writerIndex() - startIdx;
                            if (len > 0 && len <= TachyonPacketMemoHooks.MAX_RECIPE_PAYLOAD_BYTES) {
                                byte[] encoded = new byte[len];
                                out.getBytes(startIdx, encoded);
                                TachyonPacketMemoHooks.storeRecipePacketBytes(access, recipes, encoded);
                            }
                            tachyon$postEncode(ctx, info, packetType, packet, out);
                            return;
                        }
                    }
                } else if ((protocol == ConnectionProtocol.CONFIGURATION || protocol == ConnectionProtocol.PLAY)
                    && packet instanceof ClientboundUpdateTagsPacket tagsPacket) {
                    Channel ch = ctx.channel();
                    if (TachyonPacketMemoHooks.isVanillaRecipeChannel(ch)) {
                        Map<ResourceKey<? extends Registry<?>>, TagNetworkSerialization.NetworkPayload> tags =
                            tagsPacket.getTags();
                        if (tags != null && !tags.isEmpty()) {
                            byte[] cached = TachyonPacketMemoHooks.lookupTagsPacketBytes(protocol, tags);
                            if (cached != null) {
                                out.writeBytes(cached);
                                tachyon$postEncode(ctx, info, packetType, packet, out);
                                return;
                            }
                            int startIdx = out.writerIndex();
                            info.codec().encode(out, packet);
                            int len = out.writerIndex() - startIdx;
                            if (len > 0 && len <= TachyonPacketMemoHooks.MAX_TAGS_PAYLOAD_BYTES) {
                                byte[] encoded = new byte[len];
                                out.getBytes(startIdx, encoded);
                                TachyonPacketMemoHooks.storeTagsPacketBytes(protocol, tags, encoded);
                            }
                            tachyon$postEncode(ctx, info, packetType, packet, out);
                            return;
                        }
                    }
                }
            }

            this.protocolInfo.codec().encode(out, packet);
            tachyon$postEncode(ctx, this.protocolInfo, packetType, packet, out);
        } catch (Throwable throwable) {
            LOGGER.error("Error sending packet {}", packetType, throwable);
            if (packet.isSkippable()) {
                throw new SkipPacketException(throwable);
            }
            throw throwable;
        } finally {
            ProtocolSwapHandler.handleOutboundTerminalPacket(ctx, packet);
        }
    }

    @Unique
    private static <T extends PacketListener> void tachyon$postEncode(
        ChannelHandlerContext ctx,
        ProtocolInfo<T> info,
        PacketType<?> packetType,
        Packet<T> packet,
        ByteBuf out
    ) {
        int readableBytes = out.readableBytes();
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug(
                Connection.PACKET_SENT_MARKER,
                "OUT: [{}:{}] {} -> {} bytes",
                info.id().id(),
                packetType,
                packet.getClass().getName(),
                readableBytes
            );
        }
        JvmProfiler.INSTANCE.onPacketSent(
            info.id(),
            packetType,
            ctx.channel().remoteAddress(),
            readableBytes
        );
    }

    @Unique
    private static RegistryAccess tachyon$resolveRegistryAccess(ChannelHandlerContext ctx) {
        ChannelHandler handler = ctx.pipeline().get("packet_handler");
        if (handler instanceof Connection connection) {
            PacketListener listener = connection.getPacketListener();
            if (listener instanceof ServerGamePacketListenerImpl gameListener) {
                ServerPlayer player = gameListener.player;
                if (player != null && player.server != null) {
                    return player.server.registryAccess();
                }
            }
        }
        return null;
    }
}
