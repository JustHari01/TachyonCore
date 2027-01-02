// ============================================================================
// TachyonCore v3.0 — Zero-Dependency, 100% no_std Client FPS SIMD & DDA Kernels
//   1. 8-Wide AVX2 Frustum Plane AABB Culler (bit-exact with scalar fallback)
//   2. Lock-Free 3D Amanatides-Woo Voxel DDA Occlusion Raycaster (1-bit/block)
//   3. 8-Wide AVX2 Frustum + Sub-Pixel Solid-Angle Particle Culler
//
// Strictly no_std / zero-alloc / zero-libm so Linux ELF64 libtachyon_native.so
// remains 100% zero-glibc and Windows tachyon_native.dll remains static-CRT.
// ============================================================================

#[cfg(target_arch = "x86_64")]
use core::arch::x86_64::*;

pub const EMPTY_SECTION_KEY: i64 = i64::MAX;

#[inline(always)]
pub fn pack_section_key(sx: i32, sy: i32, sz: i32) -> i64 {
    (((sx as i64) & 0x3F_FFFF) << 42)
        | (((sz as i64) & 0x3F_FFFF) << 20)
        | ((sy as i64) & 0xF_FFFF)
}

#[inline(always)]
fn mix_section_key(key: i64) -> usize {
    let mut x = (key as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15);
    x ^= x >> 32;
    x as usize
}

#[inline(always)]
fn abs_f32(x: f32) -> f32 {
    f32::from_bits(x.to_bits() & 0x7FFF_FFFF)
}

#[inline(always)]
fn floor_f32_to_i32(x: f32) -> i32 {
    let xi = x as i32;
    if x < (xi as f32) {
        xi.wrapping_sub(1)
    } else {
        xi
    }
}

// ============================================================================
// 1. 8-Wide AVX2 Frustum Plane AABB Culler (Unfused IEEE-754 Parity)
// ============================================================================
#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
pub unsafe fn batch_frustum_cull_avx2(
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
    let mut nx = [0.0f32; 6];
    let mut ny = [0.0f32; 6];
    let mut nz = [0.0f32; 6];
    let mut nd = [0.0f32; 6];
    for p in 0..6 {
        nx[p] = *planes24.add(p * 4);
        ny[p] = *planes24.add(p * 4 + 1);
        nz[p] = *planes24.add(p * 4 + 2);
        nd[p] = *planes24.add(p * 4 + 3);
    }

    let v_zero = _mm256_setzero_ps();
    let v_all_ones = _mm256_castsi256_ps(_mm256_set1_epi32(-1));
    let mut visible = 0usize;
    let mut i = 0usize;

    while i + 8 <= count {
        let vmin_x = _mm256_loadu_ps(min_x.add(i));
        let vmin_y = _mm256_loadu_ps(min_y.add(i));
        let vmin_z = _mm256_loadu_ps(min_z.add(i));
        let vmax_x = _mm256_loadu_ps(max_x.add(i));
        let vmax_y = _mm256_loadu_ps(max_y.add(i));
        let vmax_z = _mm256_loadu_ps(max_z.add(i));

        let mut acc = v_all_ones;
        for p in 0..6 {
            let px = if nx[p] >= 0.0 { vmax_x } else { vmin_x };
            let py = if ny[p] >= 0.0 { vmax_y } else { vmin_y };
            let pz = if nz[p] >= 0.0 { vmax_z } else { vmin_z };

            let term_xy = _mm256_add_ps(
                _mm256_mul_ps(_mm256_set1_ps(nx[p]), px),
                _mm256_mul_ps(_mm256_set1_ps(ny[p]), py),
            );
            let term_zd = _mm256_add_ps(
                _mm256_mul_ps(_mm256_set1_ps(nz[p]), pz),
                _mm256_set1_ps(nd[p]),
            );
            let dot = _mm256_add_ps(term_xy, term_zd);
            let pass = _mm256_cmp_ps(dot, v_zero, _CMP_GE_OQ);
            acc = _mm256_and_ps(acc, pass);
        }

        let mask = _mm256_movemask_ps(acc) as u32;
        visible += mask.count_ones() as usize;
        for lane in 0..8 {
            *out_vis.add(i + lane) = ((mask >> lane) & 1) as u8;
        }
        i += 8;
    }

    while i < count {
        let vis = frustum_test_scalar(
            &nx,
            &ny,
            &nz,
            &nd,
            *min_x.add(i),
            *min_y.add(i),
            *min_z.add(i),
            *max_x.add(i),
            *max_y.add(i),
            *max_z.add(i),
        );
        *out_vis.add(i) = if vis { 1 } else { 0 };
        if vis {
            visible += 1;
        }
        i += 1;
    }
    visible
}

#[inline(always)]
fn frustum_test_scalar(
    nx: &[f32; 6],
    ny: &[f32; 6],
    nz: &[f32; 6],
    nd: &[f32; 6],
    x0: f32,
    y0: f32,
    z0: f32,
    x1: f32,
    y1: f32,
    z1: f32,
) -> bool {
    for p in 0..6 {
        let px = if nx[p] >= 0.0 { x1 } else { x0 };
        let py = if ny[p] >= 0.0 { y1 } else { y0 };
        let pz = if nz[p] >= 0.0 { z1 } else { z0 };
        let dot = (nx[p] * px + ny[p] * py) + (nz[p] * pz + nd[p]);
        if !(dot >= 0.0) {
            return false;
        }
    }
    true
}

pub unsafe fn batch_frustum_cull_scalar(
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
    let mut nx = [0.0f32; 6];
    let mut ny = [0.0f32; 6];
    let mut nz = [0.0f32; 6];
    let mut nd = [0.0f32; 6];
    for p in 0..6 {
        nx[p] = *planes24.add(p * 4);
        ny[p] = *planes24.add(p * 4 + 1);
        nz[p] = *planes24.add(p * 4 + 2);
        nd[p] = *planes24.add(p * 4 + 3);
    }
    let mut visible = 0usize;
    for i in 0..count {
        let vis = frustum_test_scalar(
            &nx,
            &ny,
            &nz,
            &nd,
            *min_x.add(i),
            *min_y.add(i),
            *min_z.add(i),
            *max_x.add(i),
            *max_y.add(i),
            *max_z.add(i),
        );
        *out_vis.add(i) = if vis { 1 } else { 0 };
        if vis {
            visible += 1;
        }
    }
    visible
}

// ============================================================================
// 2. Lock-Free 3D Amanatides-Woo Voxel DDA Occlusion Raycaster (1-bit/block)
// ============================================================================
#[inline(always)]
unsafe fn lookup_section_slot(
    sec_keys: *const i64,
    table_mask: usize,
    key: i64,
) -> isize {
    let mut idx = mix_section_key(key) & table_mask;
    // Bounded probe window (<= 24 slots) guarantees bounded worst-case DDA cost.
    for _ in 0..24 {
        let k = *sec_keys.add(idx);
        if k == key {
            return idx as isize;
        }
        if k == EMPTY_SECTION_KEY {
            return -1;
        }
        idx = (idx + 1) & table_mask;
    }
    -1
}

#[inline(always)]
unsafe fn is_voxel_opaque(
    sec_keys: *const i64,
    sec_bits: *const u64,
    table_mask: usize,
    bx: i32,
    by: i32,
    bz: i32,
    cached_key: &mut i64,
    cached_slot: &mut isize,
) -> bool {
    let sx = bx >> 4;
    let sy = by >> 4;
    let sz = bz >> 4;
    let key = pack_section_key(sx, sy, sz);
    let slot = if key == *cached_key {
        *cached_slot
    } else {
        let s = lookup_section_slot(sec_keys, table_mask, key);
        *cached_key = key;
        *cached_slot = s;
        s
    };
    if slot < 0 {
        // Conservatively treat unloaded / uncached sections as transparent (0 false occlusion).
        return false;
    }
    let lx = (bx & 15) as usize;
    let ly = (by & 15) as usize;
    let lz = (bz & 15) as usize;
    let bit_idx = (ly << 8) | (lz << 4) | lx;
    let word = *sec_bits.add(((slot as usize) << 6) + (bit_idx >> 6));
    ((word >> (bit_idx & 63)) & 1) != 0
}

#[inline(always)]
unsafe fn ray_blocked_by_opaque_voxel(
    cam_x: f32,
    cam_y: f32,
    cam_z: f32,
    tx: f32,
    ty: f32,
    tz: f32,
    t_min_bx: i32,
    t_min_by: i32,
    t_min_bz: i32,
    t_max_bx: i32,
    t_max_by: i32,
    t_max_bz: i32,
    sec_keys: *const i64,
    sec_bits: *const u64,
    table_mask: usize,
    max_steps: usize,
) -> bool {
    let mut vx = floor_f32_to_i32(cam_x);
    let mut vy = floor_f32_to_i32(cam_y);
    let mut vz = floor_f32_to_i32(cam_z);
    let ex = floor_f32_to_i32(tx);
    let ey = floor_f32_to_i32(ty);
    let ez = floor_f32_to_i32(tz);

    if vx == ex && vy == ey && vz == ez {
        return false;
    }

    let dx = tx - cam_x;
    let dy = ty - cam_y;
    let dz = tz - cam_z;

    let step_x: i32 = if dx > 0.0 { 1 } else if dx < 0.0 { -1 } else { 0 };
    let step_y: i32 = if dy > 0.0 { 1 } else if dy < 0.0 { -1 } else { 0 };
    let step_z: i32 = if dz > 0.0 { 1 } else if dz < 0.0 { -1 } else { 0 };

    const BIG_T: f32 = 1.0e30;
    let t_delta_x = if step_x != 0 { abs_f32(1.0 / dx) } else { BIG_T };
    let t_delta_y = if step_y != 0 { abs_f32(1.0 / dy) } else { BIG_T };
    let t_delta_z = if step_z != 0 { abs_f32(1.0 / dz) } else { BIG_T };

    let mut t_max_x = if step_x > 0 {
        ((vx + 1) as f32 - cam_x) * t_delta_x
    } else if step_x < 0 {
        (cam_x - vx as f32) * t_delta_x
    } else {
        BIG_T
    };
    let mut t_max_y = if step_y > 0 {
        ((vy + 1) as f32 - cam_y) * t_delta_y
    } else if step_y < 0 {
        (cam_y - vy as f32) * t_delta_y
    } else {
        BIG_T
    };
    let mut t_max_z = if step_z > 0 {
        ((vz + 1) as f32 - cam_z) * t_delta_z
    } else if step_z < 0 {
        (cam_z - vz as f32) * t_delta_z
    } else {
        BIG_T
    };

    let mut cached_key = EMPTY_SECTION_KEY;
    let mut cached_slot: isize = -1;

    for _ in 0..max_steps {
        if t_max_x <= t_max_y && t_max_x <= t_max_z {
            if t_max_x > 1.0 {
                return false;
            }
            vx = vx.wrapping_add(step_x);
            t_max_x += t_delta_x;
        } else if t_max_y <= t_max_z {
            if t_max_y > 1.0 {
                return false;
            }
            vy = vy.wrapping_add(step_y);
            t_max_y += t_delta_y;
        } else {
            if t_max_z > 1.0 {
                return false;
            }
            vz = vz.wrapping_add(step_z);
            t_max_z += t_delta_z;
        }

        // Entering the target AABB voxel envelope => visible immediately!
        if (vx >= t_min_bx && vx <= t_max_bx)
            && (vy >= t_min_by && vy <= t_max_by)
            && (vz >= t_min_bz && vz <= t_max_bz)
        {
            return false;
        }
        if vx == ex && vy == ey && vz == ez {
            return false;
        }
        if is_voxel_opaque(
            sec_keys,
            sec_bits,
            table_mask,
            vx,
            vy,
            vz,
            &mut cached_key,
            &mut cached_slot,
        ) {
            return true;
        }
    }
    false
}

pub unsafe fn batch_voxel_occlusion_dda(
    cam_x: f32,
    cam_y: f32,
    cam_z: f32,
    sec_keys: *const i64,
    sec_bits: *const u64,
    table_mask: usize,
    min_x: *const f32,
    min_y: *const f32,
    min_z: *const f32,
    max_x: *const f32,
    max_y: *const f32,
    max_z: *const f32,
    out_vis: *mut u8,
    count: usize,
    max_steps: usize,
) -> usize {
    if count == 0 {
        return 0;
    }
    if sec_keys.is_null() || sec_bits.is_null() || table_mask == 0 {
        for i in 0..count {
            core::ptr::write_volatile(out_vis.add(i), 1);
        }
        return count;
    }
    let steps = if max_steps == 0 { 96 } else if max_steps > 192 { 192 } else { max_steps };
    let mut visible = 0usize;

    for i in 0..count {
        let x0 = *min_x.add(i);
        let y0 = *min_y.add(i);
        let z0 = *min_z.add(i);
        let x1 = *max_x.add(i);
        let y1 = *max_y.add(i);
        let z1 = *max_z.add(i);

        // Closest point distance squared from camera to AABB.
        let cx = if cam_x < x0 { x0 } else if cam_x > x1 { x1 } else { cam_x };
        let cy = if cam_y < y0 { y0 } else if cam_y > y1 { y1 } else { cam_y };
        let cz = if cam_z < z0 { z0 } else if cam_z > z1 { z1 } else { cam_z };
        let ddx = cx - cam_x;
        let ddy = cy - cam_y;
        let ddz = cz - cam_z;
        let dist_sq = ddx * ddx + ddy * ddy + ddz * ddz;

        // Safety guard: never occlude near targets (<= 6.0 blocks) or giant entities/contraptions (> 8.0m).
        let ext_x = x1 - x0;
        let ext_y = y1 - y0;
        let ext_z = z1 - z0;
        if dist_sq <= 36.0 || ext_x > 8.0 || ext_y > 8.0 || ext_z > 8.0 || ext_x < 0.0 || ext_y < 0.0 || ext_z < 0.0 {
            *out_vis.add(i) = 1;
            visible += 1;
            continue;
        }

        // Inset sample targets strictly inside the AABB so blocks/entities flush against walls never self-hit.
        let ex = if ext_x * 0.1 < 0.02 { ext_x * 0.1 } else { 0.02 };
        let ey = if ext_y * 0.1 < 0.02 { ext_y * 0.1 } else { 0.02 };
        let ez = if ext_z * 0.1 < 0.02 { ext_z * 0.1 } else { 0.02 };

        let ix0 = x0 + ex;
        let iy0 = y0 + ey;
        let iz0 = z0 + ez;
        let ix1 = x1 - ex;
        let iy1 = y1 - ey;
        let iz1 = z1 - ez;

        let t_min_bx = floor_f32_to_i32(ix0);
        let t_min_by = floor_f32_to_i32(iy0);
        let t_min_bz = floor_f32_to_i32(iz0);
        let t_max_bx = floor_f32_to_i32(ix1);
        let t_max_by = floor_f32_to_i32(iy1);
        let t_max_bz = floor_f32_to_i32(iz1);

        let targets = [
            ((x0 + x1) * 0.5, (y0 + y1) * 0.5, (z0 + z1) * 0.5),
            (ix0, iy1, iz0),
            (ix1, iy1, iz1),
            (ix0, iy0, iz1),
            (ix1, iy0, iz0),
        ];

        let mut any_visible = false;
        for &(tx, ty, tz) in &targets {
            if !ray_blocked_by_opaque_voxel(
                cam_x,
                cam_y,
                cam_z,
                tx,
                ty,
                tz,
                t_min_bx,
                t_min_by,
                t_min_bz,
                t_max_bx,
                t_max_by,
                t_max_bz,
                sec_keys,
                sec_bits,
                table_mask,
                steps,
            ) {
                any_visible = true;
                break;
            }
        }
        if any_visible {
            *out_vis.add(i) = 1;
            visible += 1;
        } else {
            *out_vis.add(i) = 0;
        }
    }
    visible
}

// ============================================================================
// 3. 8-Wide AVX2 Frustum + Sub-Pixel Solid-Angle Particle Culler
// ============================================================================
#[inline(always)]
fn particle_vis_scalar(
    nx: &[f32; 6],
    ny: &[f32; 6],
    nz: &[f32; 6],
    nd: &[f32; 6],
    cam_x: f32,
    cam_y: f32,
    cam_z: f32,
    px: f32,
    py: f32,
    pz: f32,
    r: f32,
    min_tan_sq: f32,
    max_dist_sq: f32,
) -> bool {
    let rx = px - cam_x;
    let ry = py - cam_y;
    let rz = pz - cam_z;
    let dist_sq = (rx * rx + ry * ry) + rz * rz;
    if !(dist_sq <= max_dist_sq) {
        return false;
    }
    if dist_sq > 16.0 && !(r * r >= min_tan_sq * dist_sq) {
        return false;
    }
    let neg_r = -r;
    for p in 0..6 {
        let dot = (nx[p] * rx + ny[p] * ry) + (nz[p] * rz + nd[p]);
        if !(dot >= neg_r) {
            return false;
        }
    }
    true
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2")]
pub unsafe fn batch_particle_cull_avx2(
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
    let mut nx = [0.0f32; 6];
    let mut ny = [0.0f32; 6];
    let mut nz = [0.0f32; 6];
    let mut nd = [0.0f32; 6];
    for p in 0..6 {
        nx[p] = *planes24.add(p * 4);
        ny[p] = *planes24.add(p * 4 + 1);
        nz[p] = *planes24.add(p * 4 + 2);
        nd[p] = *planes24.add(p * 4 + 3);
    }

    let v_cam_x = _mm256_set1_ps(cam_x);
    let v_cam_y = _mm256_set1_ps(cam_y);
    let v_cam_z = _mm256_set1_ps(cam_z);
    let v_max_dist_sq = _mm256_set1_ps(max_dist_sq);
    let v_min_tan_sq = _mm256_set1_ps(min_tan_sq);
    let v_near_sq = _mm256_set1_ps(16.0);
    let v_neg_zero = _mm256_set1_ps(-0.0);

    let mut visible = 0usize;
    let mut i = 0usize;
    while i + 8 <= count {
        let rx = _mm256_sub_ps(_mm256_loadu_ps(px.add(i)), v_cam_x);
        let ry = _mm256_sub_ps(_mm256_loadu_ps(py.add(i)), v_cam_y);
        let rz = _mm256_sub_ps(_mm256_loadu_ps(pz.add(i)), v_cam_z);
        let vr = _mm256_loadu_ps(radius.add(i));

        let dist_sq = _mm256_add_ps(
            _mm256_add_ps(_mm256_mul_ps(rx, rx), _mm256_mul_ps(ry, ry)),
            _mm256_mul_ps(rz, rz),
        );
        let in_dist = _mm256_cmp_ps(dist_sq, v_max_dist_sq, _CMP_LE_OQ);
        let is_near = _mm256_cmp_ps(dist_sq, v_near_sq, _CMP_LE_OQ);
        let r_sq = _mm256_mul_ps(vr, vr);
        let big_enough = _mm256_cmp_ps(r_sq, _mm256_mul_ps(v_min_tan_sq, dist_sq), _CMP_GE_OQ);
        let mut acc = _mm256_and_ps(in_dist, _mm256_or_ps(is_near, big_enough));

        let neg_r = _mm256_xor_ps(vr, v_neg_zero);
        for p in 0..6 {
            let term_xy = _mm256_add_ps(
                _mm256_mul_ps(_mm256_set1_ps(nx[p]), rx),
                _mm256_mul_ps(_mm256_set1_ps(ny[p]), ry),
            );
            let term_zd = _mm256_add_ps(
                _mm256_mul_ps(_mm256_set1_ps(nz[p]), rz),
                _mm256_set1_ps(nd[p]),
            );
            let dot = _mm256_add_ps(term_xy, term_zd);
            acc = _mm256_and_ps(acc, _mm256_cmp_ps(dot, neg_r, _CMP_GE_OQ));
        }

        let mask = _mm256_movemask_ps(acc) as u32;
        visible += mask.count_ones() as usize;
        for lane in 0..8 {
            *out_vis.add(i + lane) = ((mask >> lane) & 1) as u8;
        }
        i += 8;
    }

    while i < count {
        let vis = particle_vis_scalar(
            &nx,
            &ny,
            &nz,
            &nd,
            cam_x,
            cam_y,
            cam_z,
            *px.add(i),
            *py.add(i),
            *pz.add(i),
            *radius.add(i),
            min_tan_sq,
            max_dist_sq,
        );
        *out_vis.add(i) = if vis { 1 } else { 0 };
        if vis {
            visible += 1;
        }
        i += 1;
    }
    visible
}

pub unsafe fn batch_particle_cull_scalar(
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
    let mut nx = [0.0f32; 6];
    let mut ny = [0.0f32; 6];
    let mut nz = [0.0f32; 6];
    let mut nd = [0.0f32; 6];
    for p in 0..6 {
        nx[p] = *planes24.add(p * 4);
        ny[p] = *planes24.add(p * 4 + 1);
        nz[p] = *planes24.add(p * 4 + 2);
        nd[p] = *planes24.add(p * 4 + 3);
    }
    let mut visible = 0usize;
    for i in 0..count {
        let vis = particle_vis_scalar(
            &nx,
            &ny,
            &nz,
            &nd,
            cam_x,
            cam_y,
            cam_z,
            *px.add(i),
            *py.add(i),
            *pz.add(i),
            *radius.add(i),
            min_tan_sq,
            max_dist_sq,
        );
        *out_vis.add(i) = if vis { 1 } else { 0 };
        if vis {
            visible += 1;
        }
    }
    visible
}
