package dev.tachyoncore.mc;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Unscored sensor contract check using an unspawned ordinary villager and vanilla scan cadence. */
public final class SecondaryPoiCanary {
    private static final int RATE=40;
    private static final int FLAGS=Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final BlockPos ORIGIN=new BlockPos(8,260,8);
    // Intentionally placed in non-sorted order. Readback must match vanilla x, then y, then z.
    private static final BlockPos[] TILES={
        ORIGIN.offset(4,2,4), ORIGIN.offset(-4,2,3), ORIGIN.offset(0,-2,3),
        ORIGIN.offset(-4,-2,4), ORIGIN.offset(-4,-2,-4), ORIGIN.offset(0,2,-4)
    };
    private static final int[] IN_ORDER={4,3,1,2,5,0};
    private static final BlockPos OUTSIDE=ORIGIN.offset(5,0,0);

    private SecondaryPoiCanary() {}

    public static void verify(ServerLevel level) {
        GameplayCanary.requireLab(level.getServer());
        if (level!=level.getServer().overworld() || level.getChunkSource().getChunkNow(0,0)==null)
            throw new IllegalStateException("Secondary POI canary requires its loaded overworld hub");
        if (!VillagerProfession.NONE.secondaryPoi().isEmpty() || !VillagerProfession.LIBRARIAN.secondaryPoi().isEmpty()
            || !VillagerProfession.FARMER.secondaryPoi().contains(Blocks.FARMLAND))
            throw new IllegalStateException("Unexpected native villager profession secondary POI declarations");

        for (int x=-4;x<=4;x++) for (int y=-2;y<=2;y++) for (int z=-4;z<=4;z++) {
            BlockPos p=ORIGIN.offset(x,y,z);
            if (!level.getBlockState(p).isAir() || level.getBlockEntity(p)!=null)
                throw new IllegalStateException("Nonempty isolated secondary POI canary volume at "+p);
        }
        Map<BlockPos,BlockState> original=new LinkedHashMap<>();
        for (BlockPos p : TILES) original.put(p,level.getBlockState(p));
        BlockState outside=level.getBlockState(OUTSIDE);
        if (!outside.isAir() || level.getBlockEntity(OUTSIDE)!=null)
            throw new IllegalStateException("Expected empty secondary POI decoy site");
        original.put(OUTSIDE,outside);

        Villager villager=EntityType.VILLAGER.create(level);
        if (villager==null || villager.getClass()!=Villager.class)
            throw new IllegalStateException("Could not construct detached ordinary villager");
        villager.moveTo(ORIGIN.getX()+0.5,ORIGIN.getY(),ORIGIN.getZ()+0.5,0.0F,0.0F);
        if (!ORIGIN.equals(villager.blockPosition()) || level.getEntity(villager.getUUID())!=null)
            throw new IllegalStateException("Invalid detached villager fixture");
        SecondaryPoiSensor sensor=new SecondaryPoiSensor();
        if (!sensor.requires().contains(MemoryModuleType.SECONDARY_JOB_SITE))
            throw new IllegalStateException("Sensor does not declare secondary POI memory");

        long gameTime=level.getGameTime();
        int serverTick=level.getServer().getTickCount();
        Counter receipt=new Counter();
        Optional<List<GlobalPos>> empty=Optional.empty();
        List<GlobalPos> sorted=new ArrayList<>(IN_ORDER.length);
        for (int index : IN_ORDER) sorted.add(GlobalPos.of(level.dimension(),TILES[index]));
        Optional<List<GlobalPos>> all=Optional.of(List.copyOf(sorted));
        Optional<List<GlobalPos>> two=Optional.of(List.of(
            GlobalPos.of(level.dimension(),TILES[4]),GlobalPos.of(level.dimension(),TILES[0])));
        Optional<List<GlobalPos>> stale=Optional.of(List.of(GlobalPos.of(level.dimension(),OUTSIDE)));
        int noneDue,farmerDue,goneDue,reacquireDue,changeDue;
        Throwable primary=null;
        try {
            setProfession(villager,VillagerProfession.NONE);
            villager.getBrain().setMemory(MemoryModuleType.SECONDARY_JOB_SITE,stale.orElseThrow());
            noneDue=untilDue(level,villager,sensor,stale,empty,true,receipt,"NONE stale cleanup");

            setProfession(villager,VillagerProfession.FARMER);
            put(level,OUTSIDE,Blocks.FARMLAND.defaultBlockState());
            for (BlockPos p : TILES) put(level,p,Blocks.FARMLAND.defaultBlockState());
            farmerDue=untilDue(level,villager,sensor,empty,all,false,receipt,"FARMER acquisition/order");

            for (BlockPos p : TILES) put(level,p,original.get(p));
            goneDue=untilDue(level,villager,sensor,all,empty,false,receipt,"FARMER disappearance");

            put(level,TILES[0],Blocks.FARMLAND.defaultBlockState());
            put(level,TILES[4],Blocks.FARMLAND.defaultBlockState());
            reacquireDue=untilDue(level,villager,sensor,empty,two,false,receipt,"FARMER reacquisition");

            // Leave both discovered farmland blocks in place. Only the profession has changed.
            setProfession(villager,VillagerProfession.LIBRARIAN);
            changeDue=untilDue(level,villager,sensor,two,empty,false,receipt,"FARMER to LIBRARIAN stale cleanup");
        } catch (RuntimeException | Error failure) {
            primary=failure;
            throw failure;
        } finally {
            RuntimeException cleanupFailure=null;
            for (Map.Entry<BlockPos,BlockState> saved : original.entrySet()) {
                try {
                    put(level,saved.getKey(),saved.getValue());
                } catch (RuntimeException failure) {
                    if (cleanupFailure==null) cleanupFailure=failure;
                    else cleanupFailure.addSuppressed(failure);
                }
            }
            if (cleanupFailure!=null) {
                if (primary!=null) primary.addSuppressed(cleanupFailure);
                else throw cleanupFailure;
            }
        }
        for (Map.Entry<BlockPos,BlockState> saved : original.entrySet()) {
            if (level.getBlockState(saved.getKey())!=saved.getValue() || level.getBlockEntity(saved.getKey())!=null)
                throw new IllegalStateException("Secondary POI fixture was not restored at "+saved.getKey());
        }
        if (level.getGameTime()!=gameTime || level.getServer().getTickCount()!=serverTick
            || level.getEntity(villager.getUUID())!=null)
            throw new IllegalStateException("Secondary POI probe lost isolation");

        Map<String,Object> log=new LinkedHashMap<>();
        log.put("noneDue",noneDue);
        log.put("farmerAcquireDue",farmerDue);
        log.put("farmerGoneDue",goneDue);
        log.put("farmerReacquireDue",reacquireDue);
        log.put("professionChangeDue",changeDue);
        log.put("sensorTicks",receipt.ticks);
        log.put("observedDueCallbacks",receipt.callbacks);
        log.put("memoryChecks",receipt.checks);
        log.put("farmerSites",IN_ORDER.length);
        log.put("reacquiredSites",2);
        log.put("noneCleared",true);
        log.put("farmerDisappeared",true);
        log.put("professionCleared",true);
        log.put("ordering",true);
        log.put("outOfBoxIgnored",true);
        log.put("restored",true);
        System.out.println("[TachyonSecondaryPoi] "+new Gson().toJson(log));
    }

    private static void setProfession(Villager villager,VillagerProfession profession) {
        villager.setVillagerData(villager.getVillagerData().setProfession(profession));
        if (villager.getVillagerData().getProfession()!=profession)
            throw new IllegalStateException("Could not set secondary POI canary profession");
    }

    private static void put(ServerLevel level,BlockPos pos,BlockState state) {
        if (level.getBlockState(pos)!=state
            && (!level.setBlock(pos,state,FLAGS) || level.getBlockState(pos)!=state))
            throw new IllegalStateException("Could not set/restore secondary POI fixture block at "+pos);
    }

    private static int untilDue(ServerLevel level,Villager villager,SecondaryPoiSensor sensor,
            Optional<List<GlobalPos>> before,Optional<List<GlobalPos>> after,boolean initial,Counter receipt,String step) {
        if (!read(villager,receipt).equals(before) || before.equals(after))
            throw new IllegalStateException("Invalid starting secondary POI memory for "+step);
        for (int i=1;i<=RATE;i++) {
            // Invoke the actual final Sensor.tick, not doTick. The RNG-configured initial countdown
            // and all later 40-invocation deadlines are left untouched.
            sensor.tick(level,villager);
            ++receipt.ticks;
            Optional<List<GlobalPos>> actual=read(villager,receipt);
            if (actual.equals(after)) {
                if (!initial && i!=RATE) throw new IllegalStateException("Early secondary POI refresh for "+step+" at "+i);
                ++receipt.callbacks;
                return i;
            }
            if (!actual.equals(before)) throw new IllegalStateException("Wrong secondary POI memory for "+step+": "+actual);
        }
        throw new IllegalStateException("Secondary POI did not reach the expected memory by invocation 40 for "+step);
    }

    private static Optional<List<GlobalPos>> read(Villager villager,Counter receipt) {
        ++receipt.checks;
        return villager.getBrain().getMemory(MemoryModuleType.SECONDARY_JOB_SITE);
    }

    private static final class Counter {
        int ticks;
        int callbacks;
        int checks;
    }
}
