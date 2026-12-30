use core::ffi::c_void;
use core::ptr;
use std::sync::{Mutex, OnceLock};

// ============================================================================
// 1. Win32 Thread Director EcoQoS / HighQoS & Priority FFI (Windows x86_64)
// ============================================================================
#[cfg(target_os = "windows")]
mod win32_qos {
    use core::ffi::c_void;

    const THREAD_POWER_THROTTLING_CLASS: u32 = 3; // ThreadPowerThrottling (processthreadsapi.h, BL-18)
    const THREAD_POWER_THROTTLING_CURRENT_VERSION: u32 = 1;
    const THREAD_POWER_THROTTLING_EXECUTION_SPEED: u32 = 0x1;

    const THREAD_PRIORITY_BELOW_NORMAL: i32 = -1;
    const THREAD_PRIORITY_NORMAL: i32 = 0;

    #[repr(C)]
    struct ThreadPowerThrottlingState {
        version: u32,
        control_mask: u32,
        state_mask: u32,
    }

    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentThread() -> *mut c_void;
        fn SetThreadPriority(h_thread: *mut c_void, n_priority: i32) -> i32;
        fn SetThreadInformation(
            h_thread: *mut c_void,
            thread_information_class: u32,
            thread_information: *const c_void,
            thread_information_size: u32,
        ) -> i32;
    }

    pub fn apply_current_thread_qos(eco_mode: bool) -> bool {
        unsafe {
            let thread = GetCurrentThread();
            let prio = if eco_mode {
                THREAD_PRIORITY_BELOW_NORMAL
            } else {
                THREAD_PRIORITY_NORMAL
            };
            let _ok_prio = SetThreadPriority(thread, prio) != 0;

            let state = ThreadPowerThrottlingState {
                version: THREAD_POWER_THROTTLING_CURRENT_VERSION,
                control_mask: THREAD_POWER_THROTTLING_EXECUTION_SPEED,
                state_mask: if eco_mode {
                    THREAD_POWER_THROTTLING_EXECUTION_SPEED
                } else {
                    0
                },
            };
            let ok_qos = SetThreadInformation(
                thread,
                THREAD_POWER_THROTTLING_CLASS,
                &state as *const _ as *const c_void,
                core::mem::size_of::<ThreadPowerThrottlingState>() as u32,
            ) != 0;
            // BL-18: Report honest Win32 ThreadPowerThrottling outcome without masking behind SetThreadPriority.
            ok_qos
        }
    }
}

pub fn set_current_thread_eco_qos(eco_mode: bool) -> bool {
    #[cfg(target_os = "windows")]
    {
        win32_qos::apply_current_thread_qos(eco_mode)
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = eco_mode;
        false
    }
}

// ============================================================================
// 2. Zero-Dependency Dynamic OpenCL 1.2+ GPU Compute Offload Engine
//    (Loads OpenCL.dll via LoadLibraryA at runtime — ZERO LWJGL conflict,
//     ZERO crash if machine has no GPU or no OpenCL runtime!)
// ============================================================================
const CL_SUCCESS: i32 = 0;
const CL_DEVICE_TYPE_GPU: u64 = 1 << 2;
const CL_DEVICE_MAX_COMPUTE_UNITS: u32 = 0x1002;
const CL_DEVICE_NAME: u32 = 0x102B;
const CL_DEVICE_GLOBAL_MEM_SIZE: u32 = 0x101F;
const CL_MEM_WRITE_ONLY: u64 = 1 << 1;
const CL_MEM_READ_ONLY: u64 = 1 << 2;
const CL_TRUE: u32 = 1;

type FnClGetPlatformIDs = unsafe extern "system" fn(u32, *mut *mut c_void, *mut u32) -> i32;
type FnClGetDeviceIDs =
    unsafe extern "system" fn(*mut c_void, u64, u32, *mut *mut c_void, *mut u32) -> i32;
type FnClGetDeviceInfo =
    unsafe extern "system" fn(*mut c_void, u32, usize, *mut c_void, *mut usize) -> i32;
type FnClCreateContext = unsafe extern "system" fn(
    *const isize,
    u32,
    *const *mut c_void,
    *const c_void,
    *mut c_void,
    *mut i32,
) -> *mut c_void;
type FnClCreateCommandQueue =
    unsafe extern "system" fn(*mut c_void, *mut c_void, u64, *mut i32) -> *mut c_void;
type FnClCreateProgramWithSource = unsafe extern "system" fn(
    *mut c_void,
    u32,
    *const *const u8,
    *const usize,
    *mut i32,
) -> *mut c_void;
type FnClBuildProgram = unsafe extern "system" fn(
    *mut c_void,
    u32,
    *const *mut c_void,
    *const u8,
    *const c_void,
    *mut c_void,
) -> i32;
type FnClCreateKernel =
    unsafe extern "system" fn(*mut c_void, *const u8, *mut i32) -> *mut c_void;
type FnClCreateBuffer =
    unsafe extern "system" fn(*mut c_void, u64, usize, *mut c_void, *mut i32) -> *mut c_void;
type FnClReleaseContext = unsafe extern "system" fn(*mut c_void) -> i32;
type FnClReleaseCommandQueue = unsafe extern "system" fn(*mut c_void) -> i32;
type FnClReleaseProgram = unsafe extern "system" fn(*mut c_void) -> i32;
type FnClReleaseKernel = unsafe extern "system" fn(*mut c_void) -> i32;
type FnClReleaseMemObject = unsafe extern "system" fn(*mut c_void) -> i32;
type FnClSetKernelArg =
    unsafe extern "system" fn(*mut c_void, u32, usize, *const c_void) -> i32;
type FnClEnqueueWriteBuffer = unsafe extern "system" fn(
    *mut c_void,
    *mut c_void,
    u32,
    usize,
    usize,
    *const c_void,
    u32,
    *const *mut c_void,
    *mut *mut c_void,
) -> i32;
type FnClEnqueueNDRangeKernel = unsafe extern "system" fn(
    *mut c_void,
    *mut c_void,
    u32,
    *const usize,
    *const usize,
    *const usize,
    u32,
    *const *mut c_void,
    *mut *mut c_void,
) -> i32;
type FnClEnqueueReadBuffer = unsafe extern "system" fn(
    *mut c_void,
    *mut c_void,
    u32,
    usize,
    usize,
    *mut c_void,
    u32,
    *const *mut c_void,
    *mut *mut c_void,
) -> i32;
type FnClFinish = unsafe extern "system" fn(*mut c_void) -> i32;

const OPENCL_KERNEL_SOURCE: &[u8] = br#"
inline float grad_dot_f32(int hash, float x, float y, float z) {
    int h = hash & 15;
    // Exact 16-case Mojang SimplexNoise.GRADIENT match:
    switch (h) {
        case 0:  return  x + y;
        case 1:  return -x + y;
        case 2:  return  x - y;
        case 3:  return -x - y;
        case 4:  return  x + z;
        case 5:  return -x + z;
        case 6:  return  x - z;
        case 7:  return -x - z;
        case 8:  return  y + z;
        case 9:  return -y + z;
        case 10: return  y - z;
        case 11: return -y - z;
        case 12: return  x + y;
        case 13: return -y + z;
        case 14: return -x + y;
        default: return -y - z;
    }
}

__kernel void tachyon_perlin3d_f32(
    __global const int* perm512,
    const float xo,
    const float yo,
    const float zo,
    __global const float* xs,
    __global const float* ys,
    __global const float* zs,
    __global float* out,
    const int count
) {
    int i = get_global_id(0);
    if (i >= count) return;

    float dx = xs[i] + xo;
    float dy = ys[i] + yo;
    float dz = zs[i] + zo;

    float flx = floor(dx);
    float fly = floor(dy);
    float flz = floor(dz);

    int px = ((int)flx) & 255;
    int py = ((int)fly) & 255;
    int pz = ((int)flz) & 255;

    float fx = dx - flx;
    float fy = dy - fly;
    float fz = dz - flz;

    // BL-20: Mask every perm512 load with & 255 so adversarial/negative values never fault VRAM.
    int a  = perm512[px] & 255;
    int b  = perm512[px + 1] & 255;
    int aa = perm512[a + py] & 255;
    int ab = perm512[a + py + 1] & 255;
    int ba = perm512[b + py] & 255;
    int bb = perm512[b + py + 1] & 255;

    float g000 = grad_dot_f32(perm512[aa + pz],     fx,        fy,        fz);
    float g100 = grad_dot_f32(perm512[ba + pz],     fx - 1.0f, fy,        fz);
    float g010 = grad_dot_f32(perm512[ab + pz],     fx,        fy - 1.0f, fz);
    float g110 = grad_dot_f32(perm512[bb + pz],     fx - 1.0f, fy - 1.0f, fz);
    float g001 = grad_dot_f32(perm512[aa + pz + 1], fx,        fy,        fz - 1.0f);
    float g101 = grad_dot_f32(perm512[ba + pz + 1], fx - 1.0f, fy,        fz - 1.0f);
    float g011 = grad_dot_f32(perm512[ab + pz + 1], fx,        fy - 1.0f, fz - 1.0f);
    float g111 = grad_dot_f32(perm512[bb + pz + 1], fx - 1.0f, fy - 1.0f, fz - 1.0f);

    float u = fx * fx * fx * fma(fx, fma(fx, 6.0f, -15.0f), 10.0f);
    float v = fy * fy * fy * fma(fy, fma(fy, 6.0f, -15.0f), 10.0f);
    float w = fz * fz * fz * fma(fz, fma(fz, 6.0f, -15.0f), 10.0f);

    float x00 = fma(u, g100 - g000, g000);
    float x10 = fma(u, g110 - g010, g010);
    float x01 = fma(u, g101 - g001, g001);
    float x11 = fma(u, g111 - g011, g011);

    float y0 = fma(v, x10 - x00, x00);
    float y1 = fma(v, x11 - x01, x01);
    out[i] = fma(w, y1 - y0, y0);
}
"#;

struct OpenClApi {
    create_buffer: FnClCreateBuffer,
    release_mem: FnClReleaseMemObject,
    set_kernel_arg: FnClSetKernelArg,
    enqueue_write: FnClEnqueueWriteBuffer,
    enqueue_ndrange: FnClEnqueueNDRangeKernel,
    enqueue_read: FnClEnqueueReadBuffer,
    finish: FnClFinish,
}

struct GpuMetadata {
    available: bool,
    compute_units: u32,
    vram_mb: u64,
    summary: String,
}

impl GpuMetadata {
    fn unavailable() -> Self {
        Self {
            available: false,
            compute_units: 0,
            vram_mb: 0,
            summary: "No OpenCL GPU (CPU SIMD Active)".to_string(),
        }
    }
}

struct GpuOpenClEngine {
    api: OpenClApi,
    context: *mut c_void,
    queue: *mut c_void,
    kernel_perlin_f32: *mut c_void,
    // Persistent pooled GPU VRAM buffers (avoids clCreateBuffer overhead per batch!)
    buf_perm: *mut c_void,
    buf_xs: *mut c_void,
    buf_ys: *mut c_void,
    buf_zs: *mut c_void,
    buf_out: *mut c_void,
    allocated_capacity: usize,
}

unsafe impl Send for GpuOpenClEngine {}

/// BL-19 / BL-33: Guarantees clFinish runs on EVERY exit path after any CL_FALSE write,
/// preventing asynchronous GPU DMA Use-After-Free if an error returns before readback.
struct QueueFinishOnDrop {
    finish: FnClFinish,
    queue: *mut c_void,
    armed: bool,
}

impl Drop for QueueFinishOnDrop {
    fn drop(&mut self) {
        if self.armed {
            unsafe {
                let _ = (self.finish)(self.queue);
            }
        }
    }
}

#[cfg(target_os = "windows")]
#[link(name = "kernel32")]
extern "system" {
    fn LoadLibraryA(lp_lib_file_name: *const u8) -> *mut c_void;
    fn GetProcAddress(h_module: *mut c_void, lp_proc_name: *const u8) -> *mut c_void;
    fn FreeLibrary(h_lib_module: *mut c_void) -> i32;
}

#[cfg(target_os = "windows")]
struct LibGuard(*mut c_void);

#[cfg(target_os = "windows")]
impl LibGuard {
    fn disarm(mut self) -> *mut c_void {
        let p = self.0;
        self.0 = ptr::null_mut();
        p
    }
}

#[cfg(target_os = "windows")]
impl Drop for LibGuard {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                let _ = FreeLibrary(self.0);
            }
        }
    }
}

struct ClHandleGuard {
    handle: *mut c_void,
    release: unsafe extern "system" fn(*mut c_void) -> i32,
}

impl ClHandleGuard {
    fn disarm(mut self) -> *mut c_void {
        let h = self.handle;
        self.handle = ptr::null_mut();
        h
    }
}

impl Drop for ClHandleGuard {
    fn drop(&mut self) {
        if !self.handle.is_null() {
            unsafe {
                let _ = (self.release)(self.handle);
            }
        }
    }
}

impl GpuOpenClEngine {
    #[cfg(target_os = "windows")]
    unsafe fn try_init() -> Option<(GpuMetadata, Self)> {
        let lib_raw = LoadLibraryA(b"OpenCL.dll\0".as_ptr());
        if lib_raw.is_null() {
            return None;
        }
        let lib_guard = LibGuard(lib_raw);
        let lib = lib_guard.0;
        macro_rules! sym {
            ($name:literal, $ty:ty) => {{
                let p = GetProcAddress(lib, concat!($name, "\0").as_ptr());
                if p.is_null() {
                    return None;
                }
                core::mem::transmute::<*mut c_void, $ty>(p)
            }};
        }

        let get_platforms = sym!("clGetPlatformIDs", FnClGetPlatformIDs);
        let get_devices = sym!("clGetDeviceIDs", FnClGetDeviceIDs);
        let get_device_info = sym!("clGetDeviceInfo", FnClGetDeviceInfo);
        let create_context = sym!("clCreateContext", FnClCreateContext);
        let release_context = sym!("clReleaseContext", FnClReleaseContext);
        let create_queue = sym!("clCreateCommandQueue", FnClCreateCommandQueue);
        let release_queue = sym!("clReleaseCommandQueue", FnClReleaseCommandQueue);
        let create_program = sym!("clCreateProgramWithSource", FnClCreateProgramWithSource);
        let build_program = sym!("clBuildProgram", FnClBuildProgram);
        let release_program = sym!("clReleaseProgram", FnClReleaseProgram);
        let create_kernel = sym!("clCreateKernel", FnClCreateKernel);
        let release_kernel = sym!("clReleaseKernel", FnClReleaseKernel);
        let create_buffer = sym!("clCreateBuffer", FnClCreateBuffer);
        let release_mem = sym!("clReleaseMemObject", FnClReleaseMemObject);
        let set_kernel_arg = sym!("clSetKernelArg", FnClSetKernelArg);
        let enqueue_write = sym!("clEnqueueWriteBuffer", FnClEnqueueWriteBuffer);
        let enqueue_ndrange = sym!("clEnqueueNDRangeKernel", FnClEnqueueNDRangeKernel);
        let enqueue_read = sym!("clEnqueueReadBuffer", FnClEnqueueReadBuffer);
        let finish = sym!("clFinish", FnClFinish);

        let mut num_platforms = 0u32;
        if get_platforms(0, ptr::null_mut(), &mut num_platforms) != CL_SUCCESS || num_platforms == 0 {
            return None;
        }
        let plat_cap = num_platforms as usize;
        let mut platforms = vec![ptr::null_mut(); plat_cap];
        let mut actual_platforms = 0u32;
        if get_platforms(num_platforms, platforms.as_mut_ptr(), &mut actual_platforms) != CL_SUCCESS {
            return None;
        }
        let plat_count = (actual_platforms as usize).min(plat_cap);

        // Select the strongest GPU across all installed OpenCL platforms (discrete NVIDIA/AMD/Arc preferred over iGPU)
        let mut best_dev: *mut c_void = ptr::null_mut();
        let mut best_score = 0u64;
        let mut best_name = String::new();
        let mut best_cu = 0u32;
        let mut best_vram_mb = 0u64;

        for &plat in &platforms[..plat_count] {
            if plat.is_null() {
                continue;
            }
            let mut num_devs = 0u32;
            if get_devices(plat, CL_DEVICE_TYPE_GPU, 0, ptr::null_mut(), &mut num_devs) != CL_SUCCESS
                || num_devs == 0
            {
                continue;
            }
            let dev_cap = num_devs as usize;
            let mut devs = vec![ptr::null_mut(); dev_cap];
            let mut actual_devs = 0u32;
            if get_devices(plat, CL_DEVICE_TYPE_GPU, num_devs, devs.as_mut_ptr(), &mut actual_devs) != CL_SUCCESS {
                continue;
            }
            let dev_count = (actual_devs as usize).min(dev_cap);
            for &dev in &devs[..dev_count] {
                if dev.is_null() {
                    continue;
                }
                let mut cu = 0u32;
                let _ = get_device_info(
                    dev,
                    CL_DEVICE_MAX_COMPUTE_UNITS,
                    core::mem::size_of::<u32>(),
                    &mut cu as *mut _ as *mut c_void,
                    ptr::null_mut(),
                );
                let mut mem_bytes = 0u64;
                let _ = get_device_info(
                    dev,
                    CL_DEVICE_GLOBAL_MEM_SIZE,
                    core::mem::size_of::<u64>(),
                    &mut mem_bytes as *mut _ as *mut c_void,
                    ptr::null_mut(),
                );
                let mut name_buf = [0u8; 128];
                let mut name_len = 0usize;
                let _ = get_device_info(
                    dev,
                    CL_DEVICE_NAME,
                    name_buf.len() - 1,
                    name_buf.as_mut_ptr() as *mut c_void,
                    &mut name_len,
                );
                let clean_len = name_buf.iter().position(|&b| b == 0).unwrap_or(name_len.min(127));
                let name = String::from_utf8_lossy(&name_buf[..clean_len]).trim().to_string();
                let vram_mb = mem_bytes / (1024 * 1024);
                let score = (cu as u64) * 1024 + vram_mb;
                if score > best_score || best_dev.is_null() {
                    best_score = score;
                    best_dev = dev;
                    best_name = name;
                    best_cu = cu.max(1);
                    best_vram_mb = vram_mb;
                }
            }
        }

        if best_dev.is_null() {
            return None;
        }

        let mut err = 0i32;
        let context_raw = create_context(ptr::null(), 1, &best_dev, ptr::null(), ptr::null_mut(), &mut err);
        if context_raw.is_null() || err != CL_SUCCESS {
            return None;
        }
        let context_guard = ClHandleGuard { handle: context_raw, release: release_context };

        let queue_raw = create_queue(context_guard.handle, best_dev, 0, &mut err);
        if queue_raw.is_null() || err != CL_SUCCESS {
            return None;
        }
        let queue_guard = ClHandleGuard { handle: queue_raw, release: release_queue };

        let src_ptr = OPENCL_KERNEL_SOURCE.as_ptr();
        let src_len = OPENCL_KERNEL_SOURCE.len();
        let program_raw = create_program(context_guard.handle, 1, &src_ptr, &src_len, &mut err);
        if program_raw.is_null() || err != CL_SUCCESS {
            return None;
        }
        // BL-22: program_guard releases cl_program automatically on both error and after kernel creation.
        let program_guard = ClHandleGuard { handle: program_raw, release: release_program };
        if build_program(
            program_guard.handle,
            1,
            &best_dev,
            b"-cl-fast-relaxed-math -cl-mad-enable\0".as_ptr(),
            ptr::null(),
            ptr::null_mut(),
        ) != CL_SUCCESS
        {
            return None;
        }

        let kernel_raw = create_kernel(program_guard.handle, b"tachyon_perlin3d_f32\0".as_ptr(), &mut err);
        if kernel_raw.is_null() || err != CL_SUCCESS {
            return None;
        }
        let kernel_guard = ClHandleGuard { handle: kernel_raw, release: release_kernel };
        drop(program_guard);

        let buf_perm_raw = create_buffer(context_guard.handle, CL_MEM_READ_ONLY, 512 * 4, ptr::null_mut(), &mut err);
        if buf_perm_raw.is_null() || err != CL_SUCCESS {
            return None;
        }
        let buf_perm_guard = ClHandleGuard { handle: buf_perm_raw, release: release_mem };

        // All OpenCL resources succeeded — disarm cleanup guards and keep OpenCL.dll loaded for singleton lifetime.
        let _ = lib_guard.disarm();
        let summary = format!(
            "OpenCL GPU: {} ({} CUs, {} MB VRAM)",
            best_name, best_cu, best_vram_mb
        );
        let meta = GpuMetadata {
            available: true,
            compute_units: best_cu,
            vram_mb: best_vram_mb,
            summary,
        };
        let engine = Self {
            api: OpenClApi {
                create_buffer,
                release_mem,
                set_kernel_arg,
                enqueue_write,
                enqueue_ndrange,
                enqueue_read,
                finish,
            },
            context: context_guard.disarm(),
            queue: queue_guard.disarm(),
            kernel_perlin_f32: kernel_guard.disarm(),
            buf_perm: buf_perm_guard.disarm(),
            buf_xs: ptr::null_mut(),
            buf_ys: ptr::null_mut(),
            buf_zs: ptr::null_mut(),
            buf_out: ptr::null_mut(),
            allocated_capacity: 0,
        };
        Some((meta, engine))
    }

    #[cfg(not(target_os = "windows"))]
    unsafe fn try_init() -> Option<(GpuMetadata, Self)> {
        None
    }

    unsafe fn ensure_buffers(&mut self, count: usize) -> bool {
        if count <= self.allocated_capacity {
            return true;
        }
        let new_cap = count.next_power_of_two().max(4096);
        let byte_size = new_cap * core::mem::size_of::<f32>();

        for old in [self.buf_xs, self.buf_ys, self.buf_zs, self.buf_out] {
            if !old.is_null() {
                let _ = (self.api.release_mem)(old);
            }
        }
        self.buf_xs = ptr::null_mut();
        self.buf_ys = ptr::null_mut();
        self.buf_zs = ptr::null_mut();
        self.buf_out = ptr::null_mut();
        self.allocated_capacity = 0;

        let mut e1 = 0i32;
        let mut e2 = 0i32;
        let mut e3 = 0i32;
        let mut e4 = 0i32;
        let bx = (self.api.create_buffer)(self.context, CL_MEM_READ_ONLY, byte_size, ptr::null_mut(), &mut e1);
        let by = (self.api.create_buffer)(self.context, CL_MEM_READ_ONLY, byte_size, ptr::null_mut(), &mut e2);
        let bz = (self.api.create_buffer)(self.context, CL_MEM_READ_ONLY, byte_size, ptr::null_mut(), &mut e3);
        let bo = (self.api.create_buffer)(self.context, CL_MEM_WRITE_ONLY, byte_size, ptr::null_mut(), &mut e4);

        if bx.is_null() || by.is_null() || bz.is_null() || bo.is_null()
            || e1 != CL_SUCCESS || e2 != CL_SUCCESS || e3 != CL_SUCCESS || e4 != CL_SUCCESS
        {
            for b in [bx, by, bz, bo] {
                if !b.is_null() {
                    let _ = (self.api.release_mem)(b);
                }
            }
            return false;
        }

        self.buf_xs = bx;
        self.buf_ys = by;
        self.buf_zs = bz;
        self.buf_out = bo;
        self.allocated_capacity = new_cap;
        true
    }

    unsafe fn execute_perlin_f32(
        &mut self,
        perm512: *const i32,
        xo: f32,
        yo: f32,
        zo: f32,
        xs: *const f32,
        ys: *const f32,
        zs: *const f32,
        out: *mut f32,
        count: usize,
    ) -> bool {
        if count == 0 || count > i32::MAX as usize || !self.ensure_buffers(count) {
            return false;
        }
        let Some(bytes_f32) = count.checked_mul(4) else {
            return false;
        };
        // BL-19 / BL-33: RAII guard ensures clFinish drains any pending CL_FALSE DMA before staging Vecs drop.
        let mut finish_guard = QueueFinishOnDrop {
            finish: self.api.finish,
            queue: self.queue,
            armed: false,
        };
        if (self.api.enqueue_write)(
            self.queue, self.buf_perm, 0, 0, 512 * 4,
            perm512 as *const c_void, 0, ptr::null(), ptr::null_mut(),
        ) != CL_SUCCESS {
            return false;
        }
        finish_guard.armed = true;
        if (self.api.enqueue_write)(
            self.queue, self.buf_xs, 0, 0, bytes_f32,
            xs as *const c_void, 0, ptr::null(), ptr::null_mut(),
        ) != CL_SUCCESS {
            return false;
        }
        if (self.api.enqueue_write)(
            self.queue, self.buf_ys, 0, 0, bytes_f32,
            ys as *const c_void, 0, ptr::null(), ptr::null_mut(),
        ) != CL_SUCCESS {
            return false;
        }
        if (self.api.enqueue_write)(
            self.queue, self.buf_zs, 0, 0, bytes_f32,
            zs as *const c_void, 0, ptr::null(), ptr::null_mut(),
        ) != CL_SUCCESS {
            return false;
        }

        let count_i32 = count as i32;
        let ptr_sz = core::mem::size_of::<*mut c_void>();
        let mut ok = true;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 0, ptr_sz, &self.buf_perm as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 1, 4, &xo as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 2, 4, &yo as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 3, 4, &zo as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 4, ptr_sz, &self.buf_xs as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 5, ptr_sz, &self.buf_ys as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 6, ptr_sz, &self.buf_zs as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 7, ptr_sz, &self.buf_out as *const _ as *const c_void) == CL_SUCCESS;
        ok &= (self.api.set_kernel_arg)(self.kernel_perlin_f32, 8, 4, &count_i32 as *const _ as *const c_void) == CL_SUCCESS;
        if !ok {
            return false;
        }

        // BL-22: Let the OpenCL runtime choose optimal work-group size (ptr::null()) with global_size = count.
        let global_size: usize = count;
        if (self.api.enqueue_ndrange)(
            self.queue,
            self.kernel_perlin_f32,
            1,
            ptr::null(),
            &global_size,
            ptr::null(),
            0,
            ptr::null(),
            ptr::null_mut(),
        ) != CL_SUCCESS {
            return false;
        }

        if (self.api.enqueue_read)(
            self.queue,
            self.buf_out,
            CL_TRUE,
            0,
            bytes_f32,
            out as *mut c_void,
            0,
            ptr::null(),
            ptr::null_mut(),
        ) != CL_SUCCESS {
            return false;
        }
        let _ = (self.api.finish)(self.queue);
        finish_guard.armed = false;
        true
    }
}

struct GpuState {
    meta: GpuMetadata,
    engine: Option<Mutex<GpuOpenClEngine>>,
}

static GPU_SINGLETON: OnceLock<GpuState> = OnceLock::new();

fn gpu_state() -> &'static GpuState {
    GPU_SINGLETON.get_or_init(|| unsafe {
        match GpuOpenClEngine::try_init() {
            Some((meta, eng)) => GpuState {
                meta,
                engine: Some(Mutex::new(eng)),
            },
            None => GpuState {
                meta: GpuMetadata::unavailable(),
                engine: None,
            },
        }
    })
}

pub fn gpu_is_available() -> bool {
    gpu_state().meta.available
}

pub fn gpu_device_summary() -> &'static str {
    &gpu_state().meta.summary
}

pub fn gpu_compute_units() -> i32 {
    gpu_state().meta.compute_units as i32
}

pub fn gpu_vram_mb() -> i64 {
    gpu_state().meta.vram_mb as i64
}

pub unsafe fn gpu_batch_perlin_f32(
    perm512: *const i32,
    xo: f32,
    yo: f32,
    zo: f32,
    xs: *const f32,
    ys: *const f32,
    zs: *const f32,
    out: *mut f32,
    count: usize,
) -> bool {
    if let Some(ref mutex) = gpu_state().engine {
        if let Ok(mut eng) = mutex.lock() {
            return eng.execute_perlin_f32(perm512, xo, yo, zo, xs, ys, zs, out, count);
        }
    }
    false
}
