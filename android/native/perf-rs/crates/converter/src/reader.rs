use std::cell::RefCell;
use std::collections::HashSet;
use std::ffi::{c_void, CString};
use std::fs::{self, File};
use std::io::{BufWriter, Write};
use std::os::raw::{c_char, c_int, c_long};
use std::path::Path;
use std::ptr;
use std::slice;

use crate::{require, ConvResult};

const O_RDONLY: c_int = 0;
const PROT_READ: c_int = 1;
const MAP_PRIVATE: c_int = 2;
const MAP_FAILED: *mut c_void = usize::MAX as *mut c_void;
const MADV_SEQUENTIAL: c_int = 2;
const MADV_DONTNEED: c_int = 4;

extern "C" {
    fn open(path: *const c_char, oflag: c_int, ...) -> c_int;
    fn close(fd: c_int) -> c_int;
    fn mmap(
        addr: *mut c_void,
        length: usize,
        prot: c_int,
        flags: c_int,
        fd: c_int,
        offset: c_long,
    ) -> *mut c_void;
    fn munmap(addr: *mut c_void, length: usize) -> c_int;
    fn madvise(addr: *mut c_void, length: usize, advice: c_int) -> c_int;
}

pub fn slice_bytes(bytes: &[u8], offset: u64, size: u64) -> ConvResult<&[u8]> {
    let total = bytes.len() as u64;
    require(
        offset <= total && size <= total - offset,
        "Truncated resource data",
    )?;
    let start = offset as usize;
    let end = start + size as usize;
    Ok(&bytes[start..end])
}

pub struct Reader<'a> {
    pub bytes: &'a [u8],
    pub pos: usize,
    pub big: bool,
}

impl<'a> Reader<'a> {
    pub fn new(bytes: &'a [u8]) -> Self {
        Self {
            bytes,
            pos: 0,
            big: false,
        }
    }

    pub fn with_pos(bytes: &'a [u8], pos: usize) -> Self {
        Self {
            bytes,
            pos,
            big: false,
        }
    }

    pub fn big_endian(bytes: &'a [u8], pos: usize) -> Self {
        Self {
            bytes,
            pos,
            big: true,
        }
    }

    pub fn take(&mut self, count: usize) -> ConvResult<&'a [u8]> {
        let data = slice_bytes(self.bytes, self.pos as u64, count as u64)?;
        self.pos += count;
        Ok(data)
    }

    pub fn read_u8(&mut self) -> ConvResult<u8> {
        Ok(self.take(1)?[0])
    }

    pub fn read_u16(&mut self) -> ConvResult<u16> {
        let b: [u8; 2] = self.take(2)?.try_into().unwrap();
        Ok(if self.big {
            u16::from_be_bytes(b)
        } else {
            u16::from_le_bytes(b)
        })
    }

    pub fn read_i16(&mut self) -> ConvResult<i16> {
        Ok(self.read_u16()? as i16)
    }

    pub fn read_u32(&mut self) -> ConvResult<u32> {
        let b: [u8; 4] = self.take(4)?.try_into().unwrap();
        Ok(if self.big {
            u32::from_be_bytes(b)
        } else {
            u32::from_le_bytes(b)
        })
    }

    pub fn read_i32(&mut self) -> ConvResult<i32> {
        Ok(self.read_u32()? as i32)
    }

    pub fn read_u64(&mut self) -> ConvResult<u64> {
        let b: [u8; 8] = self.take(8)?.try_into().unwrap();
        Ok(if self.big {
            u64::from_be_bytes(b)
        } else {
            u64::from_le_bytes(b)
        })
    }

    pub fn align(&mut self, boundary: usize) -> ConvResult<()> {
        let pad = (boundary - (self.pos % boundary)) % boundary;
        self.take(pad)?;
        Ok(())
    }

    pub fn c_string(&mut self) -> ConvResult<String> {
        require(self.pos < self.bytes.len(), "Truncated resource string")?;
        let rest = &self.bytes[self.pos..];
        let len = rest
            .iter()
            .position(|&b| b == 0)
            .ok_or_else(|| "Truncated resource data".to_string())?;
        let data = self.take(len)?;
        self.take(1)?;
        Ok(String::from_utf8_lossy(data).into_owned())
    }

    pub fn aligned_string(&mut self) -> ConvResult<String> {
        let len = self.read_u32()? as usize;
        let data = self.take(len)?;
        self.align(4)?;
        Ok(String::from_utf8_lossy(data).into_owned())
    }
}

#[inline]
pub fn put_le(out: &mut Vec<u8>, value: u64, count: usize) {
    for i in 0..count {
        out.push((value >> (i * 8)) as u8);
    }
}

pub fn ensure_parent_dir(parent: &Path) -> ConvResult<()> {
    if parent.as_os_str().is_empty() {
        return Ok(());
    }
    thread_local! {
        static CREATED: RefCell<HashSet<String>> = RefCell::new(HashSet::new());
    }
    let key = parent.to_string_lossy().into_owned();
    let already = CREATED.with(|cell| {
        let mut set = cell.borrow_mut();
        if set.len() > 256 {
            set.clear();
        }
        set.contains(&key)
    });
    if already {
        return Ok(());
    }
    fs::create_dir_all(parent).map_err(|e| format!("Could not create directory: {e}"))?;
    CREATED.with(|cell| {
        cell.borrow_mut().insert(key);
    });
    Ok(())
}

pub fn output_file(path: &Path) -> ConvResult<BufWriter<File>> {
    let file = File::create(path).map_err(|e| format!("Could not create output file: {e}"))?;
    Ok(BufWriter::with_capacity(64 * 1024, file))
}

pub fn save_file(path: &Path, data: &[u8]) -> ConvResult<()> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent).map_err(|e| format!("Could not create directory: {e}"))?;
        }
    }
    let mut writer = output_file(path)?;
    writer
        .write_all(data)
        .and_then(|_| writer.flush())
        .map_err(|e| format!("Could not write output file: {e}"))?;
    Ok(())
}

pub struct MappedFile {
    ptr: *mut u8,
    len: usize,
}

impl MappedFile {
    pub fn open(path: &Path) -> ConvResult<Self> {
        let meta = fs::metadata(path).map_err(|e| format!("Unable to open Unity data: {e}"))?;
        let size = meta.len();
        require(
            size > 0 && size <= (1u64 << 31),
            "Unsupported Unity file size",
        )?;
        let c_path = CString::new(path.to_string_lossy().as_bytes())
            .map_err(|_| "Unable to open Unity data".to_string())?;
        let fd = unsafe { open(c_path.as_ptr(), O_RDONLY) };
        require(fd >= 0, "Unable to open Unity data")?;
        let mapped = unsafe {
            mmap(
                ptr::null_mut(),
                size as usize,
                PROT_READ,
                MAP_PRIVATE,
                fd,
                0,
            )
        };
        unsafe { close(fd) };
        require(
            mapped != MAP_FAILED && !mapped.is_null(),
            "Unable to map Unity data",
        )?;
        Ok(Self {
            ptr: mapped as *mut u8,
            len: size as usize,
        })
    }

    #[inline]
    pub fn bytes(&self) -> &[u8] {
        if self.len == 0 {
            &[]
        } else {
            unsafe { slice::from_raw_parts(self.ptr, self.len) }
        }
    }

    pub fn advise_sequential(&self) {
        if self.len > 0 {
            unsafe {
                madvise(self.ptr as *mut c_void, self.len, MADV_SEQUENTIAL);
            }
        }
    }
}

impl Drop for MappedFile {
    fn drop(&mut self) {
        if self.len > 0 && !self.ptr.is_null() {
            unsafe {
                madvise(self.ptr as *mut c_void, self.len, MADV_DONTNEED);
                munmap(self.ptr as *mut c_void, self.len);
            }
        }
    }
}

#[derive(Clone)]
pub struct Image {
    pub width: i32,
    pub height: i32,
    pub rgba: Vec<u8>,
}

impl Image {
    pub fn new(width: i32, height: i32) -> ConvResult<Self> {
        require(
            width > 0 && height > 0 && (width as u64) * (height as u64) <= 8192u64 * 8192,
            "Unsupported texture dimensions",
        )?;
        let len = (width as usize) * (height as usize) * 4;
        Ok(Self {
            width,
            height,
            rgba: vec![0u8; len],
        })
    }

    #[inline]
    pub fn offset(&self, x: i32, y: i32) -> usize {
        ((y as usize) * (self.width as usize) + (x as usize)) * 4
    }
}
