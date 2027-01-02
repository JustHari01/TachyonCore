#![allow(non_snake_case)]
#![cfg_attr(all(not(target_os = "windows"), not(test)), no_std)]

pub mod client_fps;

#[cfg(target_os = "windows")]
mod gpu_qos;

use core::ffi::c_void;
use core::ptr;
use core::sync::atomic::{AtomicI32, Ordering};

#[cfg(target_arch = "x86_64")]
use core::arch::x86_64::*;

#[cfg(all(not(target_os = "windows"), not(test)))]
#[panic_handler]
fn tachyon_panic(_info: &core::panic::PanicInfo) -> ! {
    // BL-22: Trap immediately with hardware illegal instruction rather than spinning at 100% CPU forever.
    #[cfg(target_arch = "x86_64")]
    unsafe {
        core::arch::asm!("ud2", options(noreturn, nomem, nostack));
    }
    #[cfg(target_arch = "aarch64")]
    unsafe {
        core::arch::asm!("brk #0x1", options(noreturn, nomem, nostack));
    }
    #[cfg(not(any(target_arch = "x86_64", target_arch = "aarch64")))]
    loop {
        core::hint::spin_loop();
    }
}

#[cfg(all(not(target_os = "windows"), not(test)))]
#[no_mangle]
pub extern "C" fn rust_eh_personality() {}

// ============================================================================
// Minimal Zero-Dependency JNI ABI Bindings (Verified against JDK 21 jni.h)
// ============================================================================
pub type JInt = i32;
pub type JLong = i64;
pub type JFloat = f32;
pub type JDouble = f64;
pub type JByte = i8;
pub type JBoolean = u8;
pub type JSize = i32;
pub type JObject = *mut c_void;
pub type JClass = JObject;
pub type JArray = JObject;
pub type JByteArray = JArray;
pub type JIntArray = JArray;
pub type JLongArray = JArray;
pub type JFloatArray = JArray;
pub type JDoubleArray = JArray;

const JNI_COMMIT_RELEASE: JInt = 0;
const JNI_ABORT: JInt = 2;

const SLOT_GET_ARRAY_LENGTH: usize = 171;
// BL-19 / BL-33: Exact JDK 21 JNINativeInterface_ vtable slots (203=Int, 205=Float, 213=SetFloat; NEVER 204=Long!).
#[cfg(target_os = "windows")]
const SLOT_GET_INT_ARRAY_REGION: usize = 203;
#[cfg(target_os = "windows")]
const SLOT_GET_FLOAT_ARRAY_REGION: usize = 205;
#[cfg(target_os = "windows")]
const SLOT_SET_FLOAT_ARRAY_REGION: usize = 213;
const SLOT_GET_PRIMITIVE_ARRAY_CRITICAL: usize = 222;
const SLOT_RELEASE_PRIMITIVE_ARRAY_CRITICAL: usize = 223;

pub type JNIEnv = *const *const *const c_void;

type FnGetArrayLength = unsafe extern "system" fn(JNIEnv, JArray) -> JSize;
#[cfg(target_os = "windows")]
type FnGetIntArrayRegion = unsafe extern "system" fn(JNIEnv, JIntArray, JSize, JSize, *mut JInt);
#[cfg(target_os = "windows")]
type FnGetFloatArrayRegion = unsafe extern "system" fn(JNIEnv, JFloatArray, JSize, JSize, *mut JFloat);
#[cfg(target_os = "windows")]
type FnSetFloatArrayRegion = unsafe extern "system" fn(JNIEnv, JFloatArray, JSize, JSize, *const JFloat);
type FnGetPrimitiveArrayCritical =
    unsafe extern "system" fn(JNIEnv, JArray, *mut JBoolean) -> *mut c_void;
type FnReleasePrimitiveArrayCritical =
    unsafe extern "system" fn(JNIEnv, JArray, *mut c_void, JInt);

#[inline(always)]
unsafe fn jni_get_array_length(env: JNIEnv, arr: JArray) -> JSize {
    if env.is_null() || arr.is_null() {
        return 0;
    }
    let vtable = *env;
    let f: FnGetArrayLength = core::mem::transmute(*vtable.add(SLOT_GET_ARRAY_LENGTH));
    f(env, arr)
}

#[cfg(target_os = "windows")]
#[inline(always)]
unsafe fn jni_get_int_array_region(
    env: JNIEnv,
    arr: JIntArray,
    start: JSize,
    len: JSize,
    buf: *mut JInt,
) {
    if env.is_null() || arr.is_null() || buf.is_null() || len <= 0 {
        return;
    }
    let vtable = *env;
    let f: FnGetIntArrayRegion = core::mem::transmute(*vtable.add(SLOT_GET_INT_ARRAY_REGION));
    f(env, arr, start, len, buf);
}

#[cfg(target_os = "windows")]
#[inline(always)]
unsafe fn jni_get_float_array_region(
    env: JNIEnv,
    arr: JFloatArray,
    start: JSize,
    len: JSize,
    buf: *mut JFloat,
) {
    if env.is_null() || arr.is_null() || buf.is_null() || len <= 0 {
        return;
    }
    let vtable = *env;
    let f: FnGetFloatArrayRegion = core::mem::transmute(*vtable.add(SLOT_GET_FLOAT_ARRAY_REGION));
    f(env, arr, start, len, buf);
}

#[cfg(target_os = "windows")]
#[inline(always)]
unsafe fn jni_set_float_array_region(
    env: JNIEnv,
    arr: JFloatArray,
    start: JSize,
    len: JSize,
    buf: *const JFloat,
) {
    if env.is_null() || arr.is_null() || buf.is_null() || len <= 0 {
        return;
    }
    let vtable = *env;
    let f: FnSetFloatArrayRegion = core::mem::transmute(*vtable.add(SLOT_SET_FLOAT_ARRAY_REGION));
    f(env, arr, start, len, buf);
}

#[inline(always)]
unsafe fn jni_get_critical(env: JNIEnv, arr: JArray) -> *mut c_void {
    if env.is_null() || arr.is_null() {
        return ptr::null_mut();
    }
    let vtable = *env;
    let f: FnGetPrimitiveArrayCritical =
        core::mem::transmute(*vtable.add(SLOT_GET_PRIMITIVE_ARRAY_CRITICAL));
    f(env, arr, ptr::null_mut())
}

#[inline(always)]
unsafe fn jni_release_critical(env: JNIEnv, arr: JArray, ptr_val: *mut c_void, mode: JInt) {
    if env.is_null() || arr.is_null() || ptr_val.is_null() {
        return;
    }
    let vtable = *env;
    let f: FnReleasePrimitiveArrayCritical =
        core::mem::transmute(*vtable.add(SLOT_RELEASE_PRIMITIVE_ARRAY_CRITICAL));
    f(env, arr, ptr_val, mode);
}

/// RAII Guard ensuring ReleasePrimitiveArrayCritical is ALWAYS invoked in LIFO order.
struct CriticalGuard<T> {
    env: JNIEnv,
    arr: JArray,
    ptr: *mut T,
    mode: JInt,
}

impl<T> CriticalGuard<T> {
    #[inline(always)]
    unsafe fn acquire(env: JNIEnv, arr: JArray, writable: bool) -> Option<Self> {
        let raw = jni_get_critical(env, arr);
        if raw.is_null() {
            return None;
        }
        Some(Self {
            env,
            arr,
            ptr: raw as *mut T,
            mode: if writable { JNI_COMMIT_RELEASE } else { JNI_ABORT },
        })
    }

    #[inline(always)]
    fn as_ptr(&self) -> *const T {
        self.ptr as *const T
    }

    #[inline(always)]
    fn as_mut_ptr(&mut self) -> *mut T {
        self.ptr
    }
}

impl<T> Drop for CriticalGuard<T> {
    #[inline(always)]
    fn drop(&mut self) {
        unsafe {
            jni_release_critical(self.env, self.arr, self.ptr as *mut c_void, self.mode);
        }
    }
}

// ============================================================================
// 1. CPU SIMD Capability Detection (Zero-Dependency CPUID + XGETBV)
// ============================================================================
pub const CAP_AVX2: i32 = 1 << 0;
pub const CAP_FMA: i32 = 1 << 1;
pub const CAP_BMI2: i32 = 1 << 2;
pub const CAP_SSE42: i32 = 1 << 3;
pub const CAP_POPCNT: i32 = 1 << 4;

static CACHED_SIMD_CAPS: AtomicI32 = AtomicI32::new(-1);

#[inline]
pub fn detect_simd_capabilities() -> i32 {
    let cached = CACHED_SIMD_CAPS.load(Ordering::Relaxed);
    if cached >= 0 {
        return cached;
    }
    let mut mask = 0i32;
    #[cfg(target_arch = "x86_64")]
    unsafe {
        let leaf0 = __cpuid(0);
        if leaf0.eax >= 1 {
            let leaf1 = __cpuid(1);
            if (leaf1.ecx & (1 << 20)) != 0 {
                mask |= CAP_SSE42;
            }
            if (leaf1.ecx & (1 << 23)) != 0 {
                mask |= CAP_POPCNT;
            }
            // BL-22: Require CPUID.01H:ECX.AVX[bit 28] AND OSXSAVE[bit 27] AND XCR0[2:1]==11b.
            let avx_cpu = (leaf1.ecx & (1 << 28)) != 0;
            let osxsave = (leaf1.ecx & (1 << 27)) != 0;
            let ymm_os_enabled = avx_cpu && osxsave && ((_xgetbv(0) & 0x6) == 0x6);
            if ymm_os_enabled && (leaf1.ecx & (1 << 12)) != 0 {
                mask |= CAP_FMA;
            }
            if leaf0.eax >= 7 {
                let leaf7 = __cpuid_count(7, 0);
                if ymm_os_enabled && (leaf7.ebx & (1 << 5)) != 0 {
                    mask |= CAP_AVX2;
                }
                if (leaf7.ebx & (1 << 8)) != 0 {
                    mask |= CAP_BMI2;
                }
            }
        }
    }
    CACHED_SIMD_CAPS.store(mask, Ordering::Relaxed);
    mask
}

#[inline(always)]
fn has_cap(cap: i32) -> bool {
    (detect_simd_capabilities() & cap) == cap
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeGetSimdCapabilities(
    _env: JNIEnv,
    _class: JClass,
) -> JInt {
    detect_simd_capabilities()
}

// ============================================================================
// 2. 64-bit 3D Morton Z-Order Curve Encoding (BMI2 _pdep_u64 + Scalar)
// ============================================================================
const MORTON_BIAS: i64 = 1 << 20;
const MORTON_MASK_21: u64 = (1u64 << 21) - 1;
const PDEP_MASK_X: u64 = 0x1249_2492_4924_9249;
const PDEP_MASK_Y: u64 = 0x2492_4924_9249_2492;
const PDEP_MASK_Z: u64 = 0x4924_9249_2492_4924;

#[inline(always)]
fn split_by_3_scalar(v: u64) -> u64 {
    let mut x = v & MORTON_MASK_21;
    x = (x | (x << 32)) & 0x001F_0000_0000_FFFF;
    x = (x | (x << 16)) & 0x001F_0000_FF00_00FF;
    x = (x | (x << 8)) & 0x100F_00F0_0F00_F00F;
    x = (x | (x << 4)) & 0x10C3_0C30_C30C_30C3;
    x = (x | (x << 2)) & 0x1249_2492_4924_9249;
    x
}

#[inline(always)]
pub fn morton3d_scalar(x: i32, y: i32, z: i32) -> i64 {
    let ux = ((x as i64 + MORTON_BIAS) as u64) & MORTON_MASK_21;
    let uy = ((y as i64 + MORTON_BIAS) as u64) & MORTON_MASK_21;
    let uz = ((z as i64 + MORTON_BIAS) as u64) & MORTON_MASK_21;
    (split_by_3_scalar(ux) | (split_by_3_scalar(uy) << 1) | (split_by_3_scalar(uz) << 2)) as i64
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "bmi2")]
unsafe fn batch_morton3d_bmi2(
    xs: *const i32,
    ys: *const i32,
    zs: *const i32,
    out: *mut i64,
    count: usize,
) {
    for i in 0..count {
        let ux = ((*xs.add(i) as i64 + MORTON_BIAS) as u64) & MORTON_MASK_21;
        let uy = ((*ys.add(i) as i64 + MORTON_BIAS) as u64) & MORTON_MASK_21;
        let uz = ((*zs.add(i) as i64 + MORTON_BIAS) as u64) & MORTON_MASK_21;
        let m = _pdep_u64(ux, PDEP_MASK_X)
            | _pdep_u64(uy, PDEP_MASK_Y)
            | _pdep_u64(uz, PDEP_MASK_Z);
        *out.add(i) = m as i64;
    }
}

unsafe fn batch_morton3d_dispatch(
    xs: *const i32,
    ys: *const i32,
    zs: *const i32,
    out: *mut i64,
    count: usize,
) {
    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_BMI2) {
            batch_morton3d_bmi2(xs, ys, zs, out, count);
            return;
        }
    }
    for i in 0..count {
        *out.add(i) = morton3d_scalar(*xs.add(i), *ys.add(i), *zs.add(i));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeBatchMorton3D(
    env: JNIEnv,
    _class: JClass,
    xs_arr: JIntArray,
    ys_arr: JIntArray,
    zs_arr: JIntArray,
    out_arr: JLongArray,
    count: JInt,
) {
    if count <= 0 {
        return;
    }
    // BL-33: Compare as signed JSize so negative lengths never wrap to usize::MAX.
    if jni_get_array_length(env, xs_arr) < count
        || jni_get_array_length(env, ys_arr) < count
        || jni_get_array_length(env, zs_arr) < count
        || jni_get_array_length(env, out_arr) < count
    {
        return;
    }
    let n = count as usize;
    let xs = match CriticalGuard::<i32>::acquire(env, xs_arr, false) {
        Some(g) => g,
        None => return,
    };
    let ys = match CriticalGuard::<i32>::acquire(env, ys_arr, false) {
        Some(g) => g,
        None => return,
    };
    let zs = match CriticalGuard::<i32>::acquire(env, zs_arr, false) {
        Some(g) => g,
        None => return,
    };
    let mut out = match CriticalGuard::<i64>::acquire(env, out_arr, true) {
        Some(g) => g,
        None => return,
    };
    batch_morton3d_dispatch(xs.as_ptr(), ys.as_ptr(), zs.as_ptr(), out.as_mut_ptr(), n);
}

// ============================================================================
// 3. AVX2 8-Wide SoA AABB Sweep-and-Prune Broadphase Collision Kernel
// ============================================================================
/// Input arrays are already sorted by ascending `min_x`.
/// Emits colliding index pairs `(orig_i, orig_j)` into `out_pairs[2*k], out_pairs[2*k+1]`.
const STACK_AABB_COUNT_CAP: usize = 4096;

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
unsafe fn batch_aabb_broadphase_avx2(
    min_x: *const f32,
    min_y: *const f32,
    min_z: *const f32,
    max_x: *const f32,
    max_y: *const f32,
    max_z: *const f32,
    orig_idx: *const i32,
    count: usize,
    max_pairs_per_entity: usize,
    out_pairs: *mut i32,
    max_total_pairs: usize,
) -> usize {
    let mut total_pairs = 0usize;
    let max_per = max_pairs_per_entity.min(u16::MAX as usize) as u16;
    let n = count.min(STACK_AABB_COUNT_CAP);
    let mut counts_uninit = core::mem::MaybeUninit::<[u16; STACK_AABB_COUNT_CAP]>::uninit();
    let counts_ptr = counts_uninit.as_mut_ptr() as *mut u16;
    for k in 0..n {
        ptr::write_volatile(counts_ptr.add(k), 0);
    }

    for i in 0..n {
        if total_pairs >= max_total_pairs {
            break;
        }
        if *counts_ptr.add(i) >= max_per {
            continue;
        }
        let ix0 = *min_x.add(i);
        let iy0 = *min_y.add(i);
        let iz0 = *min_z.add(i);
        let ix1 = *max_x.add(i);
        let iy1 = *max_y.add(i);
        let iz1 = *max_z.add(i);
        let id_i = *orig_idx.add(i);

        let v_ix1 = _mm256_set1_ps(ix1);
        let v_iy0 = _mm256_set1_ps(iy0);
        let v_iy1 = _mm256_set1_ps(iy1);
        let v_iz0 = _mm256_set1_ps(iz0);
        let v_iz1 = _mm256_set1_ps(iz1);

        let mut j = i + 1;
        while j + 8 <= n {
            if *min_x.add(j) > ix1 {
                break;
            }
            let j_min_x = _mm256_loadu_ps(min_x.add(j));
            let j_min_y = _mm256_loadu_ps(min_y.add(j));
            let j_max_y = _mm256_loadu_ps(max_y.add(j));
            let j_min_z = _mm256_loadu_ps(min_z.add(j));
            let j_max_z = _mm256_loadu_ps(max_z.add(j));

            let c_x = _mm256_cmp_ps(j_min_x, v_ix1, _CMP_LE_OQ);
            let c_y1 = _mm256_cmp_ps(j_min_y, v_iy1, _CMP_LE_OQ);
            let c_y2 = _mm256_cmp_ps(j_max_y, v_iy0, _CMP_GE_OQ);
            let c_z1 = _mm256_cmp_ps(j_min_z, v_iz1, _CMP_LE_OQ);
            let c_z2 = _mm256_cmp_ps(j_max_z, v_iz0, _CMP_GE_OQ);

            let combined = _mm256_and_ps(
                c_x,
                _mm256_and_ps(_mm256_and_ps(c_y1, c_y2), _mm256_and_ps(c_z1, c_z2)),
            );
            let mut mask = _mm256_movemask_ps(combined) as u32;
            while mask != 0 {
                let lane = mask.trailing_zeros() as usize;
                mask &= mask - 1;
                let jj = j + lane;
                if *max_x.add(jj) >= ix0
                    && *counts_ptr.add(i) < max_per
                    && *counts_ptr.add(jj) < max_per
                    && total_pairs < max_total_pairs
                {
                    *out_pairs.add(total_pairs * 2) = id_i;
                    *out_pairs.add(total_pairs * 2 + 1) = *orig_idx.add(jj);
                    total_pairs += 1;
                    *counts_ptr.add(i) += 1;
                    *counts_ptr.add(jj) += 1;
                }
            }
            if *counts_ptr.add(i) >= max_per || total_pairs >= max_total_pairs {
                break;
            }
            if *min_x.add(j + 7) > ix1 {
                j = n;
                break;
            }
            j += 8;
        }

        while j < n {
            if *min_x.add(j) > ix1 {
                break;
            }
            if *counts_ptr.add(i) >= max_per || total_pairs >= max_total_pairs {
                break;
            }
            if *max_x.add(j) >= ix0
                && *min_y.add(j) <= iy1
                && *max_y.add(j) >= iy0
                && *min_z.add(j) <= iz1
                && *max_z.add(j) >= iz0
                && *counts_ptr.add(j) < max_per
            {
                *out_pairs.add(total_pairs * 2) = id_i;
                *out_pairs.add(total_pairs * 2 + 1) = *orig_idx.add(j);
                total_pairs += 1;
                *counts_ptr.add(i) += 1;
                *counts_ptr.add(j) += 1;
            }
            j += 1;
        }
    }
    total_pairs
}

unsafe fn batch_aabb_broadphase_scalar(
    min_x: *const f32,
    min_y: *const f32,
    min_z: *const f32,
    max_x: *const f32,
    max_y: *const f32,
    max_z: *const f32,
    orig_idx: *const i32,
    count: usize,
    max_pairs_per_entity: usize,
    out_pairs: *mut i32,
    max_total_pairs: usize,
) -> usize {
    let mut total_pairs = 0usize;
    let max_per = max_pairs_per_entity.min(u16::MAX as usize) as u16;
    let n = count.min(STACK_AABB_COUNT_CAP);
    let mut counts_uninit = core::mem::MaybeUninit::<[u16; STACK_AABB_COUNT_CAP]>::uninit();
    let counts_ptr = counts_uninit.as_mut_ptr() as *mut u16;
    for k in 0..n {
        ptr::write_volatile(counts_ptr.add(k), 0);
    }

    for i in 0..n {
        if total_pairs >= max_total_pairs {
            break;
        }
        if *counts_ptr.add(i) >= max_per {
            continue;
        }
        let ix0 = *min_x.add(i);
        let iy0 = *min_y.add(i);
        let iz0 = *min_z.add(i);
        let ix1 = *max_x.add(i);
        let iy1 = *max_y.add(i);
        let iz1 = *max_z.add(i);
        let id_i = *orig_idx.add(i);

        for j in (i + 1)..n {
            if *min_x.add(j) > ix1 {
                break;
            }
            if *counts_ptr.add(i) >= max_per || total_pairs >= max_total_pairs {
                break;
            }
            if *max_x.add(j) >= ix0
                && *min_y.add(j) <= iy1
                && *max_y.add(j) >= iy0
                && *min_z.add(j) <= iz1
                && *max_z.add(j) >= iz0
                && *counts_ptr.add(j) < max_per
            {
                *out_pairs.add(total_pairs * 2) = id_i;
                *out_pairs.add(total_pairs * 2 + 1) = *orig_idx.add(j);
                total_pairs += 1;
                *counts_ptr.add(i) += 1;
                *counts_ptr.add(j) += 1;
            }
        }
    }
    total_pairs
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeBatchAabbBroadphase(
    env: JNIEnv,
    _class: JClass,
    min_x_arr: JFloatArray,
    min_y_arr: JFloatArray,
    min_z_arr: JFloatArray,
    max_x_arr: JFloatArray,
    max_y_arr: JFloatArray,
    max_z_arr: JFloatArray,
    orig_idx_arr: JIntArray,
    count: JInt,
    max_pairs_per_entity: JInt,
    out_pairs_arr: JIntArray,
    max_total_pairs: JInt,
) -> JInt {
    if count <= 1 || max_pairs_per_entity <= 0 || max_total_pairs <= 0 {
        return 0;
    }
    // BL-22 / BL-33: Never silently clamp mega-farms (> 4096 entities); return -1 to trigger Java fallback.
    if (count as usize) > STACK_AABB_COUNT_CAP {
        return -1;
    }
    let Some(req_out_len) = max_total_pairs.checked_mul(2) else {
        return -1;
    };
    if jni_get_array_length(env, min_x_arr) < count
        || jni_get_array_length(env, min_y_arr) < count
        || jni_get_array_length(env, min_z_arr) < count
        || jni_get_array_length(env, max_x_arr) < count
        || jni_get_array_length(env, max_y_arr) < count
        || jni_get_array_length(env, max_z_arr) < count
        || jni_get_array_length(env, orig_idx_arr) < count
        || jni_get_array_length(env, out_pairs_arr) < req_out_len
    {
        return 0;
    }
    let n = count as usize;
    let max_total = max_total_pairs as usize;

    let min_x = match CriticalGuard::<f32>::acquire(env, min_x_arr, false) { Some(g) => g, None => return 0 };
    let min_y = match CriticalGuard::<f32>::acquire(env, min_y_arr, false) { Some(g) => g, None => return 0 };
    let min_z = match CriticalGuard::<f32>::acquire(env, min_z_arr, false) { Some(g) => g, None => return 0 };
    let max_x = match CriticalGuard::<f32>::acquire(env, max_x_arr, false) { Some(g) => g, None => return 0 };
    let max_y = match CriticalGuard::<f32>::acquire(env, max_y_arr, false) { Some(g) => g, None => return 0 };
    let max_z = match CriticalGuard::<f32>::acquire(env, max_z_arr, false) { Some(g) => g, None => return 0 };
    let orig_idx = match CriticalGuard::<i32>::acquire(env, orig_idx_arr, false) { Some(g) => g, None => return 0 };
    let mut out_pairs = match CriticalGuard::<i32>::acquire(env, out_pairs_arr, true) { Some(g) => g, None => return 0 };

    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_AVX2) {
            return batch_aabb_broadphase_avx2(
                min_x.as_ptr(),
                min_y.as_ptr(),
                min_z.as_ptr(),
                max_x.as_ptr(),
                max_y.as_ptr(),
                max_z.as_ptr(),
                orig_idx.as_ptr(),
                n,
                max_pairs_per_entity as usize,
                out_pairs.as_mut_ptr(),
                max_total,
            ) as JInt;
        }
    }

    batch_aabb_broadphase_scalar(
        min_x.as_ptr(),
        min_y.as_ptr(),
        min_z.as_ptr(),
        max_x.as_ptr(),
        max_y.as_ptr(),
        max_z.as_ptr(),
        orig_idx.as_ptr(),
        n,
        max_pairs_per_entity as usize,
        out_pairs.as_mut_ptr(),
        max_total,
    ) as JInt
}

// ============================================================================
// 4. Mojang-Exact ImprovedNoise Batch Sampler (AVX2 + FMA f64x4 + Scalar)
// ============================================================================
/// Exact gradient table matching Mojang `net.minecraft.world.level.levelgen.synth.SimplexNoise.GRADIENT`.
#[inline(always)]
fn mojang_grad_dot(hash: i32, x: f64, y: f64, z: f64) -> f64 {
    match hash & 15 {
        0 => x + y,
        1 => -x + y,
        2 => x - y,
        3 => -x - y,
        4 => x + z,
        5 => -x + z,
        6 => x - z,
        7 => -x - z,
        8 => y + z,
        9 => -y + z,
        10 => y - z,
        11 => -y - z,
        12 => x + y,
        13 => -y + z,
        14 => -x + y,
        _ => -y - z,
    }
}

#[inline(always)]
fn floor_f64_to_i64(x: f64) -> i64 {
    let xi = x as i64;
    if x < (xi as f64) { xi.wrapping_sub(1) } else { xi }
}

#[inline(always)]
fn improved_noise_scalar(perm512: *const i32, xo: f64, yo: f64, zo: f64, x: f64, y: f64, z: f64) -> f64 {
    unsafe {
        let dx = x + xo;
        let dy = y + yo;
        let dz = z + zo;
        let ix = floor_f64_to_i64(dx);
        let iy = floor_f64_to_i64(dy);
        let iz = floor_f64_to_i64(dz);
        let fx = dx - (ix as f64);
        let fy = dy - (iy as f64);
        let fz = dz - (iz as f64);

        let px = (ix & 255) as usize;
        let py = (iy & 255) as usize;
        let pz = (iz & 255) as usize;

        // BL-20: Mask every perm512 load with & 255 (max index = 255 + 255 + 1 = 511 < 512).
        let a = (*perm512.add(px) & 255) as usize;
        let b = (*perm512.add(px + 1) & 255) as usize;
        let aa = (*perm512.add(a + py) & 255) as usize;
        let ab = (*perm512.add(a + py + 1) & 255) as usize;
        let ba = (*perm512.add(b + py) & 255) as usize;
        let bb = (*perm512.add(b + py + 1) & 255) as usize;

        let g000 = mojang_grad_dot(*perm512.add(aa + pz), fx, fy, fz);
        let g100 = mojang_grad_dot(*perm512.add(ba + pz), fx - 1.0, fy, fz);
        let g010 = mojang_grad_dot(*perm512.add(ab + pz), fx, fy - 1.0, fz);
        let g110 = mojang_grad_dot(*perm512.add(bb + pz), fx - 1.0, fy - 1.0, fz);
        let g001 = mojang_grad_dot(*perm512.add(aa + pz + 1), fx, fy, fz - 1.0);
        let g101 = mojang_grad_dot(*perm512.add(ba + pz + 1), fx - 1.0, fy, fz - 1.0);
        let g011 = mojang_grad_dot(*perm512.add(ab + pz + 1), fx, fy - 1.0, fz - 1.0);
        let g111 = mojang_grad_dot(*perm512.add(bb + pz + 1), fx - 1.0, fy - 1.0, fz - 1.0);

        let u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0);
        let v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0);
        let w = fz * fz * fz * (fz * (fz * 6.0 - 15.0) + 10.0);

        let x00 = g000 + u * (g100 - g000);
        let x10 = g010 + u * (g110 - g010);
        let x01 = g001 + u * (g101 - g001);
        let x11 = g011 + u * (g111 - g011);
        let y0 = x00 + v * (x10 - x00);
        let y1 = x01 + v * (x11 - x01);
        y0 + w * (y1 - y0)
    }
}

// BL-02 / BL-21 / BL-33: Unfused IEEE-754 AVX2 (NO FMA) guaranteeing exact 0-ULP bit parity with Mojang Java!
#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
unsafe fn batch_improved_noise_avx2(
    perm512: *const i32,
    xo: f64,
    yo: f64,
    zo: f64,
    xs: *const f64,
    ys: *const f64,
    zs: *const f64,
    out: *mut f64,
    count: usize,
) {
    let v_xo = _mm256_set1_pd(xo);
    let v_yo = _mm256_set1_pd(yo);
    let v_zo = _mm256_set1_pd(zo);
    let v_6 = _mm256_set1_pd(6.0);
    let v_15 = _mm256_set1_pd(15.0);
    let v_10 = _mm256_set1_pd(10.0);

    let mut i = 0usize;
    while i + 4 <= count {
        let dx = _mm256_add_pd(_mm256_loadu_pd(xs.add(i)), v_xo);
        let dy = _mm256_add_pd(_mm256_loadu_pd(ys.add(i)), v_yo);
        let dz = _mm256_add_pd(_mm256_loadu_pd(zs.add(i)), v_zo);

        let flx = _mm256_floor_pd(dx);
        let fly = _mm256_floor_pd(dy);
        let flz = _mm256_floor_pd(dz);

        let fx = _mm256_sub_pd(dx, flx);
        let fy = _mm256_sub_pd(dy, fly);
        let fz = _mm256_sub_pd(dz, flz);

        // Unfused Mojang quintic fade: ((t * t) * t) * (t * (t * 6.0 - 15.0) + 10.0)
        let u = _mm256_mul_pd(
            _mm256_mul_pd(_mm256_mul_pd(fx, fx), fx),
            _mm256_add_pd(_mm256_mul_pd(fx, _mm256_sub_pd(_mm256_mul_pd(fx, v_6), v_15)), v_10),
        );
        let v = _mm256_mul_pd(
            _mm256_mul_pd(_mm256_mul_pd(fy, fy), fy),
            _mm256_add_pd(_mm256_mul_pd(fy, _mm256_sub_pd(_mm256_mul_pd(fy, v_6), v_15)), v_10),
        );
        let w = _mm256_mul_pd(
            _mm256_mul_pd(_mm256_mul_pd(fz, fz), fz),
            _mm256_add_pd(_mm256_mul_pd(fz, _mm256_sub_pd(_mm256_mul_pd(fz, v_6), v_15)), v_10),
        );

        let mut ix_a = [0f64; 4];
        let mut iy_a = [0f64; 4];
        let mut iz_a = [0f64; 4];
        let mut fx_a = [0f64; 4];
        let mut fy_a = [0f64; 4];
        let mut fz_a = [0f64; 4];
        _mm256_storeu_pd(ix_a.as_mut_ptr(), flx);
        _mm256_storeu_pd(iy_a.as_mut_ptr(), fly);
        _mm256_storeu_pd(iz_a.as_mut_ptr(), flz);
        _mm256_storeu_pd(fx_a.as_mut_ptr(), fx);
        _mm256_storeu_pd(fy_a.as_mut_ptr(), fy);
        _mm256_storeu_pd(fz_a.as_mut_ptr(), fz);

        let mut g000 = [0f64; 4];
        let mut g100 = [0f64; 4];
        let mut g010 = [0f64; 4];
        let mut g110 = [0f64; 4];
        let mut g001 = [0f64; 4];
        let mut g101 = [0f64; 4];
        let mut g011 = [0f64; 4];
        let mut g111 = [0f64; 4];

        for lane in 0..4 {
            let px = ((ix_a[lane] as i64) & 255) as usize;
            let py = ((iy_a[lane] as i64) & 255) as usize;
            let pz = ((iz_a[lane] as i64) & 255) as usize;

            // BL-20: Mask every perm512 load with & 255.
            let a = (*perm512.add(px) & 255) as usize;
            let b = (*perm512.add(px + 1) & 255) as usize;
            let aa = (*perm512.add(a + py) & 255) as usize;
            let ab = (*perm512.add(a + py + 1) & 255) as usize;
            let ba = (*perm512.add(b + py) & 255) as usize;
            let bb = (*perm512.add(b + py + 1) & 255) as usize;

            let lx = fx_a[lane];
            let ly = fy_a[lane];
            let lz = fz_a[lane];
            let lx1 = lx - 1.0;
            let ly1 = ly - 1.0;
            let lz1 = lz - 1.0;

            g000[lane] = mojang_grad_dot(*perm512.add(aa + pz), lx, ly, lz);
            g100[lane] = mojang_grad_dot(*perm512.add(ba + pz), lx1, ly, lz);
            g010[lane] = mojang_grad_dot(*perm512.add(ab + pz), lx, ly1, lz);
            g110[lane] = mojang_grad_dot(*perm512.add(bb + pz), lx1, ly1, lz);
            g001[lane] = mojang_grad_dot(*perm512.add(aa + pz + 1), lx, ly, lz1);
            g101[lane] = mojang_grad_dot(*perm512.add(ba + pz + 1), lx1, ly, lz1);
            g011[lane] = mojang_grad_dot(*perm512.add(ab + pz + 1), lx, ly1, lz1);
            g111[lane] = mojang_grad_dot(*perm512.add(bb + pz + 1), lx1, ly1, lz1);
        }

        // Unfused 4-wide IEEE-754 trilinear lerp: start + delta * (end - start) (exact 0-ULP Mojang parity!)
        let vg000 = _mm256_loadu_pd(g000.as_ptr());
        let vg100 = _mm256_loadu_pd(g100.as_ptr());
        let vg010 = _mm256_loadu_pd(g010.as_ptr());
        let vg110 = _mm256_loadu_pd(g110.as_ptr());
        let vg001 = _mm256_loadu_pd(g001.as_ptr());
        let vg101 = _mm256_loadu_pd(g101.as_ptr());
        let vg011 = _mm256_loadu_pd(g011.as_ptr());
        let vg111 = _mm256_loadu_pd(g111.as_ptr());

        let x00 = _mm256_add_pd(vg000, _mm256_mul_pd(u, _mm256_sub_pd(vg100, vg000)));
        let x10 = _mm256_add_pd(vg010, _mm256_mul_pd(u, _mm256_sub_pd(vg110, vg010)));
        let x01 = _mm256_add_pd(vg001, _mm256_mul_pd(u, _mm256_sub_pd(vg101, vg001)));
        let x11 = _mm256_add_pd(vg011, _mm256_mul_pd(u, _mm256_sub_pd(vg111, vg011)));

        let y0 = _mm256_add_pd(x00, _mm256_mul_pd(v, _mm256_sub_pd(x10, x00)));
        let y1 = _mm256_add_pd(x01, _mm256_mul_pd(v, _mm256_sub_pd(x11, x01)));
        let res = _mm256_add_pd(y0, _mm256_mul_pd(w, _mm256_sub_pd(y1, y0)));

        _mm256_storeu_pd(out.add(i), res);
        i += 4;
    }

    while i < count {
        *out.add(i) = improved_noise_scalar(perm512, xo, yo, zo, *xs.add(i), *ys.add(i), *zs.add(i));
        i += 1;
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeBatchImprovedNoise(
    env: JNIEnv,
    _class: JClass,
    perm512_arr: JIntArray,
    xo: JDouble,
    yo: JDouble,
    zo: JDouble,
    xs_arr: JDoubleArray,
    ys_arr: JDoubleArray,
    zs_arr: JDoubleArray,
    out_arr: JDoubleArray,
    count: JInt,
) {
    if count <= 0 {
        return;
    }
    if jni_get_array_length(env, perm512_arr) < 512
        || jni_get_array_length(env, xs_arr) < count
        || jni_get_array_length(env, ys_arr) < count
        || jni_get_array_length(env, zs_arr) < count
        || jni_get_array_length(env, out_arr) < count
    {
        return;
    }
    let n = count as usize;

    let perm512 = match CriticalGuard::<i32>::acquire(env, perm512_arr, false) { Some(g) => g, None => return };
    let xs = match CriticalGuard::<f64>::acquire(env, xs_arr, false) { Some(g) => g, None => return };
    let ys = match CriticalGuard::<f64>::acquire(env, ys_arr, false) { Some(g) => g, None => return };
    let zs = match CriticalGuard::<f64>::acquire(env, zs_arr, false) { Some(g) => g, None => return };
    let mut out = match CriticalGuard::<f64>::acquire(env, out_arr, true) { Some(g) => g, None => return };

    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_AVX2) {
            batch_improved_noise_avx2(
                perm512.as_ptr(),
                xo,
                yo,
                zo,
                xs.as_ptr(),
                ys.as_ptr(),
                zs.as_ptr(),
                out.as_mut_ptr(),
                n,
            );
            return;
        }
    }

    for i in 0..n {
        *out.as_mut_ptr().add(i) = improved_noise_scalar(
            perm512.as_ptr(),
            xo,
            yo,
            zo,
            *xs.as_ptr().add(i),
            *ys.as_ptr().add(i),
            *zs.as_ptr().add(i),
        );
    }
}

// ============================================================================
// 5. Hardware SSE4.2 CRC32C + XXH3 Avalanche Fast 64-bit Fingerprint
// ============================================================================
#[inline(always)]
fn avalanche64(mut h: u64) -> u64 {
    h ^= h >> 33;
    h = h.wrapping_mul(0xFF51_AFD7_ED55_8CCD);
    h ^= h >> 33;
    h = h.wrapping_mul(0xC4CE_B9FE_1A85_EC53);
    h ^ (h >> 33)
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "sse4.2")]
unsafe fn fast_hash64_sse42(ptr_bytes: *const u8, len: usize, seed: u64) -> u64 {
    let mut h1 = seed ^ (len as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15);
    let mut h2 = seed.rotate_left(31) ^ 0xBF58_476D_1CE4_E5B9;
    let mut i = 0usize;

    while i + 16 <= len {
        let v1 = ptr::read_unaligned(ptr_bytes.add(i) as *const u64);
        let v2 = ptr::read_unaligned(ptr_bytes.add(i + 8) as *const u64);
        h1 = _mm_crc32_u64(h1, v1);
        h2 = _mm_crc32_u64(h2, v2);
        i += 16;
    }
    while i + 8 <= len {
        let v = ptr::read_unaligned(ptr_bytes.add(i) as *const u64);
        h1 = _mm_crc32_u64(h1, v);
        i += 8;
    }
    while i < len {
        h2 = _mm_crc32_u8(h2 as u32, *ptr_bytes.add(i)) as u64;
        i += 1;
    }
    avalanche64(h1 ^ h2.rotate_left(27))
}

unsafe fn fast_hash64_scalar(ptr_bytes: *const u8, len: usize, seed: u64) -> u64 {
    let mut h = seed ^ (len as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15);
    let mut i = 0usize;
    while i + 8 <= len {
        let v = ptr::read_unaligned(ptr_bytes.add(i) as *const u64);
        h ^= v.wrapping_mul(0xBF58_476D_1CE4_E5B9);
        h = h.rotate_left(29).wrapping_mul(0x94D0_49BB_1331_11EB);
        i += 8;
    }
    while i < len {
        h ^= (*ptr_bytes.add(i) as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15);
        h = h.rotate_left(13);
        i += 1;
    }
    avalanche64(h)
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeFastHash64(
    env: JNIEnv,
    _class: JClass,
    bytes_arr: JByteArray,
    offset: JInt,
    len: JInt,
    seed: JLong,
) -> JLong {
    if offset < 0 || len < 0 {
        return 0;
    }
    let total_len = jni_get_array_length(env, bytes_arr);
    if offset > total_len || len > total_len - offset {
        return 0;
    }
    let guard = match CriticalGuard::<u8>::acquire(env, bytes_arr, false) {
        Some(g) => g,
        None => return 0,
    };
    let slice_ptr = guard.as_ptr().add(offset as usize);
    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_SSE42) {
            return fast_hash64_sse42(slice_ptr, len as usize, seed as u64) as JLong;
        }
    }
    fast_hash64_scalar(slice_ptr, len as usize, seed as u64) as JLong
}

// ============================================================================
// 6. Win32 Thread Director EcoQoS + Dynamic OpenCL GPU Compute JNI Exports
// ============================================================================
#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeApplyThreadEcoQos(
    _env: JNIEnv,
    _class: JClass,
    eco_mode: JBoolean,
) -> JBoolean {
    #[cfg(target_os = "windows")]
    {
        if gpu_qos::set_current_thread_eco_qos(eco_mode != 0) { 1 } else { 0 }
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = eco_mode;
        0
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeIsGpuAvailable(
    _env: JNIEnv,
    _class: JClass,
) -> JBoolean {
    #[cfg(target_os = "windows")]
    {
        if gpu_qos::gpu_is_available() { 1 } else { 0 }
    }
    #[cfg(not(target_os = "windows"))]
    {
        0
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeGetGpuComputeUnits(
    _env: JNIEnv,
    _class: JClass,
) -> JInt {
    #[cfg(target_os = "windows")]
    {
        gpu_qos::gpu_compute_units()
    }
    #[cfg(not(target_os = "windows"))]
    {
        0
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeGetGpuVramMb(
    _env: JNIEnv,
    _class: JClass,
) -> JLong {
    #[cfg(target_os = "windows")]
    {
        gpu_qos::gpu_vram_mb()
    }
    #[cfg(not(target_os = "windows"))]
    {
        0
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeWriteGpuSummaryUtf8(
    env: JNIEnv,
    _class: JClass,
    out_bytes_arr: JByteArray,
) -> JInt {
    #[cfg(target_os = "windows")]
    let src: &[u8] = gpu_qos::gpu_device_summary().as_bytes();
    #[cfg(not(target_os = "windows"))]
    let src: &[u8] = b"Linux Headless CPU SIMD (AVX2/BMI2/SSE4.2)";

    let cap = jni_get_array_length(env, out_bytes_arr);
    if cap <= 0 {
        return 0;
    }
    let copy_len = src.len().min(cap as usize);
    let mut out_guard = match CriticalGuard::<u8>::acquire(env, out_bytes_arr, true) {
        Some(g) => g,
        None => return 0,
    };
    let dst_ptr = out_guard.as_mut_ptr();
    let src_ptr = src.as_ptr();
    for i in 0..copy_len {
        ptr::write_volatile(dst_ptr.add(i), *src_ptr.add(i));
    }
    copy_len as JInt
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeGpuBatchPerlinF32(
    env: JNIEnv,
    _class: JClass,
    perm512_arr: JIntArray,
    xo: JFloat,
    yo: JFloat,
    zo: JFloat,
    xs_arr: JFloatArray,
    ys_arr: JFloatArray,
    zs_arr: JFloatArray,
    out_arr: JFloatArray,
    count: JInt,
) -> JBoolean {
    #[cfg(not(target_os = "windows"))]
    {
        let _ = (env, perm512_arr, xo, yo, zo, xs_arr, ys_arr, zs_arr, out_arr, count);
        return 0;
    }
    #[cfg(target_os = "windows")]
    {
        // BL-19 / BL-33: NEVER hold GetPrimitiveArrayCritical across blocking/OpenCL calls!
        // Copy strictly [0..count) via Get*ArrayRegion (203/205) into owned staging Vecs,
        // and write back strictly [0..count) via SetFloatArrayRegion (213) ONLY on GPU success.
        const MAX_GPU_BATCH: JInt = 4_194_304;
        if count <= 0 || count > MAX_GPU_BATCH {
            return 0;
        }
        if jni_get_array_length(env, perm512_arr) < 512
            || jni_get_array_length(env, xs_arr) < count
            || jni_get_array_length(env, ys_arr) < count
            || jni_get_array_length(env, zs_arr) < count
            || jni_get_array_length(env, out_arr) < count
        {
            return 0;
        }
        let n = count as usize;
        let mut perm_buf = [0i32; 512];
        let mut xs_buf = vec![0.0f32; n];
        let mut ys_buf = vec![0.0f32; n];
        let mut zs_buf = vec![0.0f32; n];
        let mut out_buf = vec![0.0f32; n];

        jni_get_int_array_region(env, perm512_arr, 0, 512, perm_buf.as_mut_ptr());
        jni_get_float_array_region(env, xs_arr, 0, count, xs_buf.as_mut_ptr());
        jni_get_float_array_region(env, ys_arr, 0, count, ys_buf.as_mut_ptr());
        jni_get_float_array_region(env, zs_arr, 0, count, zs_buf.as_mut_ptr());

        let ok = gpu_qos::gpu_batch_perlin_f32(
            perm_buf.as_ptr(), xo, yo, zo,
            xs_buf.as_ptr(), ys_buf.as_ptr(), zs_buf.as_ptr(),
            out_buf.as_mut_ptr(), n,
        );
        if ok {
            jni_set_float_array_region(env, out_arr, 0, count, out_buf.as_ptr());
            1
        } else {
            0
        }
    }
}

// ============================================================================
// 7. Client FPS SIMD Culling JNI Exports + Raw C-ABI Exports (Java 25 Panama)
// ============================================================================
#[inline(always)]
unsafe fn dispatch_frustum_cull(
    planes24: *const f32,
    min_x: *const f32,
    min_y: *const f32,
    min_z: *const f32,
    max_x: *const f32,
    max_y: *const f32,
    max_z: *const f32,
    out_vis: *mut u8,
    count: usize,
) -> usize {
    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_AVX2) {
            return client_fps::batch_frustum_cull_avx2(
                planes24, min_x, min_y, min_z, max_x, max_y, max_z, out_vis, count,
            );
        }
    }
    client_fps::batch_frustum_cull_scalar(
        planes24, min_x, min_y, min_z, max_x, max_y, max_z, out_vis, count,
    )
}

#[inline(always)]
unsafe fn dispatch_particle_cull(
    planes24: *const f32,
    cam_x: f32,
    cam_y: f32,
    cam_z: f32,
    px: *const f32,
    py: *const f32,
    pz: *const f32,
    radius: *const f32,
    min_tan_sq: f32,
    max_dist_sq: f32,
    out_vis: *mut u8,
    count: usize,
) -> usize {
    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_AVX2) {
            return client_fps::batch_particle_cull_avx2(
                planes24, cam_x, cam_y, cam_z, px, py, pz, radius, min_tan_sq, max_dist_sq, out_vis, count,
            );
        }
    }
    client_fps::batch_particle_cull_scalar(
        planes24, cam_x, cam_y, cam_z, px, py, pz, radius, min_tan_sq, max_dist_sq, out_vis, count,
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeBatchFrustumCull(
    env: JNIEnv,
    _class: JClass,
    planes_arr: JFloatArray,
    min_x_arr: JFloatArray,
    min_y_arr: JFloatArray,
    min_z_arr: JFloatArray,
    max_x_arr: JFloatArray,
    max_y_arr: JFloatArray,
    max_z_arr: JFloatArray,
    out_vis_arr: JByteArray,
    count: JInt,
) -> JInt {
    if count <= 0 {
        return 0;
    }
    if jni_get_array_length(env, planes_arr) < 24
        || jni_get_array_length(env, min_x_arr) < count
        || jni_get_array_length(env, min_y_arr) < count
        || jni_get_array_length(env, min_z_arr) < count
        || jni_get_array_length(env, max_x_arr) < count
        || jni_get_array_length(env, max_y_arr) < count
        || jni_get_array_length(env, max_z_arr) < count
        || jni_get_array_length(env, out_vis_arr) < count
    {
        return 0;
    }
    let planes = match CriticalGuard::<f32>::acquire(env, planes_arr, false) { Some(g) => g, None => return 0 };
    let min_x = match CriticalGuard::<f32>::acquire(env, min_x_arr, false) { Some(g) => g, None => return 0 };
    let min_y = match CriticalGuard::<f32>::acquire(env, min_y_arr, false) { Some(g) => g, None => return 0 };
    let min_z = match CriticalGuard::<f32>::acquire(env, min_z_arr, false) { Some(g) => g, None => return 0 };
    let max_x = match CriticalGuard::<f32>::acquire(env, max_x_arr, false) { Some(g) => g, None => return 0 };
    let max_y = match CriticalGuard::<f32>::acquire(env, max_y_arr, false) { Some(g) => g, None => return 0 };
    let max_z = match CriticalGuard::<f32>::acquire(env, max_z_arr, false) { Some(g) => g, None => return 0 };
    let mut out_vis = match CriticalGuard::<u8>::acquire(env, out_vis_arr, true) { Some(g) => g, None => return 0 };

    dispatch_frustum_cull(
        planes.as_ptr(),
        min_x.as_ptr(),
        min_y.as_ptr(),
        min_z.as_ptr(),
        max_x.as_ptr(),
        max_y.as_ptr(),
        max_z.as_ptr(),
        out_vis.as_mut_ptr(),
        count as usize,
    ) as JInt
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeBatchVoxelOcclusionDda(
    env: JNIEnv,
    _class: JClass,
    cam_x: JFloat,
    cam_y: JFloat,
    cam_z: JFloat,
    sec_keys_arr: JLongArray,
    sec_bits_arr: JLongArray,
    table_mask: JInt,
    min_x_arr: JFloatArray,
    min_y_arr: JFloatArray,
    min_z_arr: JFloatArray,
    max_x_arr: JFloatArray,
    max_y_arr: JFloatArray,
    max_z_arr: JFloatArray,
    out_vis_arr: JByteArray,
    count: JInt,
    max_steps: JInt,
) -> JInt {
    if count <= 0 || table_mask < 0 {
        return 0;
    }
    let table_cap = (table_mask as usize).saturating_add(1);
    let req_bits = match table_cap.checked_mul(64) {
        Some(v) if v <= i32::MAX as usize => v as JInt,
        _ => return 0,
    };
    if jni_get_array_length(env, sec_keys_arr) < table_cap as JInt
        || jni_get_array_length(env, sec_bits_arr) < req_bits
        || jni_get_array_length(env, min_x_arr) < count
        || jni_get_array_length(env, min_y_arr) < count
        || jni_get_array_length(env, min_z_arr) < count
        || jni_get_array_length(env, max_x_arr) < count
        || jni_get_array_length(env, max_y_arr) < count
        || jni_get_array_length(env, max_z_arr) < count
        || jni_get_array_length(env, out_vis_arr) < count
    {
        return 0;
    }
    let sec_keys = match CriticalGuard::<i64>::acquire(env, sec_keys_arr, false) { Some(g) => g, None => return 0 };
    let sec_bits = match CriticalGuard::<u64>::acquire(env, sec_bits_arr, false) { Some(g) => g, None => return 0 };
    let min_x = match CriticalGuard::<f32>::acquire(env, min_x_arr, false) { Some(g) => g, None => return 0 };
    let min_y = match CriticalGuard::<f32>::acquire(env, min_y_arr, false) { Some(g) => g, None => return 0 };
    let min_z = match CriticalGuard::<f32>::acquire(env, min_z_arr, false) { Some(g) => g, None => return 0 };
    let max_x = match CriticalGuard::<f32>::acquire(env, max_x_arr, false) { Some(g) => g, None => return 0 };
    let max_y = match CriticalGuard::<f32>::acquire(env, max_y_arr, false) { Some(g) => g, None => return 0 };
    let max_z = match CriticalGuard::<f32>::acquire(env, max_z_arr, false) { Some(g) => g, None => return 0 };
    let mut out_vis = match CriticalGuard::<u8>::acquire(env, out_vis_arr, true) { Some(g) => g, None => return 0 };

    client_fps::batch_voxel_occlusion_dda(
        cam_x,
        cam_y,
        cam_z,
        sec_keys.as_ptr(),
        sec_bits.as_ptr(),
        table_mask as usize,
        min_x.as_ptr(),
        min_y.as_ptr(),
        min_z.as_ptr(),
        max_x.as_ptr(),
        max_y.as_ptr(),
        max_z.as_ptr(),
        out_vis.as_mut_ptr(),
        count as usize,
        if max_steps > 0 { max_steps as usize } else { 96 },
    ) as JInt
}

#[no_mangle]
pub unsafe extern "system" fn Java_dev_tachyoncore_engine_nativeaccel_NativeBridge_nativeBatchParticleCull(
    env: JNIEnv,
    _class: JClass,
    planes_arr: JFloatArray,
    cam_x: JFloat,
    cam_y: JFloat,
    cam_z: JFloat,
    px_arr: JFloatArray,
    py_arr: JFloatArray,
    pz_arr: JFloatArray,
    radius_arr: JFloatArray,
    min_tan_sq: JFloat,
    max_dist_sq: JFloat,
    out_vis_arr: JByteArray,
    count: JInt,
) -> JInt {
    if count <= 0 {
        return 0;
    }
    if jni_get_array_length(env, planes_arr) < 24
        || jni_get_array_length(env, px_arr) < count
        || jni_get_array_length(env, py_arr) < count
        || jni_get_array_length(env, pz_arr) < count
        || jni_get_array_length(env, radius_arr) < count
        || jni_get_array_length(env, out_vis_arr) < count
    {
        return 0;
    }
    let planes = match CriticalGuard::<f32>::acquire(env, planes_arr, false) { Some(g) => g, None => return 0 };
    let px = match CriticalGuard::<f32>::acquire(env, px_arr, false) { Some(g) => g, None => return 0 };
    let py = match CriticalGuard::<f32>::acquire(env, py_arr, false) { Some(g) => g, None => return 0 };
    let pz = match CriticalGuard::<f32>::acquire(env, pz_arr, false) { Some(g) => g, None => return 0 };
    let radius = match CriticalGuard::<f32>::acquire(env, radius_arr, false) { Some(g) => g, None => return 0 };
    let mut out_vis = match CriticalGuard::<u8>::acquire(env, out_vis_arr, true) { Some(g) => g, None => return 0 };

    dispatch_particle_cull(
        planes.as_ptr(),
        cam_x,
        cam_y,
        cam_z,
        px.as_ptr(),
        py.as_ptr(),
        pz.as_ptr(),
        radius.as_ptr(),
        min_tan_sq,
        max_dist_sq,
        out_vis.as_mut_ptr(),
        count as usize,
    ) as JInt
}

// ============================================================================
// Raw C-ABI Exports for Java 25 Project Panama Linker.Option.critical(true)
// ============================================================================
#[no_mangle]
pub unsafe extern "C" fn tachyon_c_get_simd_caps() -> i32 {
    detect_simd_capabilities()
}

#[no_mangle]
pub unsafe extern "C" fn tachyon_c_batch_morton3d(
    xs: *const i32,
    ys: *const i32,
    zs: *const i32,
    out: *mut i64,
    count: i32,
) {
    if count <= 0 || xs.is_null() || ys.is_null() || zs.is_null() || out.is_null() {
        return;
    }
    batch_morton3d_dispatch(xs, ys, zs, out, count as usize);
}

#[no_mangle]
pub unsafe extern "C" fn tachyon_c_batch_aabb_broadphase(
    min_x: *const f32,
    min_y: *const f32,
    min_z: *const f32,
    max_x: *const f32,
    max_y: *const f32,
    max_z: *const f32,
    orig_idx: *const i32,
    count: i32,
    max_per: i32,
    out_pairs: *mut i32,
    max_total: i32,
) -> i32 {
    if count <= 1 || max_per <= 0 || max_total <= 0 {
        return 0;
    }
    if (count as usize) > STACK_AABB_COUNT_CAP {
        return -1;
    }
    if min_x.is_null() || min_y.is_null() || min_z.is_null()
        || max_x.is_null() || max_y.is_null() || max_z.is_null()
        || orig_idx.is_null() || out_pairs.is_null()
    {
        return 0;
    }
    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_AVX2) {
            return batch_aabb_broadphase_avx2(
                min_x, min_y, min_z, max_x, max_y, max_z, orig_idx,
                count as usize, max_per as usize, out_pairs, max_total as usize,
            ) as i32;
        }
    }
    batch_aabb_broadphase_scalar(
        min_x, min_y, min_z, max_x, max_y, max_z, orig_idx,
        count as usize, max_per as usize, out_pairs, max_total as usize,
    ) as i32
}

#[no_mangle]
pub unsafe extern "C" fn tachyon_c_batch_improved_noise(
    perm512: *const i32,
    xo: f64,
    yo: f64,
    zo: f64,
    xs: *const f64,
    ys: *const f64,
    zs: *const f64,
    out: *mut f64,
    count: i32,
) {
    if count <= 0 || perm512.is_null() || xs.is_null() || ys.is_null() || zs.is_null() || out.is_null() {
        return;
    }
    let n = count as usize;
    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_AVX2) {
            batch_improved_noise_avx2(perm512, xo, yo, zo, xs, ys, zs, out, n);
            return;
        }
    }
    for i in 0..n {
        *out.add(i) = improved_noise_scalar(perm512, xo, yo, zo, *xs.add(i), *ys.add(i), *zs.add(i));
    }
}

#[no_mangle]
pub unsafe extern "C" fn tachyon_c_fast_hash64(
    bytes: *const u8,
    offset: i32,
    len: i32,
    seed: i64,
) -> i64 {
    if bytes.is_null() || offset < 0 || len < 0 {
        return 0;
    }
    let slice_ptr = bytes.add(offset as usize);
    #[cfg(target_arch = "x86_64")]
    {
        if has_cap(CAP_SSE42) {
            return fast_hash64_sse42(slice_ptr, len as usize, seed as u64) as i64;
        }
    }
    fast_hash64_scalar(slice_ptr, len as usize, seed as u64) as i64
}

#[no_mangle]
pub unsafe extern "C" fn tachyon_c_batch_frustum_cull(
    planes24: *const f32,
    min_x: *const f32,
    min_y: *const f32,
    min_z: *const f32,
    max_x: *const f32,
    max_y: *const f32,
    max_z: *const f32,
    out_vis: *mut u8,
    count: i32,
) -> i32 {
    if count <= 0 || planes24.is_null() || min_x.is_null() || min_y.is_null() || min_z.is_null()
        || max_x.is_null() || max_y.is_null() || max_z.is_null() || out_vis.is_null()
    {
        return 0;
    }
    dispatch_frustum_cull(planes24, min_x, min_y, min_z, max_x, max_y, max_z, out_vis, count as usize) as i32
}

#[no_mangle]
pub unsafe extern "C" fn tachyon_c_batch_voxel_dda(
    cam_x: f32,
    cam_y: f32,
    cam_z: f32,
    sec_keys: *const i64,
    sec_bits: *const u64,
    table_mask: i32,
    min_x: *const f32,
    min_y: *const f32,
    min_z: *const f32,
    max_x: *const f32,
    max_y: *const f32,
    max_z: *const f32,
    out_vis: *mut u8,
    count: i32,
    max_steps: i32,
) -> i32 {
    if count <= 0 || table_mask < 0 || min_x.is_null() || min_y.is_null() || min_z.is_null()
        || max_x.is_null() || max_y.is_null() || max_z.is_null() || out_vis.is_null()
    {
        return 0;
    }
    client_fps::batch_voxel_occlusion_dda(
        cam_x,
        cam_y,
        cam_z,
        sec_keys,
        sec_bits,
        table_mask as usize,
        min_x,
        min_y,
        min_z,
        max_x,
        max_y,
        max_z,
        out_vis,
        count as usize,
        if max_steps > 0 { max_steps as usize } else { 96 },
    ) as i32
}

#[no_mangle]
pub unsafe extern "C" fn tachyon_c_batch_particle_cull(
    planes24: *const f32,
    cam_x: f32,
    cam_y: f32,
    cam_z: f32,
    px: *const f32,
    py: *const f32,
    pz: *const f32,
    radius: *const f32,
    min_tan_sq: f32,
    max_dist_sq: f32,
    out_vis: *mut u8,
    count: i32,
) -> i32 {
    if count <= 0 || planes24.is_null() || px.is_null() || py.is_null() || pz.is_null()
        || radius.is_null() || out_vis.is_null()
    {
        return 0;
    }
    dispatch_particle_cull(
        planes24, cam_x, cam_y, cam_z, px, py, pz, radius, min_tan_sq, max_dist_sq, out_vis, count as usize,
    ) as i32
}

// ============================================================================
// Unit Tests: Verify Exact Hardware SIMD vs Scalar Mathematical Parity
// ============================================================================
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_simd_capabilities_detected() {
        let caps = detect_simd_capabilities();
        println!("Detected SIMD capabilities mask: 0x{:X}", caps);
        #[cfg(target_arch = "x86_64")]
        assert!(caps > 0, "Expected at least SSE4.2/AVX2 on host x86_64 CPU");
    }

    #[test]
    fn test_morton3d_bmi2_vs_scalar_parity() {
        let n = 1024usize;
        let mut xs = Vec::with_capacity(n);
        let mut ys = Vec::with_capacity(n);
        let mut zs = Vec::with_capacity(n);
        for i in 0..n {
            xs.push((i as i32 * 37) - 10_000);
            ys.push(((i as i32 * 13) % 384) - 64);
            zs.push((i as i32 * -53) + 20_000);
        }
        let mut out_simd = vec![0i64; n];
        unsafe {
            batch_morton3d_dispatch(xs.as_ptr(), ys.as_ptr(), zs.as_ptr(), out_simd.as_mut_ptr(), n);
        }
        for i in 0..n {
            let expected = morton3d_scalar(xs[i], ys[i], zs[i]);
            assert_eq!(out_simd[i], expected, "Morton mismatch at index {}", i);
        }
    }

    #[test]
    fn test_aabb_avx2_vs_scalar_parity() {
        let n = 257usize;
        let mut min_x = Vec::with_capacity(n);
        let mut min_y = Vec::with_capacity(n);
        let mut min_z = Vec::with_capacity(n);
        let mut max_x = Vec::with_capacity(n);
        let mut max_y = Vec::with_capacity(n);
        let mut max_z = Vec::with_capacity(n);
        let mut orig = Vec::with_capacity(n);

        for i in 0..n {
            let x = (i as f32) * 0.25;
            let y = ((i % 7) as f32) * 0.4;
            let z = ((i % 5) as f32) * 0.4;
            min_x.push(x);
            min_y.push(y);
            min_z.push(z);
            max_x.push(x + 0.8);
            max_y.push(y + 1.8);
            max_z.push(z + 0.8);
            orig.push(i as i32);
        }
        let mut pairs_avx = vec![0i32; 8192];
        let mut pairs_ref = vec![0i32; 8192];

        let count_ref = unsafe {
            batch_aabb_broadphase_scalar(
                min_x.as_ptr(), min_y.as_ptr(), min_z.as_ptr(),
                max_x.as_ptr(), max_y.as_ptr(), max_z.as_ptr(),
                orig.as_ptr(), n, 24, pairs_ref.as_mut_ptr(), 4096,
            )
        };
        #[cfg(target_arch = "x86_64")]
        let count_avx = if std::is_x86_feature_detected!("avx2") {
            unsafe {
                batch_aabb_broadphase_avx2(
                    min_x.as_ptr(), min_y.as_ptr(), min_z.as_ptr(),
                    max_x.as_ptr(), max_y.as_ptr(), max_z.as_ptr(),
                    orig.as_ptr(), n, 24, pairs_avx.as_mut_ptr(), 4096,
                )
            }
        } else {
            count_ref
        };
        assert_eq!(count_avx, count_ref, "AABB collision pair count mismatch");
        assert_eq!(&pairs_avx[..count_avx * 2], &pairs_ref[..count_ref * 2]);
        assert!(count_ref > 100);
    }

    #[test]
    fn test_improved_noise_avx2_zero_ulp_vs_scalar_and_adversarial_perm() {
        let mut perm512 = [0i32; 512];
        for i in 0..256 {
            let v = ((i * 197 + 13) & 255) as i32;
            perm512[i] = v;
            perm512[i + 256] = v;
        }
        let n = 515usize;
        let mut xs = Vec::with_capacity(n);
        let mut ys = Vec::with_capacity(n);
        let mut zs = Vec::with_capacity(n);
        for i in 0..n {
            xs.push((i as f64) * 0.137 - 42.5);
            ys.push((i as f64) * 0.071 + 12.25);
            zs.push((i as f64) * -0.193 + 8.75);
        }
        // Duplicate coordinate at lane 3 (AVX2) and index 514 (scalar tail) to prove 0-ULP lane parity (BL-21).
        xs[514] = xs[3];
        ys[514] = ys[3];
        zs[514] = zs[3];

        let mut out_simd = vec![0.0f64; n];
        #[cfg(target_arch = "x86_64")]
        if std::is_x86_feature_detected!("avx2") {
            unsafe {
                batch_improved_noise_avx2(
                    perm512.as_ptr(),
                    17.25, -3.5, 91.125,
                    xs.as_ptr(), ys.as_ptr(), zs.as_ptr(),
                    out_simd.as_mut_ptr(), n,
                );
            }
            for i in 0..n {
                let ref_val = improved_noise_scalar(
                    perm512.as_ptr(), 17.25, -3.5, 91.125, xs[i], ys[i], zs[i],
                );
                assert_eq!(
                    out_simd[i].to_bits(),
                    ref_val.to_bits(),
                    "BL-21 0-ULP violation at index {}: simd={} ref={}",
                    i, out_simd[i], ref_val
                );
            }
            assert_eq!(out_simd[3].to_bits(), out_simd[514].to_bits(), "AVX2 lane 3 != scalar tail 514");

            // BL-20: Adversarial negative/huge perm512 values must NEVER OOB or crash and must match 0-ULP.
            let mut bad_perm = [0i32; 512];
            for i in 0..512 {
                bad_perm[i] = match i & 3 {
                    0 => -1,
                    1 => i32::MIN,
                    2 => i32::MAX,
                    _ => 999_999,
                };
            }
            let mut bad_out = vec![0.0f64; 17];
            unsafe {
                batch_improved_noise_avx2(
                    bad_perm.as_ptr(),
                    1.25, -2.5, 3.75,
                    xs.as_ptr(), ys.as_ptr(), zs.as_ptr(),
                    bad_out.as_mut_ptr(), 17,
                );
            }
            for i in 0..17 {
                let ref_val = improved_noise_scalar(bad_perm.as_ptr(), 1.25, -2.5, 3.75, xs[i], ys[i], zs[i]);
                assert_eq!(bad_out[i].to_bits(), ref_val.to_bits(), "BL-20 adversarial perm mismatch at {}", i);
            }
        }
    }

    #[test]
    fn test_fast_hash64_determinism() {
        let data1 = b"TachyonCore Minecraft Chunk Section Payload v1.0.0!";
        let data2 = b"TachyonCore Minecraft Chunk Section Payload v1.0.1!";
        unsafe {
            let h1a_s = fast_hash64_scalar(data1.as_ptr(), data1.len(), 0x12345678);
            let h1b_s = fast_hash64_scalar(data1.as_ptr(), data1.len(), 0x12345678);
            let h2_s = fast_hash64_scalar(data2.as_ptr(), data2.len(), 0x12345678);
            assert_eq!(h1a_s, h1b_s);
            assert_ne!(h1a_s, h2_s);
            #[cfg(target_arch = "x86_64")]
            if std::is_x86_feature_detected!("sse4.2") {
                let h1a = fast_hash64_sse42(data1.as_ptr(), data1.len(), 0x12345678);
                let h1b = fast_hash64_sse42(data1.as_ptr(), data1.len(), 0x12345678);
                let h2 = fast_hash64_sse42(data2.as_ptr(), data2.len(), 0x12345678);
                assert_eq!(h1a, h1b);
                assert_ne!(h1a, h2);
            }
        }
    }

    #[test]
    fn test_win32_thread_eco_qos_toggle() {
        #[cfg(target_os = "windows")]
        {
            assert!(gpu_qos::set_current_thread_eco_qos(true), "EcoQoS enable should succeed");
            assert!(gpu_qos::set_current_thread_eco_qos(false), "HighQoS restore should succeed");
        }
    }

    #[test]
    fn test_opencl_gpu_perlin3d_parity_on_host_gpu() {
        println!("GPU probe summary: {}", gpu_qos::gpu_device_summary());
        if !gpu_qos::gpu_is_available() {
            return;
        }
        let mut perm512 = [0i32; 512];
        for i in 0..256 {
            let v = ((i * 197 + 13) & 255) as i32;
            perm512[i] = v;
            perm512[i + 256] = v;
        }
        let n = 16_384usize;
        let mut xs = vec![0.0f32; n];
        let mut ys = vec![0.0f32; n];
        let mut zs = vec![0.0f32; n];
        let mut gpu_out = vec![0.0f32; n];
        for i in 0..n {
            xs[i] = (i as f32) * 0.0625 - 12.5;
            ys[i] = ((i % 64) as f32) * 0.125 + 3.25;
            zs[i] = -((i / 64) as f32) * 0.0625 + 9.75;
        }
        let ok = unsafe {
            gpu_qos::gpu_batch_perlin_f32(
                perm512.as_ptr(), 4.5, -2.25, 11.125,
                xs.as_ptr(), ys.as_ptr(), zs.as_ptr(),
                gpu_out.as_mut_ptr(), n,
            )
        };
        assert!(ok, "OpenCL GPU kernel dispatch must succeed");
        for i in (0..n).step_by(61) {
            let cpu_ref = improved_noise_scalar(
                perm512.as_ptr(), 4.5, -2.25, 11.125,
                xs[i] as f64, ys[i] as f64, zs[i] as f64,
            ) as f32;
            let diff = (gpu_out[i] - cpu_ref).abs();
            assert!(diff < 2e-4, "GPU vs CPU Perlin mismatch at {}: gpu={} cpu={}", i, gpu_out[i], cpu_ref);
        }
    }

    #[test]
    fn test_client_frustum_and_particle_avx2_vs_scalar_parity() {
        // Simple axis-aligned frustum box: x in [-20, 20], y in [-15, 15], z in [1, 100]
        let planes: [f32; 24] = [
             1.0,  0.0,  0.0,  20.0,
            -1.0,  0.0,  0.0,  20.0,
             0.0,  1.0,  0.0,  15.0,
             0.0, -1.0,  0.0,  15.0,
             0.0,  0.0,  1.0,  -1.0,
             0.0,  0.0, -1.0, 100.0,
        ];
        let n = 519usize;
        let mut min_x = Vec::with_capacity(n);
        let mut min_y = Vec::with_capacity(n);
        let mut min_z = Vec::with_capacity(n);
        let mut max_x = Vec::with_capacity(n);
        let mut max_y = Vec::with_capacity(n);
        let mut max_z = Vec::with_capacity(n);
        let mut rad = Vec::with_capacity(n);
        for i in 0..n {
            let x = ((i as i32 % 61) - 30) as f32;
            let y = ((i as i32 % 41) - 20) as f32;
            let z = ((i as i32 % 130) - 10) as f32;
            min_x.push(x - 0.5);
            min_y.push(y - 0.5);
            min_z.push(z - 0.5);
            max_x.push(x + 0.5);
            max_y.push(y + 0.5);
            max_z.push(z + 0.5);
            rad.push(0.05 + ((i % 7) as f32) * 0.04);
        }
        let mut out_scalar = vec![0u8; n];
        let mut out_avx2 = vec![0u8; n];
        let vis_s = unsafe {
            client_fps::batch_frustum_cull_scalar(
                planes.as_ptr(), min_x.as_ptr(), min_y.as_ptr(), min_z.as_ptr(),
                max_x.as_ptr(), max_y.as_ptr(), max_z.as_ptr(), out_scalar.as_mut_ptr(), n,
            )
        };
        let vis_a = unsafe {
            dispatch_frustum_cull(
                planes.as_ptr(), min_x.as_ptr(), min_y.as_ptr(), min_z.as_ptr(),
                max_x.as_ptr(), max_y.as_ptr(), max_z.as_ptr(), out_avx2.as_mut_ptr(), n,
            )
        };
        assert_eq!(vis_a, vis_s);
        assert_eq!(out_avx2, out_scalar);
        assert!(vis_s > 50 && vis_s < n);

        let mut p_s = vec![0u8; n];
        let mut p_a = vec![0u8; n];
        let pv_s = unsafe {
            client_fps::batch_particle_cull_scalar(
                planes.as_ptr(), 0.0, 0.0, 0.0,
                min_x.as_ptr(), min_y.as_ptr(), min_z.as_ptr(), rad.as_ptr(),
                1.0e-5, 90.0 * 90.0, p_s.as_mut_ptr(), n,
            )
        };
        let pv_a = unsafe {
            dispatch_particle_cull(
                planes.as_ptr(), 0.0, 0.0, 0.0,
                min_x.as_ptr(), min_y.as_ptr(), min_z.as_ptr(), rad.as_ptr(),
                1.0e-5, 90.0 * 90.0, p_a.as_mut_ptr(), n,
            )
        };
        assert_eq!(pv_a, pv_s);
        assert_eq!(p_a, p_s);
    }

    #[test]
    fn test_client_voxel_dda_wall_occlusion_and_window_visibility() {
        let cap = 64usize;
        let mask = cap - 1;
        let mut keys = vec![client_fps::EMPTY_SECTION_KEY; cap];
        let mut bits = vec![0u64; cap * 64];

        // Insert section (0, 4, 0) covering bx in [0..15], by in [64..79], bz in [0..15]
        let key = client_fps::pack_section_key(0, 4, 0);
        let mut idx = {
            let mut x = (key as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15);
            x ^= x >> 32;
            (x as usize) & mask
        };
        while keys[idx] != client_fps::EMPTY_SECTION_KEY {
            idx = (idx + 1) & mask;
        }
        keys[idx] = key;

        // Build solid 16x16 opaque wall at bz = 6 (leaving a 1-block peephole window at bx=12, by=68)
        for bx in 0..16usize {
            for by in 0..16usize {
                if bx == 12 && by == 4 {
                    continue; // window at (12, 68, 6)
                }
                let bit_idx = (by << 8) | (6 << 4) | bx;
                bits[(idx << 6) + (bit_idx >> 6)] |= 1u64 << (bit_idx & 63);
            }
        }

        // Camera at (4.5, 68.5, 1.5):
        // Target 0: hidden chest at (4..5, 68..69, 10..11) behind solid wall bz=6 -> MUST BE OCCLUDED (0)
        // Target 1: entity at (12..13, 68..69, 10..11) visible straight through window at (12, 68, 6) -> MUST BE VISIBLE (1)
        // Target 2: close entity at (4..5, 68..69, 4..5) in front of wall (<6m) -> MUST BE VISIBLE (1)
        let min_x = [4.0f32, 12.0, 4.0];
        let min_y = [68.0f32, 68.0, 68.0];
        let min_z = [10.0f32, 10.0, 4.0];
        let max_x = [5.0f32, 13.0, 5.0];
        let max_y = [69.0f32, 69.0, 69.0];
        let max_z = [11.0f32, 11.0, 5.0];
        let mut out_vis = [9u8; 3];

        // Camera at (12.5, 68.5, 1.5) looks directly through window at Target 1, blocked to Target 0.
        let vis_count = unsafe {
            client_fps::batch_voxel_occlusion_dda(
                12.5, 68.5, 1.5,
                keys.as_ptr(), bits.as_ptr(), mask,
                min_x.as_ptr(), min_y.as_ptr(), min_z.as_ptr(),
                max_x.as_ptr(), max_y.as_ptr(), max_z.as_ptr(),
                out_vis.as_mut_ptr(), 3, 64,
            )
        };
        assert_eq!(out_vis[0], 0, "Chest behind solid wall must be occluded");
        assert_eq!(out_vis[1], 1, "Target seen through 1x1 window must remain visible");
        assert_eq!(out_vis[2], 1, "Target in front of wall must remain visible");
        assert_eq!(vis_count, 2);
    }
}
