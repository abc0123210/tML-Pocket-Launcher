use std::env;
use std::ffi::{c_void, CStr};
use std::os::raw::{c_char, c_int};
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicPtr, Ordering};
use std::sync::Mutex;

use crate::log;

pub const SWAPPY_DEFAULT_TARGET_FPS: i32 = 60;
pub const SWAPPY_MIN_TARGET_FPS: i32 = 30;
pub const SWAPPY_MAX_TARGET_FPS: i32 = 240;
pub const SWAPPY_MIN_VALID_REFRESH_NS: u64 = 2_000_000; // 500 Hz
pub const SWAPPY_MAX_VALID_REFRESH_NS: u64 = 100_000_000; // 10 Hz
pub const SWAPPY_MAX_AUTO_SWAP_INTERVAL_NS: u64 = 33_333_333;

const GL_MAX_CONSECUTIVE_FAILURES: i32 = 3;
const VK_ERROR_INITIALIZATION_FAILED: c_int = -3;

#[cfg(target_os = "android")]
extern "C" {
    fn rs_bridge_get_jni_env() -> *mut c_void;
    fn rs_bridge_detach_current_thread();
    fn rs_bridge_get_activity_local_ref(env: *mut c_void) -> *mut c_void;
    fn rs_bridge_delete_local_ref(env: *mut c_void, obj: *mut c_void);

    fn Swappy_versionString() -> *const c_char;

    fn SwappyGL_init(env: *mut c_void, jactivity: *mut c_void) -> bool;
    fn SwappyGL_isEnabled() -> bool;
    fn SwappyGL_destroy();
    fn SwappyGL_setWindow(window: *mut c_void) -> bool;
    fn SwappyGL_swap(display: *mut c_void, surface: *mut c_void) -> bool;
    fn SwappyGL_setSwapIntervalNS(swap_ns: u64);
    fn SwappyGL_getRefreshPeriodNanos() -> u64;
    fn SwappyGL_getSupportedRefreshPeriodsNS(
        out_refreshrates: *mut u64,
        allocated_entries: c_int,
    ) -> c_int;
    fn SwappyGL_setAutoSwapInterval(enabled: bool);
    fn SwappyGL_setAutoPipelineMode(enabled: bool);
    fn SwappyGL_setMaxAutoSwapIntervalNS(max_swap_ns: u64);
    fn SwappyGL_resetFramePacing();

    fn SwappyVk_determineDeviceExtensions(
        physical_device: *mut c_void,
        available_extension_count: u32,
        available_extensions: *mut c_void,
        required_extension_count: *mut u32,
        required_extensions: *mut *mut c_char,
    );
    fn SwappyVk_setQueueFamilyIndex(
        device: *mut c_void,
        queue: *mut c_void,
        queue_family_index: u32,
    );
    fn SwappyVk_initAndGetRefreshCycleDuration(
        env: *mut c_void,
        jactivity: *mut c_void,
        physical_device: *mut c_void,
        device: *mut c_void,
        swapchain: u64,
        refresh_duration: *mut u64,
    ) -> bool;
    fn SwappyVk_isEnabled(swapchain: u64, is_enabled: *mut bool) -> bool;
    fn SwappyVk_setAutoSwapInterval(enabled: bool);
    fn SwappyVk_setAutoPipelineMode(enabled: bool);
    fn SwappyVk_setMaxAutoSwapIntervalNS(max_swap_ns: u64);
    fn SwappyVk_setWindow(device: *mut c_void, swapchain: u64, window: *mut c_void);
    fn SwappyVk_getSupportedRefreshPeriodsNS(
        out_refreshrates: *mut u64,
        allocated_entries: c_int,
        swapchain: u64,
    ) -> c_int;
    fn SwappyVk_setSwapIntervalNS(device: *mut c_void, swapchain: u64, swap_ns: u64);
    fn SwappyVk_resetFramePacing(swapchain: u64);
    fn SwappyVk_queuePresent(queue: *mut c_void, present_info: *const c_void) -> c_int;
    fn SwappyVk_destroySwapchain(device: *mut c_void, swapchain: u64);
    fn SwappyVk_destroyDevice(device: *mut c_void);
}

#[cfg(not(target_os = "android"))]
#[allow(non_snake_case)]
mod stubs {
    use super::*;
    pub unsafe fn rs_bridge_get_jni_env() -> *mut c_void {
        ptr::null_mut()
    }
    pub unsafe fn rs_bridge_detach_current_thread() {}
    pub unsafe fn rs_bridge_get_activity_local_ref(_env: *mut c_void) -> *mut c_void {
        ptr::null_mut()
    }
    pub unsafe fn rs_bridge_delete_local_ref(_env: *mut c_void, _obj: *mut c_void) {}
    pub unsafe fn Swappy_versionString() -> *const c_char {
        b"stub\0".as_ptr() as *const c_char
    }
    pub unsafe fn SwappyGL_init(_env: *mut c_void, _act: *mut c_void) -> bool {
        false
    }
    pub unsafe fn SwappyGL_isEnabled() -> bool {
        false
    }
    pub unsafe fn SwappyGL_destroy() {}
    pub unsafe fn SwappyGL_setWindow(_w: *mut c_void) -> bool {
        false
    }
    pub unsafe fn SwappyGL_swap(_d: *mut c_void, _s: *mut c_void) -> bool {
        false
    }
    pub unsafe fn SwappyGL_setSwapIntervalNS(_ns: u64) {}
    pub unsafe fn SwappyGL_getRefreshPeriodNanos() -> u64 {
        0
    }
    pub unsafe fn SwappyGL_getSupportedRefreshPeriodsNS(_o: *mut u64, _n: c_int) -> c_int {
        0
    }
    pub unsafe fn SwappyGL_setAutoSwapInterval(_e: bool) {}
    pub unsafe fn SwappyGL_setAutoPipelineMode(_e: bool) {}
    pub unsafe fn SwappyGL_setMaxAutoSwapIntervalNS(_ns: u64) {}
    pub unsafe fn SwappyGL_resetFramePacing() {}
    pub unsafe fn SwappyVk_determineDeviceExtensions(
        _p: *mut c_void,
        _c: u32,
        _a: *mut c_void,
        rc: *mut u32,
        _r: *mut *mut c_char,
    ) {
        if !rc.is_null() {
            *rc = 0;
        }
    }
    pub unsafe fn SwappyVk_setQueueFamilyIndex(_d: *mut c_void, _q: *mut c_void, _i: u32) {}
    pub unsafe fn SwappyVk_initAndGetRefreshCycleDuration(
        _e: *mut c_void,
        _a: *mut c_void,
        _p: *mut c_void,
        _d: *mut c_void,
        _s: u64,
        _r: *mut u64,
    ) -> bool {
        false
    }
    pub unsafe fn SwappyVk_isEnabled(_s: u64, _e: *mut bool) -> bool {
        false
    }
    pub unsafe fn SwappyVk_setAutoSwapInterval(_e: bool) {}
    pub unsafe fn SwappyVk_setAutoPipelineMode(_e: bool) {}
    pub unsafe fn SwappyVk_setMaxAutoSwapIntervalNS(_ns: u64) {}
    pub unsafe fn SwappyVk_setWindow(_d: *mut c_void, _s: u64, _w: *mut c_void) {}
    pub unsafe fn SwappyVk_getSupportedRefreshPeriodsNS(_o: *mut u64, _n: c_int, _s: u64) -> c_int {
        0
    }
    pub unsafe fn SwappyVk_setSwapIntervalNS(_d: *mut c_void, _s: u64, _ns: u64) {}
    pub unsafe fn SwappyVk_resetFramePacing(_s: u64) {}
    pub unsafe fn SwappyVk_queuePresent(_q: *mut c_void, _p: *const c_void) -> c_int {
        VK_ERROR_INITIALIZATION_FAILED
    }
    pub unsafe fn SwappyVk_destroySwapchain(_d: *mut c_void, _s: u64) {}
    pub unsafe fn SwappyVk_destroyDevice(_d: *mut c_void) {}
}
#[cfg(not(target_os = "android"))]
use stubs::*;

pub const fn clamp_target_fps(fps: i32) -> i32 {
    if fps <= 0 {
        SWAPPY_DEFAULT_TARGET_FPS
    } else if fps < SWAPPY_MIN_TARGET_FPS {
        SWAPPY_MIN_TARGET_FPS
    } else if fps > SWAPPY_MAX_TARGET_FPS {
        SWAPPY_MAX_TARGET_FPS
    } else {
        fps
    }
}

pub const fn is_valid_refresh_period_ns(period_ns: u64) -> bool {
    period_ns >= SWAPPY_MIN_VALID_REFRESH_NS && period_ns <= SWAPPY_MAX_VALID_REFRESH_NS
}

/// High-FPS OpenGL caps (>= 90 FPS) hit 22-27 ms present stalls under SwappyGL's auto pipeline
/// switching on Adreno; keep auto-pipeline enabled for <= 60 FPS pacing only.
/// Return a 1 ns distinct swap interval so SwappyCommon::onSettingsChanged() observes a change
/// after resetFramePacing() clears mSwapDuration without updating mNextTimingSettings.
pub const fn nudge_swap_interval_ns(swap_ns: u64) -> u64 {
    if swap_ns <= 1 {
        2
    } else {
        swap_ns ^ 1
    }
}

pub const fn should_enable_gl_auto_pipeline_mode(target_fps: i32) -> bool {
    clamp_target_fps(target_fps) < 90
}

pub fn is_disabled_env_value(value: Option<&str>) -> bool {
    match value {
        None | Some("") => false,
        Some("0") => true,
        Some(v) => v.eq_ignore_ascii_case("false") || v.eq_ignore_ascii_case("off"),
    }
}

/// Snap a requested FPS onto a clean integer display interval (e.g. 120/90/60/45/40/30 Hz)
/// given the active refresh period and optional device-supported refresh periods.
pub fn compute_clean_swap_interval_ns(
    target_fps: i32,
    active_refresh_ns: u64,
    supported_refresh_ns: &[u64],
) -> u64 {
    let clamped_fps = clamp_target_fps(target_fps) as u64;
    let desired_ns = (1_000_000_000u64 + clamped_fps / 2) / clamped_fps;

    let mut min_period_ns = 0u64;
    let mut best_candidate_ns = 0u64;
    let mut best_diff_ns = u64::MAX;
    let mut best_multiplier = u64::MAX;

    let mut consider_period = |period_ns: u64| {
        if !is_valid_refresh_period_ns(period_ns) {
            return;
        }
        if min_period_ns == 0 || period_ns < min_period_ns {
            min_period_ns = period_ns;
        }
        let multiplier = ((desired_ns + period_ns / 2) / period_ns).max(1);
        let candidate_ns = multiplier.saturating_mul(period_ns);
        let diff_ns = candidate_ns.abs_diff(desired_ns);
        if diff_ns < best_diff_ns || (diff_ns == best_diff_ns && multiplier < best_multiplier) {
            best_diff_ns = diff_ns;
            best_candidate_ns = candidate_ns;
            best_multiplier = multiplier;
        }
    };

    for &p in supported_refresh_ns {
        consider_period(p);
    }
    consider_period(active_refresh_ns);

    if min_period_ns == 0 {
        return desired_ns;
    }
    if desired_ns < min_period_ns {
        return min_period_ns;
    }
    // Accept exact/near-integer display multiples within 5% tolerance (handles 59.94/119.88 Hz).
    if best_candidate_ns > 0 && best_diff_ns.saturating_mul(20) <= desired_ns {
        return best_candidate_ns;
    }
    desired_ns
}

fn is_enabled_by_env() -> bool {
    let frame_cap = env::var("TML_GAME_FRAME_RATE_CAP").ok();
    let swappy_env = env::var("TML_PERF_SWAPPY").ok();
    frame_cap.as_deref() != Some("0") && !is_disabled_env_value(swappy_env.as_deref())
}

fn is_vk_enabled_by_env() -> bool {
    let vk_env = env::var("TML_PERF_SWAPPY_VK").ok();
    is_enabled_by_env() && !is_disabled_env_value(vk_env.as_deref())
}

fn swappy_version_str() -> String {
    unsafe {
        let p = Swappy_versionString();
        if p.is_null() {
            "unknown".to_string()
        } else {
            CStr::from_ptr(p).to_string_lossy().into_owned()
        }
    }
}

struct SwappyState {
    vk_active: bool,
    vk_device: *mut c_void,
    vk_swapchain: u64,
    vk_refresh_ns: u64,
    vk_supported_refresh_ns: Vec<u64>,
    vk_applied_swap_ns: u64,

    gl_active: bool,
    gl_swap_failed: bool,
    gl_unavailable: bool,
    gl_window: *mut c_void,
    gl_refresh_ns: u64,
    gl_supported_refresh_ns: Vec<u64>,
    gl_applied_swap_ns: u64,
    gl_auto_pipeline_mode: Option<bool>,
}

unsafe impl Send for SwappyState {}

impl SwappyState {
    const fn new() -> Self {
        Self {
            vk_active: false,
            vk_device: ptr::null_mut(),
            vk_swapchain: 0,
            vk_refresh_ns: 0,
            vk_supported_refresh_ns: Vec::new(),
            vk_applied_swap_ns: 0,
            gl_active: false,
            gl_swap_failed: false,
            gl_unavailable: false,
            gl_window: ptr::null_mut(),
            gl_refresh_ns: 0,
            gl_supported_refresh_ns: Vec::new(),
            gl_applied_swap_ns: 0,
            gl_auto_pipeline_mode: None,
        }
    }

    fn update_any_active(&self) {
        let gl_effective =
            self.gl_active && !self.gl_swap_failed && !GL_BYPASSED.load(Ordering::Relaxed);
        GL_WINDOW_FAST.store(self.gl_window, Ordering::Release);
        GL_READY_FAST.store(self.gl_active && !self.gl_swap_failed, Ordering::Release);
        ANY_SWAPPY_ACTIVE.store(
            !SHUTTING_DOWN.load(Ordering::Acquire) && (self.vk_active || gl_effective),
            Ordering::Release,
        );
    }

    fn apply_vk_swap_interval(&mut self, force_nudge: bool) {
        if !self.vk_active || self.vk_device.is_null() || self.vk_swapchain == 0 {
            return;
        }
        let fps = TARGET_FPS.load(Ordering::Acquire);
        let swap_ns =
            compute_clean_swap_interval_ns(fps, self.vk_refresh_ns, &self.vk_supported_refresh_ns);
        if force_nudge {
            self.vk_applied_swap_ns = 0;
        }
        if swap_ns != self.vk_applied_swap_ns {
            unsafe {
                // SwappyCommon::resetFramePacing() wipes mAutoSwapInterval=1 and mSwapDuration=0
                // onPostSwap without changing mNextTimingSettings, so re-passing the same swap_ns
                // is ignored by onSettingsChanged() unless we nudge by 1 ns first.
                if force_nudge {
                    SwappyVk_setSwapIntervalNS(
                        self.vk_device,
                        self.vk_swapchain,
                        nudge_swap_interval_ns(swap_ns),
                    );
                }
                SwappyVk_setSwapIntervalNS(self.vk_device, self.vk_swapchain, swap_ns);
            }
            self.vk_applied_swap_ns = swap_ns;
            log::info(&format!(
                "SwappyVk swap interval set: target={fps} fps, swap={swap_ns} ns (refresh={} ns, force={force_nudge})",
                self.vk_refresh_ns
            ));
        }
    }

    fn refresh_gl_display_periods(&mut self) {
        let refresh = unsafe { SwappyGL_getRefreshPeriodNanos() };
        if is_valid_refresh_period_ns(refresh) {
            self.gl_refresh_ns = refresh;
        }
        let count = unsafe { SwappyGL_getSupportedRefreshPeriodsNS(ptr::null_mut(), 0) };
        if count > 0 && count <= 64 {
            let mut periods = vec![0u64; count as usize];
            let filled =
                unsafe { SwappyGL_getSupportedRefreshPeriodsNS(periods.as_mut_ptr(), count) };
            if filled >= 0 && filled <= count {
                periods.truncate(filled as usize);
                self.gl_supported_refresh_ns = periods;
            }
        }
    }

    fn apply_gl_swap_interval(&mut self, force_nudge: bool) {
        if !self.gl_active {
            return;
        }
        self.refresh_gl_display_periods();
        let fps = TARGET_FPS.load(Ordering::Acquire);
        let want_auto_pipeline = should_enable_gl_auto_pipeline_mode(fps);
        if self.gl_auto_pipeline_mode != Some(want_auto_pipeline) {
            unsafe { SwappyGL_setAutoPipelineMode(want_auto_pipeline) };
            self.gl_auto_pipeline_mode = Some(want_auto_pipeline);
        }
        let swap_ns =
            compute_clean_swap_interval_ns(fps, self.gl_refresh_ns, &self.gl_supported_refresh_ns);
        if force_nudge {
            self.gl_applied_swap_ns = 0;
        }
        if swap_ns != self.gl_applied_swap_ns {
            unsafe {
                if force_nudge {
                    SwappyGL_setSwapIntervalNS(nudge_swap_interval_ns(swap_ns));
                }
                SwappyGL_setSwapIntervalNS(swap_ns);
            }
            self.gl_applied_swap_ns = swap_ns;
            log::info(&format!(
                "SwappyGL swap interval set: target={fps} fps, swap={swap_ns} ns (refresh={} ns, autoPipeline={want_auto_pipeline}, force={force_nudge})",
                self.gl_refresh_ns
            ));
        }
    }

    fn ensure_gl_initialized(&mut self, native_window: *mut c_void) -> bool {
        if self.gl_active {
            if !native_window.is_null() && native_window != self.gl_window {
                unsafe { SwappyGL_setWindow(native_window) };
                self.gl_window = native_window;
                self.gl_swap_failed = false;
                GL_CONSECUTIVE_FAILURES.store(0, Ordering::Release);
                self.apply_gl_swap_interval(false);
                self.update_any_active();
            }
            return !self.gl_swap_failed;
        }
        if self.gl_unavailable || SHUTTING_DOWN.load(Ordering::Acquire) || !is_enabled_by_env() {
            return false;
        }

        let env = unsafe { rs_bridge_get_jni_env() };
        if env.is_null() {
            return false;
        }
        let activity = unsafe { rs_bridge_get_activity_local_ref(env) };
        if activity.is_null() {
            unsafe { rs_bridge_detach_current_thread() };
            return false;
        }

        let ok = unsafe { SwappyGL_init(env, activity) };
        unsafe {
            rs_bridge_delete_local_ref(env, activity);
            rs_bridge_detach_current_thread();
        }

        if !ok || !unsafe { SwappyGL_isEnabled() } {
            self.gl_unavailable = true;
            log::info(
                "SwappyGL unavailable on this device/context; falling back to standard EGL swap",
            );
            return false;
        }

        let initial_auto_pipeline =
            should_enable_gl_auto_pipeline_mode(TARGET_FPS.load(Ordering::Acquire));
        unsafe {
            SwappyGL_setAutoSwapInterval(false);
            SwappyGL_setAutoPipelineMode(initial_auto_pipeline);
            SwappyGL_setMaxAutoSwapIntervalNS(SWAPPY_MAX_AUTO_SWAP_INTERVAL_NS);
            if !native_window.is_null() {
                SwappyGL_setWindow(native_window);
                self.gl_window = native_window;
            }
        }
        self.gl_auto_pipeline_mode = Some(initial_auto_pipeline);
        self.gl_supported_refresh_ns.clear();
        self.gl_refresh_ns = 0;
        self.refresh_gl_display_periods();

        self.gl_active = true;
        self.gl_swap_failed = false;
        GL_CONSECUTIVE_FAILURES.store(0, Ordering::Release);
        self.gl_applied_swap_ns = 0;
        GL_INTERVAL_DIRTY.store(false, Ordering::Release);
        GL_RESET_REQUESTED.store(false, Ordering::Release);
        self.apply_gl_swap_interval(false);
        self.update_any_active();
        log::info(&format!(
            "SwappyGL initialized (version={}, refresh={} ns, modes={})",
            swappy_version_str(),
            self.gl_refresh_ns,
            self.gl_supported_refresh_ns.len()
        ));
        true
    }
}

static SWAPPY_STATE: Mutex<SwappyState> = Mutex::new(SwappyState::new());
static ANY_SWAPPY_ACTIVE: AtomicBool = AtomicBool::new(false);
static SHUTTING_DOWN: AtomicBool = AtomicBool::new(false);
static PAUSED: AtomicBool = AtomicBool::new(false);
static TARGET_FPS: AtomicI32 = AtomicI32::new(SWAPPY_DEFAULT_TARGET_FPS);
static VK_INTERVAL_DIRTY: AtomicBool = AtomicBool::new(false);
static GL_INTERVAL_DIRTY: AtomicBool = AtomicBool::new(false);
static VK_RESET_REQUESTED: AtomicBool = AtomicBool::new(false);
static GL_RESET_REQUESTED: AtomicBool = AtomicBool::new(false);
static GL_CONSECUTIVE_FAILURES: AtomicI32 = AtomicI32::new(0);
static GL_BYPASSED: AtomicBool = AtomicBool::new(false);
static GL_READY_FAST: AtomicBool = AtomicBool::new(false);
static GL_WINDOW_FAST: AtomicPtr<c_void> = AtomicPtr::new(ptr::null_mut());

#[no_mangle]
pub extern "C" fn rs_perf_swappy_set_target_fps(fps: i32) {
    let clamped = clamp_target_fps(fps);
    let previous = TARGET_FPS.swap(clamped, Ordering::AcqRel);
    if previous != clamped {
        VK_INTERVAL_DIRTY.store(true, Ordering::Release);
        GL_INTERVAL_DIRTY.store(true, Ordering::Release);
    }
}

#[no_mangle]
pub extern "C" fn rs_perf_swappy_is_active() -> bool {
    ANY_SWAPPY_ACTIVE.load(Ordering::Acquire)
}

#[no_mangle]
pub extern "C" fn rs_perf_swappy_set_paused(paused: bool) {
    PAUSED.store(paused, Ordering::Release);
    if !paused {
        {
            let mut state = match SWAPPY_STATE.lock() {
                Ok(g) => g,
                Err(e) => e.into_inner(),
            };
            state.gl_swap_failed = false;
            GL_CONSECUTIVE_FAILURES.store(0, Ordering::Release);
            state.update_any_active();
        }
        rs_perf_swappy_request_reset();
    }
}

#[no_mangle]
pub extern "C" fn rs_perf_swappy_request_reset() {
    VK_RESET_REQUESTED.store(true, Ordering::Release);
    GL_RESET_REQUESTED.store(true, Ordering::Release);
}

#[no_mangle]
pub extern "C" fn rs_perf_swappy_reset_for_activity() {
    let mut state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    SHUTTING_DOWN.store(false, Ordering::Release);
    PAUSED.store(false, Ordering::Release);
    state.gl_unavailable = false;
    state.gl_swap_failed = false;
    GL_CONSECUTIVE_FAILURES.store(0, Ordering::Release);
    GL_BYPASSED.store(false, Ordering::Release);
    state.update_any_active();
}

#[no_mangle]
pub extern "C" fn rs_perf_swappy_shutdown() {
    let _state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    SHUTTING_DOWN.store(true, Ordering::Release);
    ANY_SWAPPY_ACTIVE.store(false, Ordering::Release);
}

// Dynamic entry points resolved via dlsym from libSDL3.so.
#[no_mangle]
pub extern "C" fn tml_swappy_is_enabled_config() -> c_int {
    if SHUTTING_DOWN.load(Ordering::Acquire) {
        return 0;
    }
    if is_vk_enabled_by_env() {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn tml_swappy_vk_determine_device_extensions(
    physical_device: *mut c_void,
    available_extension_count: u32,
    available_extensions: *mut c_void,
    required_extension_count: *mut u32,
    required_extensions: *mut *mut c_char,
) {
    if required_extension_count.is_null() {
        return;
    }
    if !is_vk_enabled_by_env() || physical_device.is_null() {
        unsafe { *required_extension_count = 0 };
        return;
    }
    unsafe {
        SwappyVk_determineDeviceExtensions(
            physical_device,
            available_extension_count,
            available_extensions,
            required_extension_count,
            required_extensions,
        );
    }
}

#[no_mangle]
pub extern "C" fn tml_swappy_vk_set_queue_family_index(
    device: *mut c_void,
    queue: *mut c_void,
    queue_family_index: u32,
) {
    if !is_vk_enabled_by_env() || device.is_null() || queue.is_null() {
        return;
    }
    unsafe { SwappyVk_setQueueFamilyIndex(device, queue, queue_family_index) };
}

#[no_mangle]
pub extern "C" fn tml_swappy_vk_init_swapchain(
    physical_device: *mut c_void,
    device: *mut c_void,
    swapchain_raw: u64,
    native_window: *mut c_void,
) -> c_int {
    if SHUTTING_DOWN.load(Ordering::Acquire)
        || !is_vk_enabled_by_env()
        || physical_device.is_null()
        || device.is_null()
        || swapchain_raw == 0
    {
        return 0;
    }

    let env = unsafe { rs_bridge_get_jni_env() };
    if env.is_null() {
        return 0;
    }
    let activity = unsafe { rs_bridge_get_activity_local_ref(env) };
    if activity.is_null() {
        unsafe { rs_bridge_detach_current_thread() };
        return 0;
    }

    let mut refresh_ns = 0u64;
    let ok = unsafe {
        SwappyVk_initAndGetRefreshCycleDuration(
            env,
            activity,
            physical_device,
            device,
            swapchain_raw,
            &mut refresh_ns,
        )
    };
    unsafe {
        rs_bridge_delete_local_ref(env, activity);
        rs_bridge_detach_current_thread();
    }

    if !ok {
        log::info("SwappyVk init failed; falling back to direct vkQueuePresentKHR");
        return 0;
    }

    let mut enabled = false;
    if !unsafe { SwappyVk_isEnabled(swapchain_raw, &mut enabled) } || !enabled {
        unsafe { SwappyVk_destroySwapchain(device, swapchain_raw) };
        log::info("SwappyVk disabled by runtime/device; falling back to direct vkQueuePresentKHR");
        return 0;
    }

    unsafe {
        SwappyVk_setAutoSwapInterval(false);
        SwappyVk_setAutoPipelineMode(true);
        SwappyVk_setMaxAutoSwapIntervalNS(SWAPPY_MAX_AUTO_SWAP_INTERVAL_NS);
        if !native_window.is_null() {
            SwappyVk_setWindow(device, swapchain_raw, native_window);
        }
    }

    let mut supported_periods = Vec::new();
    let count = unsafe { SwappyVk_getSupportedRefreshPeriodsNS(ptr::null_mut(), 0, swapchain_raw) };
    if count > 0 && count <= 64 {
        let mut periods = vec![0u64; count as usize];
        let filled = unsafe {
            SwappyVk_getSupportedRefreshPeriodsNS(periods.as_mut_ptr(), count, swapchain_raw)
        };
        if filled >= 0 && filled <= count {
            periods.truncate(filled as usize);
            supported_periods = periods;
        }
    }

    let mut state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    state.vk_device = device;
    state.vk_swapchain = swapchain_raw;
    state.vk_refresh_ns = refresh_ns;
    state.vk_supported_refresh_ns = supported_periods;
    state.vk_active = true;
    state.vk_applied_swap_ns = 0;
    VK_INTERVAL_DIRTY.store(false, Ordering::Release);
    VK_RESET_REQUESTED.store(false, Ordering::Release);
    state.apply_vk_swap_interval(false);
    state.update_any_active();
    log::info(&format!(
        "SwappyVk initialized (version={}, refresh={refresh_ns} ns, modes={})",
        swappy_version_str(),
        state.vk_supported_refresh_ns.len()
    ));
    1
}

#[no_mangle]
pub extern "C" fn tml_swappy_vk_queue_present(
    queue: *mut c_void,
    present_info: *const c_void,
) -> c_int {
    if queue.is_null() || present_info.is_null() {
        return VK_ERROR_INITIALIZATION_FAILED;
    }

    let did_reset = if VK_RESET_REQUESTED.swap(false, Ordering::AcqRel) {
        let swapchain = {
            let state = match SWAPPY_STATE.lock() {
                Ok(g) => g,
                Err(e) => e.into_inner(),
            };
            if state.vk_active {
                state.vk_swapchain
            } else {
                0
            }
        };
        if swapchain != 0 {
            unsafe { SwappyVk_resetFramePacing(swapchain) };
            true
        } else {
            false
        }
    } else {
        false
    };

    if !did_reset && VK_INTERVAL_DIRTY.swap(false, Ordering::AcqRel) {
        let mut state = match SWAPPY_STATE.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        state.apply_vk_swap_interval(false);
    }

    let rc = unsafe { SwappyVk_queuePresent(queue, present_info) };
    if did_reset {
        VK_INTERVAL_DIRTY.store(false, Ordering::Release);
        let mut state = match SWAPPY_STATE.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        state.apply_vk_swap_interval(true);
    }
    rc
}

#[no_mangle]
pub extern "C" fn tml_swappy_vk_destroy_swapchain(device: *mut c_void, swapchain_raw: u64) {
    if device.is_null() || swapchain_raw == 0 {
        return;
    }
    let mut state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    if state.vk_swapchain == swapchain_raw {
        state.vk_swapchain = 0;
        state.vk_active = false;
        state.vk_applied_swap_ns = 0;
        state.update_any_active();
    }
    unsafe { SwappyVk_destroySwapchain(device, swapchain_raw) };
}

#[no_mangle]
pub extern "C" fn tml_swappy_vk_destroy_device(device: *mut c_void) {
    if device.is_null() {
        return;
    }
    let mut state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    if state.vk_device == device {
        state.vk_device = ptr::null_mut();
        state.vk_swapchain = 0;
        state.vk_active = false;
        state.vk_applied_swap_ns = 0;
        state.update_any_active();
    }
    unsafe { SwappyVk_destroyDevice(device) };
}

#[no_mangle]
pub extern "C" fn tml_swappy_gl_init(native_window: *mut c_void) -> c_int {
    let mut state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    GL_BYPASSED.store(false, Ordering::Release);
    state.gl_swap_failed = false;
    GL_CONSECUTIVE_FAILURES.store(0, Ordering::Release);
    let ok = state.ensure_gl_initialized(native_window);
    state.update_any_active();
    if ok {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "C" fn tml_swappy_gl_set_bypassed(bypassed: c_int) {
    let want_bypassed = bypassed != 0;
    if GL_BYPASSED.load(Ordering::Acquire) == want_bypassed {
        return;
    }
    let state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    if GL_BYPASSED.load(Ordering::Relaxed) == want_bypassed {
        return;
    }
    GL_BYPASSED.store(want_bypassed, Ordering::Release);
    state.update_any_active();
}

#[no_mangle]
pub extern "C" fn tml_swappy_gl_swap(
    egl_display: *mut c_void,
    egl_surface: *mut c_void,
    native_window: *mut c_void,
) -> c_int {
    if egl_display.is_null() || egl_surface.is_null() {
        return 0;
    }
    if SHUTTING_DOWN.load(Ordering::Acquire) || PAUSED.load(Ordering::Acquire) {
        return 0;
    }

    let fast_ready = GL_READY_FAST.load(Ordering::Acquire)
        && (native_window.is_null() || native_window == GL_WINDOW_FAST.load(Ordering::Acquire))
        && !GL_INTERVAL_DIRTY.load(Ordering::Acquire)
        && !GL_RESET_REQUESTED.load(Ordering::Acquire);

    let mut did_reset = false;
    if !fast_ready {
        let mut state = match SWAPPY_STATE.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        if !state.ensure_gl_initialized(native_window) {
            return 0;
        }
        if GL_RESET_REQUESTED.swap(false, Ordering::AcqRel) {
            unsafe { SwappyGL_resetFramePacing() };
            did_reset = true;
        } else if GL_INTERVAL_DIRTY.swap(false, Ordering::AcqRel) {
            state.apply_gl_swap_interval(false);
        }
    }

    let ok = unsafe { SwappyGL_swap(egl_display, egl_surface) };
    if !ok {
        if did_reset {
            GL_INTERVAL_DIRTY.store(true, Ordering::Release);
        }
        if PAUSED.load(Ordering::Acquire) || SHUTTING_DOWN.load(Ordering::Acquire) {
            return 0;
        }
        let failures = GL_CONSECUTIVE_FAILURES.fetch_add(1, Ordering::AcqRel) + 1;
        if failures >= GL_MAX_CONSECUTIVE_FAILURES {
            let mut state = match SWAPPY_STATE.lock() {
                Ok(g) => g,
                Err(e) => e.into_inner(),
            };
            state.gl_swap_failed = true;
            state.update_any_active();
            log::info(
                "SwappyGL swap failed repeatedly on active surface; using standard EGL until resume",
            );
        }
        return 0;
    }
    if did_reset {
        GL_INTERVAL_DIRTY.store(false, Ordering::Release);
        let mut state = match SWAPPY_STATE.lock() {
            Ok(g) => g,
            Err(e) => e.into_inner(),
        };
        state.apply_gl_swap_interval(true);
    }
    if GL_CONSECUTIVE_FAILURES.load(Ordering::Relaxed) != 0 {
        GL_CONSECUTIVE_FAILURES.store(0, Ordering::Relaxed);
    }
    1
}

#[no_mangle]
pub extern "C" fn tml_swappy_gl_destroy() {
    let mut state = match SWAPPY_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    GL_BYPASSED.store(false, Ordering::Release);
    GL_CONSECUTIVE_FAILURES.store(0, Ordering::Release);
    if !state.gl_active {
        state.update_any_active();
        return;
    }
    state.gl_active = false;
    state.gl_swap_failed = false;
    state.gl_window = ptr::null_mut();
    state.gl_applied_swap_ns = 0;
    state.gl_auto_pipeline_mode = None;
    state.update_any_active();
    unsafe { SwappyGL_destroy() };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clamps_fps_and_validates_env() {
        assert_eq!(clamp_target_fps(0), 60);
        assert_eq!(clamp_target_fps(-5), 60);
        assert_eq!(clamp_target_fps(15), 30);
        assert_eq!(clamp_target_fps(500), 240);
        assert_eq!(clamp_target_fps(120), 120);

        assert!(!is_disabled_env_value(None));
        assert!(!is_disabled_env_value(Some("")));
        assert!(!is_disabled_env_value(Some("1")));
        assert!(is_disabled_env_value(Some("0")));
        assert!(is_disabled_env_value(Some("false")));
        assert!(is_disabled_env_value(Some("FALSE")));
        assert!(is_disabled_env_value(Some("Off")));
    }

    #[test]
    fn computes_clean_display_swap_intervals() {
        let hz120 = 8_333_333u64;
        let hz60 = 16_666_667u64;
        let hz59_94 = 16_683_350u64;
        // 60 FPS on a 120 Hz display snaps to 2 * 8.333ms = 16.666ms.
        assert_eq!(
            compute_clean_swap_interval_ns(60, hz120, &[hz120]),
            2 * hz120
        );
        // 120 FPS on a 60 Hz display clamps to min display period (60 Hz).
        assert_eq!(compute_clean_swap_interval_ns(120, hz60, &[hz60]), hz60);
        // 60 FPS on 59.94 Hz snaps within 5% tolerance.
        assert_eq!(compute_clean_swap_interval_ns(60, hz59_94, &[]), hz59_94);
        // No valid refresh period falls back to desired_ns.
        assert_eq!(compute_clean_swap_interval_ns(60, 0, &[]), 16_666_667);
    }

    #[test]
    fn disables_gl_auto_pipeline_for_high_fps_caps() {
        assert!(should_enable_gl_auto_pipeline_mode(30));
        assert!(should_enable_gl_auto_pipeline_mode(60));
        assert!(should_enable_gl_auto_pipeline_mode(0)); // clamps to 60
        assert!(!should_enable_gl_auto_pipeline_mode(90));
        assert!(!should_enable_gl_auto_pipeline_mode(120));
        assert!(!should_enable_gl_auto_pipeline_mode(240));
    }

    #[test]
    fn nudge_swap_interval_always_differs_by_one_ns() {
        assert_eq!(nudge_swap_interval_ns(16_666_666), 16_666_667);
        assert_eq!(nudge_swap_interval_ns(16_666_667), 16_666_666);
        assert_eq!(nudge_swap_interval_ns(8_333_333), 8_333_332);
        assert_eq!(nudge_swap_interval_ns(0), 2);
        assert_eq!(nudge_swap_interval_ns(1), 2);
    }
}
