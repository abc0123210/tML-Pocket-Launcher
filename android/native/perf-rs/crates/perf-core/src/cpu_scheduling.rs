use std::env;
use std::fs;
use std::mem::size_of;
use std::os::raw::c_int;
use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::log;

const PRIO_PROCESS: c_int = 0;

// Matches Bionic's cpu_set_t: 128 bytes (1024 CPUs) on 64-bit, 4 bytes (32 CPUs) on 32-bit.
#[cfg(target_pointer_width = "64")]
const CPU_SET_WORDS: usize = 16;
#[cfg(target_pointer_width = "32")]
const CPU_SET_WORDS: usize = 1;

const BITS_PER_WORD: usize = usize::BITS as usize;
pub const CPU_SETSIZE: usize = CPU_SET_WORDS * BITS_PER_WORD;

#[repr(C)]
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct CpuSet {
    bits: [usize; CPU_SET_WORDS],
}

impl CpuSet {
    pub const fn zero() -> Self {
        Self {
            bits: [0; CPU_SET_WORDS],
        }
    }

    pub fn set(&mut self, cpu: usize) {
        if cpu < CPU_SETSIZE {
            self.bits[cpu / BITS_PER_WORD] |= 1usize << (cpu % BITS_PER_WORD);
        }
    }

    pub fn is_set(&self, cpu: usize) -> bool {
        if cpu >= CPU_SETSIZE {
            return false;
        }
        (self.bits[cpu / BITS_PER_WORD] & (1usize << (cpu % BITS_PER_WORD))) != 0
    }

    pub fn count(&self) -> usize {
        self.bits.iter().map(|w| w.count_ones() as usize).sum()
    }
}

#[cfg(target_pointer_width = "64")]
const _: () = assert!(size_of::<CpuSet>() == 128);
#[cfg(target_pointer_width = "32")]
const _: () = assert!(size_of::<CpuSet>() == 4);

#[cfg(target_os = "android")]
extern "C" {
    fn gettid() -> c_int;
    fn setpriority(which: c_int, who: c_int, prio: c_int) -> c_int;
    fn sched_getaffinity(pid: c_int, cpusetsize: usize, mask: *mut CpuSet) -> c_int;
    fn sched_setaffinity(pid: c_int, cpusetsize: usize, mask: *const CpuSet) -> c_int;
}

#[cfg(not(target_os = "android"))]
unsafe fn gettid() -> c_int {
    1
}
#[cfg(not(target_os = "android"))]
unsafe fn setpriority(_which: c_int, _who: c_int, _prio: c_int) -> c_int {
    0
}
#[cfg(not(target_os = "android"))]
unsafe fn sched_getaffinity(_pid: c_int, _cpusetsize: usize, _mask: *mut CpuSet) -> c_int {
    -1
}
#[cfg(not(target_os = "android"))]
unsafe fn sched_setaffinity(_pid: c_int, _cpusetsize: usize, _mask: *const CpuSet) -> c_int {
    -1
}

fn read_core_scores(allowed: &CpuSet, attribute: &str) -> Option<Vec<(usize, i32)>> {
    let mut scores = Vec::new();
    for cpu in 0..CPU_SETSIZE {
        if !allowed.is_set(cpu) {
            continue;
        }
        let path = format!("/sys/devices/system/cpu/cpu{cpu}/{attribute}");
        let content = fs::read_to_string(path).ok()?;
        let val = content.trim().parse::<i32>().ok()?;
        if val <= 0 {
            return None;
        }
        scores.push((cpu, val));
    }
    if scores.is_empty() {
        None
    } else {
        Some(scores)
    }
}

/// Returns `Some(mask)` of performance cores (above lowest capacity), or `None` if
/// all-big topology (`lowest * 100 >= highest * 55`) or all capacities are equal.
pub fn select_performance_cores(scores: &[(usize, i32)]) -> Option<CpuSet> {
    if scores.is_empty() {
        return None;
    }
    let mut lowest = i32::MAX;
    let mut highest = 0i32;
    for &(_, score) in scores {
        if score < lowest {
            lowest = score;
        }
        if score > highest {
            highest = score;
        }
    }
    // All-big SoCs (e.g. Snapdragon 8 Elite, Dimensity 9300/9400) have no slow LITTLE cluster;
    // pinning above lowest would trap the game thread on just 1-2 prime cores and worsen heat/throttling.
    if highest > 0 && (lowest as i64) * 100 >= (highest as i64) * 55 {
        return None;
    }
    let mut perf = CpuSet::zero();
    for &(cpu, score) in scores {
        if score > lowest {
            perf.set(cpu);
        }
    }
    if perf.count() == 0 {
        None
    } else {
        Some(perf)
    }
}

/// Parses a comma-separated CPU core selection string filtered by `allowed`.
pub fn parse_custom_cpu_list(selection: &str, allowed: &CpuSet) -> Option<CpuSet> {
    if selection.is_empty() {
        return Some(CpuSet::zero());
    }
    let mut requested = CpuSet::zero();
    for part in selection.split(',') {
        let trimmed = part.trim_start();
        if trimmed.is_empty() {
            return None;
        }
        let id = trimmed.parse::<usize>().ok()?;
        if id < CPU_SETSIZE && allowed.is_set(id) {
            requested.set(id);
        }
    }
    Some(requested)
}

/// Selects non-fastest cores for steady-FPS economical parking.
pub fn select_economical_cores(scores: &[(usize, i32)]) -> CpuSet {
    let fastest = scores.iter().map(|&(_, s)| s).max().unwrap_or(0);
    let mut economical = CpuSet::zero();
    for &(cpu, score) in scores {
        if score < fastest {
            economical.set(cpu);
        }
    }
    economical
}

fn apply_profile() {
    // Custom mode exposes CPU and ADPF as separate dimensions. Keep the CPU
    // scheduler on its own profile and retain the old variable as a fallback.
    let profile = env::var("TML_CPU_PROFILE")
        .ok()
        .or_else(|| env::var("TML_PERFORMANCE_PROFILE").ok());
    let legacy_mode = env::var("TML_CPU_SCHEDULING").ok();
    let pin_performance = match profile.as_deref() {
        Some("high") | Some("max") | Some("ultra") => true,
        Some(_) => false,
        None => legacy_mode.as_deref() == Some("performance"),
    };
    if !pin_performance {
        return;
    }

    let target_nice = match profile.as_deref() {
        Some("ultra") => -6,
        Some("max") => -4,
        _ => -2,
    };
    let boost_max = matches!(profile.as_deref(), Some("max") | Some("ultra"));
    let tid = unsafe { gettid() };
    if unsafe { setpriority(PRIO_PROCESS, 0, target_nice) } == 0 {
        log::info(&format!(
            "CPU scheduling: game thread {tid} priority boosted (nice={target_nice})"
        ));
    } else if boost_max {
        let err = std::io::Error::last_os_error();
        log::info(&format!(
            "CPU scheduling: game thread priority boost unavailable ({err})"
        ));
    }

    let mut allowed = CpuSet::zero();
    if unsafe { sched_getaffinity(0, size_of::<CpuSet>(), &mut allowed) } != 0 {
        log::warn("CPU scheduling: cannot read game thread affinity; keeping system scheduling");
        return;
    }

    let Some(scores) = read_core_scores(&allowed, "cpu_capacity")
        .or_else(|| read_core_scores(&allowed, "cpufreq/cpuinfo_max_freq"))
    else {
        log::info("CPU scheduling: no complete core topology; keeping system scheduling");
        return;
    };

    let Some(performance) = select_performance_cores(&scores) else {
        let lowest = scores.iter().map(|&(_, s)| s).min().unwrap_or(0);
        let highest = scores.iter().map(|&(_, s)| s).max().unwrap_or(0);
        if highest > 0 && (lowest as i64) * 100 >= (highest as i64) * 55 && lowest != highest {
            log::info("CPU scheduling: all-big topology detected; keeping system scheduling");
        } else {
            log::info(
                "CPU scheduling: allowed cores have equal capacity; keeping system scheduling",
            );
        }
        return;
    };

    let count = performance.count();
    if unsafe { sched_setaffinity(0, size_of::<CpuSet>(), &performance) } != 0 {
        let err = std::io::Error::last_os_error();
        log::warn(&format!(
            "CPU scheduling: game thread affinity failed: {err}"
        ));
        return;
    }
    log::info(&format!(
        "CPU scheduling: game thread {tid} restricted to {count} performance cores"
    ));
}

struct SchedulingState {
    game_tid: c_int,
    baseline: CpuSet,
    economical: CpuSet,
    parked: bool,
    steady_since: Option<Instant>,
    last_sample: Option<Instant>,
    retry_after: Option<Instant>,
}

impl SchedulingState {
    const fn new() -> Self {
        Self {
            game_tid: 0,
            baseline: CpuSet::zero(),
            economical: CpuSet::zero(),
            parked: false,
            steady_since: None,
            last_sample: None,
            retry_after: None,
        }
    }

    fn apply_mask(&self, mask: &CpuSet) -> bool {
        if unsafe { sched_setaffinity(self.game_tid, size_of::<CpuSet>(), mask) } == 0 {
            return true;
        }
        let err = std::io::Error::last_os_error();
        log::warn(&format!("CPU affinity unavailable: {err}"));
        false
    }

    fn restore_baseline(&mut self) {
        if self.parked && self.apply_mask(&self.baseline) {
            self.parked = false;
            log::info("Steady FPS: restored game cores");
        }
        self.steady_since = None;
    }
}

static SCHED_STATE: Mutex<SchedulingState> = Mutex::new(SchedulingState::new());
static ACTIVE_GAME_TID: AtomicI32 = AtomicI32::new(0);
static TARGET_FPS: AtomicI32 = AtomicI32::new(0);
static PAUSED: AtomicBool = AtomicBool::new(false);

fn is_performance_profile() -> bool {
    let profile = env::var("TML_CPU_PROFILE")
        .ok()
        .or_else(|| env::var("TML_PERFORMANCE_PROFILE").ok());
    let legacy_mode = env::var("TML_CPU_SCHEDULING").ok();
    match profile.as_deref() {
        Some("high") | Some("max") | Some("ultra") => true,
        Some(_) => false,
        None => legacy_mode.as_deref() == Some("performance"),
    }
}

#[no_mangle]
pub extern "C" fn rs_perf_cpu_configure_game_thread() {
    let mut state = match SCHED_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    let tid = unsafe { gettid() };
    if state.game_tid == tid {
        return;
    }
    // Reset stale steady-FPS parking state when a new game thread is configured across restarts.
    state.game_tid = tid;
    state.parked = false;
    state.steady_since = None;
    state.last_sample = None;
    state.retry_after = None;
    TARGET_FPS.store(0, Ordering::Release);
    ACTIVE_GAME_TID.store(tid, Ordering::Release);

    let mut allowed = CpuSet::zero();
    if unsafe { sched_getaffinity(0, size_of::<CpuSet>(), &mut allowed) } != 0 {
        return;
    }

    let selection = env::var("TML_GAME_CORES").ok();
    match selection.as_deref() {
        None | Some("profile") => apply_profile(),
        Some("system") => {}
        Some(custom) => {
            let Some(requested) = parse_custom_cpu_list(custom, &allowed) else {
                return;
            };
            if requested.count() > 0 && state.apply_mask(&requested) {
                log::info("Applied custom game-thread CPU affinity");
            } else {
                log::warn("Selected cores unavailable; using system scheduling");
            }
        }
    }

    let steady = env::var("TML_STEADY_CORES").ok();
    let cap = env::var("TML_GAME_FRAME_RATE_CAP").ok();
    if steady.as_deref() != Some("1") {
        return;
    }
    let Some(cap_str) = cap else {
        return;
    };
    let cap_fps = cap_str.trim().parse::<i32>().unwrap_or(0);
    if cap_fps <= 0 {
        TARGET_FPS.store(0, Ordering::Release);
        return;
    }

    let mut baseline = CpuSet::zero();
    if unsafe { sched_getaffinity(0, size_of::<CpuSet>(), &mut baseline) } != 0 {
        return;
    }
    // Derive economical cores from the post-profile baseline mask so high/max never pulls in LITTLE cores.
    let Some(scores) = read_core_scores(&baseline, "cpu_capacity")
        .or_else(|| read_core_scores(&baseline, "cpufreq/cpuinfo_max_freq"))
    else {
        return;
    };

    let economical = select_economical_cores(&scores);
    state.baseline = baseline;
    state.economical = economical;
    if economical.count() > 0 && baseline != economical {
        TARGET_FPS.store(cap_fps, Ordering::Release);
    }
}

#[no_mangle]
pub extern "C" fn rs_perf_cpu_sample_frame_rate(fps: c_int) {
    let target = TARGET_FPS.load(Ordering::Acquire);
    if target <= 0 || PAUSED.load(Ordering::Relaxed) {
        return;
    }

    thread_local! {
        static THIS_TID: c_int = unsafe { gettid() };
    }
    let tid = THIS_TID.with(|t| *t);

    let mut state = match SCHED_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    if TARGET_FPS.load(Ordering::Relaxed) <= 0
        || PAUSED.load(Ordering::Relaxed)
        || tid != state.game_tid
    {
        return;
    }

    let now = Instant::now();
    if let Some(last) = state.last_sample {
        if now.saturating_duration_since(last) > Duration::from_secs(3) {
            state.restore_baseline();
        }
    }
    state.last_sample = Some(now);

    if fps.saturating_mul(100) < target.saturating_mul(95) {
        state.restore_baseline();
        state.retry_after = Some(now + Duration::from_secs(20));
    } else if !state.parked
        && state.retry_after.map_or(true, |retry| now >= retry)
        && fps.saturating_mul(100) >= target.saturating_mul(98)
    {
        let since = *state.steady_since.get_or_insert(now);
        if now.saturating_duration_since(since) >= Duration::from_secs(8) {
            let econ = state.economical;
            state.parked = state.apply_mask(&econ);
            if state.parked {
                log::info("Steady FPS: using lower-frequency game cores");
            } else {
                state.retry_after = Some(now + Duration::from_secs(20));
            }
            state.steady_since = None;
        }
    } else {
        state.steady_since = None;
    }
}

#[no_mangle]
pub extern "C" fn rs_perf_cpu_pause_scheduling(pause: bool) {
    let mut state = match SCHED_STATE.lock() {
        Ok(g) => g,
        Err(e) => e.into_inner(),
    };
    PAUSED.store(pause, Ordering::Release);
    if pause {
        state.restore_baseline();
    }
}

#[no_mangle]
pub extern "C" fn tml_cpu_pin_loader_thread(saved_mask_out: *mut u64) -> c_int {
    if !saved_mask_out.is_null() {
        unsafe { *saved_mask_out = 0 };
    }
    let self_tid = unsafe { gettid() };
    if self_tid == ACTIVE_GAME_TID.load(Ordering::Acquire) {
        return 0;
    }

    let selection = env::var("TML_GAME_CORES").ok();
    if selection.as_deref() == Some("system") {
        return 0;
    }

    let mut allowed = CpuSet::zero();
    if unsafe { sched_getaffinity(0, size_of::<CpuSet>(), &mut allowed) } != 0 {
        return 0;
    }

    let target = match selection.as_deref() {
        None | Some("profile") => {
            if !is_performance_profile() {
                return 0;
            }
            let Some(scores) = read_core_scores(&allowed, "cpu_capacity")
                .or_else(|| read_core_scores(&allowed, "cpufreq/cpuinfo_max_freq"))
            else {
                return 0;
            };
            let Some(perf) = select_performance_cores(&scores) else {
                return 0;
            };
            perf
        }
        Some(custom) => {
            let Some(req) = parse_custom_cpu_list(custom, &allowed) else {
                return 0;
            };
            if req.count() == 0 {
                return 0;
            }
            req
        }
    };

    let mut saved: u64 = 0;
    let limit = CPU_SETSIZE.min(64);
    for cpu in 0..limit {
        if allowed.is_set(cpu) {
            saved |= 1u64 << cpu;
        }
    }
    if saved == 0 {
        return 0;
    }

    if unsafe { sched_setaffinity(0, size_of::<CpuSet>(), &target) } != 0 {
        let err = std::io::Error::last_os_error();
        log::warn(&format!(
            "CPU scheduling: loader thread {self_tid} affinity failed: {err}"
        ));
        return 0;
    }
    if !saved_mask_out.is_null() {
        unsafe { *saved_mask_out = saved };
    }
    let count = target.count();
    log::info(&format!(
        "CPU scheduling: loader thread {self_tid} restricted to {count} performance cores"
    ));
    1
}

#[no_mangle]
pub extern "C" fn tml_cpu_restore_thread_affinity(saved_mask: u64) {
    if saved_mask == 0 {
        return;
    }
    let mut restored = CpuSet::zero();
    let limit = CPU_SETSIZE.min(64);
    for cpu in 0..limit {
        if (saved_mask & (1u64 << cpu)) != 0 {
            restored.set(cpu);
        }
    }
    if restored.count() > 0 {
        unsafe {
            let _ = sched_setaffinity(0, size_of::<CpuSet>(), &restored);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn selects_big_and_prime_on_three_cluster_soc() {
        let scores = vec![
            (0, 300),
            (1, 300),
            (2, 300),
            (3, 300),
            (4, 700),
            (5, 700),
            (6, 700),
            (7, 1024),
        ];
        let perf = select_performance_cores(&scores).expect("expected perf cluster");
        assert_eq!(perf.count(), 4);
        assert!(!perf.is_set(0));
        assert!(perf.is_set(4));
        assert!(perf.is_set(7));
    }

    #[test]
    fn keeps_system_scheduling_on_all_big_soc() {
        // Snapdragon 8 Elite / Dimensity 9300+ style capacities (all >= 55% of max).
        let scores = vec![
            (0, 620),
            (1, 620),
            (2, 620),
            (3, 620),
            (4, 620),
            (5, 620),
            (6, 1024),
            (7, 1024),
        ];
        assert!(select_performance_cores(&scores).is_none());
    }

    #[test]
    fn parses_custom_cpu_list_and_rejects_malformed() {
        let mut allowed = CpuSet::zero();
        for c in 0..8 {
            allowed.set(c);
        }
        let parsed = parse_custom_cpu_list("4,5,6,7", &allowed).unwrap();
        assert_eq!(parsed.count(), 4);
        assert!(parsed.is_set(4));
        assert!(!parsed.is_set(3));

        assert_eq!(parse_custom_cpu_list("", &allowed).unwrap().count(), 0);
        assert!(parse_custom_cpu_list("4,,5", &allowed).is_none());
        assert!(parse_custom_cpu_list("4,abc", &allowed).is_none());
    }

    #[test]
    fn economical_cores_exclude_fastest_cluster() {
        let scores = vec![(4, 700), (5, 700), (6, 700), (7, 1024)];
        let econ = select_economical_cores(&scores);
        assert_eq!(econ.count(), 3);
        assert!(econ.is_set(4));
        assert!(!econ.is_set(7));
    }
}
