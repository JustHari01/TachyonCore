package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.cache.ChunkDeflateMemo;
import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.network.FastVarInt;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonDeflateCache;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.nio.ByteBuffer;
import java.util.zip.Deflater;
import net.minecraft.network.CompressionEncoder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-Copy Direct NIO Netty Packet Compression Encoder + Bounded Repeated-Frame Memo (MC 1.20.1 Java 17).
 * Eliminates `new byte[readableBytes]` heap allocations and 4-copy loops on every packet >= threshold.
 */
@Mixin(CompressionEncoder.class)
public abstract class CompressionEncoderMixin {
    @Shadow @Final private byte[] encodeBuf;
    @Shadow @Final private Deflater deflater;
    @Shadow private int threshold;

    @Inject(
        method = "encode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void tachyon$zeroCopyDirectDeflate(
        ChannelHandlerContext ctx,
        ByteBuf in,
        ByteBuf out,
        CallbackInfo ci
    ) {
        if (!TachyonConfig.get().zeroCopyNettyCompressionEnabled) {
            return;
        }
        int readable = in.readableBytes();
        if (readable > 8_388_608) {
            return;
        }
        if (readable < this.threshold) {
            out.writeByte(0);
            out.writeBytes(in);
            ci.cancel();
            return;
        }
        if (in.nioBufferCount() != 1) {
            return;
        }

        tachyon$writeVarInt(out, readable);
        ByteBuffer srcNio = in.nioBuffer(in.readerIndex(), readable);
        int bodyStart = out.writerIndex();
        ChunkDeflateMemo cache = null;
        long epoch = 0L;
        ChunkDeflateMemo memo = TachyonDeflateCache.ENABLED ? TachyonDeflateCache.get() : null;
        if (memo != null && memo.isEligible(srcNio)
            && this.deflater.needsInput() && !this.deflater.finished()) {
            cache = memo;
            epoch = TickTelemetry.get().getTickEpoch();
            ByteBuffer compressed = cache.lookup(srcNio, epoch);
            if (compressed != null) {
                out.writeBytes(compressed);
                in.skipBytes(readable);
                ci.cancel();
                return;
            }
        }
        int srcStart = srcNio.position();
        this.deflater.setInput(srcNio);
        this.deflater.finish();

        boolean directOut = out.nioBufferCount() == 1;
        while (!this.deflater.finished()) {
            if (directOut) {
                out.ensureWritable(8192);
                int wIdx = out.writerIndex();
                ByteBuffer dstNio = out.internalNioBuffer(wIdx, out.writableBytes());
                int written = this.deflater.deflate(dstNio);
                out.writerIndex(wIdx + written);
            } else {
                int written = this.deflater.deflate(this.encodeBuf);
                out.writeBytes(this.encodeBuf, 0, written);
            }
        }
        this.deflater.reset();
        if (cache != null && directOut) {
            srcNio.position(srcStart);
            cache.remember(srcNio, out.nioBuffer(bodyStart, out.writerIndex() - bodyStart), epoch);
        }
        in.skipBytes(readable);
        CpsTelemetry.get().recordZeroCopyNettyPacket(readable);
        ci.cancel();
    }

    @Unique
    private static void tachyon$writeVarInt(ByteBuf out, int value) {
        if ((value & (0xFFFFFFFF << 7)) == 0) {
            out.writeByte(value);
        } else if ((value & (0xFFFFFFFF << 14)) == 0) {
            out.writeShort(FastVarInt.pack2(value));
        } else if ((value & (0xFFFFFFFF << 21)) == 0) {
            out.writeMedium(FastVarInt.pack3(value));
        } else if ((value & (0xFFFFFFFF << 28)) == 0) {
            out.writeInt(FastVarInt.pack4(value));
        } else {
            int first4 = ((value & 0x7F | 0x80) << 24)
                | (((value >>> 7) & 0x7F | 0x80) << 16)
                | (((value >>> 14) & 0x7F | 0x80) << 8)
                | ((value >>> 21) & 0x7F | 0x80);
            out.writeInt(first4);
            out.writeByte(value >>> 28);
        }
    }
}
