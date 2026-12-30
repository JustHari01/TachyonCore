package dev.tachyoncore.mc.mixin;

import dev.tachyoncore.mc.TachyonConnectionBatchAccess;
import dev.tachyoncore.mc.TachyonTrackerFlushScope;
import io.netty.channel.Channel;
import java.util.Arrays;
import javax.crypto.Cipher;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Coalesced per-player Netty event-loop batching across {@code MinecraftServer.tickChildren()},
 * {@code ServerLevel.tick()}, and {@code ChunkMap.tick()} (MC 1.21.1; {@code BL-75d}, {@code BL-81b},
 * {@code BL-82c}).
 *
 * <p>Reduces hundreds of per-packet {@code EventLoop.execute()} + {@code WEPollSelectorImpl.wakeup()} +
 * {@code WSASend} syscalls per player per tick to a single event-loop task with one trailing TCP flush,
 * preserving 100% strict FIFO ordering on every packet, terminal protocol transition, listener,
 * {@code flushChannel}, {@code setupOutboundProtocol}, {@code setupCompression},
 * {@code setEncryptionKey}, and {@code disconnect}.
 */
@Mixin(value = Connection.class, priority = 900)
public abstract class ConnectionBatchFlushMixin implements TachyonConnectionBatchAccess {
    @Shadow
    private Channel channel;

    @Shadow
    private int sentPackets;

    @Shadow
    private void doSendPacket(Packet<?> packet, @Nullable PacketSendListener listener, boolean flush) {
        throw new AssertionError();
    }

    @Unique
    private volatile Thread tachyon$batchOwner;

    @Unique
    private Packet<?>[] tachyon$batch;

    @Unique
    private int tachyon$batchSize;

    @Unique
    private boolean tachyon$dirtyRegistered;

    @Inject(method = "sendPacket", at = @At("HEAD"), cancellable = true)
    private void tachyon$batchTrackerPacket(
        Packet<?> packet,
        @Nullable PacketSendListener listener,
        boolean flush,
        CallbackInfo ci
    ) {
        if (!TachyonTrackerFlushScope.isCurrentThreadActive()) {
            return;
        }
        Thread cur = Thread.currentThread();
        Thread owner = this.tachyon$batchOwner;
        if (owner != cur) {
            if (owner != null) {
                return;
            }
            synchronized (this) {
                owner = this.tachyon$batchOwner;
                if (owner == null) {
                    this.tachyon$batchOwner = cur;
                } else if (owner != cur) {
                    return;
                }
            }
        }
        Channel ch = this.channel;
        if (ch == null || !ch.isOpen() || ch.eventLoop().inEventLoop()) {
            if (this.tachyon$batchSize > 0) {
                this.tachyon$flushTrackerBatch();
            }
            return;
        }
        if (listener == null && flush && !packet.isTerminal()) {
            this.sentPackets++;
            Packet<?>[] buf = this.tachyon$batch;
            int size = this.tachyon$batchSize;
            if (buf == null) {
                buf = new Packet<?>[32];
                this.tachyon$batch = buf;
            } else if (size >= buf.length) {
                buf = Arrays.copyOf(buf, Math.min(256, buf.length << 1));
                this.tachyon$batch = buf;
            }
            buf[size] = packet;
            this.tachyon$batchSize = size + 1;
            if (!this.tachyon$dirtyRegistered) {
                this.tachyon$dirtyRegistered = true;
                TachyonTrackerFlushScope.markDirty(this);
            }
            if (this.tachyon$batchSize >= 256) {
                this.tachyon$flushTrackerBatch();
            }
            ci.cancel();
            return;
        }
        if (this.tachyon$batchSize > 0) {
            this.tachyon$flushTrackerBatch();
        }
    }

    @Unique
    private void tachyon$flushIfOwnedByCurrentThread() {
        if (this.tachyon$batchOwner == Thread.currentThread() && this.tachyon$batchSize > 0) {
            this.tachyon$flushTrackerBatch();
        }
    }

    @Inject(method = "flushChannel", at = @At("HEAD"))
    private void tachyon$flushBatchBeforeFlushChannel(CallbackInfo ci) {
        this.tachyon$flushIfOwnedByCurrentThread();
    }

    @Inject(method = "disconnect(Lnet/minecraft/network/DisconnectionDetails;)V", at = @At("HEAD"))
    private void tachyon$flushBatchBeforeDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        this.tachyon$flushIfOwnedByCurrentThread();
    }

    @Inject(method = "setupOutboundProtocol", at = @At("HEAD"))
    private void tachyon$flushBatchBeforeOutboundProtocol(ProtocolInfo<?> protocol, CallbackInfo ci) {
        this.tachyon$flushIfOwnedByCurrentThread();
    }

    @Inject(method = "setupCompression", at = @At("HEAD"))
    private void tachyon$flushBatchBeforeCompression(int threshold, boolean validateDecompressed, CallbackInfo ci) {
        this.tachyon$flushIfOwnedByCurrentThread();
    }

    @Inject(method = "setEncryptionKey", at = @At("HEAD"))
    private void tachyon$flushBatchBeforeEncryption(Cipher decryptCipher, Cipher encryptCipher, CallbackInfo ci) {
        this.tachyon$flushIfOwnedByCurrentThread();
    }

    @Override
    public void tachyon$flushAndResetScope() {
        this.tachyon$dirtyRegistered = false;
        this.tachyon$flushTrackerBatch();
    }

    @Override
    public void tachyon$flushTrackerBatch() {
        int size = this.tachyon$batchSize;
        if (size <= 0) {
            return;
        }
        Packet<?>[] buf = this.tachyon$batch;
        this.tachyon$batchSize = 0;
        Packet<?>[] slice = Arrays.copyOf(buf, size);
        Arrays.fill(buf, 0, size, null);
        Channel ch = this.channel;
        if (ch != null && ch.isOpen()) {
            ch.eventLoop().execute(new TachyonTrackerFlushScope.BatchDeliveryTask(this, slice, size));
        }
    }

    @Override
    public void tachyon$deliverBatchOnEventLoop(Packet<?>[] packets, int count) {
        Channel ch = this.channel;
        if (ch == null || !ch.isOpen() || count <= 0) {
            return;
        }
        int last = count - 1;
        for (int i = 0; i < last; i++) {
            this.doSendPacket(packets[i], null, false);
        }
        this.doSendPacket(packets[last], null, true);
    }
}
