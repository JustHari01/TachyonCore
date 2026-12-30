package dev.tachyoncore.mc;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** Private, unscored, disposable post-window probes. No manual entity or hopper ticks. */
final class GameplayCanary {
    private static final BlockPos HOPPER=new BlockPos(4,220,4);
    private static final BlockPos OUTPUT=HOPPER.below();
    private final ServerLevel level;
    private final List<Entity> spawned=new ArrayList<>();
    private final List<ItemEntity> merges=new ArrayList<>();
    private final List<ExperienceOrb> orbs=new ArrayList<>();
    private final boolean originallyForced;
    private boolean hopperSet,outputSet;
    private int startTick,pickupTick,transferTick,mergeTick,xpTick;
    private int minOrbCount=41;
    private long trace=0xcbf29ce484222325L;

    static void requireLab(MinecraftServer server) {
        Path base=Path.of("").toAbsolutePath().normalize();
        Path world=server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        if (!Boolean.getBoolean("tachyon.mmo.bench") || !Boolean.getBoolean("tachyon.mmo.lightCanary")
            || !Boolean.getBoolean("tachyon.mmo.interactions") || !server.isSameThread() || !server.isDedicatedServer()
            || !"127.0.0.1".equals(server.getLocalIp()) || server.getPlayerList().getPlayerCount()!=0
            || !world.equals(base.resolve("generated-world")) || !base.getFileName().toString().matches("r[0-9]+-[a-zA-Z0-9_-]+")
            || !base.getParent().getParent().endsWith(Path.of("bench","runs")))
            throw new IllegalStateException("Interactions require a dedicated disposable loopback fixture");
    }

    GameplayCanary(MinecraftServer server) {
        requireLab(server);
        level=server.overworld();
        originallyForced=level.getForcedChunks().contains(ChunkPos.asLong(0,0));
    }

    /**
     * Run after the measured window, with two of this fixture's own synthetic players.
     * Compare the real level delegate and independent frozen view on the game thread.
     * This is not a proof of arbitrary modded off-thread predicates.
     */
    static void probeSpatial(MinecraftServer server,List<ServerPlayer> peers) {
        ServerLevel world=server.overworld();
        if (peers.size()!=100 || world.players().size()!=100 || !peers.containsAll(world.players()))
            throw new IllegalStateException("Unexpected peer in isolated spatial receipt");
        ServerPlayer first=world.players().get(0), second=world.players().get(1);
        Vec3 a=first.position(), b=second.position();
        GameType mode=first.gameMode.getGameModeForPlayer();
        var frozen=new TachyonPlayerSpatialBridge.WorkerView();
        try {
            first.setPos(4.0,245.0,5.0);
            second.setPos(6.0,245.0,5.0);
            frozen.rebuild(List.of(first,second));
            var predicate=EntitySelector.NO_SPECTATORS;
            if (world.getNearestPlayer(5,245,5,1,predicate)!=null
                    || frozen.nearest(5,245,5,1,predicate)!=null
                    || world.hasNearbyAlivePlayer(5,245,5,1) || frozen.hasAliveNearby(5,245,5,1)
                    || world.getNearestPlayer(5,245,5,2,predicate)!=first
                    || frozen.nearest(5,245,5,2,predicate)!=first
                    || !world.hasNearbyAlivePlayer(5,245,5,-1) || !frozen.hasAliveNearby(5,245,5,-1)
                    || world.hasNearbyAlivePlayer(5,245,5,Double.NaN) || frozen.hasAliveNearby(5,245,5,Double.NaN)
                    || world.getNearestPlayer(5,245,5,2,other->other==second)!=second)
                throw new IllegalStateException("Nearest-player tie, range or predicate mismatch");
            first.setPos(4.5,245.0,5.0);
            if (!first.setGameMode(GameType.CREATIVE) || !first.isCreative())
                throw new IllegalStateException("Failed spatial mode change");
            var survival=EntitySelector.NO_CREATIVE_OR_SPECTATOR;
            if (world.getNearestPlayer(5,245,5,2,survival)!=second || frozen.nearest(5,245,5,2,survival)!=first)
                throw new IllegalStateException("Live and frozen player views did not diverge on change");
            frozen.rebuild(List.of(first,second));
            if (frozen.nearest(5,245,5,2,survival)!=second || frozen.nearest(5,245,5,1,predicate)!=first)
                throw new IllegalStateException("Rebuilt player flags did not refresh");
            frozen.rebuild(List.of(second,world.players().get(2)));
            if (frozen.nearest(5,245,5,2,predicate)!=second)
                throw new IllegalStateException("Stale same-size membership");
        } finally {
            if (first.gameMode.getGameModeForPlayer()!=mode) first.setGameMode(mode);
            first.setPos(a.x,a.y,a.z);
            second.setPos(b.x,b.y,b.z);
        }
        if (first.gameMode.getGameModeForPlayer()!=mode || !first.position().equals(a) || !second.position().equals(b))
            throw new IllegalStateException("Could not restore controlled peer state");
        System.out.println("[TachyonSpatial] tie=true boundary=true negative=true nan=true predicate=true liveMode=true frozen=true refreshed=true replaced=true restored=true");
    }

    void start(MinecraftServer server) {
        probeProfiler();
        probeRecipes(server);
        if (!originallyForced) level.setChunkForced(0,0,true);
        level.getChunk(0,0);
        for(int x=3;x<=12;x++) for(int z=3;z<=6;z++) for(int y=218;y<=223;y++) {
            if (!level.getBlockState(new BlockPos(x,y,z)).isAir())
                throw new IllegalStateException("Nonempty disposable gameplay pad");
        }
        // A real dropped item is picked up and transferred over successive block entity ticks.
        outputSet=level.setBlockAndUpdate(OUTPUT,Blocks.CHEST.defaultBlockState());
        hopperSet=level.setBlockAndUpdate(HOPPER,Blocks.HOPPER.defaultBlockState());
        if(!outputSet || !hopperSet || count(HOPPER)!=0 || count(OUTPUT)!=0)
            throw new IllegalStateException("Failed to construct empty hopper and output");
        add(new ItemEntity(level,4.5,221.1,4.5,new ItemStack(Items.GOLD_INGOT,4)));
        merges.add(add(new ItemEntity(level,8.5,221.25,4.5,new ItemStack(Items.COPPER_INGOT,3))));
        // Forty-one sequential orbs exercise the vanilla modulo-40 merge predicate.
        for (int i=0;i<41;i++) orbs.add(add(new ExperienceOrb(level,11.5,221.25,4.5,3)));
        startTick=server.getTickCount();
    }

    private void probeProfiler() {
        var main=level.getProfiler();
        if (main==null || main!=level.getProfilerSupplier().get())
            throw new IllegalStateException("Level profiler and live supplier disagree");
        boolean observer=Boolean.getBoolean("tachyon.benchmarkObserverOnly");
        if (!observer) {
            // Getter only: no entity/world tick or live mutation from this short-lived thread.
            var answer=new java.util.concurrent.FutureTask<>(level::getProfiler);
            var worker=new dev.tachyoncore.engine.scheduler.TachyonWorkerThread(answer,"TachyonProbe-Profiling",0);
            worker.start();
            try {
                if (answer.get(3,java.util.concurrent.TimeUnit.SECONDS)!=net.minecraft.util.profiling.InactiveProfiler.INSTANCE)
                    throw new IllegalStateException("Worker received live profiler");
                worker.join(3000);
                if (worker.isAlive()) throw new IllegalStateException("Profiler probe worker not closed");
            } catch (Exception e) {
                throw new IllegalStateException("Worker profiler probe failed",e);
            }
        }
        System.out.println("[TachyonProfiler] sameAsSupplier=true worker="+(observer?"notRequested":"inactive"));
    }

    private <E extends Entity> E add(E e) {
        e.setNoGravity(true);
        e.setDeltaMovement(Vec3.ZERO);
        e.setInvulnerable(true);
        if (!level.addFreshEntity(e)) throw new IllegalStateException("Failed gameplay entity admission");
        spawned.add(e);
        return e;
    }

    private int count(BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof Container c)) throw new IllegalStateException("Missing container");
        int total=0;
        for(int i=0;i<c.getContainerSize();i++) {
            ItemStack s=c.getItem(i);
            if(!s.isEmpty() && !s.is(Items.GOLD_INGOT)) throw new IllegalStateException("Unexpected hopper contents");
            total+=s.getCount();
        }
        return total;
    }

    boolean tick(MinecraftServer server) {
        int t=server.getTickCount()-startTick;
        if (t==9) merges.add(add(new ItemEntity(level,8.55,221.25,4.5,new ItemStack(Items.COPPER_INGOT,7))));
        int inside=count(HOPPER), sent=count(OUTPUT);
        if (inside+sent>0 && pickupTick==0) pickupTick=t;
        if (sent==4 && transferTick==0) transferTick=t;
        int loose=0,looseCount=0,orbTotal=0,orbCount=0;
        for(ItemEntity e:merges) if(!e.isRemoved()) {
            if(!e.getItem().is(Items.COPPER_INGOT)) throw new IllegalStateException("Unexpected merge item");
            loose+=e.getItem().getCount(); looseCount++;
        }
        for(ExperienceOrb orb:orbs) if (!orb.isRemoved()) {
            CompoundTag data=new CompoundTag();
            orb.saveWithoutId(data);
            orbTotal+=data.getShort("Value")*data.getInt("Count");
            orbCount++;
        }
        var ground=(ItemEntity)spawned.get(0);
        int remaining=ground.isRemoved()?0:ground.getItem().getCount();
        if (loose!=(t<9?3:10) || orbTotal!=123 || inside+sent+remaining!=4 || sent>4)
            throw new IllegalStateException("Gameplay conservation failed at "+t+": copper="+loose+" xp="+orbTotal+
                " gold="+inside+"/"+sent+"/"+remaining);
        if (t>=9 && looseCount==1 && mergeTick==0) mergeTick=t;
        minOrbCount=Math.min(orbCount,minOrbCount);
        if (orbCount<41 && xpTick==0) xpTick=t;
        long event=remaining+8L*inside+64L*sent+512L*looseCount+2048L*orbCount;
        trace=(trace^event)*0x100000001b3L;
        if (t<64) return false;
        if (t!=64 || pickupTick<1 || transferTick<=pickupTick || inside!=0 || sent!=4 || mergeTick==0
            || looseCount!=1 || xpTick==0 || minOrbCount!=40 || orbCount!=40)
            throw new IllegalStateException("Unexercised 64-tick gameplay: pickup="+pickupTick+" transferred="+transferTick+
                " merged="+mergeTick+" orbs="+orbCount+" xpMerge="+xpTick);
        System.out.printf(Locale.ROOT,"[TachyonInteractions] ticks=64 gold=4 copper=10 xp=123 orbs=40 "+
            "pickup=%d transferred=%d itemMerge=%d xpMerge=%d trace=0x%016X%n",pickupTick,transferTick,mergeTick,xpTick,trace);
        return true;
    }

    void cleanup() {
        for(Entity e:spawned) if(!e.isRemoved()) e.discard();
        if (hopperSet) clear(HOPPER);
        if (outputSet) clear(OUTPUT);
        if (!originallyForced) level.setChunkForced(0,0,false);
    }

    private void clear(BlockPos p) {
        if (level.getBlockEntity(p) instanceof Container c) c.clearContent();
        level.setBlockAndUpdate(p,Blocks.AIR.defaultBlockState());
    }

    private static void probeRecipes(MinecraftServer server) {
        // Never replace the server's live recipe manager. Use two overlapping rules; warming
        // the broader second recipe must not shadow a more specific preceding match.
        RecipeManager recipes=new RecipeManager(server.registryAccess());
        var narrow=new RecipeHolder<>(ResourceLocation.fromNamespaceAndPath("tachyoncore","lab_a"),
            new SmeltingRecipe("a",CookingBookCategory.MISC,Ingredient.of(Items.RAW_IRON),new ItemStack(Items.IRON_INGOT),0.1F,200));
        var broad=new RecipeHolder<>(ResourceLocation.fromNamespaceAndPath("tachyoncore","lab_b"),
            new SmeltingRecipe("b",CookingBookCategory.MISC,Ingredient.of(Items.RAW_IRON,Items.RAW_GOLD),
                new ItemStack(Items.GOLD_INGOT),0.1F,200));
        recipes.replaceRecipes(List.of(narrow,broad));
        var iron=new SingleRecipeInput(new ItemStack(Items.RAW_IRON));
        var gold=new SingleRecipeInput(new ItemStack(Items.RAW_GOLD));
        var world=server.overworld();
        if(recipes.getAllRecipesFor(RecipeType.SMELTING).get(0)!=narrow
            || recipes.getRecipeFor(RecipeType.SMELTING,gold,world).orElseThrow()!=broad
            || recipes.getRecipeFor(RecipeType.SMELTING,iron,world).orElseThrow()!=narrow
            || recipes.getRecipeFor(RecipeType.SMELTING,iron,world,broad).orElseThrow()!=broad
            || recipes.getRecipeFor(RecipeType.SMELTING,new SingleRecipeInput(ItemStack.EMPTY),world,narrow).isPresent())
            throw new IllegalStateException("Overlapping recipe, hint or empty-input order differs");
        recipes.replaceRecipes(List.of(broad));
        if(recipes.getRecipeFor(RecipeType.SMELTING,iron,world).orElseThrow()!=broad)
            throw new IllegalStateException("Stale recipe after replaceRecipes");
        System.out.println("[TachyonRecipes] overlap=true explicitHint=true empty=true replace=true");
    }
}
