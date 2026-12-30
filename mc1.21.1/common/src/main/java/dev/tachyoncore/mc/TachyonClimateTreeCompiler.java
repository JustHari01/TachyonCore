package dev.tachyoncore.mc;

import dev.tachyoncore.engine.worldgen.TachyonFlatRTree;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.biome.Climate;

/**
 * Reflection-free-by-name (type-driven) compiler that flattens Mojang's immutable
 * {@link Climate.RTree} into a cache-line-contiguous BFS {@link TachyonFlatRTree}.
 *
 * <p>Uses field-type matching rather than obfuscated field names so it works identically across
 * Mojang, Intermediary (Fabric), and SRG (Forge) mappings on MC 1.20.1, 1.21.1, and 1.21.11+.
 */
public final class TachyonClimateTreeCompiler {
    private TachyonClimateTreeCompiler() {}

    public static TachyonFlatRTree compile(Climate.ParameterList<?> paramList) {
        if (paramList == null) {
            return null;
        }
        try {
            Object tree = extractRTree(paramList);
            if (tree == null) {
                return null;
            }
            Object root = extractRootNode(tree);
            if (root == null) {
                return null;
            }
            Class<?> nodeSuper = root.getClass().getSuperclass();
            if (nodeSuper == null || nodeSuper == Object.class) {
                return null;
            }
            Field paramSpaceField = findFieldOfType(nodeSuper, Climate.Parameter[].class);
            if (paramSpaceField == null) {
                return null;
            }

            // First pass: BFS enumerate all nodes so every SubTree's children occupy contiguous indices
            ArrayList<Object> bfsNodes = new ArrayList<>(256);
            ArrayList<Integer> bfsFirstChild = new ArrayList<>(256);
            ArrayList<Integer> bfsChildEnd = new ArrayList<>(256);
            ArrayList<Object> bfsLeafValue = new ArrayList<>(256);

            bfsNodes.add(root);
            bfsFirstChild.add(-1);
            bfsChildEnd.add(-1);
            bfsLeafValue.add(null);

            Field cachedChildrenField = null;
            Class<?> cachedSubTreeClass = null;
            Field cachedLeafValueField = null;
            Class<?> cachedLeafClass = null;

            for (int i = 0; i < bfsNodes.size(); i++) {
                Object cur = bfsNodes.get(i);
                Class<?> curCls = cur.getClass();

                Field childrenField = null;
                if (curCls == cachedSubTreeClass) {
                    childrenField = cachedChildrenField;
                } else if (curCls != cachedLeafClass) {
                    childrenField = findNodeArrayField(curCls, nodeSuper);
                    if (childrenField != null) {
                        cachedSubTreeClass = curCls;
                        cachedChildrenField = childrenField;
                    }
                }

                if (childrenField != null) {
                    Object childArr = childrenField.get(cur);
                    if (childArr == null) {
                        return null;
                    }
                    int len = Array.getLength(childArr);
                    int start = bfsNodes.size();
                    for (int k = 0; k < len; k++) {
                        Object ch = Array.get(childArr, k);
                        if (ch == null) {
                            return null;
                        }
                        bfsNodes.add(ch);
                        bfsFirstChild.add(-1);
                        bfsChildEnd.add(-1);
                        bfsLeafValue.add(null);
                    }
                    bfsFirstChild.set(i, start);
                    bfsChildEnd.set(i, start + len);
                } else {
                    Field leafField;
                    if (curCls == cachedLeafClass) {
                        leafField = cachedLeafValueField;
                    } else {
                        leafField = findSingleInstanceField(curCls);
                        if (leafField == null) {
                            return null;
                        }
                        cachedLeafClass = curCls;
                        cachedLeafValueField = leafField;
                    }
                    bfsLeafValue.set(i, leafField.get(cur));
                }
            }

            int n = bfsNodes.size();
            long[] bounds14 = new long[n * 14];
            int[] firstChild = new int[n];
            int[] childEnd = new int[n];
            Object[] leafValues = new Object[n];

            for (int i = 0; i < n; i++) {
                Climate.Parameter[] space = (Climate.Parameter[]) paramSpaceField.get(bfsNodes.get(i));
                if (space == null || space.length != 7) {
                    return null;
                }
                int off = i * 14;
                for (int d = 0; d < 7; d++) {
                    Climate.Parameter p = space[d];
                    bounds14[off + (d << 1)] = p.min();
                    bounds14[off + (d << 1) + 1] = p.max();
                }
                firstChild[i] = bfsFirstChild.get(i);
                childEnd[i] = bfsChildEnd.get(i);
                leafValues[i] = bfsLeafValue.get(i);
            }
            return new TachyonFlatRTree(n, bounds14, firstChild, childEnd, leafValues);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object extractRTree(Climate.ParameterList<?> paramList) throws IllegalAccessException {
        for (Field f : Climate.ParameterList.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (List.class.isAssignableFrom(f.getType())) {
                continue;
            }
            f.setAccessible(true);
            return f.get(paramList);
        }
        return null;
    }

    private static Object extractRootNode(Object tree) throws IllegalAccessException {
        for (Field f : tree.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (ThreadLocal.class.isAssignableFrom(f.getType())) {
                continue;
            }
            f.setAccessible(true);
            return f.get(tree);
        }
        return null;
    }

    private static Field findFieldOfType(Class<?> cls, Class<?> targetType) {
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == targetType) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static Field findNodeArrayField(Class<?> cls, Class<?> nodeSuper) {
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Class<?> t = f.getType();
            if (t.isArray() && nodeSuper.isAssignableFrom(t.getComponentType())) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private static Field findSingleInstanceField(Class<?> cls) {
        Field found = null;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                continue;
            }
            if (found != null) {
                return null;
            }
            found = f;
        }
        if (found != null) {
            found.setAccessible(true);
        }
        return found;
    }
}
