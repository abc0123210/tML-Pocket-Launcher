//! Adapted from DroidDeck, waylandcomp/src/gpu_clock_pin.c (GPL-3.0).
//! Pins Adreno KGSL clocks using a lightweight PWR_CONSTRAINT NOP submission loop.

use std::ffi::c_void;
use std::mem::size_of;
use std::os::raw::{c_int, c_long, c_uint, c_ulong};
use std::ptr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Condvar, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use crate::log;

const KGSL_CONTEXT_NO_GMEM_ALLOC: c_uint = 0x0000_0002;
const KGSL_CONTEXT_PREAMBLE: c_uint = 0x0000_0010;
const KGSL_CONTEXT_PWR_CONSTRAINT: c_uint = 0x0000_0800;

const KGSL_CMDBATCH_PWR_CONSTRAINT: u64 = 0x0000_0800;
const KGSL_CMDLIST_IB: c_uint = 0x0000_0001;

const KGSL_PROP_DEVICE_INFO: c_uint = 0x1;
const KGSL_PROP_PWR_CONSTRAINT: c_uint = 0x12;

const KGSL_CONSTRAINT_PWRLEVEL: c_uint = 1;
const KGSL_CONSTRAINT_PWR_MAX: c_uint = 1;
const KGSL_GPUMEM_CACHE_CLEAN: c_uint = 1 << 0;

// Verified against Android NDK aarch64 kgsl.h.
const IOCTL_KGSL_DEVICE_GETPROPERTY: c_ulong = 0xc018_0902;
const IOCTL_KGSL_SETPROPERTY: c_ulong = 0x4018_0932;
const IOCTL_KGSL_DRAWCTXT_CREATE: c_ulong = 0xc008_0913;
const IOCTL_KGSL_DRAWCTXT_DESTROY: c_ulong = 0x4004_0914;
const IOCTL_KGSL_GPUMEM_ALLOC_ID: c_ulong = 0xc030_0934;
const IOCTL_KGSL_GPUMEM_FREE_ID: c_ulong = 0xc008_0935;
const IOCTL_KGSL_GPUMEM_SYNC_CACHE: c_ulong = 0x4020_0937;
const IOCTL_KGSL_GPU_COMMAND: c_ulong = 0xc040_094a;
const IOCTL_KGSL_DEVICE_WAITTIMESTAMP_CTXTID: c_ulong = 0x400c_0907;

const O_RDWR: c_int = 2;
const O_CLOEXEC: c_int = 0x80000;
const PROT_READ: c_int = 1;
const PROT_WRITE: c_int = 2;
const MAP_SHARED: c_int = 1;
const MAP_FAILED: *mut c_void = usize::MAX as *mut c_void;
const EINTR: c_int = 4;
const ETIMEDOUT: c_int = 110;
const _SC_PAGESIZE: c_int = 39;

#[repr(C)]
#[derive(Default)]
struct KgslDevinfo {
    device_id: c_uint,
    chip_id: c_uint,
    mmu_enabled: c_uint,
    gmem_gpubaseaddr: c_ulong,
    gpu_id: c_uint,
    gmem_sizebytes: usize,
}

#[repr(C)]
struct KgslDeviceGetproperty {
    prop_type: c_uint,
    value: *mut c_void,
    sizebytes: usize,
}

#[repr(C)]
#[derive(Default)]
struct KgslDrawctxtCreate {
    flags: c_uint,
    drawctxt_id: c_uint,
}

#[repr(C)]
struct KgslDrawctxtDestroy {
    drawctxt_id: c_uint,
}

#[repr(C)]
struct KgslDeviceConstraintPwrlevel {
    level: c_uint,
}

#[repr(C)]
struct KgslDeviceConstraint {
    constraint_type: c_uint,
    context_id: c_uint,
    data: *mut c_void,
    size: usize,
}

#[repr(C)]
#[derive(Default)]
struct KgslGpumemAllocId {
    id: c_uint,
    flags: c_uint,
    size: usize,
    mmapsize: usize,
    gpuaddr: c_ulong,
    pad: [c_ulong; 2],
}

#[repr(C)]
struct KgslGpumemFreeId {
    id: c_uint,
    pad: c_uint,
}

#[repr(C)]
#[derive(Default)]
struct KgslGpumemSyncCache {
    gpuaddr: c_ulong,
    id: c_uint,
    op: c_uint,
    offset: usize,
    length: usize,
}

#[repr(C)]
#[derive(Default)]
struct KgslCommandObject {
    offset: u64,
    gpuaddr: u64,
    size: u64,
    flags: c_uint,
    id: c_uint,
}

#[repr(C)]
#[derive(Default)]
struct KgslGpuCommand {
    flags: u64,
    cmdlist: u64,
    cmdsize: c_uint,
    numcmds: c_uint,
    objlist: u64,
    objsize: c_uint,
    numobjs: c_uint,
    synclist: u64,
    syncsize: c_uint,
    numsyncs: c_uint,
    context_id: c_uint,
    timestamp: c_uint,
}

#[repr(C)]
struct KgslDeviceWaittimestampCtxtid {
    context_id: c_uint,
    timestamp: c_uint,
    timeout: c_uint,
}

#[cfg(target_pointer_width = "64")]
const _: () = {
    assert!(size_of::<KgslDevinfo>() == 40);
    assert!(size_of::<KgslDeviceGetproperty>() == 24);
    assert!(size_of::<KgslDrawctxtCreate>() == 8);
    assert!(size_of::<KgslDrawctxtDestroy>() == 4);
    assert!(size_of::<KgslDeviceConstraint>() == 24);
    assert!(size_of::<KgslDeviceConstraintPwrlevel>() == 4);
    assert!(size_of::<KgslGpumemAllocId>() == 48);
    assert!(size_of::<KgslGpumemFreeId>() == 8);
    assert!(size_of::<KgslGpumemSyncCache>() == 32);
    assert!(size_of::<KgslCommandObject>() == 32);
    assert!(size_of::<KgslGpuCommand>() == 64);
    assert!(size_of::<KgslDeviceWaittimestampCtxtid>() == 12);
};

extern "C" {
    fn open(path: *const std::os::raw::c_char, oflag: c_int, ...) -> c_int;
    fn close(fd: c_int) -> c_int;
    fn ioctl(fd: c_int, request: c_ulong, ...) -> c_int;
    fn sysconf(name: c_int) -> c_long;
    fn mmap(
        addr: *mut c_void,
        length: usize,
        prot: c_int,
        flags: c_int,
        fd: c_int,
        offset: i64,
    ) -> *mut c_void;
    fn munmap(addr: *mut c_void, length: usize) -> c_int;
}

pub fn nop_opcode_for_gpu(chip_id: u32, gpu_id: u32) -> Option<u32> {
    let mut core = chip_id >> 24;
    if core == 0 {
        core = gpu_id / 100;
    }
    if core < 3 {
        return None;
    }
    Some(if core >= 5 { 0x7010_0001 } else { 0xc000_1000 })
}

struct PinResources {
    fd: c_int,
    context: c_uint,
    memory: c_uint,
    timestamp: c_uint,
    gpuaddr: c_ulong,
    commands: *mut c_void,
    size: usize,
}

// Raw pointer is only accessed by the single pin worker or during prepare/drop under mutex.
unsafe impl Send for PinResources {}

impl PinResources {
    fn new_empty() -> Self {
        Self {
            fd: -1,
            context: 0,
            memory: 0,
            timestamp: 0,
            gpuaddr: 0,
            commands: ptr::null_mut(),
            size: 0,
        }
    }

    fn submit(&mut self) -> bool {
        let object = KgslCommandObject {
            offset: 0,
            gpuaddr: self.gpuaddr as u64,
            size: (2 * size_of::<u32>()) as u64,
            flags: KGSL_CMDLIST_IB,
            id: self.memory,
        };
        let mut command = KgslGpuCommand {
            flags: KGSL_CMDBATCH_PWR_CONSTRAINT,
            cmdlist: (&object as *const KgslCommandObject) as usize as u64,
            cmdsize: size_of::<KgslCommandObject>() as c_uint,
            numcmds: 1,
            context_id: self.context,
            ..Default::default()
        };
        let rc = unsafe { ioctl(self.fd, IOCTL_KGSL_GPU_COMMAND, &mut command) };
        if rc < 0 {
            return false;
        }
        self.timestamp = command.timestamp;
        true
    }

    fn prepare() -> Option<Self> {
        let mut pin = Self::new_empty();
        let dev_path = b"/dev/kgsl-3d0\0";
        pin.fd = unsafe { open(dev_path.as_ptr() as *const _, O_RDWR | O_CLOEXEC) };
        if pin.fd < 0 {
            return None;
        }

        let mut info = KgslDevinfo::default();
        let mut device_info = KgslDeviceGetproperty {
            prop_type: KGSL_PROP_DEVICE_INFO,
            value: (&mut info as *mut KgslDevinfo).cast(),
            sizebytes: size_of::<KgslDevinfo>(),
        };
        if unsafe { ioctl(pin.fd, IOCTL_KGSL_DEVICE_GETPROPERTY, &mut device_info) } < 0 {
            return None;
        }

        let nop = nop_opcode_for_gpu(info.chip_id, info.gpu_id)?;

        let mut context = KgslDrawctxtCreate {
            flags: KGSL_CONTEXT_NO_GMEM_ALLOC | KGSL_CONTEXT_PREAMBLE | KGSL_CONTEXT_PWR_CONSTRAINT,
            drawctxt_id: 0,
        };
        if unsafe { ioctl(pin.fd, IOCTL_KGSL_DRAWCTXT_CREATE, &mut context) } < 0 {
            return None;
        }
        pin.context = context.drawctxt_id;

        let mut level = KgslDeviceConstraintPwrlevel {
            level: KGSL_CONSTRAINT_PWR_MAX,
        };
        let mut constraint = KgslDeviceConstraint {
            constraint_type: KGSL_CONSTRAINT_PWRLEVEL,
            context_id: pin.context,
            data: (&mut level as *mut KgslDeviceConstraintPwrlevel).cast(),
            size: size_of::<KgslDeviceConstraintPwrlevel>(),
        };
        let mut property = KgslDeviceGetproperty {
            prop_type: KGSL_PROP_PWR_CONSTRAINT,
            value: (&mut constraint as *mut KgslDeviceConstraint).cast(),
            sizebytes: size_of::<KgslDeviceConstraint>(),
        };
        if unsafe { ioctl(pin.fd, IOCTL_KGSL_SETPROPERTY, &mut property) } < 0 {
            return None;
        }

        let mut page_size = unsafe { sysconf(_SC_PAGESIZE) };
        if page_size <= 0 {
            page_size = 4096;
        }
        let mut memory = KgslGpumemAllocId {
            size: page_size as usize,
            ..Default::default()
        };
        if unsafe { ioctl(pin.fd, IOCTL_KGSL_GPUMEM_ALLOC_ID, &mut memory) } < 0 {
            return None;
        }
        pin.memory = memory.id;
        pin.gpuaddr = memory.gpuaddr;
        pin.size = memory.mmapsize;

        let offset = (pin.memory as i64).wrapping_mul(page_size as i64);
        let commands = unsafe {
            mmap(
                ptr::null_mut(),
                pin.size,
                PROT_READ | PROT_WRITE,
                MAP_SHARED,
                pin.fd,
                offset,
            )
        };
        if commands == MAP_FAILED || commands.is_null() {
            return None;
        }
        pin.commands = commands;

        unsafe {
            let words = commands.cast::<u32>();
            ptr::write_volatile(words, nop);
            ptr::write_volatile(words.add(1), 0);
        }

        let mut sync = KgslGpumemSyncCache {
            id: pin.memory,
            op: KGSL_GPUMEM_CACHE_CLEAN,
            ..Default::default()
        };
        if unsafe { ioctl(pin.fd, IOCTL_KGSL_GPUMEM_SYNC_CACHE, &mut sync) } < 0 {
            return None;
        }

        if !pin.submit() {
            return None;
        }
        Some(pin)
    }
}

impl Drop for PinResources {
    fn drop(&mut self) {
        unsafe {
            if self.context != 0 {
                let mut destroy = KgslDrawctxtDestroy {
                    drawctxt_id: self.context,
                };
                let _ = ioctl(self.fd, IOCTL_KGSL_DRAWCTXT_DESTROY, &mut destroy);
            }
            if !self.commands.is_null() {
                let _ = munmap(self.commands, self.size);
            }
            if self.memory != 0 {
                let mut free_mem = KgslGpumemFreeId {
                    id: self.memory,
                    pad: 0,
                };
                let _ = ioctl(self.fd, IOCTL_KGSL_GPUMEM_FREE_ID, &mut free_mem);
            }
            if self.fd >= 0 {
                let _ = close(self.fd);
            }
        }
    }
}

static PIN_LOCK: Mutex<Option<JoinHandle<()>>> = Mutex::new(None);
static WAKE_STATE: (Mutex<bool>, Condvar) = (Mutex::new(false), Condvar::new());
static RUNNING: AtomicBool = AtomicBool::new(false);

fn hold_pin_loop(mut pin: PinResources) {
    while RUNNING.load(Ordering::Acquire) {
        let mut wait = KgslDeviceWaittimestampCtxtid {
            context_id: pin.context,
            timestamp: pin.timestamp,
            timeout: 15,
        };
        let rc = unsafe { ioctl(pin.fd, IOCTL_KGSL_DEVICE_WAITTIMESTAMP_CTXTID, &mut wait) };
        if rc < 0 {
            let err = std::io::Error::last_os_error().raw_os_error().unwrap_or(0);
            if err == EINTR || err == ETIMEDOUT {
                continue;
            }
            break;
        }

        let (wake_lock, wake_cond) = &WAKE_STATE;
        if let Ok(guard) = wake_lock.lock() {
            if RUNNING.load(Ordering::Acquire) && *guard {
                let _ = wake_cond.wait_timeout(guard, Duration::from_millis(25));
            }
        }

        if RUNNING.load(Ordering::Acquire) && !pin.submit() {
            break;
        }
    }

    if RUNNING.swap(false, Ordering::AcqRel) {
        let err = std::io::Error::last_os_error();
        log::write_tag(
            log::ANDROID_LOG_WARN,
            "GpuClockPin",
            &format!("constraint stopped: {err}"),
        );
    }
    drop(pin);
}

#[no_mangle]
pub extern "C" fn gpu_clock_pin_is_running() -> bool {
    RUNNING.load(Ordering::Acquire)
}

#[no_mangle]
pub extern "C" fn gpu_clock_pin_set(on: bool) -> bool {
    let mut worker_slot = match PIN_LOCK.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };

    if worker_slot.is_some() {
        if on && RUNNING.load(Ordering::Acquire) {
            return true;
        }
        {
            let (wake_lock, wake_cond) = &WAKE_STATE;
            if let Ok(mut active) = wake_lock.lock() {
                *active = false;
                RUNNING.store(false, Ordering::Release);
                wake_cond.notify_all();
            } else {
                RUNNING.store(false, Ordering::Release);
            }
        }
        if let Some(handle) = worker_slot.take() {
            let _ = handle.join();
        }
    }

    if !on {
        return true;
    }

    let Some(pin) = PinResources::prepare() else {
        return false;
    };

    {
        let (wake_lock, _) = &WAKE_STATE;
        if let Ok(mut active) = wake_lock.lock() {
            *active = true;
        }
    }
    RUNNING.store(true, Ordering::Release);

    match thread::Builder::new()
        .name("gpu-clock-pin".to_string())
        .spawn(move || hold_pin_loop(pin))
    {
        Ok(handle) => {
            *worker_slot = Some(handle);
            true
        }
        Err(_) => {
            RUNNING.store(false, Ordering::Release);
            false
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nop_opcode_matches_adreno_generations() {
        assert_eq!(nop_opcode_for_gpu(0x0700_0000, 0), Some(0x7010_0001));
        assert_eq!(nop_opcode_for_gpu(0x0500_0000, 0), Some(0x7010_0001));
        assert_eq!(nop_opcode_for_gpu(0x0400_0000, 0), Some(0xc000_1000));
        assert_eq!(nop_opcode_for_gpu(0x0300_0000, 0), Some(0xc000_1000));
        assert_eq!(nop_opcode_for_gpu(0, 650), Some(0x7010_0001));
        assert_eq!(nop_opcode_for_gpu(0, 420), Some(0xc000_1000));
        assert_eq!(nop_opcode_for_gpu(0x0200_0000, 220), None);
        assert_eq!(nop_opcode_for_gpu(0, 200), None);
    }

    #[test]
    fn idle_worker_reports_not_running() {
        assert!(!gpu_clock_pin_is_running());
    }
}
