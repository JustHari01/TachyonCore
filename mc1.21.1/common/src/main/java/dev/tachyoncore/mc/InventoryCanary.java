package dev.tachyoncore.mc;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Detached 36/4/1 slot-order and identity checks. Never writes to a real or simulated player's inventory. */
public final class InventoryCanary {
    private static Inventory subject;
    private static int reached;
    private static long slots;

    private InventoryCanary() {}

    public static void observed(Object inventory,int index) {
        if (inventory==subject) {
            reached++;
            slots|=1L<<index;
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("Unexpected ordered inventory read");
    }

    static void verify(ServerPlayer player) {
        var server=player.serverLevel().getServer();
        if (!Boolean.getBoolean("tachyon.mmo.bench") || !Boolean.getBoolean("tachyon.mmo.interactions")
                || !server.isDedicatedServer() || !server.isSameThread()
                || !"127.0.0.1".equals(server.getLocalIp()) || subject!=null)
            throw new IllegalStateException("Must be on the isolated owner thread");
        boolean enabled = !dev.tachyoncore.engine.compat.EcosystemCompatController.get().isBenchmarkObserverOnly()
            && !"false".equalsIgnoreCase(System.getProperty("tachyon.orderedSlots"));
        Inventory original=player.getInventory();
        try {
            Inventory detached=new Inventory(player);
            require(original!=detached && detached.getContainerSize()==41);
            subject=detached;
            slots=0;
            reached=0;
            ItemStack[] witnesses=new ItemStack[41];
            for(int i=0;i<41;i++){
                witnesses[i]=new ItemStack(Items.STONE,i+1);
                detached.setItem(i,witnesses[i]);
            }
            for(int i=0;i<41;i++){
                ItemStack expect=i<36 ? detached.items.get(i) : i<40 ? detached.armor.get(i-36) : detached.offhand.get(i-40);
                require(witnesses[i]==expect && detached.getItem(i)==expect && expect.getCount()==i+1);
            }
            for(int i=40;i>=0;i--){
                ItemStack replacement=new ItemStack(Items.APPLE,41-i);
                if(i<36)detached.items.set(i,replacement);
                else if(i<40)detached.armor.set(i-36,replacement);
                else detached.offhand.set(i-40,replacement);
                require(detached.getItem(i)==replacement);
                replacement.shrink(1);
                require(detached.getItem(i)==replacement && replacement.getCount()==40-i);
                detached.setItem(i,ItemStack.EMPTY);
                require(detached.getItem(i)==ItemStack.EMPTY);
            }
            require(detached.getItem(41)==ItemStack.EMPTY && detached.getItem(Integer.MAX_VALUE)==ItemStack.EMPTY);
            try {
                detached.getItem(-1);
                throw new IllegalStateException("Expected native negative-slot exception");
            } catch(IndexOutOfBoundsException expected) {
                // A fast path must not convert a native invalid negative slot into EMPTY.
            }
            require(reached==(enabled?164:0) && slots==(enabled?(1L<<41)-1:0));
            int observed=reached;
            Inventory custom=new Inventory(player) {};
            subject=custom;
            custom.setItem(36,witnesses[36]);
            require(custom.getItem(36)==witnesses[36] && custom.getItem(40)==ItemStack.EMPTY && reached==observed);
            require(original==player.getInventory());
            System.out.println("[TachyonOrderedSlots] distinct=41 reverse=41 references=164 high=2 negative=throw subclass=native fast="+observed);
        } finally {
            subject=null;
            slots=0;
            reached=0;
        }
    }
}
