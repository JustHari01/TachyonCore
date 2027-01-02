package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.engine.config.TachyonConfig;
import dev.tachyoncore.engine.cache.ChunkDeflateMemo;
import dev.tachyoncore.engine.telemetry.CpsTelemetry;
import dev.tachyoncore.engine.telemetry.TickTelemetry;
import dev.tachyoncore.mc.TachyonDeflateCache;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.nio.ByteBuffer;
import java.util.zip.Deflater;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.VarInt;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zero-Copy Direct NIO Netty Packet Compression Encoder (MC 1.21.11).
 *
 * Vanilla CompressionEncoder.encode allocates a brand-new `new byte[readableBytes]` on the Java Heap
 * for each packet at or above threshold. The NIO path avoids copying the input
 * into a new heap array for each compression. An optional, explicitly bounded
 * repeated-frame cache copies only admitted input/output pairs.
 * Automatically yielded if Krypton (native libdeflate) is installed.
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
            return; // Let vanilla throw exact IllegalArgumentException message
        }
        if (readable < this.threshold) {
            VarInt.write(out, 0);
            out.writeBytes(in);
            ci.cancel();
            return;
        }
        if (in.nioBufferCount() != 1) {
            return; // Rare composite buffer fallback to vanilla
        }

        VarInt.write(out, readable);
        ByteBuffer srcNio = in.nioBuffer(in.readerIndex(), readable);
        int bodyStart=out.writerIndex();
        ChunkDeflateMemo cache=null;
        long epoch=0;
        ChunkDeflateMemo memo = TachyonDeflateCache.ENABLED ? TachyonDeflateCache.get() : null;
        if (memo != null && memo.isEligible(srcNio)
                && this.deflater.needsInput() && !this.deflater.finished()) {
            cache=memo;
            epoch=TickTelemetry.get().getTickEpoch();
            ByteBuffer compressed=cache.lookup(srcNio,epoch);
            if (compressed!=null) {
                out.writeBytes(compressed);
                in.skipBytes(readable);
                ci.cancel();
                return;
            }
        }
        int srcStart=srcNio.position();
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
        if (cache!=null && directOut) {
            srcNio.position(srcStart);
            cache.remember(srcNio,out.nioBuffer(bodyStart,out.writerIndex()-bodyStart),epoch);
        }
        in.skipBytes(readable);
        CpsTelemetry.get().recordZeroCopyNettyPacket(readable);
        ci.cancel();
    }
}
