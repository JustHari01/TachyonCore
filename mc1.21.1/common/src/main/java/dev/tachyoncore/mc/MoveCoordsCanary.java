package dev.tachyoncore.mc;

import com.google.gson.Gson;
import dev.tachyoncore.engine.compat.EcosystemCompatController;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.ArrayVoxelShape;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CubePointRange;
import net.minecraft.world.phys.shapes.CubeVoxelShape;
import net.minecraft.world.phys.shapes.DiscreteVoxelShape;
import net.minecraft.world.phys.shapes.OffsetDoubleList;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Targeted unscored proof. Delegate inspection exists only here; no hot-path counters. */
public final class MoveCoordsCanary {
    private static final Direction.Axis[] AXES=Direction.Axis.values();
    private static final double[][] SHIFTS={
        {-0.0,+0.0,-0.0}, {-0.3125,0.59375,-1.03125},
        {0.123456789,-0.3333333333333333,0x1.0p-53}, {-Double.MIN_VALUE,Double.MIN_VALUE,-1.125}
    };
    private static final double[] CHAIN={0.21875,-0x1.0p-54,0.3333333333333333};

    private MoveCoordsCanary() {}

    public static void verify(ServerLevel level) {
        GameplayCanary.requireLab(level.getServer());
        if (level!=level.getServer().overworld()) throw new IllegalStateException("Move proof requires isolated overworld");
        boolean observer=EcosystemCompatController.get().isBenchmarkObserverOnly();
        boolean flag = !"false".equalsIgnoreCase(System.getProperty("tachyon.moveCoords"));
        boolean expectShared=flag && !observer;

        Stats stats=new Stats();
        try {
            Field delegate=findDelegate();
            Constructor<CubeVoxelShape> nativeCube=CubeVoxelShape.class.getDeclaredConstructor(DiscreteVoxelShape.class);
            if (!nativeCube.trySetAccessible()) throw new IllegalStateException("Unable to construct native uncommon-bit test cubes");
            VoxelShape[] inputs={
                Shapes.block(),Shapes.box(0.0,0.25,0.0,0.5,0.75,0.875),
                Shapes.box(0.125,0.0,0.5,0.625,0.75,1.0),
                nativeCube.newInstance(BitSetDiscreteVoxelShape.withFilledBounds(16,2,8,1,0,1,12,2,7)),
                nativeCube.newInstance(BitSetDiscreteVoxelShape.withFilledBounds(16,3,5,1,0,1,12,3,5)),
                Shapes.box(-0.13,0.21,-0.39,0.79,1.42,0.88)
            };
            for (int i=0;i<inputs.length;i++) {
                Class<?> expected=i<inputs.length-1 ? CubeVoxelShape.class : ArrayVoxelShape.class;
                if (inputs[i].isEmpty() || inputs[i].getClass()!=expected)
                    throw new IllegalStateException("Unexpected native shape class for fixture "+i);
                verifyShape(inputs[i],expectShared,delegate,stats);
            }
            for (double[] delta : SHIFTS) {
                if (move(Shapes.empty(),delta)!=Shapes.empty())
                    throw new IllegalStateException("Empty move identity changed");
                ++stats.emptyMoves;
            }
            verifyCollisions(stats);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not inspect exact native move delegates",failure);
        }

        if (!stats.supportedParts.equals(Set.of(1,2,4,8)) || stats.eligiblePairs!=44
            || stats.supportedSharedPairs!=(expectShared ? 44 : 0)
            || stats.supportedFreshPairs!=(expectShared ? 0 : 44) || stats.unsupportedFreshPairs!=16
            || stats.arrayDelegatePairs!=12 || stats.chainAxes!=72 || stats.publicFreshAxes!=15
            || stats.rawCoordinateChecks!=1224 || stats.emptyMoves!=4 || stats.collisionChecks!=8) {
            throw new IllegalStateException("Incomplete native move receipt or mismatched path");
        }
        Map<String,Object> log=new LinkedHashMap<>();
        log.put("flag",expectShared);
        log.put("observer",observer);
        log.put("sharingObserved",stats.supportedSharedPairs==stats.eligiblePairs);
        log.put("eligiblePairs",stats.eligiblePairs);
        log.put("supportedSharedPairs",stats.supportedSharedPairs);
        log.put("supportedFreshPairs",stats.supportedFreshPairs);
        log.put("unsupportedFreshPairs",stats.unsupportedFreshPairs);
        log.put("arrayDelegatePairs",stats.arrayDelegatePairs);
        log.put("chainAxes",stats.chainAxes);
        log.put("publicFreshAxes",stats.publicFreshAxes);
        log.put("rawCoordinateChecks",stats.rawCoordinateChecks);
        log.put("emptyMoves",stats.emptyMoves);
        log.put("collisionChecks",stats.collisionChecks);
        log.put("parts",stats.supportedParts.stream().sorted().toList());
        System.out.println("[TachyonMoveCoords] "+new Gson().toJson(log));
    }

    private static Field findDelegate() {
        Field member=null;
        for (Field f : OffsetDoubleList.class.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType()==DoubleList.class) {
                if (member!=null) throw new IllegalStateException("Ambiguous native offset-list delegate");
                member=f;
            }
        }
        if (member==null || !Modifier.isFinal(member.getModifiers()) || !member.trySetAccessible())
            throw new IllegalStateException("Missing native immutable offset-list delegate reference");
        return member;
    }

    private static void verifyShape(VoxelShape shape,boolean expectShared,Field field,Stats stats)
            throws IllegalAccessException {
        boolean cube=shape.getClass()==CubeVoxelShape.class;
        DoubleList[] nativeCoords=new DoubleList[3];
        for (Direction.Axis axis : AXES) {
            DoubleList direct=shape.getCoords(axis);
            nativeCoords[axis.ordinal()]=direct;
            if (cube) {
                if (direct.getClass()!=CubePointRange.class || direct==shape.getCoords(axis))
                    throw new IllegalStateException("Public CubeVoxelShape.getCoords changed");
                ++stats.publicFreshAxes;
            }
        }
        for (double[] delta : SHIFTS) {
            VoxelShape first=move(shape,delta);
            VoxelShape second=move(shape,delta);
            VoxelShape chain=move(first,CHAIN);
            if (first==shape || second==first || chain==first || chain==second || first.getClass()!=ArrayVoxelShape.class
                || second.getClass()!=ArrayVoxelShape.class || chain.getClass()!=ArrayVoxelShape.class)
                throw new IllegalStateException("Native move allocation/return class changed");
            for (Direction.Axis axis : AXES) {
                int k=axis.ordinal();
                DoubleList base=nativeCoords[k];
                DoubleList a=first.getCoords(axis),b=second.getCoords(axis),c=chain.getCoords(axis);
                if (a==b || c==a || c==b || a.size()!=base.size() || b.size()!=base.size() || c.size()!=base.size())
                    throw new IllegalStateException("Move coordinate wrapper identity or dimension changed");
                DoubleList da=wrapped(field,a),db=wrapped(field,b);
                if (wrapped(field,c)!=a) throw new IllegalStateException("Chained move did not use native array fallback");
                ++stats.chainAxes;

                int parts=base.size()-1;
                if (cube) {
                    DoubleList stillPublic=shape.getCoords(axis);
                    if (da.getClass()!=CubePointRange.class || db.getClass()!=CubePointRange.class
                        || da==base || db==base || stillPublic==base || stillPublic==da || stillPublic==db) {
                        throw new IllegalStateException("Cube delegate leaked outside native move");
                    }
                    if (parts==1 || parts==2 || parts==4 || parts==8) {
                        if ((da==db)!=expectShared) throw new IllegalStateException("Unexpected sharing on supported range "+parts);
                        ++stats.eligiblePairs;
                        if (da==db) ++stats.supportedSharedPairs;
                        else ++stats.supportedFreshPairs;
                        stats.supportedParts.add(parts);
                    } else {
                        if (da==db) throw new IllegalStateException("Unexpected sharing on unsupported range "+parts);
                        ++stats.unsupportedFreshPairs;
                    }
                } else {
                    if (da!=base || db!=base) throw new IllegalStateException("Arbitrary-array native fallback changed");
                    ++stats.arrayDelegatePairs;
                }
                for (int i=0;i<base.size();i++) {
                    double expected=base.getDouble(i)+delta[k];
                    equalBits(expected,a.getDouble(i),"first "+axis);
                    equalBits(expected,b.getDouble(i),"repeat "+axis);
                    equalBits(expected+CHAIN[k],c.getDouble(i),"chain "+axis);
                    stats.rawCoordinateChecks+=3;
                }
            }
        }
    }

    private static void verifyCollisions(Stats stats) {
        double[] origin={-1.25,0.125,0.3125};
        VoxelShape moved=move(Shapes.block(),origin);
        AABB within=new AABB(-1.0,0.375,0.5625,-0.75,0.625,0.8125);
        AABB outside=new AABB(3.25,0.375,0.5625,3.75,0.625,0.8125);
        if (!Shapes.joinIsNotEmpty(moved,Shapes.create(within),BooleanOp.AND)
            || Shapes.joinIsNotEmpty(moved,Shapes.create(outside),BooleanOp.AND)) {
            throw new IllegalStateException("Native shape intersection changed");
        }
        stats.collisionChecks+=2;
        for (Direction.Axis axis : AXES) {
            int k=axis.ordinal();
            for (int sign : new int[]{1,-1}) {
                double[] min={origin[0]+0.25,origin[1]+0.25,origin[2]+0.25};
                double[] max={origin[0]+0.75,origin[1]+0.75,origin[2]+0.75};
                min[k]=origin[k]+(sign>0 ? -0.75 : 1.25);
                max[k]=origin[k]+(sign>0 ? -0.25 : 1.75);
                AABB approach=new AABB(min[0],min[1],min[2],max[0],max[1],max[2]);
                equalBits(sign*0.25,moved.collide(axis,approach,sign),"collision "+axis);
                ++stats.collisionChecks;
            }
        }
    }

    private static DoubleList wrapped(Field member,DoubleList list) throws IllegalAccessException {
        if (list.getClass()!=OffsetDoubleList.class) throw new IllegalStateException("Native OffsetDoubleList class changed");
        return (DoubleList)member.get(list);
    }

    private static VoxelShape move(VoxelShape value,double[] offset) {
        return value.move(offset[0],offset[1],offset[2]);
    }

    private static void equalBits(double expected,double actual,String context) {
        if (Double.doubleToRawLongBits(expected)!=Double.doubleToRawLongBits(actual))
            throw new IllegalStateException("Move raw bits differ: "+context+" expected="+expected+" actual="+actual);
    }

    private static final class Stats {
        final Set<Integer> supportedParts=new HashSet<>();
        int eligiblePairs,supportedSharedPairs,supportedFreshPairs,unsupportedFreshPairs,arrayDelegatePairs;
        int chainAxes,publicFreshAxes,rawCoordinateChecks,emptyMoves,collisionChecks;
    }
}
