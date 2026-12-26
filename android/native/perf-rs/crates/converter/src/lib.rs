pub mod adpcm;
pub mod control_art;
pub mod converter;
pub mod lzx;
pub mod reader;
pub mod unity;
pub mod xnb;

use std::ffi::{c_void, CStr, CString};
use std::os::raw::{c_char, c_int, c_uint, c_ulong};
use std::path::Path;
use std::ptr;

pub type ConvResult<T> = Result<T, String>;

#[inline]
pub fn require(cond: bool, msg: &str) -> ConvResult<()> {
    if cond {
        Ok(())
    } else {
        Err(msg.to_string())
    }
}

pub const LZ4_MAX_INPUT_SIZE: usize = 0x7e00_0000;

pub type TmlPcmSinkFn = unsafe extern "C" fn(
    pcm: *const u8,
    size: usize,
    channels: c_int,
    rate: c_int,
    userdata: *mut c_void,
) -> c_int;

#[cfg(target_os = "android")]
extern "C" {
    pub fn LZ4_compressBound(input_size: c_int) -> c_int;
    pub fn LZ4_compress_default(
        src: *const c_char,
        dst: *mut c_char,
        src_size: c_int,
        dst_capacity: c_int,
    ) -> c_int;
    pub fn LZ4_decompress_safe(
        src: *const c_char,
        dst: *mut c_char,
        compressed_size: c_int,
        dst_capacity: c_int,
    ) -> c_int;
    pub fn crc32(crc: c_ulong, buf: *const u8, len: c_uint) -> c_ulong;
    pub fn tml_decode_fsb5_stream(
        input: *const c_char,
        sink: TmlPcmSinkFn,
        userdata: *mut c_void,
        channels: *mut c_int,
        rate: *mut c_int,
    ) -> c_int;
    fn dlopen(filename: *const c_char, flags: c_int) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
mod stubs {
    use super::*;
    pub unsafe fn LZ4_compressBound(input_size: c_int) -> c_int {
        input_size + (input_size / 255) + 16
    }
    pub unsafe fn LZ4_compress_default(
        src: *const c_char,
        dst: *mut c_char,
        src_size: c_int,
        dst_capacity: c_int,
    ) -> c_int {
        // Minimal valid literal-only LZ4 block so host unit tests can exercise LZX/TexturePack.
        if src_size < 0 {
            return 0;
        }
        let n = src_size as usize;
        let mut out = Vec::with_capacity(n + 16);
        if n < 15 {
            out.push((n as u8) << 4);
        } else {
            out.push(15u8 << 4);
            let mut rem = n - 15;
            while rem >= 255 {
                out.push(255);
                rem -= 255;
            }
            out.push(rem as u8);
        }
        let src_slice = std::slice::from_raw_parts(src as *const u8, n);
        out.extend_from_slice(src_slice);
        if out.len() > dst_capacity as usize {
            return 0;
        }
        ptr::copy_nonoverlapping(out.as_ptr(), dst as *mut u8, out.len());
        out.len() as c_int
    }
    pub unsafe fn LZ4_decompress_safe(
        _src: *const c_char,
        _dst: *mut c_char,
        _compressed_size: c_int,
        _dst_capacity: c_int,
    ) -> c_int {
        -1
    }
    pub unsafe fn crc32(crc: c_ulong, buf: *const u8, len: c_uint) -> c_ulong {
        let mut c = !(crc as u32);
        let data = if buf.is_null() || len == 0 {
            &[]
        } else {
            std::slice::from_raw_parts(buf, len as usize)
        };
        for &b in data {
            c ^= b as u32;
            for _ in 0..8 {
                let mask = (c & 1).wrapping_neg();
                c = (c >> 1) ^ (0xedb8_8320 & mask);
            }
        }
        (!c) as c_ulong
    }
    pub unsafe fn tml_decode_fsb5_stream(
        _input: *const c_char,
        _sink: TmlPcmSinkFn,
        _userdata: *mut c_void,
        _channels: *mut c_int,
        _rate: *mut c_int,
    ) -> c_int {
        -1
    }
}
#[cfg(not(target_os = "android"))]
pub use stubs::*;

pub fn crc32_bytes(data: &[u8]) -> u32 {
    if data.is_empty() {
        return 0;
    }
    unsafe { crc32(0, data.as_ptr(), data.len() as c_uint) as u32 }
}

pub fn purge_native_heap() {
    #[cfg(target_os = "android")]
    unsafe {
        const M_PURGE: c_int = -101;
        #[cfg(target_pointer_width = "64")]
        const RTLD_NOW: c_int = 2;
        #[cfg(target_pointer_width = "32")]
        const RTLD_NOW: c_int = 0;
        const RTLD_NOLOAD: c_int = 4;

        let handle = dlopen(
            b"libc.so\0".as_ptr() as *const c_char,
            RTLD_NOW | RTLD_NOLOAD,
        );
        if !handle.is_null() {
            let sym = dlsym(handle, b"mallopt\0".as_ptr() as *const c_char);
            if !sym.is_null() {
                let func: unsafe extern "C" fn(c_int, c_int) -> c_int = std::mem::transmute(sym);
                let _ = func(M_PURGE, 0);
            }
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum ConversionMode {
    Legacy = 0,
    Install = 1,
    TexturePack = 2,
}

impl ConversionMode {
    pub fn from_raw(value: c_int) -> ConvResult<Self> {
        match value {
            0 => Ok(Self::Legacy),
            1 => Ok(Self::Install),
            2 => Ok(Self::TexturePack),
            _ => Err("Unknown Terraria conversion mode".to_string()),
        }
    }
}

/// Progress callback invoked from Rust into JNI.
/// Return: 1 = continue, 0 = cancelled, <0 = JNI exception already pending.
pub type RsProgressFn = unsafe extern "C" fn(
    stage: *const c_char,
    current: c_int,
    total: c_int,
    userdata: *mut c_void,
) -> c_int;

pub struct ProgressReporter<'a> {
    cb: &'a mut dyn FnMut(&str, i32, i32) -> ConvResult<()>,
}

impl<'a> ProgressReporter<'a> {
    pub fn new(cb: &'a mut dyn FnMut(&str, i32, i32) -> ConvResult<()>) -> Self {
        Self { cb }
    }

    pub fn report(&mut self, stage: &str, current: usize, total: usize) -> ConvResult<()> {
        (self.cb)(stage, current as i32, total as i32)
    }
}

#[no_mangle]
pub unsafe extern "C" fn rs_terraria_convert(
    workspace: *const c_char,
    output: *const c_char,
    mode: c_int,
    progress_cb: Option<RsProgressFn>,
    userdata: *mut c_void,
    out_report: *mut *mut c_char,
    out_error: *mut *mut c_char,
) -> c_int {
    if !out_report.is_null() {
        *out_report = ptr::null_mut();
    }
    if !out_error.is_null() {
        *out_error = ptr::null_mut();
    }

    let result = (|| -> ConvResult<String> {
        require(
            !workspace.is_null() && !output.is_null(),
            "Unable to read converter path",
        )?;
        let ws = CStr::from_ptr(workspace)
            .to_str()
            .map_err(|_| "Unable to read converter path".to_string())?;
        let out = CStr::from_ptr(output)
            .to_str()
            .map_err(|_| "Unable to read converter path".to_string())?;
        let conv_mode = ConversionMode::from_raw(mode)?;

        let mut cb_wrapper = |stage: &str, current: i32, total: i32| -> ConvResult<()> {
            if let Some(cb) = progress_cb {
                let c_stage = CString::new(stage)
                    .map_err(|_| "Unable to report conversion progress".to_string())?;
                let rc = cb(c_stage.as_ptr(), current, total, userdata);
                if rc < 0 {
                    return Err("Conversion progress callback failed".to_string());
                }
                if rc == 0 {
                    return Err("Mobile Terraria conversion cancelled".to_string());
                }
            }
            Ok(())
        };
        let mut progress = ProgressReporter::new(&mut cb_wrapper);
        converter::convert(Path::new(ws), Path::new(out), &mut progress, conv_mode)
    })();

    match result {
        Ok(report) => {
            if !out_report.is_null() {
                if let Ok(cstr) = CString::new(report) {
                    *out_report = cstr.into_raw();
                }
            }
            0
        }
        Err(err) => {
            if !out_error.is_null() {
                let sanitized = err.replace('\0', " ");
                if let Ok(cstr) = CString::new(sanitized) {
                    *out_error = cstr.into_raw();
                }
            }
            -1
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn rs_terraria_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(CString::from_raw(ptr));
    }
}
