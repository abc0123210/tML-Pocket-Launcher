mod cache;

use cache::{LiveBudget, OriginalData};
use std::collections::{BTreeMap, HashSet, VecDeque};
#[cfg(any(unix, test))]
use std::ffi::CString;
use std::ffi::{c_void, CStr};
use std::fs::{self, File};
use std::io::{Read, Write};
#[cfg(any(unix, target_pointer_width = "32"))]
use std::mem::offset_of;
use std::mem::{align_of, size_of};
use std::os::raw::{c_char, c_int, c_uint, c_ulong};
#[cfg(unix)]
use std::os::unix::io::FromRawFd;
use std::path::{Path, PathBuf};
use std::ptr;
use std::slice;
#[cfg(not(target_os = "android"))]
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};

const BLOCK_DIM: usize = 6;
const MULTI_THREAD_PIXEL_THRESHOLD: usize = 65_536; // >= 256x256 benefits from parallel ASTC encoding
const CACHE_BUDGET: usize = 384 * 1024 * 1024;
const SPOOL_BUDGET: u64 = 384 * 1024 * 1024;
const MAX_BG_CACHE_QUEUE_BYTES: usize = 16 * 1024 * 1024;
const MAX_BG_CACHE_QUEUE_ITEMS: usize = 16;
const MAGIC: [u8; 4] = *b"TA62";
const HEADER_SIZE: usize = 4 + 8 * 2 + 4 * 2; // 28 bytes

const ASTCENC_SUCCESS: c_int = 0;
const ASTCENC_PRF_LDR: c_int = 1;
const ASTCENC_PRE_FASTEST: f32 = 0.0;
const ASTCENC_TYPE_U8: c_int = 0;
const ASTCENC_SWZ_R: c_int = 0;
const ASTCENC_SWZ_G: c_int = 1;
const ASTCENC_SWZ_B: c_int = 2;
const ASTCENC_SWZ_A: c_int = 3;

const Z_OK: c_int = 0;
const Z_STREAM_END: c_int = 1;
const Z_NO_FLUSH: c_int = 0;
const Z_BEST_SPEED: c_int = 1;
const ZLIB_VERSION_BYTES: &[u8] = b"1.2.8\0";

#[repr(C)]
struct AstcencContext {
    _private: [u8; 0],
}

#[repr(C)]
struct AstcencSwizzle {
    r: c_int,
    g: c_int,
    b: c_int,
    a: c_int,
}

#[repr(C)]
struct AstcencConfig {
    profile: c_int,
    flags: c_uint,
    block_x: c_uint,
    block_y: c_uint,
    block_z: c_uint,
    cw_r_weight: f32,
    cw_g_weight: f32,
    cw_b_weight: f32,
    cw_a_weight: f32,
    a_scale_radius: c_uint,
    rgbm_m_scale: f32,
    tune_partition_count_limit: c_uint,
    tune_2partition_index_limit: c_uint,
    tune_3partition_index_limit: c_uint,
    tune_4partition_index_limit: c_uint,
    tune_block_mode_limit: c_uint,
    tune_refinement_limit: c_uint,
    tune_candidate_limit: c_uint,
    tune_2partitioning_candidate_limit: c_uint,
    tune_3partitioning_candidate_limit: c_uint,
    tune_4partitioning_candidate_limit: c_uint,
    tune_db_limit: f32,
    tune_mse_overshoot: f32,
    tune_2partition_early_out_limit_factor: f32,
    tune_3partition_early_out_limit_factor: f32,
    tune_2plane_early_out_limit_correlation: f32,
    tune_search_mode0_enable: f32,
    progress_callback: Option<unsafe extern "C" fn(f32)>,
}

#[repr(C)]
struct AstcencImage {
    dim_x: c_uint,
    dim_y: c_uint,
    dim_z: c_uint,
    data_type: c_int,
    data: *mut *mut c_void,
}

#[repr(C)]
struct ZStream {
    next_in: *const u8,
    avail_in: c_uint,
    total_in: c_ulong,
    next_out: *mut u8,
    avail_out: c_uint,
    total_out: c_ulong,
    msg: *const c_char,
    state: *mut c_void,
    zalloc: *mut c_void,
    zfree: *mut c_void,
    opaque: *mut c_void,
    data_type: c_int,
    adler: c_ulong,
    reserved: c_ulong,
}

#[cfg(target_pointer_width = "64")]
const _: () = {
    assert!(size_of::<AstcencConfig>() == 120);
    assert!(align_of::<AstcencConfig>() == 8);
    assert!(size_of::<AstcencImage>() == 24);
    assert!(size_of::<AstcencSwizzle>() == 16);
};

// On LP64 Unix/Android targets c_ulong is 8 bytes (ZStream = 112B); Windows x64 is LLP64 (c_ulong = 4B).
#[cfg(all(target_pointer_width = "64", unix))]
const _: () = {
    assert!(size_of::<ZStream>() == 112);
    assert!(align_of::<ZStream>() == 8);
    assert!(offset_of!(ZStream, next_in) == 0);
    assert!(offset_of!(ZStream, avail_in) == 8);
    assert!(offset_of!(ZStream, next_out) == 24);
    assert!(offset_of!(ZStream, avail_out) == 32);
};

#[cfg(target_pointer_width = "32")]
const _: () = {
    assert!(size_of::<AstcencConfig>() == 112);
    assert!(align_of::<AstcencConfig>() == 4);
    assert!(size_of::<AstcencImage>() == 20);
    assert!(size_of::<AstcencSwizzle>() == 16);
    assert!(size_of::<ZStream>() == 56);
    assert!(align_of::<ZStream>() == 4);
    assert!(offset_of!(ZStream, next_in) == 0);
    assert!(offset_of!(ZStream, avail_in) == 4);
    assert!(offset_of!(ZStream, next_out) == 12);
    assert!(offset_of!(ZStream, avail_out) == 16);
};

extern "C" {
    fn malloc(size: usize) -> *mut c_void;
    fn free(ptr: *mut c_void);
    #[cfg(unix)]
    fn mkstemp(template: *mut c_char) -> c_int;
    #[cfg(unix)]
    fn unlink(path: *const c_char) -> c_int;
    #[cfg(unix)]
    fn close(fd: c_int) -> c_int;
}

#[cfg(target_os = "android")]
extern "C" {
    fn pthread_self() -> c_ulong;
    fn pthread_setname_np(thread: c_ulong, name: *const c_char) -> c_int;
    fn SDL_GetHintBoolean(name: *const c_char, default_value: bool) -> bool;

    fn astcenc_config_init(
        profile: c_int,
        block_x: c_uint,
        block_y: c_uint,
        block_z: c_uint,
        quality: f32,
        flags: c_uint,
        config: *mut AstcencConfig,
    ) -> c_int;
    fn astcenc_context_alloc(
        config: *const AstcencConfig,
        thread_count: c_uint,
        context: *mut *mut AstcencContext,
        parent_context: *const AstcencContext,
    ) -> c_int;
    fn astcenc_compress_image(
        context: *mut AstcencContext,
        image: *mut AstcencImage,
        swizzle: *const AstcencSwizzle,
        data_out: *mut u8,
        data_len: usize,
        thread_index: c_uint,
    ) -> c_int;
    fn astcenc_compress_reset(context: *mut AstcencContext) -> c_int;
    fn astcenc_context_free(context: *mut AstcencContext);

    fn crc32(crc: c_ulong, buf: *const u8, len: c_uint) -> c_ulong;
    fn compressBound(source_len: c_ulong) -> c_ulong;
    fn compress2(
        dest: *mut u8,
        dest_len: *mut c_ulong,
        source: *const u8,
        source_len: c_ulong,
        level: c_int,
    ) -> c_int;
    fn uncompress(
        dest: *mut u8,
        dest_len: *mut c_ulong,
        source: *const u8,
        source_len: c_ulong,
    ) -> c_int;
    fn inflateInit_(strm: *mut ZStream, version: *const c_char, stream_size: c_int) -> c_int;
    fn inflate(strm: *mut ZStream, flush: c_int) -> c_int;
    fn inflateEnd(strm: *mut ZStream) -> c_int;
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
mod stubs {
    use super::*;
    pub static TEST_GAMEPLAY_CACHE_ONLY: AtomicBool = AtomicBool::new(false);

    pub unsafe fn SDL_GetHintBoolean(name: *const c_char, default_value: bool) -> bool {
        if !name.is_null() {
            if let Ok("TML_ASTC_GAMEPLAY_CACHE_ONLY") = CStr::from_ptr(name).to_str() {
                return TEST_GAMEPLAY_CACHE_ONLY.load(Ordering::Acquire);
            }
        }
        default_value
    }

    pub unsafe fn astcenc_config_init(
        _p: c_int,
        _bx: c_uint,
        _by: c_uint,
        _bz: c_uint,
        _q: f32,
        _f: c_uint,
        _c: *mut AstcencConfig,
    ) -> c_int {
        ASTCENC_SUCCESS
    }
    pub unsafe fn astcenc_context_alloc(
        _c: *const AstcencConfig,
        _t: c_uint,
        out: *mut *mut AstcencContext,
        _p: *const AstcencContext,
    ) -> c_int {
        if !out.is_null() {
            *out = 1usize as *mut AstcencContext;
        }
        ASTCENC_SUCCESS
    }
    pub unsafe fn astcenc_compress_image(
        _c: *mut AstcencContext,
        image: *mut AstcencImage,
        _s: *const AstcencSwizzle,
        data_out: *mut u8,
        data_len: usize,
        thread_index: c_uint,
    ) -> c_int {
        if thread_index == 0 && !data_out.is_null() && data_len > 0 {
            let seed =
                if !image.is_null() && !(*image).data.is_null() && !(*(*image).data).is_null() {
                    *((*(*image).data) as *const u8)
                } else {
                    0x5Au8
                };
            let out = slice::from_raw_parts_mut(data_out, data_len);
            for (i, b) in out.iter_mut().enumerate() {
                *b = seed.wrapping_add((i as u8).wrapping_mul(31));
            }
        }
        ASTCENC_SUCCESS
    }
    pub unsafe fn astcenc_compress_reset(_c: *mut AstcencContext) -> c_int {
        0
    }
    pub unsafe fn astcenc_context_free(_c: *mut AstcencContext) {}
    pub unsafe fn crc32(crc: c_ulong, buf: *const u8, len: c_uint) -> c_ulong {
        if buf.is_null() || len == 0 {
            return crc;
        }
        let mut h: u32 = (crc as u32) ^ 0x811c_9dc5;
        for &b in slice::from_raw_parts(buf, len as usize) {
            h ^= b as u32;
            h = h.wrapping_mul(0x0100_0193);
        }
        h as c_ulong
    }
    pub unsafe fn compressBound(source_len: c_ulong) -> c_ulong {
        source_len + (source_len >> 12) + 16
    }
    pub unsafe fn compress2(
        dest: *mut u8,
        dest_len: *mut c_ulong,
        source: *const u8,
        source_len: c_ulong,
        _lv: c_int,
    ) -> c_int {
        if dest.is_null() || dest_len.is_null() || source.is_null() || *dest_len < source_len {
            return -1;
        }
        ptr::copy_nonoverlapping(source, dest, source_len as usize);
        *dest_len = source_len;
        Z_OK
    }
    pub unsafe fn uncompress(
        dest: *mut u8,
        dest_len: *mut c_ulong,
        source: *const u8,
        source_len: c_ulong,
    ) -> c_int {
        if dest.is_null() || dest_len.is_null() || source.is_null() || *dest_len < source_len {
            return -1;
        }
        ptr::copy_nonoverlapping(source, dest, source_len as usize);
        *dest_len = source_len;
        Z_OK
    }
    pub unsafe fn inflateInit_(_st: *mut ZStream, _v: *const c_char, _sz: c_int) -> c_int {
        -1
    }
    pub unsafe fn inflate(_st: *mut ZStream, _f: c_int) -> c_int {
        -1
    }
    pub unsafe fn inflateEnd(_st: *mut ZStream) -> c_int {
        0
    }
}
#[cfg(not(target_os = "android"))]
use stubs::*;

#[inline]
fn is_gameplay_cache_only() -> bool {
    unsafe {
        SDL_GetHintBoolean(
            b"TML_ASTC_GAMEPLAY_CACHE_ONLY\0".as_ptr() as *const c_char,
            false,
        )
    }
}

#[inline]
const fn mix64(mut x: u64) -> u64 {
    x ^= x >> 30;
    x = x.wrapping_mul(0xbf58_476d_1ce4_e5b9);
    x ^= x >> 27;
    x = x.wrapping_mul(0x94d0_49bb_1331_11eb);
    x ^ (x >> 31)
}

pub fn compute_content_hash(data: &[u8], width: i32, height: i32) -> [u64; 2] {
    let size = data.len();
    let mut h1 = 0x9e37_79b9_7f4a_7c15u64 ^ ((width as u64) << 32) ^ (height as u64);
    let mut h2 = 0xc2b2_ae3d_27d4_eb4fu64 ^ (size as u64);

    let mut i = 0usize;
    while i + 16 <= size {
        let a = u64::from_ne_bytes(data[i..i + 8].try_into().unwrap());
        let b = u64::from_ne_bytes(data[i + 8..i + 16].try_into().unwrap());
        h1 = mix64(h1 ^ a).wrapping_add(b.wrapping_mul(0x9e37_79b1_85eb_ca87));
        h2 = mix64(h2 ^ b).wrapping_add(a.wrapping_mul(0xc2b2_ae3d_27d4_eb4f));
        i += 16;
    }
    while i + 8 <= size {
        let a = u64::from_ne_bytes(data[i..i + 8].try_into().unwrap());
        h1 = mix64(h1 ^ a);
        h2 = mix64(h2.wrapping_add(a));
        i += 8;
    }
    if i < size {
        let mut tail_bytes = [0u8; 8];
        let rem = size - i;
        tail_bytes[..rem].copy_from_slice(&data[i..]);
        let tail = u64::from_ne_bytes(tail_bytes);
        h1 = mix64(h1 ^ tail);
        h2 = mix64(h2 ^ tail.wrapping_mul(0x94d0_49bb_1331_11eb));
    }

    [mix64(h1 ^ (size as u64)), mix64(h2 ^ (h1 >> 17))]
}

pub fn is_full_hash_cache_stem(stem: &str) -> bool {
    match stem.rfind('-') {
        Some(dash) => (stem.len() - dash - 1) == 32,
        None => false,
    }
}

fn format_cache_path(dir: &str, width: i32, height: i32, hash: [u64; 2]) -> Option<PathBuf> {
    let mut s = String::with_capacity(dir.len() + 64);
    s.push_str(dir);
    s.push('/');
    push_usize(&mut s, width as usize);
    s.push('x');
    push_usize(&mut s, height as usize);
    s.push('-');
    push_hex16(&mut s, hash[0]);
    push_hex16(&mut s, hash[1]);
    s.push_str(".ta6");
    if s.len() < 1120 {
        Some(PathBuf::from(s))
    } else {
        None
    }
}

fn push_usize(out: &mut String, mut v: usize) {
    let mut buf = [0u8; 20];
    let mut idx = buf.len();
    if v == 0 {
        out.push('0');
        return;
    }
    while v > 0 {
        idx -= 1;
        buf[idx] = b'0' + (v % 10) as u8;
        v /= 10;
    }
    if let Ok(digits) = std::str::from_utf8(&buf[idx..]) {
        out.push_str(digits);
    }
}

fn push_hex16(out: &mut String, v: u64) {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut buf = [0u8; 16];
    for i in 0..16 {
        let shift = (15 - i) * 4;
        buf[i] = HEX[((v >> shift) & 0xf) as usize];
    }
    if let Ok(hex) = std::str::from_utf8(&buf) {
        out.push_str(hex);
    }
}

struct AstcSpool {
    file: File,
    end: u64,
    free: BTreeMap<u64, u64>,
}

#[derive(Clone, Copy)]
struct AstcJob {
    context: *mut AstcencContext,
    image: *mut AstcencImage,
    swizzle: *const AstcencSwizzle,
    blocks: *mut u8,
    block_size: usize,
    result: c_int,
}

unsafe impl Send for AstcJob {}

impl AstcJob {
    const fn empty() -> Self {
        Self {
            context: ptr::null_mut(),
            image: ptr::null_mut(),
            swizzle: ptr::null(),
            blocks: ptr::null_mut(),
            block_size: 0,
            result: ASTCENC_SUCCESS,
        }
    }
}

struct PoolState {
    active_job: AstcJob,
    job_generation: u64,
    remaining_workers: u32,
    shutdown: bool,
}

struct PoolShared {
    state: Mutex<PoolState>,
    pool_cv: Condvar,
    done_cv: Condvar,
}

struct BgCacheJob {
    width: i32,
    height: i32,
    rgba: Vec<u8>,
    blk_size: usize,
    content_hash: [u64; 2],
    path: PathBuf,
}

struct BgCacheState {
    queue: VecDeque<BgCacheJob>,
    queued_bytes: usize,
    in_flight_paths: HashSet<PathBuf>,
    shutdown: bool,
}

struct BgCacheShared {
    state: Mutex<BgCacheState>,
    cv: Condvar,
}

struct EncoderInner {
    context: *mut AstcencContext,
    multi_context: *mut AstcencContext,
    cache_bytes: u64,
}

unsafe impl Send for EncoderInner {}

pub struct TmlAstcEncoder {
    inner: Arc<Mutex<EncoderInner>>,
    pool: Arc<PoolShared>,
    workers: Vec<JoinHandle<()>>,
    bg_cache: Arc<BgCacheShared>,
    bg_worker: Mutex<Option<JoinHandle<()>>>,
    directory: String,
    live: Arc<Mutex<LiveBudget>>,
    spool: Option<Arc<Mutex<AstcSpool>>>,
}

pub struct TmlAstcOriginal {
    width: i32,
    height: i32,
    data: OriginalData,
}

fn enqueue_bg_cache_job(
    enc: &TmlAstcEncoder,
    width: i32,
    height: i32,
    rgba_slice: &[u8],
    blk_size: usize,
    content_hash: [u64; 2],
    path: PathBuf,
) {
    if enc.directory.is_empty()
        || rgba_slice.is_empty()
        || rgba_slice.len() > MAX_BG_CACHE_QUEUE_BYTES
    {
        return;
    }

    {
        let mut guard = match enc.bg_cache.state.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        if guard.shutdown
            || guard.queue.len() >= MAX_BG_CACHE_QUEUE_ITEMS
            || guard.queued_bytes.saturating_add(rgba_slice.len()) > MAX_BG_CACHE_QUEUE_BYTES
            || guard.in_flight_paths.contains(&path)
        {
            return;
        }
        let mut rgba = Vec::new();
        if rgba.try_reserve_exact(rgba_slice.len()).is_err() {
            return;
        }
        rgba.extend_from_slice(rgba_slice);
        guard.queued_bytes = guard.queued_bytes.saturating_add(rgba.len());
        guard.in_flight_paths.insert(path.clone());
        guard.queue.push_back(BgCacheJob {
            width,
            height,
            rgba,
            blk_size,
            content_hash,
            path,
        });
    }

    {
        let mut worker_slot = match enc.bg_worker.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        if worker_slot.is_none() {
            let bg_shared = Arc::clone(&enc.bg_cache);
            let inner_shared = Arc::clone(&enc.inner);
            if let Ok(handle) = thread::Builder::new().spawn(move || {
                #[cfg(target_os = "android")]
                unsafe {
                    pthread_setname_np(pthread_self(), b"tml-astc-bg\0".as_ptr() as *const c_char);
                }
                bg_cache_worker_loop(bg_shared, inner_shared);
            }) {
                *worker_slot = Some(handle);
            }
        }
    }
    enc.bg_cache.cv.notify_one();
}

fn bg_cache_worker_loop(bg: Arc<BgCacheShared>, inner_mutex: Arc<Mutex<EncoderInner>>) {
    let mut bg_ctx: *mut AstcencContext = ptr::null_mut();
    unsafe {
        let mut config: AstcencConfig = std::mem::zeroed();
        if astcenc_config_init(
            ASTCENC_PRF_LDR,
            BLOCK_DIM as c_uint,
            BLOCK_DIM as c_uint,
            1,
            ASTCENC_PRE_FASTEST,
            0,
            &mut config,
        ) == ASTCENC_SUCCESS
        {
            let _ = astcenc_context_alloc(&config, 1, &mut bg_ctx, ptr::null());
        }
    }

    loop {
        let job = {
            let mut guard = match bg.state.lock() {
                Ok(g) => g,
                Err(e) => e.into_inner(),
            };
            while !guard.shutdown && guard.queue.is_empty() {
                guard = match bg.cv.wait(guard) {
                    Ok(g) => g,
                    Err(e) => e.into_inner(),
                };
            }
            if guard.shutdown && guard.queue.is_empty() {
                break;
            }
            let Some(job) = guard.queue.pop_front() else {
                continue;
            };
            guard.queued_bytes = guard.queued_bytes.saturating_sub(job.rgba.len());
            job
        };

        // A miss can also mean that an existing entry failed validation.
        if !bg_ctx.is_null() {
            let max_compressed = unsafe { compressBound(job.rgba.len() as c_ulong) as usize };
            let mut zipped = Vec::new();
            let mut blocks = Vec::new();
            if zipped.try_reserve_exact(max_compressed).is_ok()
                && blocks.try_reserve_exact(job.blk_size).is_ok()
            {
                zipped.resize(max_compressed, 0);
                blocks.resize(job.blk_size, 0);
                let mut dest_len = max_compressed as c_ulong;
                let zrc = unsafe {
                    compress2(
                        zipped.as_mut_ptr(),
                        &mut dest_len,
                        job.rgba.as_ptr(),
                        job.rgba.len() as c_ulong,
                        Z_BEST_SPEED,
                    )
                };
                if zrc == Z_OK {
                    zipped.truncate(dest_len as usize);
                    let mut planes = [job.rgba.as_ptr() as *mut c_void];
                    let mut image = AstcencImage {
                        dim_x: job.width as c_uint,
                        dim_y: job.height as c_uint,
                        dim_z: 1,
                        data_type: ASTCENC_TYPE_U8,
                        data: planes.as_mut_ptr(),
                    };
                    let swizzle = AstcencSwizzle {
                        r: ASTCENC_SWZ_R,
                        g: ASTCENC_SWZ_G,
                        b: ASTCENC_SWZ_B,
                        a: ASTCENC_SWZ_A,
                    };
                    let err = unsafe {
                        let rc = astcenc_compress_image(
                            bg_ctx,
                            &mut image,
                            &swizzle,
                            blocks.as_mut_ptr(),
                            blocks.len(),
                            0,
                        );
                        astcenc_compress_reset(bg_ctx);
                        rc
                    };
                    if err == ASTCENC_SUCCESS {
                        let mut inner = match inner_mutex.lock() {
                            Ok(g) => g,
                            Err(e) => e.into_inner(),
                        };
                        let _ =
                            save_blocks(&mut inner, &job.path, job.content_hash, &blocks, &zipped);
                    }
                }
            }
        }

        let mut guard = match bg.state.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        guard.in_flight_paths.remove(&job.path);
    }

    if !bg_ctx.is_null() {
        unsafe { astcenc_context_free(bg_ctx) };
    }
}

fn read_header(file: &mut File) -> Option<([u8; 4], [u64; 2], u32, u32)> {
    let mut hdr = [0u8; HEADER_SIZE];
    file.read_exact(&mut hdr).ok()?;
    let magic = [hdr[0], hdr[1], hdr[2], hdr[3]];
    let h0 = u64::from_ne_bytes(hdr[4..12].try_into().ok()?);
    let h1 = u64::from_ne_bytes(hdr[12..20].try_into().ok()?);
    let checksum = u32::from_ne_bytes(hdr[20..24].try_into().ok()?);
    let compressed_size = u32::from_ne_bytes(hdr[24..28].try_into().ok()?);
    Some((magic, [h0, h1], checksum, compressed_size))
}

fn load_blocks(
    path: &Path,
    expected_hash: [u64; 2],
    blocks: &mut [u8],
    rgba_size: usize,
) -> Option<(usize, File)> {
    let mut file = cache::open(path).ok()?;
    let (magic, stored_hash, checksum, stored_compressed_size) = read_header(&mut file)?;
    let size = stored_compressed_size as usize;
    let bound = unsafe { compressBound(rgba_size as c_ulong) } as usize;
    let expected = HEADER_SIZE.checked_add(blocks.len())?.checked_add(size)?;
    let metadata = file.metadata().ok()?;
    if magic != MAGIC
        || stored_hash != expected_hash
        || size == 0
        || bound < rgba_size
        || size > bound
        || expected > CACHE_BUDGET
        || metadata.len() != expected as u64
    {
        return None;
    }
    file.read_exact(blocks).ok()?;
    let actual_crc = unsafe { crc32(0, blocks.as_ptr(), blocks.len() as c_uint) } as u32;
    if actual_crc != checksum {
        return None;
    }
    cache::touch(&file, &metadata);
    Some((size, file))
}

fn save_blocks(
    inner: &mut EncoderInner,
    path: &Path,
    content_hash: [u64; 2],
    blocks: &[u8],
    zipped: &[u8],
) -> Option<File> {
    let total = HEADER_SIZE
        .checked_add(blocks.len())?
        .checked_add(zipped.len())?;
    let other_files = cache::make_room(path, total, inner.cache_bytes)?;

    let mut tmp_os = path.as_os_str().to_os_string();
    tmp_os.push(".tmp");
    let tmp_path = PathBuf::from(tmp_os);
    if tmp_path.as_os_str().len() >= 1160 {
        return None;
    }

    let checksum = unsafe { crc32(0, blocks.as_ptr(), blocks.len() as c_uint) } as u32;
    let compressed_size32 = zipped.len() as u32;
    let mut hdr = [0u8; HEADER_SIZE];
    hdr[0..4].copy_from_slice(&MAGIC);
    hdr[4..12].copy_from_slice(&content_hash[0].to_ne_bytes());
    hdr[12..20].copy_from_slice(&content_hash[1].to_ne_bytes());
    hdr[20..24].copy_from_slice(&checksum.to_ne_bytes());
    hdr[24..28].copy_from_slice(&compressed_size32.to_ne_bytes());

    let write_res = (|| -> std::io::Result<File> {
        let mut file = File::options()
            .read(true)
            .write(true)
            .create(true)
            .truncate(true)
            .open(&tmp_path)?;
        file.write_all(&hdr)?;
        file.write_all(blocks)?;
        file.write_all(zipped)?;
        file.flush()?;
        fs::rename(&tmp_path, path)?;
        Ok(file)
    })();

    if let Ok(file) = write_res {
        inner.cache_bytes = other_files + total as u64;
        return Some(file);
    }
    let _ = fs::remove_file(&tmp_path);
    None
}

#[no_mangle]
pub unsafe extern "C" fn TmlAstc_CreateEncoder(
    cache_directory: *const c_char,
    originals_on_disk: c_int,
) -> *mut TmlAstcEncoder {
    let mut config: AstcencConfig = std::mem::zeroed();
    if astcenc_config_init(
        ASTCENC_PRF_LDR,
        BLOCK_DIM as c_uint,
        BLOCK_DIM as c_uint,
        1,
        ASTCENC_PRE_FASTEST,
        0,
        &mut config,
    ) != ASTCENC_SUCCESS
    {
        return ptr::null_mut();
    }

    let mut context: *mut AstcencContext = ptr::null_mut();
    if astcenc_context_alloc(&config, 1, &mut context, ptr::null()) != ASTCENC_SUCCESS
        || context.is_null()
    {
        return ptr::null_mut();
    }

    let hw_threads = thread::available_parallelism()
        .map(|n| n.get() as u32)
        .unwrap_or(1);
    let multi_threads = (hw_threads / 2).clamp(1, 4);

    let mut multi_context: *mut AstcencContext = ptr::null_mut();
    let pool = Arc::new(PoolShared {
        state: Mutex::new(PoolState {
            active_job: AstcJob::empty(),
            job_generation: 0,
            remaining_workers: 0,
            shutdown: false,
        }),
        pool_cv: Condvar::new(),
        done_cv: Condvar::new(),
    });
    let mut workers = Vec::new();

    if multi_threads >= 2
        && astcenc_context_alloc(&config, multi_threads, &mut multi_context, ptr::null())
            == ASTCENC_SUCCESS
        && !multi_context.is_null()
    {
        workers.reserve((multi_threads - 1) as usize);
        for tid in 1..multi_threads {
            let shared = Arc::clone(&pool);
            if let Ok(handle) = thread::Builder::new().spawn(move || {
                #[cfg(target_os = "android")]
                unsafe {
                    pthread_setname_np(pthread_self(), b"tml-astc\0".as_ptr() as *const c_char);
                }
                let mut seen_gen = 0u64;
                loop {
                    let job = {
                        let mut guard = match shared.state.lock() {
                            Ok(g) => g,
                            Err(e) => e.into_inner(),
                        };
                        while !guard.shutdown && guard.job_generation == seen_gen {
                            guard = match shared.pool_cv.wait(guard) {
                                Ok(g) => g,
                                Err(e) => e.into_inner(),
                            };
                        }
                        if guard.shutdown {
                            return;
                        }
                        seen_gen = guard.job_generation;
                        guard.active_job
                    };

                    let err = astcenc_compress_image(
                        job.context,
                        job.image,
                        job.swizzle,
                        job.blocks,
                        job.block_size,
                        tid,
                    );

                    let mut guard = match shared.state.lock() {
                        Ok(g) => g,
                        Err(e) => e.into_inner(),
                    };
                    if err != ASTCENC_SUCCESS && guard.active_job.result == ASTCENC_SUCCESS {
                        guard.active_job.result = err;
                    }
                    guard.remaining_workers -= 1;
                    if guard.remaining_workers == 0 {
                        shared.done_cv.notify_one();
                    }
                }
            }) {
                workers.push(handle);
            }
        }
        if workers.len() != (multi_threads - 1) as usize {
            {
                let mut guard = match pool.state.lock() {
                    Ok(g) => g,
                    Err(e) => e.into_inner(),
                };
                guard.shutdown = true;
            }
            pool.pool_cv.notify_all();
            for w in workers.drain(..) {
                let _ = w.join();
            }
            astcenc_context_free(multi_context);
            multi_context = ptr::null_mut();
        }
    }

    let mut directory = String::new();
    let mut cache_bytes = 0u64;
    if !cache_directory.is_null() {
        if let Ok(dir_str) = CStr::from_ptr(cache_directory).to_str() {
            if !dir_str.is_empty() && dir_str.len() < 1024 {
                if let Ok(entries) = fs::read_dir(dir_str) {
                    let mut legacy_files = Vec::new();
                    let mut scan_ok = true;
                    for entry_res in entries {
                        let Ok(entry) = entry_res else {
                            scan_ok = false;
                            break;
                        };
                        let path = entry.path();
                        match cache::entry_hash_len(&path) {
                            Some(8 | 16) => legacy_files.push(path),
                            Some(32) => {
                                if let Ok(meta) = entry.metadata() {
                                    if meta.is_file() {
                                        cache_bytes = cache_bytes.saturating_add(meta.len());
                                    }
                                }
                            }
                            _ => {}
                        }
                    }
                    for legacy in legacy_files {
                        let _ = fs::remove_file(legacy);
                    }
                    if scan_ok {
                        directory = dir_str.to_string();
                    }
                }
            }
        }
    }

    #[cfg(unix)]
    let mut spool = None;
    #[cfg(not(unix))]
    let spool = None;
    #[cfg(unix)]
    if originals_on_disk != 0 && !directory.is_empty() {
        let mut tpl = String::with_capacity(directory.len() + 20);
        tpl.push_str(&directory);
        tpl.push_str("/.originals-XXXXXX");
        if let Ok(c_tpl) = CString::new(tpl) {
            let mut bytes = c_tpl.into_bytes_with_nul();
            let fd = mkstemp(bytes.as_mut_ptr() as *mut c_char);
            if fd >= 0 {
                if unlink(bytes.as_ptr() as *const c_char) == 0 {
                    let file = File::from_raw_fd(fd);
                    spool = Some(Arc::new(Mutex::new(AstcSpool {
                        file,
                        end: 0,
                        free: BTreeMap::new(),
                    })));
                } else {
                    close(fd);
                }
            }
        }
    }
    #[cfg(not(unix))]
    let _ = originals_on_disk;

    Box::into_raw(Box::new(TmlAstcEncoder {
        inner: Arc::new(Mutex::new(EncoderInner {
            context,
            multi_context,
            cache_bytes,
        })),
        pool,
        workers,
        bg_cache: Arc::new(BgCacheShared {
            state: Mutex::new(BgCacheState {
                queue: VecDeque::new(),
                queued_bytes: 0,
                in_flight_paths: HashSet::new(),
                shutdown: false,
            }),
            cv: Condvar::new(),
        }),
        bg_worker: Mutex::new(None),
        directory,
        live: Arc::default(),
        spool,
    }))
}

#[no_mangle]
pub unsafe extern "C" fn TmlAstc_DestroyEncoder(encoder: *mut TmlAstcEncoder) {
    if encoder.is_null() {
        return;
    }
    let mut enc = Box::from_raw(encoder);
    {
        let mut guard = match enc.bg_cache.state.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        guard.shutdown = true;
        guard.queue.clear();
        guard.queued_bytes = 0;
    }
    enc.bg_cache.cv.notify_all();
    let bg_handle = match enc.bg_worker.lock() {
        Ok(mut g) => g.take(),
        Err(e) => e.into_inner().take(),
    };
    if let Some(handle) = bg_handle {
        let _ = handle.join();
    }
    if !enc.workers.is_empty() {
        {
            let mut guard = match enc.pool.state.lock() {
                Ok(g) => g,
                Err(e) => e.into_inner(),
            };
            guard.shutdown = true;
        }
        enc.pool.pool_cv.notify_all();
        for w in enc.workers.drain(..) {
            let _ = w.join();
        }
    }
    let inner = match enc.inner.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    if !inner.multi_context.is_null() {
        astcenc_context_free(inner.multi_context);
    }
    if !inner.context.is_null() {
        astcenc_context_free(inner.context);
    }
}

#[no_mangle]
pub unsafe extern "C" fn TmlAstc_Encode(
    encoder: *mut TmlAstcEncoder,
    width: c_int,
    height: c_int,
    rgba: *const c_void,
    rgba_size: usize,
    blocks: *mut *mut u8,
    block_size: *mut usize,
) -> *mut TmlAstcOriginal {
    if blocks.is_null() || block_size.is_null() {
        return ptr::null_mut();
    }
    *blocks = ptr::null_mut();
    *block_size = 0;

    if encoder.is_null()
        || width <= 0
        || height <= 0
        || rgba.is_null()
        || rgba_size % 4 != 0
        || (width as u64).saturating_mul(height as u64) != (rgba_size as u64) / 4
        || rgba_size > u32::MAX as usize
    {
        return ptr::null_mut();
    }

    let tile_count = ((width as usize + BLOCK_DIM - 1) / BLOCK_DIM)
        * ((height as usize + BLOCK_DIM - 1) / BLOCK_DIM);
    let blk_size = tile_count * 16;
    *block_size = blk_size;
    if blk_size + size_of::<TmlAstcOriginal>() >= rgba_size {
        return ptr::null_mut();
    }

    let blocks_ptr = malloc(blk_size) as *mut u8;
    if blocks_ptr.is_null() {
        return ptr::null_mut();
    }
    *blocks = blocks_ptr;

    let enc = &*encoder;
    let rgba_slice = slice::from_raw_parts(rgba as *const u8, rgba_size);
    let blocks_slice = slice::from_raw_parts_mut(blocks_ptr, blk_size);

    let ram_budget = rgba_size - blk_size - size_of::<TmlAstcOriginal>();
    let finish = |file, size, zipped| {
        let data = OriginalData::retain(
            &enc.live,
            enc.spool.as_ref(),
            file,
            blk_size,
            size,
            ram_budget,
            zipped,
        );
        if let Some(data) = data {
            Box::into_raw(Box::new(TmlAstcOriginal {
                width,
                height,
                data,
            }))
        } else {
            // Returning no ASTC handle keeps the original RGBA8 texture in FNA3D.
            free(blocks_ptr as *mut c_void);
            *blocks = ptr::null_mut();
            ptr::null_mut()
        }
    };

    let mut content_hash = [0u64; 2];
    let cache_path = if !enc.directory.is_empty() {
        content_hash = compute_content_hash(rgba_slice, width, height);
        format_cache_path(&enc.directory, width, height, content_hash)
    } else {
        None
    };

    if let Some(ref path) = cache_path {
        if let Some((size, file)) = load_blocks(path, content_hash, blocks_slice, rgba_size) {
            return finish(Some(file), size, Vec::new());
        }
    }

    // #33: During active gameplay, never block the main render thread on synchronous CPU ASTC
    // encoding. Let FNA3D upload uncompressed RGBA8 immediately while pre-warming the .ta6 disk
    // cache asynchronously for subsequent launches.
    if is_gameplay_cache_only() {
        if let Some(path) = cache_path {
            enqueue_bg_cache_job(enc, width, height, rgba_slice, blk_size, content_hash, path);
        }
        free(blocks_ptr as *mut c_void);
        *blocks = ptr::null_mut();
        return ptr::null_mut();
    }

    let can_offload = cache_path.is_some() || enc.spool.is_some();
    let max_compressed = if can_offload {
        compressBound(rgba_size as c_ulong) as usize
    } else {
        ram_budget
    };

    let mut zipped = Vec::new();
    if zipped.try_reserve_exact(max_compressed).is_err() {
        free(blocks_ptr as *mut c_void);
        *blocks = ptr::null_mut();
        return ptr::null_mut();
    }
    zipped.resize(max_compressed, 0);
    let mut dest_len = max_compressed as c_ulong;
    let zrc = compress2(
        zipped.as_mut_ptr(),
        &mut dest_len,
        rgba_slice.as_ptr(),
        rgba_size as c_ulong,
        Z_BEST_SPEED,
    );
    if zrc != Z_OK {
        free(blocks_ptr as *mut c_void);
        *blocks = ptr::null_mut();
        return ptr::null_mut();
    }
    let comp_size = dest_len as usize;
    zipped.truncate(comp_size);

    let cached = {
        let mut inner = match enc.inner.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        let mut planes = [rgba as *mut c_void];
        let mut image = AstcencImage {
            dim_x: width as c_uint,
            dim_y: height as c_uint,
            dim_z: 1,
            data_type: ASTCENC_TYPE_U8,
            data: planes.as_mut_ptr(),
        };
        let swizzle = AstcencSwizzle {
            r: ASTCENC_SWZ_R,
            g: ASTCENC_SWZ_G,
            b: ASTCENC_SWZ_B,
            a: ASTCENC_SWZ_A,
        };
        let pixel_count = (width as usize) * (height as usize);
        let mut result: c_int;
        if !inner.multi_context.is_null()
            && !enc.workers.is_empty()
            && pixel_count >= MULTI_THREAD_PIXEL_THRESHOLD
        {
            {
                let mut guard = match enc.pool.state.lock() {
                    Ok(g) => g,
                    Err(e) => e.into_inner(),
                };
                guard.active_job = AstcJob {
                    context: inner.multi_context,
                    image: &mut image,
                    swizzle: &swizzle,
                    blocks: blocks_ptr,
                    block_size: blk_size,
                    result: ASTCENC_SUCCESS,
                };
                guard.remaining_workers = enc.workers.len() as u32;
                guard.job_generation = guard.job_generation.wrapping_add(1);
            }
            enc.pool.pool_cv.notify_all();
            result = astcenc_compress_image(
                inner.multi_context,
                &mut image,
                &swizzle,
                blocks_ptr,
                blk_size,
                0,
            );
            {
                let mut guard = match enc.pool.state.lock() {
                    Ok(g) => g,
                    Err(e) => e.into_inner(),
                };
                while guard.remaining_workers != 0 {
                    guard = match enc.pool.done_cv.wait(guard) {
                        Ok(g) => g,
                        Err(e) => e.into_inner(),
                    };
                }
                if result == ASTCENC_SUCCESS {
                    result = guard.active_job.result;
                }
            }
            astcenc_compress_reset(inner.multi_context);
        } else {
            result = astcenc_compress_image(
                inner.context,
                &mut image,
                &swizzle,
                blocks_ptr,
                blk_size,
                0,
            );
            astcenc_compress_reset(inner.context);
        }

        if result != ASTCENC_SUCCESS {
            free(blocks_ptr as *mut c_void);
            *blocks = ptr::null_mut();
            return ptr::null_mut();
        }

        cache_path
            .as_deref()
            .and_then(|path| save_blocks(&mut inner, path, content_hash, blocks_slice, &zipped))
    };
    finish(cached, comp_size, zipped)
}

#[no_mangle]
pub unsafe extern "C" fn TmlAstc_FreeOriginal(original: *mut TmlAstcOriginal) {
    if !original.is_null() {
        drop(Box::from_raw(original));
    }
}

#[no_mangle]
pub unsafe extern "C" fn TmlAstc_FreeBlocks(blocks: *mut u8) {
    if !blocks.is_null() {
        free(blocks as *mut c_void);
    }
}

#[no_mangle]
pub unsafe extern "C" fn TmlAstc_Read(
    original: *const TmlAstcOriginal,
    x: c_int,
    y: c_int,
    width: c_int,
    height: c_int,
    destination: *mut c_void,
    destination_size: usize,
) -> c_int {
    if original.is_null() || destination.is_null() {
        return 0;
    }
    let orig = &*original;
    if x < 0
        || y < 0
        || width <= 0
        || height <= 0
        || x > orig.width
        || y > orig.height
        || width > orig.width - x
        || height > orig.height - y
        || (width as usize).saturating_mul(height as usize) > destination_size / 4
    {
        return 0;
    }

    let mut stored: Vec<u8> = Vec::new();
    let Some(zipped_slice) = orig.data.bytes(&mut stored) else {
        return 0;
    };

    let full_bytes = (orig.width as usize) * (orig.height as usize) * 4;
    if width == orig.width && height == orig.height {
        let mut count = full_bytes as c_ulong;
        return if uncompress(
            destination as *mut u8,
            &mut count,
            zipped_slice.as_ptr(),
            zipped_slice.len() as c_ulong,
        ) == Z_OK
            && count as usize == full_bytes
        {
            1
        } else {
            0
        };
    }

    let stride = (orig.width as usize) * 4;
    let mut row = Vec::new();
    if row.try_reserve_exact(stride).is_err() {
        return 0;
    }
    row.resize(stride, 0);

    let mut stream: ZStream = std::mem::zeroed();
    stream.next_in = zipped_slice.as_ptr();
    stream.avail_in = zipped_slice.len() as c_uint;

    let mut ok = inflateInit_(
        &mut stream,
        ZLIB_VERSION_BYTES.as_ptr() as *const c_char,
        size_of::<ZStream>() as c_int,
    ) == Z_OK;

    if ok {
        let target = destination as *mut u8;
        let copy_bytes = (width as usize) * 4;
        let src_offset = (x as usize) * 4;
        for pos in 0..(y + height) {
            stream.next_out = row.as_mut_ptr();
            stream.avail_out = stride as c_uint;
            let status = inflate(&mut stream, Z_NO_FLUSH);
            if (status != Z_OK && status != Z_STREAM_END) || stream.avail_out != 0 {
                ok = false;
                break;
            }
            if pos >= y {
                let dst_offset = ((pos - y) as usize) * copy_bytes;
                ptr::copy_nonoverlapping(
                    row.as_ptr().add(src_offset),
                    target.add(dst_offset),
                    copy_bytes,
                );
            }
        }
        inflateEnd(&mut stream);
    }

    if ok {
        1
    } else {
        0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn content_hash_is_deterministic_and_sensitive() {
        let data = [
            1u8, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19,
        ];
        let h1 = compute_content_hash(&data, 4, 4);
        let h2 = compute_content_hash(&data, 4, 4);
        assert_eq!(h1, h2);
        assert_ne!(h1, compute_content_hash(&data, 4, 5));
        let mut mutated = data;
        mutated[18] ^= 1;
        assert_ne!(h1, compute_content_hash(&mutated, 4, 4));
    }

    #[test]
    fn full_hash_stem_detection_matches_cpp() {
        assert!(is_full_hash_cache_stem(
            "256x256-0123456789abcdef0123456789abcdef"
        ));
        assert!(!is_full_hash_cache_stem("256x256-01234567"));
        assert!(!is_full_hash_cache_stem("no-dash-short"));
    }

    #[test]
    fn cache_path_formatting_matches_printf() {
        let p = format_cache_path(
            "/cache",
            512,
            256,
            [0x0123_4567_89ab_cdef, 0xfedc_ba98_7654_3210],
        )
        .unwrap();
        assert_eq!(
            p.to_str().unwrap(),
            "/cache/512x256-0123456789abcdeffedcba9876543210.ta6"
        );
    }

    #[test]
    fn cache_hit_skips_spool_and_reads_exact_rgba() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        TEST_GAMEPLAY_CACHE_ONLY.store(false, Ordering::Release);
        let dir = std::env::temp_dir().join(format!("tml-astc-test-hit-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let c_dir = CString::new(dir.to_str().unwrap()).unwrap();

        let width = 64;
        let height = 64;
        let rgba: Vec<u8> = (0..(width * height * 4))
            .map(|i| ((i * 7 + 13) & 0xFF) as u8)
            .collect();

        unsafe {
            let enc = TmlAstc_CreateEncoder(c_dir.as_ptr(), 1);
            assert!(!enc.is_null());

            // 1. Cache miss: saves .ta6 file, does not duplicate into spool.
            let mut blocks: *mut u8 = ptr::null_mut();
            let mut block_size: usize = 0;
            let orig1 = TmlAstc_Encode(
                enc,
                width as c_int,
                height as c_int,
                rgba.as_ptr() as *const c_void,
                rgba.len(),
                &mut blocks,
                &mut block_size,
            );
            assert!(!orig1.is_null());
            assert!(!blocks.is_null());
            assert!(block_size > 0);
            assert!(matches!((*orig1).data.backing, cache::Backing::Cached(..)));
            TmlAstc_FreeBlocks(blocks);

            // 2. Cache hit: loads blocks without writing to spool, TmlAstc_Read returns exact RGBA.
            let mut blocks2: *mut u8 = ptr::null_mut();
            let mut block_size2: usize = 0;
            let orig2 = TmlAstc_Encode(
                enc,
                width as c_int,
                height as c_int,
                rgba.as_ptr() as *const c_void,
                rgba.len(),
                &mut blocks2,
                &mut block_size2,
            );
            assert!(!orig2.is_null());
            assert!(!blocks2.is_null());
            assert_eq!(block_size2, block_size);
            assert!(matches!((*orig2).data.backing, cache::Backing::Cached(..)));

            fs::remove_file(
                format_cache_path(
                    dir.to_str().unwrap(),
                    width,
                    height,
                    compute_content_hash(&rgba, width, height),
                )
                .unwrap(),
            )
            .unwrap();
            let mut out = vec![0u8; rgba.len()];
            assert_eq!(
                TmlAstc_Read(
                    orig1,
                    0,
                    0,
                    width,
                    height,
                    out.as_mut_ptr().cast(),
                    out.len()
                ),
                1
            );
            assert_eq!(out, rgba);
            TmlAstc_FreeOriginal(orig1);
            out.fill(0);
            let read_ok = TmlAstc_Read(
                orig2,
                0,
                0,
                width as c_int,
                height as c_int,
                out.as_mut_ptr() as *mut c_void,
                out.len(),
            );
            assert_eq!(read_ok, 1);
            assert_eq!(out, rgba);

            TmlAstc_FreeBlocks(blocks2);
            TmlAstc_FreeOriginal(orig2);
            TmlAstc_DestroyEncoder(enc);
        }
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn gameplay_cache_only_returns_null_on_miss_and_hits_after_bg_warm() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = std::env::temp_dir().join(format!("tml-astc-test-bg-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let c_dir = CString::new(dir.to_str().unwrap()).unwrap();

        let width = 64;
        let height = 64;
        let rgba: Vec<u8> = (0..(width * height * 4))
            .map(|i| ((i * 11 + 5) & 0xFF) as u8)
            .collect();
        let hash = compute_content_hash(&rgba, width as i32, height as i32);
        let expected_path =
            format_cache_path(dir.to_str().unwrap(), width as i32, height as i32, hash).unwrap();

        unsafe {
            let enc = TmlAstc_CreateEncoder(c_dir.as_ptr(), 1);
            assert!(!enc.is_null());

            TEST_GAMEPLAY_CACHE_ONLY.store(true, Ordering::Release);
            let mut blocks: *mut u8 = ptr::null_mut();
            let mut block_size: usize = 0;
            let orig_miss = TmlAstc_Encode(
                enc,
                width as c_int,
                height as c_int,
                rgba.as_ptr() as *const c_void,
                rgba.len(),
                &mut blocks,
                &mut block_size,
            );
            assert!(
                orig_miss.is_null(),
                "Gameplay miss must not block on sync ASTC encode"
            );
            assert!(blocks.is_null());

            // Wait for background pre-cache worker to write .ta6 file.
            for _ in 0..100 {
                if expected_path.exists() {
                    break;
                }
                std::thread::sleep(std::time::Duration::from_millis(10));
            }
            assert!(
                expected_path.exists(),
                "Background worker should populate .ta6 cache file"
            );

            // Second lookup during active gameplay hits the .ta6 cache immediately.
            let orig_hit = TmlAstc_Encode(
                enc,
                width as c_int,
                height as c_int,
                rgba.as_ptr() as *const c_void,
                rgba.len(),
                &mut blocks,
                &mut block_size,
            );
            assert!(
                !orig_hit.is_null(),
                "Gameplay cache hit should return ASTC blocks"
            );
            assert!(!blocks.is_null());

            TmlAstc_FreeBlocks(blocks);
            TmlAstc_FreeOriginal(orig_hit);
            TEST_GAMEPLAY_CACHE_ONLY.store(false, Ordering::Release);
            TmlAstc_DestroyEncoder(enc);
        }
        let _ = fs::remove_dir_all(&dir);
    }

    static TEST_LOCK: Mutex<()> = Mutex::new(());
}
