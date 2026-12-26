//! Unified Native Rust App Shell, Phase 1 Home / .NET screens, and Modal / Toast host.
//! Delegates Phase 2 Library pages to `ui_library.rs`.

use std::collections::{HashMap, VecDeque};

use crate::atlas::TextureAtlas;
use crate::renderer::{DrawList, Rect};
use crate::state::{
    icon_id, LibraryPayload, ModalKind, Rgba, ScreenMode, SettingChip, Skin, ThemePalette,
    TopTabItem, UiState,
};
use crate::ui_library;
use crate::ui_store;
use crate::ui_widgets::*;

const RAIL_ROUTES: [(&str, u8); 6] = [
    ("home", icon_id::HOME),
    ("games", icon_id::GAME),
    ("mods", icon_id::MOD),
    ("manage", icon_id::WRENCH),
    ("controls", icon_id::SLIDERS),
    ("settings", icon_id::SETTINGS),
];

#[derive(Copy, Clone, Debug)]
pub struct SpringRect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
    pub initialized: bool,
    pub settled: bool,
}

impl Default for SpringRect {
    fn default() -> Self {
        Self {
            x: 0.0,
            y: 0.0,
            w: 0.0,
            h: 0.0,
            initialized: false,
            settled: true,
        }
    }
}

impl SpringRect {
    pub fn step(&mut self, target: Rect, dt: f32, motion: bool) {
        if !self.initialized || !motion {
            self.x = target.x;
            self.y = target.y;
            self.w = target.w;
            self.h = target.h;
            self.initialized = true;
            self.settled = true;
            return;
        }
        let k = 1.0 - (-18.0 * dt.clamp(0.0, 0.05)).exp();
        self.x += (target.x - self.x) * k;
        self.y += (target.y - self.y) * k;
        self.w += (target.w - self.w) * k;
        self.h += (target.h - self.h) * k;
        if (target.x - self.x).abs() < 0.25
            && (target.y - self.y).abs() < 0.25
            && (target.w - self.w).abs() < 0.25
            && (target.h - self.h).abs() < 0.25
        {
            self.x = target.x;
            self.y = target.y;
            self.w = target.w;
            self.h = target.h;
            self.settled = true;
        } else {
            self.settled = false;
        }
    }

    pub fn as_rect(&self) -> Rect {
        Rect::new(self.x, self.y, self.w, self.h)
    }
}

#[derive(Clone, Debug)]
pub struct OpenDropdown {
    pub anchor: Rect,
    pub items: Vec<SettingChip>,
}

pub struct UiController {
    pub state: UiState,
    pub flow_time_nanos: u64,
    pub save_view: crate::ui_saves::View,
    pub home_tab: u8, // 0 = dashboard, 1 = overview
    pub selected_dotnet_major: u8,
    pub gog_panel: Option<[i32; 4]>,
    pub steam_focus: Option<(u8, i32)>,
    pub scroll_y: f32,
    pub scroll_vel: f32,
    pub max_scroll: f32,
    pub scroll_viewport: Rect,

    pub pointer_down: bool,
    pub pointer_pos: Option<(f32, f32)>,
    pub press_glow_pos: (f32, f32),
    pub press_glow_strength: f32,
    pointer_down_pos: (f32, f32),
    last_pointer_y: f32,
    dragging_scroll: bool,
    pressed_hit_id: Option<u32>,

    rail_rect: Rect,
    rail_slot_rects: [Rect; 6],
    rail_dragging: bool,
    rail_hover_idx: usize,
    rail_lens: SpringRect,
    rail_lens_bounce: BounceSpring,
    tab_lens: SpringRect,
    tab_lens_bounce: BounceSpring,
    last_tab_sig: usize,
    pub settings_cat_lens: SpringRect,
    pub settings_cat_bounce: BounceSpring,
    pub ui_time: f32,
    pub last_dt: f32,
    bounces: HashMap<u32, BounceSpring>,

    dl_anim_fraction: f32,
    dl_indeterminate_phase: f32,
    toast_alpha: f32,
    last_toast_text: String,

    pub local_confirm: Option<LocalConfirmModal>,
    pub open_dropdown_id: Option<u32>,
    pub active_dropdown: Option<OpenDropdown>,
    dropdown_anim: f32,
    pub hit_clip: Option<Rect>,
    pub(crate) hits: Vec<HitRegion>,
    sliders: Vec<SliderRegion>,
    pending_slider: Option<SliderRegion>,
    active_slider: Option<(u32, i32, String)>,
    pub actions: VecDeque<String>,
    pub(crate) translation_rows: Vec<usize>,
    last_translation_rows: Vec<usize>,
    last_translation_page: &'static str,
}

impl UiController {
    pub fn new() -> Self {
        Self {
            state: UiState::default(),
            flow_time_nanos: 0,
            save_view: Default::default(),
            home_tab: 0,
            selected_dotnet_major: 10,
            gog_panel: None,
            steam_focus: None,
            scroll_y: 0.0,
            scroll_vel: 0.0,
            max_scroll: 0.0,
            scroll_viewport: Rect::default(),
            pointer_down: false,
            pointer_pos: None,
            press_glow_pos: (-9999.0, -9999.0),
            press_glow_strength: 0.0,
            pointer_down_pos: (0.0, 0.0),
            last_pointer_y: 0.0,
            dragging_scroll: false,
            pressed_hit_id: None,
            rail_rect: Rect::default(),
            rail_slot_rects: [Rect::default(); 6],
            rail_dragging: false,
            rail_hover_idx: 0,
            rail_lens: SpringRect::default(),
            rail_lens_bounce: BounceSpring::default(),
            tab_lens: SpringRect::default(),
            tab_lens_bounce: BounceSpring::default(),
            last_tab_sig: 0,
            settings_cat_lens: SpringRect::default(),
            settings_cat_bounce: BounceSpring::default(),
            ui_time: 0.0,
            last_dt: 1.0 / 60.0,
            bounces: HashMap::new(),
            dl_anim_fraction: 0.0,
            dl_indeterminate_phase: 0.0,
            toast_alpha: 0.0,
            last_toast_text: String::new(),
            local_confirm: None,
            open_dropdown_id: None,
            active_dropdown: None,
            dropdown_anim: 0.0,
            hit_clip: None,
            hits: Vec::with_capacity(128),
            sliders: Vec::with_capacity(16),
            pending_slider: None,
            active_slider: None,
            actions: VecDeque::new(),
            translation_rows: Vec::new(),
            last_translation_rows: Vec::new(),
            last_translation_page: "",
        }
    }

    pub fn apply_state(&mut self, next: UiState) {
        // A replacement payload can change the equipment, translated labels or font in place.
        self.save_view.invalidate_equipment();
        let panel = |state: &UiState| match &state.library {
            LibraryPayload::Saves(s) => (s.expanded.clone(), s.group),
            _ => Default::default(),
        };
        if panel(&next) != panel(&self.state) {
            self.save_view.reset_panel();
            self.scroll_vel = 0.0;
            self.pressed_hit_id = None;
        }
        let screen_changed = next.screen_mode != self.state.screen_mode;
        let steam_phase_changed = matches!((&self.state.library, &next.library),
            (LibraryPayload::Steam(old), LibraryPayload::Steam(new)) if old.phase != new.phase);
        let gog_phase_changed = matches!((&self.state.library, &next.library),
            (LibraryPayload::Gog(old), LibraryPayload::Gog(new)) if old.ready != new.ready);
        if screen_changed || steam_phase_changed || gog_phase_changed {
            self.gog_panel = None;
            self.steam_focus = None;
            self.save_view = Default::default();
            self.scroll_y = 0.0;
            self.scroll_vel = 0.0;
            self.local_confirm = None;
            self.open_dropdown_id = None;
            self.active_dropdown = None;
            self.dropdown_anim = 0.0;
            self.pressed_hit_id = None;
            self.pending_slider = None;
            self.active_slider = None;
            self.settings_cat_lens.initialized = false;
            self.bounces.clear();
        }
        let was_net_modal = self.state.modal_kind == ModalKind::DotnetSetup;
        let is_net_modal = next.modal_kind == ModalKind::DotnetSetup;
        if !was_net_modal && is_net_modal {
            self.selected_dotnet_major =
                if next.preferred_dotnet_major == 11 && next.net11_supported {
                    11
                } else if next.net10_supported {
                    10
                } else {
                    11
                };
        }
        if !next.s_toast.is_empty() {
            self.last_toast_text = next.s_toast.clone();
        }
        self.state = next;
    }

    pub fn on_touch(&mut self, action: i32, x: f32, y: f32, density: f32) {
        let save_panel =
            matches!(&self.state.library, LibraryPayload::Saves(s) if !s.expanded.is_empty());
        if matches!(self.state.library, LibraryPayload::Saves(_))
            && self.local_confirm.is_none()
            && self.state.modal_kind == ModalKind::None
            && self.save_view.touch(action, x, y, density)
        {
            if let Some(pid) = self.pressed_hit_id.take() {
                if let Some(b) = self.bounces.get_mut(&pid) {
                    b.cancel();
                }
            }
            self.pointer_down = false;
            self.pointer_pos = None;
            return;
        }
        let modal_open =
            save_panel || self.state.modal_kind != ModalKind::None || self.local_confirm.is_some();
        let overlay_open = modal_open || self.open_dropdown_id.is_some();
        match action {
            0 => {
                self.pointer_down = true;
                self.pointer_pos = Some((x, y));
                self.press_glow_pos = (x, y);
                self.pointer_down_pos = (x, y);
                self.last_pointer_y = y;
                self.dragging_scroll = false;
                self.scroll_vel = 0.0;
                self.rail_dragging = false;
                self.pressed_hit_id = None;
                self.pending_slider = None;
                self.active_slider = None;

                if self.state.screen_mode != ScreenMode::DotnetDownload
                    && !overlay_open
                    && self.rail_rect.contains(x, y)
                {
                    if let Some(idx) = self.rail_index_at(x, y) {
                        self.rail_dragging = true;
                        self.rail_hover_idx = idx;
                        self.rail_lens_bounce.press(0.89);
                    }
                    return;
                }

                if !overlay_open {
                    for s in self.sliders.iter().rev() {
                        if s.hit_rect.contains(x, y) {
                            // Wait for horizontal drag vs vertical scroll disambiguation before mutating.
                            self.pending_slider = Some(s.clone());
                            return;
                        }
                    }
                }

                for hit in self.hits.iter().rev() {
                    if hit.enabled && hit.rect.contains(x, y) {
                        self.pressed_hit_id = Some(hit.id);
                        self.bounces.entry(hit.id).or_default().press(0.935);
                        if (20..30).contains(&hit.id) {
                            self.tab_lens_bounce.press(0.91);
                        } else if (4010..4025).contains(&hit.id) {
                            self.settings_cat_bounce.press(0.92);
                        }
                        break;
                    }
                }
            }
            2 => {
                self.pointer_pos = Some((x, y));
                // Smoothly follow pointer during press/drag
                self.press_glow_pos.0 += (x - self.press_glow_pos.0) * 0.45;
                self.press_glow_pos.1 += (y - self.press_glow_pos.1) * 0.45;
                if let Some((sid, _, _)) = &self.active_slider {
                    let sid = *sid;
                    if let Some(s) = self.sliders.iter().find(|s| s.id == sid) {
                        let val = s.value_for_x(x);
                        let prefix = s.action_prefix.clone();
                        self.active_slider = Some((sid, val, prefix));
                    }
                    return;
                }
                if let Some(ps) = self.pending_slider.clone() {
                    let dx = (x - self.pointer_down_pos.0).abs();
                    let dy = (y - self.pointer_down_pos.1).abs();
                    if dx > 8.0 * density && dx >= dy {
                        let val = ps.value_for_x(x);
                        self.active_slider = Some((ps.id, val, ps.action_prefix));
                        self.pending_slider = None;
                        return;
                    } else if dy > 8.0 * density && dy > dx {
                        // User intends to scroll vertically, not drag the slider.
                        self.pending_slider = None;
                    } else {
                        self.last_pointer_y = y;
                        return;
                    }
                }
                if self.rail_dragging {
                    if let Some(idx) = self.rail_index_at(x, y) {
                        self.rail_hover_idx = idx;
                    }
                    return;
                }
                if self.pointer_down
                    && self.state.screen_mode != ScreenMode::DotnetDownload
                    && !overlay_open
                    && self.max_scroll > 0.5
                    && self
                        .scroll_viewport
                        .contains(self.pointer_down_pos.0, self.pointer_down_pos.1)
                {
                    let dy_total = (y - self.pointer_down_pos.1).abs();
                    if dy_total > 8.0 * density {
                        self.dragging_scroll = true;
                        if let Some(pid) = self.pressed_hit_id.take() {
                            if let Some(b) = self.bounces.get_mut(&pid) {
                                b.cancel();
                            }
                        }
                        self.tab_lens_bounce.cancel();
                        self.settings_cat_bounce.cancel();
                    }
                    if self.dragging_scroll {
                        let dy = self.last_pointer_y - y;
                        self.scroll_y = (self.scroll_y + dy).clamp(0.0, self.max_scroll);
                        self.scroll_vel = dy * 60.0;
                    }
                }
                self.last_pointer_y = y;
            }
            1 => {
                self.pointer_down = false;
                self.pointer_pos = None;
                if let Some((_, val, prefix)) = self.active_slider.take() {
                    self.actions.push_back(format!("{prefix}:{val}"));
                    return;
                }
                if let Some(ps) = self.pending_slider.take() {
                    if !self.dragging_scroll {
                        let val = ps.value_for_x(x);
                        self.actions
                            .push_back(format!("{}:{val}", ps.action_prefix));
                    }
                    self.dragging_scroll = false;
                    return;
                }
                if self.rail_dragging {
                    self.rail_dragging = false;
                    let target = self.rail_index_at(x, y).unwrap_or(self.rail_hover_idx);
                    self.rail_hover_idx = self.state.rail_active_idx as usize;
                    // Always give the active rail lens a lively tactile bounce, even when tapping the active menu!
                    self.rail_lens_bounce.release_bounce(3.5);
                    if !self.state.active_search_key.is_empty() {
                        self.actions.push_back("search.blur".into());
                    }
                    let route = RAIL_ROUTES[target].0;
                    if target != self.state.rail_active_idx as usize || self.state.can_go_back {
                        self.actions.push_back(format!("nav:{route}"));
                    }
                    return;
                }
                let was_scroll = self.dragging_scroll;
                self.dragging_scroll = false;
                let pressed = self.pressed_hit_id.take();
                if !was_scroll {
                    let mut handled_search_hit = false;
                    if let Some(pid) = pressed {
                        let mut matched_action: Option<String> = None;
                        for hit in self.hits.iter().rev() {
                            if hit.id == pid && hit.enabled && hit.rect.contains(x, y) {
                                matched_action = Some(hit.action.clone());
                                break;
                            }
                        }
                        if let Some(act) = matched_action {
                            self.bounces.entry(pid).or_default().release_bounce(3.2);
                            if (20..30).contains(&pid) {
                                self.tab_lens_bounce.release_bounce(3.5);
                            } else if (4010..4025).contains(&pid) {
                                self.settings_cat_bounce.release_bounce(3.5);
                            }
                            if act.starts_with("prompt:") || act.starts_with("search.clear:") {
                                handled_search_hit = true;
                            }
                            self.handle_local_or_emit(&act);
                        } else {
                            if let Some(b) = self.bounces.get_mut(&pid) {
                                b.cancel();
                            }
                            self.tab_lens_bounce.cancel();
                            self.settings_cat_bounce.cancel();
                        }
                    }
                    if !handled_search_hit && !self.state.active_search_key.is_empty() {
                        self.actions.push_back("search.blur".into());
                    }
                } else if let Some(pid) = pressed {
                    if let Some(b) = self.bounces.get_mut(&pid) {
                        b.cancel();
                    }
                    self.tab_lens_bounce.cancel();
                    self.settings_cat_bounce.cancel();
                }
            }
            _ => {
                self.pointer_down = false;
                self.pointer_pos = None;
                self.dragging_scroll = false;
                self.rail_dragging = false;
                self.rail_hover_idx = self.state.rail_active_idx as usize;
                self.rail_lens_bounce.cancel();
                self.tab_lens_bounce.cancel();
                self.settings_cat_bounce.cancel();
                if let Some(pid) = self.pressed_hit_id.take() {
                    if let Some(b) = self.bounces.get_mut(&pid) {
                        b.cancel();
                    }
                }
                self.pending_slider = None;
                self.active_slider = None;
            }
        }
    }

    pub fn on_back(&mut self) -> bool {
        if self.state.screen_mode == ScreenMode::DotnetDownload {
            self.actions.push_back("cancel".into());
            return true;
        }
        if self.state.screen_mode == ScreenMode::Notice {
            self.actions.push_back("notice.exit".into());
            return true;
        }
        if self.open_dropdown_id.is_some() {
            self.open_dropdown_id = None;
            return true;
        }
        if self.local_confirm.is_some() {
            self.local_confirm = None;
            return true;
        }
        if self.state.modal_kind != ModalKind::None {
            self.actions.push_back("modal.dismiss".into());
            return true;
        }
        self.actions.push_back("sys.back".into());
        true
    }

    fn handle_local_or_emit(&mut self, action: &str) {
        if action.is_empty() {
            return;
        }
        if let Some(command) = action.strip_prefix("saveview:") {
            self.save_view.command(command);
            return;
        }
        if let Some(rest) = action.strip_prefix("confirm:") {
            let parts: Vec<&str> = rest.split('\x1f').collect();
            if parts.len() >= 5 {
                self.local_confirm = Some(LocalConfirmModal {
                    confirm_action: parts[0].to_owned(),
                    title: parts[1].to_owned(),
                    body: parts[2].to_owned(),
                    confirm_label: parts[3].to_owned(),
                    cancel_label: self.state.s_cancel_common.clone(),
                    destructive: parts[4] == "1",
                });
                return;
            }
        }
        if let Some(rest) = action.strip_prefix("info:") {
            let parts: Vec<&str> = rest.split('\x1f').collect();
            if parts.len() >= 2 {
                self.local_confirm = Some(LocalConfirmModal {
                    title: parts[0].to_owned(),
                    body: parts[1].to_owned(),
                    confirm_label: self.state.s_close_common.clone(),
                    cancel_label: String::new(),
                    confirm_action: String::new(),
                    destructive: false,
                });
                return;
            }
        }

        if let Some(id_str) = action.strip_prefix("dropdown.toggle:") {
            if let Ok(id) = id_str.parse::<u32>() {
                if self.open_dropdown_id == Some(id) {
                    self.open_dropdown_id = None;
                } else {
                    self.open_dropdown_id = Some(id);
                    self.dropdown_anim = 0.0;
                }
            }
            return;
        }
        if let Some(inner) = action.strip_prefix("dropdown.pick:") {
            self.open_dropdown_id = None;
            if !inner.is_empty() {
                self.handle_local_or_emit(inner);
            }
            return;
        }

        match action {
            "noop:bounce" => {}
            "dropdown.close" => {
                self.open_dropdown_id = None;
            }
            "local.confirm.dismiss" => {
                self.local_confirm = None;
            }
            "local.confirm.accept" => {
                if let Some(modal) = self.local_confirm.take() {
                    if !modal.confirm_action.is_empty() {
                        self.actions.push_back(modal.confirm_action);
                    }
                }
            }
            "tab:dashboard" => {
                self.home_tab = 0;
                self.scroll_y = 0.0;
            }
            "tab:overview" => {
                self.home_tab = 1;
                self.scroll_y = 0.0;
            }
            "net.select:10" => self.selected_dotnet_major = 10,
            "net.select:11" => self.selected_dotnet_major = 11,
            "net.confirm" => {
                self.actions
                    .push_back(format!("runtime.download:{}", self.selected_dotnet_major));
            }
            _ => {
                if action.starts_with("settings.cat:") {
                    self.scroll_y = 0.0;
                    self.scroll_vel = 0.0;
                    self.open_dropdown_id = None;
                }
                self.actions.push_back(action.to_owned());
            }
        }
    }

    fn rail_index_at(&self, x: f32, y: f32) -> Option<usize> {
        for (i, r) in self.rail_slot_rects.iter().enumerate() {
            if r.contains(x, y) {
                return Some(i);
            }
        }
        None
    }

    pub fn step_animations(&mut self, dt_secs: f32) {
        let dt = dt_secs.clamp(0.0, 0.1);
        self.ui_time = (self.ui_time + dt) % 1000.0;
        if self.state.motion && self.state.flow_speed > 0 && self.state.flow_fade < 100 {
            let delta_ns = (dt as f64 * 1_000_000_000.0) as u64;
            let scaled = delta_ns * (self.state.flow_speed.clamp(0, 200) as u64) / 100;
            self.flow_time_nanos = (self.flow_time_nanos + scaled) % 28_000_000_000;
        }

        let motion = self.state.motion;
        if motion {
            if self.pointer_down {
                let k_up = 1.0 - (-3.6 * dt).exp();
                self.press_glow_strength += (1.0 - self.press_glow_strength) * k_up;
            } else if self.press_glow_strength > 0.001 {
                let k_dn = 1.0 - (-2.0 * dt).exp();
                self.press_glow_strength *= 1.0 - k_dn;
                if self.press_glow_strength < 0.002 {
                    self.press_glow_strength = 0.0;
                }
            }
        } else {
            self.press_glow_strength = 0.0;
        }
        if self.open_dropdown_id.is_some() {
            if motion {
                let kd = 1.0 - (-18.0 * dt).exp();
                self.dropdown_anim += (1.0 - self.dropdown_anim) * kd;
                if (1.0 - self.dropdown_anim).abs() < 0.002 {
                    self.dropdown_anim = 1.0;
                }
            } else {
                self.dropdown_anim = 1.0;
            }
        } else {
            self.dropdown_anim = 0.0;
        }
        self.rail_lens_bounce.step(dt, motion);
        self.tab_lens_bounce.step(dt, motion);
        self.settings_cat_bounce.step(dt, motion);
        self.bounces.retain(|_, b| b.step(dt, motion));

        if !self.pointer_down && self.scroll_vel.abs() > 1.0 && self.max_scroll > 0.5 {
            self.scroll_y = (self.scroll_y + self.scroll_vel * dt).clamp(0.0, self.max_scroll);
            self.scroll_vel *= (-10.0 * dt).exp();
            if self.scroll_vel.abs() <= 1.0
                || self.scroll_y <= 0.0
                || self.scroll_y >= self.max_scroll
            {
                self.scroll_vel = 0.0;
            }
        }

        let target_frac = if self.state.download_progress >= 0 {
            (self.state.download_progress.clamp(0, 100) as f32) / 100.0
        } else {
            0.0
        };
        let k = 1.0 - (-12.0 * dt).exp();
        self.dl_anim_fraction += (target_frac - self.dl_anim_fraction) * k;
        if (target_frac - self.dl_anim_fraction).abs() < 0.001 {
            self.dl_anim_fraction = target_frac;
        }
        self.dl_indeterminate_phase = (self.dl_indeterminate_phase + dt * 1.15) % 1.0;

        let toast_target = if self.state.s_toast.is_empty() {
            0.0
        } else {
            1.0
        };
        let tk = if self.state.motion {
            1.0 - (-16.0 * dt).exp()
        } else {
            1.0
        };
        self.toast_alpha += (toast_target - self.toast_alpha) * tk;
        if (toast_target - self.toast_alpha).abs() < 0.001 {
            self.toast_alpha = toast_target;
        }
    }

    /// Returns `true` when any continuous animation, spring, scroll fling, text caret,
    /// or download progress indicator requires another VSync frame.
    pub fn needs_continuous_redraw(&self) -> bool {
        if self.state.skin == Skin::Liquid
            && self.state.motion
            && self.state.flow_speed > 0
            && self.state.flow_fade < 100
        {
            return true;
        }
        if self.pointer_down || self.press_glow_strength > 0.001 {
            return true;
        }
        if self.open_dropdown_id.is_some() && self.dropdown_anim < 0.999 {
            return true;
        }
        if !self.rail_lens.settled || !self.tab_lens.settled || !self.settings_cat_lens.settled {
            return true;
        }
        if self.rail_lens_bounce.is_bouncing()
            || self.tab_lens_bounce.is_bouncing()
            || self.settings_cat_bounce.is_bouncing()
            || !self.bounces.is_empty()
        {
            return true;
        }
        if !self.pointer_down && self.scroll_vel.abs() > 1.0 && self.max_scroll > 0.5 {
            return true;
        }
        if !self.state.active_search_key.is_empty() {
            return true;
        }
        if self.state.screen_mode == ScreenMode::DotnetDownload {
            return true;
        }
        let target_frac = if self.state.download_progress >= 0 {
            (self.state.download_progress.clamp(0, 100) as f32) / 100.0
        } else {
            0.0
        };
        if (self.dl_anim_fraction - target_frac).abs() > 0.002 {
            return true;
        }
        let toast_target = if self.state.s_toast.is_empty() {
            0.0
        } else {
            1.0
        };
        if (self.toast_alpha - toast_target).abs() > 0.002 {
            return true;
        }
        !self.actions.is_empty()
    }

    pub(crate) fn clip_rect(r: Rect, clip: Option<Rect>) -> Option<Rect> {
        let Some(c) = clip else {
            return Some(r);
        };
        let x0 = r.x.max(c.x);
        let y0 = r.y.max(c.y);
        let x1 = r.right().min(c.right());
        let y1 = r.bottom().min(c.bottom());
        if x1 - x0 > 1.0 && y1 - y0 > 1.0 {
            Some(Rect::new(x0, y0, x1 - x0, y1 - y0))
        } else {
            None
        }
    }

    pub fn is_settings_cat_pressed(&self) -> bool {
        self.pressed_hit_id
            .map_or(false, |id| (4010..4025).contains(&id))
    }

    pub fn bounce_scale(&self, id: u32) -> f32 {
        self.bounces.get(&id).map(|b| b.scale).unwrap_or(1.0)
    }

    pub fn bounce_rect(&self, id: u32, rect: Rect) -> Rect {
        rect.scale_centered(self.bounce_scale(id))
    }

    pub fn push_hit_bounced(
        &mut self,
        id: u32,
        rect: Rect,
        action: impl Into<String>,
        enabled: bool,
    ) -> (f32, Rect) {
        let p = self.push_hit(id, rect, action, enabled);
        (p, self.bounce_rect(id, rect))
    }

    pub fn push_hit(
        &mut self,
        id: u32,
        rect: Rect,
        action: impl Into<String>,
        enabled: bool,
    ) -> f32 {
        let Some(clipped) = Self::clip_rect(rect, self.hit_clip) else {
            return 0.0;
        };
        self.hits.push(HitRegion {
            id,
            rect: clipped,
            action: action.into(),
            enabled,
        });
        if enabled && self.pressed_hit_id == Some(id) {
            1.0
        } else {
            0.0
        }
    }

    pub fn push_slider(
        &mut self,
        id: u32,
        track_rect: Rect,
        hit_rect: Rect,
        min: i32,
        max: i32,
        step: i32,
        action_prefix: impl Into<String>,
    ) -> Option<i32> {
        if let Some(clipped_hit) = Self::clip_rect(hit_rect, self.hit_clip) {
            self.sliders.push(SliderRegion {
                id,
                track_rect,
                hit_rect: clipped_hit,
                min,
                max,
                step,
                action_prefix: action_prefix.into(),
            });
        }
        match &self.active_slider {
            Some((sid, val, _)) if *sid == id => Some(*val),
            _ => None,
        }
    }

    // Reuse the same culling decisions as drawing, including partially visible cards.
    fn publish_translation_rows(&mut self, page: &'static str) {
        if page == self.last_translation_page && self.translation_rows == self.last_translation_rows
        {
            return;
        }
        if !page.is_empty() {
            let rows = self
                .translation_rows
                .iter()
                .map(usize::to_string)
                .collect::<Vec<_>>()
                .join(",");
            self.actions
                .push_back(format!("translation.visible:{page}:{rows}"));
        }
        self.last_translation_page = page;
        self.last_translation_rows
            .clone_from(&self.translation_rows);
    }

    pub fn build_frame(
        &mut self,
        width: f32,
        height: f32,
        density: f32,
        dt: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        list.clear();
        self.translation_rows.clear();
        self.hits.clear();
        self.sliders.clear();
        self.active_dropdown = None;
        self.hit_clip = None;
        self.save_view.regions.clear();
        if !matches!(&self.state.library, LibraryPayload::Saves(s) if !s.map_path.is_empty()) {
            atlas.set_map("", (0, 0));
        }
        self.last_dt = dt.clamp(0.0, 0.05);
        if width <= 1.0 || height <= 1.0 {
            return;
        }

        let palette = ThemePalette::for_skin(self.state.skin, self.state.dark);
        let state = self.state.clone();

        if state.screen_mode == ScreenMode::DotnetDownload {
            self.build_dotnet_download(&state, &palette, width, height, density, atlas, list);
        } else if let (ScreenMode::Notice, LibraryPayload::Notice(notice)) =
            (state.screen_mode, &state.library)
        {
            ui_store::build_notice_screen(
                self, &state, notice, &palette, width, height, density, atlas, list,
            );
        } else {
            self.build_shell_and_page(&state, &palette, width, height, density, dt, atlas, list);
            if let LibraryPayload::Saves(saves) = &state.library {
                if !saves.expanded.is_empty() {
                    self.hits.clear();
                    self.sliders.clear();
                    self.hit_clip = None;
                    self.save_view.regions.clear();
                    crate::ui_saves::panel(
                        self, saves, &palette, width, height, density, atlas, list,
                    );
                }
            }
            if let Some(local) = self.local_confirm.clone() {
                self.build_local_confirm(
                    &state, &local, &palette, width, height, density, atlas, list,
                );
            } else if state.modal_kind != ModalKind::None {
                self.build_modal(&state, &palette, width, height, density, atlas, list);
            } else {
                self.draw_open_dropdown(&state, &palette, width, height, density, atlas, list);
            }
        }

        self.publish_translation_rows(match &state.library {
            LibraryPayload::Workshop(_) => "workshop",
            LibraryPayload::Mods(_) => "manage",
            LibraryPayload::Textures(_) => "textures",
            LibraryPayload::Downloads(_) => "downloads",
            _ => "",
        });

        // Floating Liquid Glass toast notification at bottom center.
        if self.toast_alpha > 0.02 && !self.last_toast_text.is_empty() {
            let max_w = (width - 48.0 * density).min(420.0 * density);
            let font_px = 12.5 * density;
            let (tw, th) =
                measure_text_multiline(atlas, &self.last_toast_text, font_px, false, max_w, 2);
            let pad_x = 20.0 * density;
            let pad_y = 11.0 * density;
            let pw = (tw + pad_x * 2.0).min(max_w + pad_x * 2.0);
            let ph = th + pad_y * 2.0;
            let px = (width - pw) * 0.5;
            let slide = (1.0 - self.toast_alpha) * 10.0 * density;
            let py = height - ph - 28.0 * density + slide;
            let pill = Rect::new(px, py, pw, ph);
            if state.skin == Skin::Liquid {
                list.glass(glass_spec(
                    &state,
                    &palette,
                    pill,
                    ph * 0.5,
                    2.0,
                    1.0,
                    Rgba::TRANSPARENT,
                    0.0,
                ));
            } else {
                list.rect_rounded(
                    pill,
                    11.0 * density,
                    2.0,
                    Rgba::from_rgb_hex(0x243c2d, self.toast_alpha),
                );
            }
            let text_col = if state.skin == Skin::Liquid {
                palette.on_surface.with_alpha(self.toast_alpha)
            } else {
                Rgba::from_rgb_hex(0xf1f5ea, self.toast_alpha)
            };
            list.text(
                atlas,
                &self.last_toast_text,
                px + pad_x,
                py + (ph - th) * 0.5,
                font_px,
                false,
                pw - pad_x * 2.0,
                2,
                1,
                text_col,
            );
        }
    }

    // -----------------------------------------------------------------------
    // Unified App Shell (Navigation Rail + Top Bar + Page Body + Optional Dock)
    // -----------------------------------------------------------------------
    #[allow(clippy::too_many_arguments)]
    fn build_shell_and_page(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        width: f32,
        height: f32,
        dp: f32,
        dt: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        let width_dp = width / dp;
        let portrait = width_dp <= 480.0;
        let liquid = state.skin == Skin::Liquid;
        let is_home = state.screen_mode == ScreenMode::Home;
        let in_game_overlay = !state.return_to_game_label.is_empty();

        // 1. Navigation Rail (hidden when opened from in-game Workshop overlay)
        let content_area: Rect;
        if in_game_overlay {
            self.rail_rect = Rect::default();
            content_area = Rect::new(0.0, 0.0, width, height);
        } else if portrait {
            let rail_h = if liquid { 62.0 * dp } else { 66.0 * dp };
            let rail_pad_x = if liquid { 14.0 * dp } else { 0.0 };
            let rail_pad_b = if liquid { 12.0 * dp } else { 0.0 };
            let rail = Rect::new(
                rail_pad_x,
                height - rail_h - rail_pad_b,
                width - rail_pad_x * 2.0,
                rail_h,
            );
            self.draw_rail(state, palette, rail, true, dp, dt, list);
            content_area = Rect::new(
                0.0,
                0.0,
                width,
                rail.y - if liquid { 4.0 * dp } else { 0.0 },
            );
        } else {
            let rail_w = if liquid { 74.0 * dp } else { 76.0 * dp };
            let pad = if liquid { 8.0 * dp } else { 0.0 };
            let rail = Rect::new(pad, pad, rail_w, height - pad * 2.0);
            self.draw_rail(state, palette, rail, false, dp, dt, list);
            let left = rail.right() + if liquid { 4.0 * dp } else { 0.0 };
            content_area = Rect::new(left, 0.0, width - left, height);
        }

        // 2. Top Bar
        let top_pad_x = if liquid {
            12.0 * dp
        } else if portrait {
            14.0 * dp
        } else {
            20.0 * dp
        };
        let top_pad_y = if liquid {
            if portrait {
                10.0 * dp
            } else {
                8.0 * dp
            }
        } else {
            4.0 * dp
        };
        let top_row_h = if portrait { 48.0 * dp } else { 44.0 * dp };
        let top_y = content_area.y + top_pad_y;
        let cap_h = if portrait { 42.0 * dp } else { 40.0 * dp };

        let mut left_x = content_area.x + top_pad_x;
        if in_game_overlay {
            let rw = measure_pill_w(atlas, &state.return_to_game_label, 12.5 * dp, true, dp);
            let rr = Rect::new(left_x, top_y + (top_row_h - cap_h) * 0.5, rw, cap_h);
            let (p_rtg, rrd) = self.push_hit_bounced(8, rr, "returnToGame", true);
            draw_pill_button(
                state,
                palette,
                rrd,
                &state.return_to_game_label,
                Some(icon_id::ARROW_BACK),
                PillStyle::Primary,
                true,
                p_rtg,
                dp,
                atlas,
                list,
            );
            left_x = rr.right() + 8.0 * dp;
        } else if state.can_go_back {
            let back_r = Rect::new(left_x, top_y + (top_row_h - cap_h) * 0.5, cap_h, cap_h);
            let (p_bk, bkd) = self.push_hit_bounced(9, back_r, "sys.back", true);
            if liquid {
                list.glass(glass_spec(
                    state,
                    palette,
                    bkd,
                    bkd.h * 0.5,
                    2.0,
                    1.15,
                    Rgba::TRANSPARENT,
                    p_bk,
                ));
            }
            list.icon(
                center_square(bkd, 18.0 * dp * self.bounce_scale(9)),
                icon_id::ARROW_BACK,
                palette.on_surface,
            );
            left_x = back_r.right() + 6.0 * dp;
        } else if state.screen_mode == ScreenMode::Workshop {
            // The sibling Resources tab has a back button. Reserve its space on both tabs.
            left_x += cap_h + 6.0 * dp;
        }

        // Title capsule (tactile tap bounce even on current screen)
        let title_font = if liquid { 15.0 * dp } else { 18.0 * dp };
        let (title_tw, title_th) =
            measure_text_w(atlas, &state.page_title, title_font, true, 165.0 * dp);
        let title_cap_w = (title_tw + 28.0 * dp).max(66.0 * dp);
        let title_cap = Rect::new(
            left_x,
            top_y + (top_row_h - cap_h) * 0.5,
            title_cap_w,
            cap_h,
        );
        let (p_title, title_d) = self.push_hit_bounced(7, title_cap, "noop:bounce", true);
        if liquid {
            list.glass(glass_spec(
                state,
                palette,
                title_d,
                title_d.h * 0.5,
                2.0,
                1.15,
                Rgba::TRANSPARENT,
                p_title,
            ));
        }
        list.text(
            atlas,
            &state.page_title,
            title_d.x + (title_d.w - title_tw) * 0.5,
            title_d.y + (title_d.h - title_th) * 0.5,
            title_font,
            true,
            title_cap.w - 24.0 * dp,
            1,
            0,
            palette.on_surface,
        );

        // Right action capsule (Info, [Games in portrait Home], Downloads)
        let action_btn_sz = 40.0 * dp;
        let show_portrait_games = portrait && is_home;
        let action_count = if show_portrait_games { 3 } else { 2 };
        let action_cap_w = action_btn_sz * (action_count as f32) + 8.0 * dp;
        let action_cap = Rect::new(
            content_area.right() - top_pad_x - action_cap_w,
            top_y + (top_row_h - cap_h) * 0.5,
            action_cap_w,
            cap_h,
        );
        if liquid {
            list.glass(glass_spec(
                state,
                palette,
                action_cap,
                cap_h * 0.5,
                2.0,
                1.15,
                Rgba::TRANSPARENT,
                0.0,
            ));
        }
        let mut ax = action_cap.x + 4.0 * dp;
        let info_r = Rect::new(ax, action_cap.y, action_btn_sz, cap_h);
        let (p_info, info_d) = self.push_hit_bounced(10, info_r, "home.help", true);
        if p_info > 0.0 || (self.bounce_scale(10) - 1.0).abs() > 0.01 {
            list.rect_rounded(
                info_d.inset(3.0 * dp, 3.0 * dp),
                18.0 * dp,
                2.0,
                palette.on_surface.with_alpha(0.10),
            );
        }
        list.icon(
            center_square(info_d, 19.0 * dp * self.bounce_scale(10)),
            icon_id::INFO,
            palette.on_surface,
        );
        ax += action_btn_sz;

        if show_portrait_games {
            let game_r = Rect::new(ax, action_cap.y, action_btn_sz, cap_h);
            let (p_game, game_d) = self.push_hit_bounced(11, game_r, "nav:games_terraria", true);
            if p_game > 0.0 || (self.bounce_scale(11) - 1.0).abs() > 0.01 {
                list.rect_rounded(
                    game_d.inset(3.0 * dp, 3.0 * dp),
                    18.0 * dp,
                    2.0,
                    palette.on_surface.with_alpha(0.10),
                );
            }
            list.icon(
                center_square(game_d, 18.0 * dp * self.bounce_scale(11)),
                icon_id::GAME,
                palette.on_surface,
            );
            ax += action_btn_sz;
        }

        let dl_r = Rect::new(ax, action_cap.y, action_btn_sz, cap_h);
        let (p_dl, dl_d) = self.push_hit_bounced(12, dl_r, "nav:downloads", true);
        if p_dl > 0.0 || (self.bounce_scale(12) - 1.0).abs() > 0.01 {
            list.rect_rounded(
                dl_d.inset(3.0 * dp, 3.0 * dp),
                18.0 * dp,
                2.0,
                palette.on_surface.with_alpha(0.10),
            );
        }
        list.icon(
            center_square(dl_d, 19.0 * dp * self.bounce_scale(12)),
            icon_id::DOWNLOAD,
            palette.on_surface,
        );

        // Optional primary Import capsule next to right action capsule (on Manage Mods / Textures)
        let mut center_right = action_cap.x - 10.0 * dp;
        if !state.top_import_label.is_empty() {
            let imp_w = measure_pill_w(atlas, &state.top_import_label, 12.5 * dp, true, dp);
            let imp_r = Rect::new(
                action_cap.x - 8.0 * dp - imp_w,
                top_y + (top_row_h - cap_h) * 0.5,
                imp_w,
                cap_h,
            );
            let (p_imp, imp_d) = self.push_hit_bounced(13, imp_r, "top.importMenu", !state.busy);
            draw_pill_button(
                state,
                palette,
                imp_d,
                &state.top_import_label,
                Some(icon_id::DOWNLOAD),
                PillStyle::Selected,
                !state.busy,
                p_imp,
                dp,
                atlas,
                list,
            );
            center_right = imp_r.x - 10.0 * dp;
        }

        // Top Segmented Tabs (Home uses local home_tab; Library pages pass state.top_tabs)
        let tabs: Vec<TopTabItem> = if is_home {
            vec![
                TopTabItem {
                    action: "tab:dashboard".into(),
                    label: state.s_tab_dashboard.clone(),
                    selected: self.home_tab == 0,
                },
                TopTabItem {
                    action: "tab:overview".into(),
                    label: state.s_tab_overview.clone(),
                    selected: self.home_tab == 1,
                },
                TopTabItem {
                    action: "home.news".into(),
                    label: state.s_tab_news.clone(),
                    selected: false,
                },
            ]
        } else {
            state.top_tabs.clone()
        };

        let mut top_bar_bottom = top_y + top_row_h + 10.0 * dp;
        if !tabs.is_empty() {
            let tab_font = 12.5 * dp;
            let mut tab_ws: Vec<f32> = Vec::with_capacity(tabs.len());
            let mut total_tabs_w = 8.0 * dp;
            for t in &tabs {
                // Selection changes the text weight, never the hit boxes. The translation
                // control also changes its label as results arrive or the view is toggled.
                let w = if t.action == "translation.view" {
                    // Keep this slot stable while its label changes, but size it like the
                    // neighboring tabs instead of reserving an oversized text area.
                    84.0 * dp
                } else {
                    let tw = measure_text_w(atlas, &t.label, tab_font, true, 130.0 * dp).0;
                    (tw + if portrait { 20.0 * dp } else { 28.0 * dp }).max(52.0 * dp)
                };
                tab_ws.push(w);
                total_tabs_w += w;
            }
            let tabs_h = 40.0 * dp;
            let tabs_rect = if portrait {
                let tw = total_tabs_w.min(content_area.w - top_pad_x * 2.0);
                Rect::new(
                    content_area.x + (content_area.w - tw) * 0.5,
                    top_y + top_row_h + 4.0 * dp,
                    tw,
                    tabs_h,
                )
            } else {
                let center_left = title_cap.right() + 10.0 * dp;
                let avail = (center_right - center_left).max(0.0);
                let tw = total_tabs_w.min(avail);
                Rect::new(
                    center_left + (avail - tw) * 0.5,
                    top_y + (top_row_h - tabs_h) * 0.5,
                    tw,
                    tabs_h,
                )
            };

            if tabs_rect.w > 48.0 * dp {
                if liquid {
                    list.glass(glass_spec(
                        state,
                        palette,
                        tabs_rect,
                        tabs_h * 0.5,
                        2.0,
                        1.15,
                        Rgba::TRANSPARENT,
                        0.0,
                    ));
                } else {
                    list.rect_bordered(
                        tabs_rect,
                        tabs_h * 0.5,
                        2.0,
                        palette.selected,
                        palette.outline,
                        1.0 * dp,
                    );
                }

                let scale =
                    ((tabs_rect.w - 8.0 * dp) / (total_tabs_w - 8.0 * dp).max(1.0)).min(1.0);
                let mut tx = tabs_rect.x + 4.0 * dp;
                let mut slot_rects: Vec<Rect> = Vec::with_capacity(tabs.len());
                let mut selected_idx = 0usize;
                for (i, t) in tabs.iter().enumerate() {
                    let sw = tab_ws[i] * scale;
                    slot_rects.push(Rect::new(tx, tabs_rect.y + 4.0 * dp, sw, tabs_h - 8.0 * dp));
                    if t.selected {
                        selected_idx = i;
                    }
                    tx += sw;
                }

                let sig = (state.screen_mode as usize) * 17 + tabs.len();
                if sig != self.last_tab_sig {
                    self.last_tab_sig = sig;
                    self.tab_lens.initialized = false;
                }
                self.tab_lens
                    .step(slot_rects[selected_idx], dt, state.motion);
                let lens_r = self
                    .tab_lens
                    .as_rect()
                    .scale_centered(self.tab_lens_bounce.scale);
                let lens_active = self.tab_lens_bounce.is_bouncing()
                    || self
                        .pressed_hit_id
                        .map_or(false, |id| (20..30).contains(&id));
                if liquid {
                    let tint = palette.primary.with_alpha(if lens_active {
                        if state.dark {
                            0.28
                        } else {
                            0.18
                        }
                    } else if state.dark {
                        0.22
                    } else {
                        0.14
                    });
                    list.glass(glass_spec(
                        state,
                        palette,
                        lens_r,
                        lens_r.h * 0.5,
                        2.0,
                        0.60,
                        tint,
                        if lens_active { 0.75 } else { 0.0 },
                    ));
                } else {
                    list.rect_rounded(lens_r, lens_r.h * 0.5, 2.0, palette.primary);
                }

                for (i, t) in tabs.iter().enumerate() {
                    if t.label.is_empty() {
                        continue;
                    }
                    let sr = slot_rects[i];
                    let tid = 20 + i as u32;
                    let (_, srd) = self.push_hit_bounced(tid, sr, t.action.as_str(), true);
                    let col = if t.selected {
                        if liquid {
                            palette.primary
                        } else {
                            palette.on_primary
                        }
                    } else {
                        palette.on_surface_variant
                    };
                    let (_, th) = measure_text_w(atlas, &t.label, tab_font, t.selected, sr.w);
                    list.text(
                        atlas,
                        &t.label,
                        srd.x,
                        srd.y + (srd.h - th) * 0.5,
                        tab_font,
                        t.selected,
                        srd.w,
                        1,
                        1,
                        col,
                    );
                }
                if portrait {
                    top_bar_bottom = tabs_rect.bottom() + 8.0 * dp;
                }
            }
        }

        // 3. Optional Bottom Launch Dock (Home only)
        let dock_h = if is_home {
            if portrait {
                64.0 * dp
            } else {
                68.0 * dp
            }
        } else {
            0.0
        };
        let dock_pad_x = if liquid { 14.0 * dp } else { 0.0 };
        let dock_pad_b = if is_home && liquid { 8.0 * dp } else { 0.0 };
        let dock_rect = Rect::new(
            content_area.x + dock_pad_x,
            content_area.bottom() - dock_h - dock_pad_b,
            content_area.w - dock_pad_x * 2.0,
            dock_h,
        );

        // 4. Scrollable Main Body
        let body_pad_x = if liquid {
            14.0 * dp
        } else if portrait {
            14.0 * dp
        } else {
            20.0 * dp
        };
        let body_bottom = if is_home {
            dock_rect.y - 10.0 * dp
        } else {
            content_area.bottom() - 6.0 * dp
        };
        let body_rect = Rect::new(
            content_area.x + body_pad_x,
            top_bar_bottom,
            content_area.w - body_pad_x * 2.0,
            (body_bottom - top_bar_bottom).max(80.0 * dp),
        );
        self.scroll_viewport = body_rect;

        list.push_scissor(Rect::new(
            content_area.x,
            body_rect.y - 2.0 * dp,
            content_area.w,
            body_rect.h + 4.0 * dp,
        ));
        self.hit_clip = Some(body_rect);
        let total_content_h = if is_home {
            self.build_home_body(state, palette, body_rect, portrait, dp, atlas, list)
        } else {
            ui_library::build_library_body(
                self, state, palette, body_rect, portrait, dp, atlas, list,
            )
        };
        self.hit_clip = None;
        list.pop_scissor();

        self.max_scroll = (total_content_h - body_rect.h).max(0.0);
        if self.scroll_y > self.max_scroll {
            self.scroll_y = self.max_scroll;
        }

        if is_home {
            self.draw_launch_dock(state, palette, dock_rect, portrait, dp, atlas, list);
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn build_home_body(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        body_rect: Rect,
        portrait: bool,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) -> f32 {
        let has_banners = !state.storage_granted
            || state.show_missing_runtime_banner
            || state.show_perf_conflict_banner
            || !state.s_error_banner.is_empty();
        let fill_landscape_dash = !portrait && self.home_tab == 0 && !has_banners;
        let dash_max = (body_rect.h * 0.92).clamp(290.0 * dp, 620.0 * dp);
        let dash_h = body_rect.h.clamp(212.0 * dp, dash_max);

        let mut cursor_y = body_rect.y - self.scroll_y;
        if fill_landscape_dash && body_rect.h > dash_h {
            cursor_y = body_rect.y + (body_rect.h - dash_h) * 0.5;
            self.scroll_y = 0.0;
        }
        let start_y = cursor_y;

        if !state.storage_granted {
            cursor_y = self.draw_banner(
                state,
                palette,
                Rect::new(body_rect.x, cursor_y, body_rect.w, 66.0 * dp),
                &state.s_storage_banner,
                &state.s_storage_btn,
                Some(icon_id::FOLDER),
                palette.on_surface_variant,
                palette
                    .surface
                    .with_alpha(if state.dark { 0.45 } else { 0.65 }),
                palette.outline.with_alpha(0.55),
                false,
                30,
                "files.permission",
                dp,
                atlas,
                list,
            ) + 10.0 * dp;
        }
        if state.show_missing_runtime_banner {
            cursor_y = self.draw_banner(
                state,
                palette,
                Rect::new(body_rect.x, cursor_y, body_rect.w, 56.0 * dp),
                &state.s_missing_runtime_banner,
                &state.s_missing_runtime_btn,
                None,
                palette.on_surface,
                palette
                    .primary
                    .with_alpha(if state.dark { 0.16 } else { 0.12 }),
                palette.primary.with_alpha(0.48),
                true,
                31,
                "runtime.openSetup",
                dp,
                atlas,
                list,
            ) + 10.0 * dp;
        }
        if state.show_perf_conflict_banner {
            let warn = Rgba::from_rgb_hex(0xf59e0b, 1.0);
            cursor_y = self.draw_banner(
                state,
                palette,
                Rect::new(body_rect.x, cursor_y, body_rect.w, 56.0 * dp),
                &state.s_perf_conflict_banner,
                &state.s_perf_conflict_btn,
                None,
                palette.warning,
                warn.with_alpha(if state.dark { 0.14 } else { 0.16 }),
                warn.with_alpha(0.50),
                true,
                32,
                "perfFixes.disableBanner",
                dp,
                atlas,
                list,
            ) + 10.0 * dp;
        }

        if self.home_tab == 1 {
            let ov_h = if portrait {
                164.0 * dp
            } else {
                (body_rect.h * 0.50).clamp(168.0 * dp, 300.0 * dp)
            };
            if !portrait && !has_banners && body_rect.h > ov_h {
                cursor_y = body_rect.y + (body_rect.h - ov_h) * 0.5;
                self.scroll_y = 0.0;
            }
            cursor_y = self.draw_overview_panel(
                state,
                palette,
                Rect::new(body_rect.x, cursor_y, body_rect.w, ov_h),
                dp,
                atlas,
                list,
            );
        } else if portrait {
            let setup_h = 228.0 * dp;
            self.draw_game_setup_panel(
                state,
                palette,
                Rect::new(body_rect.x, cursor_y, body_rect.w, setup_h),
                true,
                dp,
                atlas,
                list,
            );
            cursor_y += setup_h + 12.0 * dp;
            let tools_h = 196.0 * dp;
            self.draw_home_tools(
                state,
                palette,
                Rect::new(body_rect.x, cursor_y, body_rect.w, tools_h),
                true,
                dp,
                atlas,
                list,
            );
            cursor_y += tools_h;
        } else {
            let gap = 12.0 * dp;
            let left_w = (body_rect.w - gap) * (1.16 / 2.16);
            let right_w = body_rect.w - gap - left_w;
            let row_h = dash_h;
            self.draw_game_setup_panel(
                state,
                palette,
                Rect::new(body_rect.x, cursor_y, left_w, row_h),
                false,
                dp,
                atlas,
                list,
            );
            self.draw_home_tools(
                state,
                palette,
                Rect::new(body_rect.x + left_w + gap, cursor_y, right_w, row_h),
                false,
                dp,
                atlas,
                list,
            );
            cursor_y += row_h;
        }

        if !state.s_error_banner.is_empty() {
            cursor_y += 8.0 * dp;
            let err_r = Rect::new(body_rect.x, cursor_y, body_rect.w, 34.0 * dp);
            self.push_hit(35, err_r, "nav:downloads", true);
            list.text(
                atlas,
                &state.s_error_banner,
                err_r.x + 8.0 * dp,
                err_r.y + 8.0 * dp,
                12.0 * dp,
                false,
                err_r.w - 16.0 * dp,
                2,
                0,
                palette.error,
            );
            cursor_y += 34.0 * dp;
        }

        if fill_landscape_dash {
            0.0
        } else {
            (cursor_y - start_y) + 12.0 * dp
        }
    }

    // -----------------------------------------------------------------------
    // Full-screen .NET Runtime Download Progress Screen
    // -----------------------------------------------------------------------
    #[allow(clippy::too_many_arguments)]
    fn build_dotnet_download(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        width: f32,
        height: f32,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        let liquid = state.skin == Skin::Liquid;
        let determinate = state.download_progress >= 0;
        let display_pct = if determinate {
            (self.dl_anim_fraction * 100.0).round().clamp(0.0, 100.0) as i32
        } else {
            0
        };
        let pct_str = format!("{display_pct}%");

        let col_w = (width - 64.0 * dp).min(360.0 * dp);
        let col_x = (width - col_w) * 0.5;
        let total_h = 200.0 * dp;
        let mut y = (height - total_h) * 0.5;

        let pct_col = if liquid && state.dark {
            Rgba::WHITE
        } else {
            palette.primary
        };
        let (_, pct_h) = list.text(
            atlas,
            &pct_str,
            col_x,
            y,
            60.0 * dp,
            true,
            col_w,
            1,
            1,
            pct_col,
        );
        y += pct_h.max(66.0 * dp) + 16.0 * dp;

        let bar_h = 10.0 * dp;
        let bar_r = if state.skin == Skin::Tml {
            2.0 * dp
        } else {
            bar_h * 0.5
        };
        let track_rect = Rect::new(col_x, y, col_w, bar_h);
        let track_col = if liquid {
            Rgba::from_rgb_hex(0x232a42, if state.dark { 0.85 } else { 0.22 })
        } else {
            palette.selected
        };
        list.rect_rounded(track_rect, bar_r, 2.0, track_col);

        let (g0, g1, g2) = if liquid {
            (
                Rgba::from_rgb_hex(0xff8ec7, 1.0),
                Rgba::from_rgb_hex(0xa78bfa, 1.0),
                Rgba::from_rgb_hex(0x60d5ff, 1.0),
            )
        } else {
            (palette.primary, palette.primary, palette.selected)
        };

        if determinate {
            let frac = self.dl_anim_fraction.clamp(0.02, 1.0);
            list.gradient3(
                Rect::new(col_x, y, col_w * frac, bar_h),
                bar_r,
                g0,
                g1,
                g2,
                1.0,
            );
        } else {
            let seg_w = col_w * 0.34;
            let sx = col_x - seg_w + (col_w + seg_w) * self.dl_indeterminate_phase;
            list.push_scissor(track_rect);
            list.gradient3(Rect::new(sx, y, seg_w, bar_h), bar_r, g0, g1, g2, 1.0);
            list.pop_scissor();
        }
        y += bar_h + 18.0 * dp;

        let (_, st_h) = list.text(
            atlas,
            &state.s_dl_status,
            col_x,
            y,
            14.0 * dp,
            true,
            col_w,
            2,
            1,
            palette.on_surface,
        );
        y += st_h.max(19.0 * dp) + 4.0 * dp;
        let (_, sub_h) = list.text(
            atlas,
            &state.s_dl_subtitle,
            col_x,
            y,
            12.0 * dp,
            false,
            col_w,
            1,
            1,
            palette.on_surface_variant,
        );
        y += sub_h.max(16.0 * dp) + 18.0 * dp;

        let btn_w = 136.0 * dp;
        let btn_h = 38.0 * dp;
        let btn_rect = Rect::new((width - btn_w) * 0.5, y, btn_w, btn_h);
        let press = self.push_hit(901, btn_rect, "cancel", true);
        list.glass(glass_spec(
            state,
            palette,
            btn_rect,
            btn_h * 0.5,
            2.0,
            0.65,
            Rgba::TRANSPARENT,
            press,
        ));
        list.text(
            atlas,
            &state.s_dl_cancel,
            btn_rect.x + 8.0 * dp,
            btn_rect.y + (btn_h - 17.0 * dp) * 0.5,
            13.0 * dp,
            false,
            btn_w - 16.0 * dp,
            1,
            1,
            palette.on_surface_variant,
        );
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_rail(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        rect: Rect,
        horizontal: bool,
        dp: f32,
        dt: f32,
        list: &mut DrawList,
    ) {
        self.rail_rect = rect;
        let liquid = state.skin == Skin::Liquid;
        let radius = if horizontal { rect.h * 0.5 } else { 30.0 * dp };
        let power = if horizontal { 2.0 } else { 4.0 };
        list.glass(glass_spec(
            state,
            palette,
            rect,
            radius,
            power,
            1.15,
            Rgba::TRANSPARENT,
            0.0,
        ));

        let inner = if horizontal {
            rect.inset(6.0 * dp, 4.0 * dp)
        } else {
            rect.inset(5.0 * dp, 8.0 * dp)
        };
        if horizontal {
            let sw = inner.w / 6.0;
            for i in 0..6 {
                self.rail_slot_rects[i] =
                    Rect::new(inner.x + sw * (i as f32), inner.y, sw, inner.h);
            }
        } else {
            // Cap slot pitch on tall tablet rails and center the 6 slots vertically so icons stay cohesive.
            let sh = (inner.h / 6.0).min(88.0 * dp);
            let start_y = inner.y + (inner.h - sh * 6.0) * 0.5;
            for i in 0..6 {
                self.rail_slot_rects[i] =
                    Rect::new(inner.x, start_y + sh * (i as f32), inner.w, sh);
            }
        }

        let shown_idx = if self.rail_dragging {
            self.rail_hover_idx.min(5)
        } else {
            (state.rail_active_idx as usize).min(5)
        };
        let raw_target = self.rail_slot_rects[shown_idx].inset(2.0 * dp, 2.0 * dp);
        let target = if horizontal {
            raw_target
        } else {
            // Keep the active vertical rail pill a crisp squircle instead of stretching tall on tablets.
            let max_lens_h = raw_target.w.max(48.0 * dp);
            let h = raw_target.h.min(max_lens_h);
            Rect::new(
                raw_target.x,
                raw_target.y + (raw_target.h - h) * 0.5,
                raw_target.w,
                h,
            )
        };
        self.rail_lens.step(target, dt, state.motion);
        let lens = self
            .rail_lens
            .as_rect()
            .scale_centered(self.rail_lens_bounce.scale);
        let lens_r = if horizontal {
            lens.h * 0.5
        } else {
            (22.0 * dp * self.rail_lens_bounce.scale).min(lens.h * 0.5)
        };
        let rail_active = self.rail_dragging || self.rail_lens_bounce.is_bouncing();
        if liquid {
            let tint = palette.primary.with_alpha(if rail_active {
                if state.dark {
                    0.28
                } else {
                    0.18
                }
            } else if state.dark {
                0.20
            } else {
                0.13
            });
            list.glass(glass_spec(
                state,
                palette,
                lens,
                lens_r,
                if horizontal { 2.0 } else { 4.0 },
                0.60,
                tint,
                if rail_active { 0.85 } else { 0.0 },
            ));
        } else {
            list.rect_rounded(lens, 14.0 * dp, 2.0, palette.selected);
        }

        let icon_sz = if liquid { 20.0 * dp } else { 21.0 * dp };
        for i in 0..6 {
            let sr = self.rail_slot_rects[i];
            let ink = if i == shown_idx {
                palette.primary
            } else {
                palette.on_surface_variant
            };
            let isz = if i == shown_idx {
                icon_sz * self.rail_lens_bounce.scale
            } else {
                icon_sz
            };
            list.icon(center_square(sr, isz), RAIL_ROUTES[i].1, ink);
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_banner(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        rect: Rect,
        text: &str,
        btn_label: &str,
        leading_icon: Option<u8>,
        text_color: Rgba,
        fill: Rgba,
        stroke: Rgba,
        highlighted_btn: bool,
        hit_id: u32,
        action: &str,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) -> f32 {
        let liquid = state.skin == Skin::Liquid;
        let r = if liquid { 18.0 * dp } else { 12.0 * dp };
        let power = if liquid { 4.0 } else { 2.0 };
        list.rect_bordered(rect, r, power, fill, stroke, 1.0 * dp);

        let btn_w = 104.0 * dp;
        let btn_h = 34.0 * dp;
        let btn_rect = Rect::new(
            rect.right() - 12.0 * dp - btn_w,
            rect.y + (rect.h - btn_h) * 0.5,
            btn_w,
            btn_h,
        );
        let press = self.push_hit(hit_id, btn_rect, action, true);
        let btn_fill = if highlighted_btn {
            palette.primary
        } else {
            palette.selected
        };
        list.rect_rounded(
            btn_rect,
            if liquid { btn_h * 0.5 } else { 10.0 * dp },
            2.0,
            boost_col(btn_fill, press),
        );
        let btn_text_col = if highlighted_btn {
            palette.on_primary
        } else {
            palette.on_surface
        };
        list.text(
            atlas,
            btn_label,
            btn_rect.x + 6.0 * dp,
            btn_rect.y + (btn_h - 14.5 * dp) * 0.5,
            11.0 * dp,
            true,
            btn_w - 12.0 * dp,
            1,
            1,
            btn_text_col,
        );

        let mut tx = rect.x + 14.0 * dp;
        if let Some(ico) = leading_icon {
            list.icon(
                Rect::new(
                    tx,
                    rect.y + (rect.h - 18.0 * dp) * 0.5,
                    18.0 * dp,
                    18.0 * dp,
                ),
                ico,
                palette.on_surface,
            );
            tx += 28.0 * dp;
        }
        let max_tw = (btn_rect.x - 10.0 * dp - tx).max(40.0 * dp);
        let (_, th) = measure_text_multiline(atlas, text, 11.5 * dp, false, max_tw, 2);
        list.text(
            atlas,
            text,
            tx,
            rect.y + (rect.h - th) * 0.5,
            11.5 * dp,
            false,
            max_tw,
            2,
            0,
            text_color,
        );

        rect.bottom()
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_game_setup_panel(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        rect: Rect,
        compact: bool,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        let liquid = state.skin == Skin::Liquid;
        let radius = if liquid {
            28.0 * dp
        } else if state.skin == Skin::Tml {
            6.0 * dp
        } else {
            16.0 * dp
        };
        let power = if liquid { 4.0 } else { 2.0 };
        list.glass(glass_spec(
            state,
            palette,
            rect,
            radius,
            power,
            1.15,
            Rgba::TRANSPARENT,
            0.0,
        ));

        let scale = if compact {
            1.0
        } else {
            (rect.h / (270.0 * dp)).clamp(1.0, 1.32)
        };
        let text_scale = 1.0 + (scale - 1.0) * 0.65;
        let h_pad = 14.0 * dp * text_scale;
        let header_h = (44.0 * dp * text_scale).min(rect.h * 0.25);
        let available = (rect.w - 2.0 * h_pad).max(1.0);
        let badge_px = 11.0 * dp * text_scale;
        let (bw, bh) = measure_text_w(
            atlas,
            &state.s_ready_badge,
            badge_px,
            false,
            available * 0.48,
        );
        let tw = (available - bw - 8.0 * dp).max(1.0);
        let title_px = 15.0 * dp * text_scale;
        let (_, th) = measure_text_w(atlas, &state.s_setup_eyebrow, title_px, true, tw);
        list.text(
            atlas,
            &state.s_setup_eyebrow,
            rect.x + h_pad,
            rect.y + (header_h - th) * 0.5,
            title_px,
            true,
            tw,
            1,
            0,
            palette.on_surface,
        );
        list.text(
            atlas,
            &state.s_ready_badge,
            rect.right() - h_pad - bw,
            rect.y + (header_h - bh) * 0.5,
            badge_px,
            false,
            bw.max(1.0),
            1,
            0,
            palette.on_surface_variant,
        );
        let rows_top = rect.y + header_h;
        list.rect_rounded(
            Rect::new(rect.x, rows_top, rect.w, dp),
            0.0,
            2.0,
            palette.outline,
        );
        let row_h = (rect.bottom() - rows_top) / 3.0;
        let rows = [
            (
                40u32,
                "nav:games_terraria",
                state.s_terraria_title.as_str(),
                state.s_terraria_caption.as_str(),
                state.terraria_ready,
            ),
            (
                41u32,
                "nav:versions",
                state.s_tml_title.as_str(),
                state.s_tml_caption.as_str(),
                state.tml_ready,
            ),
            (
                42u32,
                if !state.runtime_ready && (state.net10_supported || state.net11_supported) {
                    "runtime.openSetup"
                } else {
                    "home.runtimeCheck"
                },
                state.s_runtime_title.as_str(),
                state.s_runtime_caption.as_str(),
                state.runtime_ready,
            ),
        ];

        let row_title_px = 13.0 * dp * text_scale;
        let row_cap_px = 11.0 * dp * text_scale;
        let trail_sz = 13.0 * dp * text_scale;
        for (idx, &(hid, act, title, caption, ok)) in rows.iter().enumerate() {
            let rr = Rect::new(rect.x, rows_top + row_h * (idx as f32), rect.w, row_h);
            let press = self.push_hit(hid, rr, act, true);
            let b_scale = self.bounce_scale(hid);
            if press > 0.0 || (b_scale - 1.0).abs() > 0.006 {
                let hl = rr.inset(6.0 * dp, 4.0 * dp).scale_centered(b_scale);
                list.rect_rounded(
                    hl,
                    16.0 * dp,
                    2.0,
                    palette
                        .on_surface
                        .with_alpha(if press > 0.0 { 0.10 } else { 0.06 }),
                );
            }
            let trail_r = Rect::new(
                rr.right() - h_pad - trail_sz,
                rr.y + (rr.h - trail_sz) * 0.5,
                trail_sz,
                trail_sz,
            );
            list.icon(
                trail_r,
                if ok { icon_id::CHECK } else { icon_id::CHEVRON },
                if ok {
                    Rgba::from_rgb_hex(0x86bc75, 1.0)
                } else {
                    palette.primary
                },
            );

            let tx = rr.x + h_pad;
            let tw = (trail_r.x - 10.0 * dp - tx).max(40.0 * dp);
            let (_, th) = measure_text_w(atlas, title, row_title_px, true, tw);
            let (_, ch) = measure_text_multiline(atlas, caption, row_cap_px, false, tw, 2);
            let ty = rr.y + (rr.h - (th + 2.0 * dp * text_scale + ch)) * 0.5;
            list.text(
                atlas,
                title,
                tx,
                ty,
                row_title_px,
                true,
                tw,
                1,
                0,
                palette.on_surface,
            );
            list.text(
                atlas,
                caption,
                tx,
                ty + th + 2.0 * dp * text_scale,
                row_cap_px,
                false,
                tw,
                2,
                0,
                palette.on_surface_variant,
            );

            if idx < 2 {
                let div = Rect::new(
                    rect.x + h_pad,
                    rr.bottom() - 0.5 * dp,
                    rect.w - h_pad * 2.0,
                    1.0 * dp,
                );
                list.rect_rounded(
                    div,
                    0.0,
                    2.0,
                    palette.outline.with_alpha(if liquid { 0.28 } else { 0.85 }),
                );
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_home_tools(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        rect: Rect,
        compact: bool,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        let liquid = state.skin == Skin::Liquid;
        let scale = if compact {
            1.0
        } else {
            (rect.h / (270.0 * dp)).clamp(1.0, 1.32)
        };
        let text_scale = 1.0 + (scale - 1.0) * 0.65;
        let header_h = if compact {
            32.0 * dp
        } else {
            (30.0 * dp * text_scale).min(38.0 * dp)
        };

        let hdr_px = 15.0 * dp * text_scale;
        let (_, hdr_th) = measure_text_w(
            atlas,
            &state.s_quick_tools_header,
            hdr_px,
            true,
            rect.w * 0.56,
        );
        list.text(
            atlas,
            &state.s_quick_tools_header,
            rect.x + 4.0 * dp,
            rect.y + (header_h - hdr_th) * 0.5,
            hdr_px,
            true,
            rect.w * 0.56,
            1,
            0,
            palette.on_surface,
        );

        let cust_px = 12.0 * dp * text_scale;
        let cust_ico_sz = 13.0 * dp * text_scale;
        let (cw, ch) = measure_text_w(atlas, &state.s_customize_btn, cust_px, false, 130.0 * dp);
        let cust_pad_l = 12.0 * dp * text_scale;
        let cust_gap = 7.0 * dp * text_scale;
        let cust_pad_r = 11.0 * dp * text_scale;
        let cust_w = cw + cust_pad_l + cust_gap + cust_ico_sz + cust_pad_r;
        let cust_r = Rect::new(rect.right() - cust_w, rect.y, cust_w, header_h);
        let (p_cust, cust_d) = self.push_hit_bounced(50, cust_r, "home.customize", true);
        if liquid {
            list.glass(glass_spec(
                state,
                palette,
                cust_d,
                cust_d.h * 0.5,
                2.0,
                0.65,
                Rgba::TRANSPARENT,
                p_cust,
            ));
        }
        list.text(
            atlas,
            &state.s_customize_btn,
            cust_d.x + cust_pad_l,
            cust_d.y + (cust_d.h - ch) * 0.5,
            cust_px,
            false,
            cw + 4.0 * dp,
            1,
            0,
            palette.primary,
        );
        list.icon(
            Rect::new(
                cust_d.right() - cust_pad_r - cust_ico_sz,
                cust_d.y + (cust_d.h - cust_ico_sz) * 0.5,
                cust_ico_sz,
                cust_ico_sz,
            ),
            icon_id::SLIDERS,
            palette.primary,
        );

        let grid_top = rect.y + header_h + 6.0 * dp * text_scale;
        let gap = 8.0 * dp * text_scale;
        let card_w = (rect.w - gap) * 0.5;
        let card_h = ((rect.bottom() - grid_top - gap) * 0.5).max(74.0 * dp);
        let radius = if liquid { 20.0 * dp } else { 14.0 * dp };
        let power = if liquid { 4.0 } else { 2.0 };

        for i in 0..state.quick_tools.len().min(4) {
            let tool = &state.quick_tools[i];
            let col = (i % 2) as f32;
            let row = (i / 2) as f32;
            let cr_raw = Rect::new(
                rect.x + col * (card_w + gap),
                grid_top + row * (card_h + gap),
                card_w,
                card_h,
            );
            let (press, cr) = self.push_hit_bounced(
                60 + i as u32,
                cr_raw,
                format!("nav:quick:{}", tool.id),
                true,
            );
            list.glass(glass_spec(
                state,
                palette,
                cr,
                radius,
                power,
                0.65,
                Rgba::TRANSPARENT,
                press,
            ));

            let pad_x = if compact {
                13.0 * dp
            } else {
                15.0 * dp * scale
            };
            let ico_sz = if compact {
                19.0 * dp
            } else {
                (19.0 * dp * scale).min(28.0 * dp)
            };
            if compact {
                let ir = Rect::new(cr.x + pad_x, cr.y + (cr.h - ico_sz) * 0.5, ico_sz, ico_sz);
                list.icon(ir, tool.icon, palette.primary);
                let tx = ir.right() + 10.0 * dp;
                let tw = (cr.right() - pad_x - tx).max(32.0 * dp);
                let ty = cr.y + (cr.h - 34.0 * dp) * 0.5;
                list.text(
                    atlas,
                    &tool.title,
                    tx,
                    ty,
                    12.5 * dp,
                    true,
                    tw,
                    1,
                    0,
                    palette.on_surface,
                );
                list.text(
                    atlas,
                    &tool.subtitle,
                    tx,
                    ty + 18.0 * dp,
                    10.5 * dp,
                    false,
                    tw,
                    2,
                    0,
                    palette.on_surface_variant,
                );
            } else {
                let title_px = 13.0 * dp * text_scale;
                let sub_px = 10.5 * dp * text_scale;
                let tw = (cr.w - pad_x * 2.0).max(32.0 * dp);
                let (_, th) = measure_text_w(atlas, &tool.title, title_px, true, tw);
                let (_, sh) = measure_text_multiline(atlas, &tool.subtitle, sub_px, false, tw, 2);
                let gap1 = 7.0 * dp * text_scale;
                let gap2 = 3.0 * dp * text_scale;
                let content_h = ico_sz + gap1 + th + gap2 + sh;
                let ty = cr.y + ((cr.h - content_h) * 0.5).max(10.0 * dp);
                let ir = Rect::new(cr.x + pad_x, ty, ico_sz, ico_sz);
                list.icon(ir, tool.icon, palette.primary);
                let title_y = ir.bottom() + gap1;
                list.text(
                    atlas,
                    &tool.title,
                    cr.x + pad_x,
                    title_y,
                    title_px,
                    true,
                    tw,
                    1,
                    0,
                    palette.on_surface,
                );
                list.text(
                    atlas,
                    &tool.subtitle,
                    cr.x + pad_x,
                    title_y + th + gap2,
                    sub_px,
                    false,
                    tw,
                    2,
                    0,
                    palette.on_surface_variant,
                );
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_overview_panel(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        rect: Rect,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) -> f32 {
        let liquid = state.skin == Skin::Liquid;
        let radius = if liquid { 28.0 * dp } else { 16.0 * dp };
        list.glass(glass_spec(
            state,
            palette,
            rect,
            radius,
            if liquid { 4.0 } else { 2.0 },
            1.15,
            Rgba::TRANSPARENT,
            0.0,
        ));

        let pad = 14.0 * dp;
        list.text(
            atlas,
            &state.s_overview_title,
            rect.x + pad,
            rect.y + 12.0 * dp,
            15.0 * dp,
            true,
            rect.w * 0.6,
            1,
            0,
            palette.on_surface,
        );
        list.text(
            atlas,
            &state.s_overview_version,
            rect.x + pad,
            rect.y + 33.0 * dp,
            12.0 * dp,
            false,
            rect.w * 0.6,
            1,
            0,
            palette.on_surface_variant,
        );

        let (mw, mh) = measure_text_w(atlas, &state.s_manage_btn, 13.0 * dp, true, 120.0 * dp);
        let mg_w = mw + 30.0 * dp;
        let mg_r = Rect::new(
            rect.right() - pad - mg_w,
            rect.y + 12.0 * dp,
            mg_w,
            34.0 * dp,
        );
        let (p_mg, mg_d) = self.push_hit_bounced(70, mg_r, "nav:games", true);
        if p_mg > 0.0 || (self.bounce_scale(70) - 1.0).abs() > 0.008 {
            list.rect_rounded(mg_d, 12.0 * dp, 2.0, palette.on_surface.with_alpha(0.08));
        }
        list.text(
            atlas,
            &state.s_manage_btn,
            mg_d.x + 8.0 * dp,
            mg_d.y + (mg_d.h - mh) * 0.5,
            13.0 * dp,
            true,
            mw + 4.0 * dp,
            1,
            0,
            palette.primary,
        );
        list.icon(
            Rect::new(
                mg_d.right() - 18.0 * dp,
                mg_d.y + (mg_d.h - 13.0 * dp) * 0.5,
                13.0 * dp,
                13.0 * dp,
            ),
            icon_id::CHEVRON,
            palette.primary,
        );

        let gap = 10.0 * dp;
        let card_top = rect.y + 62.0 * dp;
        let card_h = (rect.bottom() - card_top - pad).max(76.0 * dp);
        let card_w = (rect.w - pad * 2.0 - gap * 2.0) / 3.0;
        let mods_val = format!("{} / {}", state.enabled_mods_count, state.total_mods_count);
        let dl_val = format!("{}", state.active_downloads_count);
        let stats = [
            (
                71u32,
                "nav:manage",
                Some(mods_val.as_str()),
                None,
                state.s_stat_mods_label.as_str(),
            ),
            (
                72u32,
                "nav:controls",
                None,
                Some(icon_id::SLIDERS),
                state.s_stat_controls_label.as_str(),
            ),
            (
                73u32,
                "nav:downloads",
                Some(dl_val.as_str()),
                None,
                state.s_stat_tasks_label.as_str(),
            ),
        ];

        for (i, &(hid, act, val_txt, val_ico, label)) in stats.iter().enumerate() {
            let sr_raw = Rect::new(
                rect.x + pad + (card_w + gap) * (i as f32),
                card_top,
                card_w,
                card_h,
            );
            let (press, sr) = self.push_hit_bounced(hid, sr_raw, act, true);
            list.glass(glass_spec(
                state,
                palette,
                sr,
                20.0 * dp,
                if liquid { 4.0 } else { 2.0 },
                0.65,
                Rgba::TRANSPARENT,
                press,
            ));
            let val_h = 26.0 * dp;
            let (_, lbl_h) = measure_text_w(atlas, label, 12.0 * dp, false, sr.w - 28.0 * dp);
            let stack_y = sr.y + (sr.h - (val_h + 10.0 * dp + lbl_h)) * 0.5;
            if let Some(txt) = val_txt {
                list.text(
                    atlas,
                    txt,
                    sr.x + 16.0 * dp,
                    stack_y,
                    22.0 * dp,
                    true,
                    sr.w - 32.0 * dp,
                    1,
                    0,
                    palette.on_surface,
                );
            } else if let Some(ico) = val_ico {
                list.icon(
                    Rect::new(sr.x + 16.0 * dp, stack_y + 2.0 * dp, 24.0 * dp, 24.0 * dp),
                    ico,
                    palette.primary,
                );
            }
            list.text(
                atlas,
                label,
                sr.x + 16.0 * dp,
                stack_y + val_h + 10.0 * dp,
                12.0 * dp,
                false,
                sr.w - 32.0 * dp,
                1,
                0,
                palette.on_surface_variant,
            );
        }

        rect.bottom()
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_launch_dock(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        rect: Rect,
        narrow: bool,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        let liquid = state.skin == Skin::Liquid;
        let radius = if liquid {
            rect.h * 0.5
        } else if state.skin == Skin::Tml {
            6.0 * dp
        } else {
            14.0 * dp
        };
        list.glass(glass_spec(
            state,
            palette,
            rect,
            radius,
            2.0,
            1.15,
            Rgba::TRANSPARENT,
            0.0,
        ));

        let wide = !narrow && rect.w >= 760.0 * dp;
        let pad_x = if narrow { 14.0 * dp } else { 20.0 * dp };
        let play_w = if narrow {
            128.0 * dp
        } else if wide {
            154.0 * dp
        } else {
            140.0 * dp
        };
        let btn_h = 44.0 * dp;
        let btn_y = rect.y + (rect.h - btn_h) * 0.5;

        let play_r = Rect::new(rect.right() - pad_x - play_w, btn_y, play_w, btn_h);
        let play_enabled = state.can_prepare_assets || !state.launch_blocked;
        let play_act = if state.game_ready {
            "launch"
        } else {
            "guidedSetup"
        };
        let (p_play, play_d) = self.push_hit_bounced(80, play_r, play_act, play_enabled);
        let play_fill = palette
            .primary
            .with_alpha(if play_enabled { 1.0 } else { 0.45 });
        if liquid {
            list.glass(glass_spec(
                state,
                palette,
                play_d,
                play_d.h * 0.5,
                2.0,
                0.65,
                play_fill.with_alpha(if play_enabled { 0.88 } else { 0.38 }),
                p_play,
            ));
        } else {
            list.rect_rounded(play_d, 12.0 * dp, 2.0, play_fill);
        }
        let (ptw, pth) = measure_text_w(
            atlas,
            &state.s_dock_play_label,
            13.5 * dp,
            true,
            play_w - 36.0 * dp,
        );
        let cx = play_d.x + (play_d.w - (15.0 * dp + 6.0 * dp + ptw)) * 0.5;
        list.icon(
            Rect::new(
                cx,
                play_d.y + (play_d.h - 15.0 * dp) * 0.5,
                15.0 * dp,
                15.0 * dp,
            ),
            icon_id::PLAY,
            palette.on_primary,
        );
        list.text(
            atlas,
            &state.s_dock_play_label,
            cx + 21.0 * dp,
            play_d.y + (play_d.h - pth) * 0.5,
            13.5 * dp,
            true,
            play_w - 32.0 * dp,
            1,
            0,
            palette.on_primary,
        );

        let inst_w = if narrow {
            (play_r.x - 10.0 * dp - (rect.x + pad_x)).max(90.0 * dp)
        } else if wide {
            206.0 * dp
        } else {
            180.0 * dp
        };
        let inst_r = Rect::new(play_r.x - 10.0 * dp - inst_w, btn_y, inst_w, btn_h);
        let (p_inst, inst_d) = self.push_hit_bounced(81, inst_r, "nav:instances", true);
        list.glass(glass_spec(
            state,
            palette,
            inst_d,
            if liquid { inst_d.h * 0.5 } else { 12.0 * dp },
            2.0,
            0.65,
            palette
                .on_surface
                .with_alpha(if state.dark { 0.06 } else { 0.04 }),
            p_inst,
        ));
        let mut ix = inst_d.x + 12.0 * dp;
        if !narrow {
            list.icon(
                Rect::new(
                    ix,
                    inst_d.y + (inst_d.h - 26.0 * dp) * 0.5,
                    26.0 * dp,
                    26.0 * dp,
                ),
                icon_id::TML_LOGO,
                Rgba::WHITE,
            );
            ix += 32.0 * dp;
        }
        let chev_x = inst_d.right() - 22.0 * dp;
        list.icon(
            Rect::new(
                chev_x,
                inst_d.y + (inst_d.h - 13.0 * dp) * 0.5,
                13.0 * dp,
                13.0 * dp,
            ),
            icon_id::CHEVRON,
            palette.primary,
        );
        let itw = (chev_x - 6.0 * dp - ix).max(30.0 * dp);
        if narrow {
            list.text(
                atlas,
                &state.s_dock_instance_name,
                ix,
                inst_d.y + (inst_d.h - 16.0 * dp) * 0.5,
                12.5 * dp,
                true,
                itw,
                1,
                0,
                palette.on_surface,
            );
        } else {
            list.text(
                atlas,
                &state.s_dock_tml_version,
                ix,
                inst_d.y + 6.0 * dp,
                10.0 * dp,
                false,
                itw,
                1,
                0,
                palette.on_surface_variant,
            );
            list.text(
                atlas,
                &state.s_dock_instance_name,
                ix,
                inst_d.y + 21.0 * dp,
                12.0 * dp,
                true,
                itw,
                1,
                0,
                palette.on_surface,
            );
        }

        if !narrow {
            let log_r = Rect::new(
                inst_r.x - 10.0 * dp - 40.0 * dp,
                btn_y + 2.0 * dp,
                40.0 * dp,
                40.0 * dp,
            );
            let (p_log, log_d) = self.push_hit_bounced(82, log_r, "nav:logs", true);
            if p_log > 0.0 || (self.bounce_scale(82) - 1.0).abs() > 0.008 {
                list.rect_rounded(
                    log_d,
                    log_d.h * 0.5,
                    2.0,
                    palette.on_surface.with_alpha(0.10),
                );
            }
            list.icon(
                center_square(log_d, 14.0 * dp * self.bounce_scale(82)),
                icon_id::FILE,
                palette.primary,
            );

            let res_max_w = (log_r.x - 12.0 * dp - (rect.x + pad_x)).max(110.0 * dp);
            let badge_sz = 34.0 * dp;
            let max_text_avail = (res_max_w - badge_sz - 36.0 * dp).max(40.0 * dp);
            let (t1_w, t1_h) = measure_text_w(
                atlas,
                &state.s_dock_terraria_title,
                13.0 * dp,
                true,
                max_text_avail,
            );
            let (t2_w, t2_h) = measure_text_w(
                atlas,
                &state.s_dock_terraria_sub,
                10.0 * dp,
                false,
                max_text_avail,
            );
            let tight_w = badge_sz + 8.0 * dp + t1_w.max(t2_w) + 12.0 * dp + 13.0 * dp + 8.0 * dp;
            let res_r = Rect::new(
                rect.x + pad_x,
                btn_y,
                tight_w.clamp(110.0 * dp, res_max_w.min(300.0 * dp)),
                btn_h,
            );
            let (p_res, res_d) = self.push_hit_bounced(83, res_r, "nav:games_terraria", true);
            if p_res > 0.0 || (self.bounce_scale(83) - 1.0).abs() > 0.008 {
                list.rect_rounded(res_d, 18.0 * dp, 2.0, palette.on_surface.with_alpha(0.08));
            }
            let badge_r = Rect::new(
                res_d.x,
                res_d.y + (res_d.h - badge_sz) * 0.5,
                badge_sz,
                badge_sz,
            );
            list.rect_bordered(
                badge_r,
                badge_sz * 0.5,
                2.0,
                palette.selected,
                palette.outline,
                1.0 * dp,
            );
            list.icon(
                center_square(badge_r, 24.0 * dp),
                icon_id::TERRARIA_LOGO,
                Rgba::WHITE,
            );
            let rtx = badge_r.right() + 8.0 * dp;
            let rtw = (res_d.right() - 24.0 * dp - rtx).max(40.0 * dp);
            let stack_y = res_d.y + (res_d.h - (t1_h + 2.0 * dp + t2_h)) * 0.5;
            list.text(
                atlas,
                &state.s_dock_terraria_title,
                rtx,
                stack_y,
                13.0 * dp,
                true,
                rtw,
                1,
                0,
                palette.on_surface,
            );
            list.text(
                atlas,
                &state.s_dock_terraria_sub,
                rtx,
                stack_y + t1_h + 2.0 * dp,
                10.0 * dp,
                false,
                rtw,
                1,
                0,
                palette.on_surface_variant,
            );
            list.icon(
                Rect::new(
                    res_d.right() - 18.0 * dp,
                    res_d.y + (res_d.h - 13.0 * dp) * 0.5,
                    13.0 * dp,
                    13.0 * dp,
                ),
                icon_id::CHEVRON,
                palette.primary,
            );
        }
    }

    // -----------------------------------------------------------------------
    // Local Rust Confirmation / Info Modal
    // -----------------------------------------------------------------------
    #[allow(clippy::too_many_arguments)]
    fn build_local_confirm(
        &mut self,
        state: &UiState,
        modal: &LocalConfirmModal,
        palette: &ThemePalette,
        width: f32,
        height: f32,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        self.hits.clear();
        let full = Rect::new(0.0, 0.0, width, height);
        list.rect_rounded(full, 0.0, 2.0, Rgba(0.0, 0.0, 0.0, 0.52));
        self.push_hit(600, full, "local.confirm.dismiss", true);

        let liquid = state.skin == Skin::Liquid;
        let card_w = (width - 40.0 * dp).min(420.0 * dp);
        let pad = 22.0 * dp;
        let inner_w = card_w - pad * 2.0;
        let (_, body_h) = measure_text_multiline(atlas, &modal.body, 13.0 * dp, false, inner_w, 16);
        let card_h = (pad * 2.0 + 32.0 * dp + body_h.min(height * 0.54) + 20.0 * dp + 42.0 * dp)
            .min(height - 32.0 * dp);
        let card = Rect::new(
            (width - card_w) * 0.5,
            (height - card_h) * 0.5,
            card_w,
            card_h,
        );

        self.push_hit(601, card, "", true);
        list.glass(glass_spec(
            state,
            palette,
            card,
            if liquid { 28.0 * dp } else { 18.0 * dp },
            if liquid { 4.0 } else { 2.0 },
            1.0,
            palette
                .surface
                .with_alpha(if state.dark { 0.68 } else { 0.82 }),
            0.0,
        ));

        let mut y = card.y + pad;
        list.text(
            atlas,
            &modal.title,
            card.x + pad,
            y,
            17.5 * dp,
            true,
            inner_w,
            2,
            0,
            palette.on_surface,
        );
        y += 32.0 * dp;

        let body_max_h = (card.bottom() - pad - 54.0 * dp - y).max(28.0 * dp);
        list.push_scissor(Rect::new(card.x + pad, y, inner_w, body_max_h));
        list.text(
            atlas,
            &modal.body,
            card.x + pad,
            y,
            13.0 * dp,
            false,
            inner_w,
            16,
            0,
            palette.on_surface_variant,
        );
        list.pop_scissor();

        let btn_h = 38.0 * dp;
        let btn_y = card.bottom() - pad - btn_h;
        let mut bx = card.right() - pad;

        let cw = measure_pill_w(atlas, &modal.confirm_label, 13.0 * dp, false, dp).max(86.0 * dp);
        bx -= cw;
        let cr = Rect::new(bx, btn_y, cw, btn_h);
        let p = self.push_hit(610, cr, "local.confirm.accept", true);
        let style = if modal.destructive {
            PillStyle::Destructive
        } else {
            PillStyle::Primary
        };
        draw_pill_button(
            state,
            palette,
            cr,
            &modal.confirm_label,
            None,
            style,
            true,
            p,
            dp,
            atlas,
            list,
        );

        if !modal.cancel_label.is_empty() {
            bx -= 8.0 * dp;
            let xw = measure_pill_w(atlas, &modal.cancel_label, 13.0 * dp, false, dp);
            bx -= xw;
            let xr = Rect::new(bx, btn_y, xw, btn_h);
            let p = self.push_hit(611, xr, "local.confirm.dismiss", true);
            draw_pill_button(
                state,
                palette,
                xr,
                &modal.cancel_label,
                None,
                PillStyle::Normal,
                true,
                p,
                dp,
                atlas,
                list,
            );
        }
    }

    // -----------------------------------------------------------------------
    // State-Driven Optical Liquid Glass Modals (Phase 1)
    // -----------------------------------------------------------------------
    #[allow(clippy::too_many_arguments)]
    fn build_modal(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        width: f32,
        height: f32,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        self.hits.clear();
        let full = Rect::new(0.0, 0.0, width, height);
        list.rect_rounded(full, 0.0, 2.0, Rgba(0.0, 0.0, 0.0, 0.52));
        self.push_hit(500, full, "modal.dismiss", true);

        let liquid = state.skin == Skin::Liquid;
        let max_cw = if state.modal_kind == ModalKind::CrashReport {
            540.0 * dp
        } else {
            430.0 * dp
        };
        let card_w = (width - 40.0 * dp).min(max_cw);

        if state.modal_kind == ModalKind::DotnetSetup {
            self.build_dotnet_setup_modal(state, palette, width, height, card_w, dp, atlas, list);
            return;
        }

        let pad = 22.0 * dp;
        let inner_w = card_w - pad * 2.0;
        let (_, body_h) =
            measure_text_multiline(atlas, &state.s_modal_body, 13.0 * dp, false, inner_w, 16);
        let card_h =
            (pad * 2.0 + 30.0 * dp + 12.0 * dp + body_h.min(height * 0.55) + 20.0 * dp + 42.0 * dp)
                .min(height - 32.0 * dp);
        let card = Rect::new(
            (width - card_w) * 0.5,
            (height - card_h) * 0.5,
            card_w,
            card_h,
        );

        self.push_hit(501, card, "", true);
        list.glass(glass_spec(
            state,
            palette,
            card,
            if liquid { 28.0 * dp } else { 18.0 * dp },
            if liquid { 4.0 } else { 2.0 },
            1.0,
            palette
                .surface
                .with_alpha(if state.dark { 0.65 } else { 0.78 }),
            0.0,
        ));

        let mut y = card.y + pad;
        list.text(
            atlas,
            &state.s_modal_title,
            card.x + pad,
            y,
            18.0 * dp,
            true,
            inner_w,
            2,
            0,
            palette.on_surface,
        );
        y += 32.0 * dp;

        let body_max_h = (card.bottom() - pad - 54.0 * dp - y).max(32.0 * dp);
        list.push_scissor(Rect::new(card.x + pad, y, inner_w, body_max_h));
        list.text(
            atlas,
            &state.s_modal_body,
            card.x + pad,
            y,
            13.0 * dp,
            false,
            inner_w,
            16,
            0,
            palette.on_surface_variant,
        );
        list.pop_scissor();

        let btn_h = 38.0 * dp;
        let btn_y = card.bottom() - pad - btn_h;
        let mut bx = card.right() - pad;

        if !state.s_modal_btn_primary.is_empty() {
            let bw = measure_pill_w(atlas, &state.s_modal_btn_primary, 13.0 * dp, false, dp)
                .max(84.0 * dp);
            bx -= bw;
            let r = Rect::new(bx, btn_y, bw, btn_h);
            let p = self.push_hit(510, r, "modal.primary", true);
            draw_pill_button(
                state,
                palette,
                r,
                &state.s_modal_btn_primary,
                None,
                PillStyle::Primary,
                true,
                p,
                dp,
                atlas,
                list,
            );
            bx -= 8.0 * dp;
        }
        if !state.s_modal_btn_secondary.is_empty() {
            let bw = measure_pill_w(atlas, &state.s_modal_btn_secondary, 13.0 * dp, false, dp);
            bx -= bw;
            let r = Rect::new(bx, btn_y, bw, btn_h);
            let p = self.push_hit(511, r, "modal.secondary", true);
            draw_pill_button(
                state,
                palette,
                r,
                &state.s_modal_btn_secondary,
                None,
                PillStyle::Normal,
                true,
                p,
                dp,
                atlas,
                list,
            );
            bx -= 8.0 * dp;
        }
        if !state.s_modal_btn_cancel.is_empty() {
            let bw = measure_pill_w(atlas, &state.s_modal_btn_cancel, 13.0 * dp, false, dp);
            bx -= bw;
            let r = Rect::new(bx, btn_y, bw, btn_h);
            let p = self.push_hit(512, r, "modal.dismiss", true);
            draw_pill_button(
                state,
                palette,
                r,
                &state.s_modal_btn_cancel,
                None,
                PillStyle::Normal,
                true,
                p,
                dp,
                atlas,
                list,
            );
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn build_dotnet_setup_modal(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        width: f32,
        height: f32,
        card_w: f32,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        let liquid = state.skin == Skin::Liquid;
        let pad = 22.0 * dp;
        let inner_w = card_w - pad * 2.0;

        let mut choices: Vec<(u8, &str, &str, bool, bool, &str)> = Vec::new();
        if state.net10_supported {
            choices.push((
                10,
                ".NET 10 (10.0.4)",
                "~21 MB",
                state.net10_installed,
                true,
                &state.s_net10_desc,
            ));
        }
        if state.net11_supported {
            choices.push((
                11,
                ".NET 11 (11.0.0)",
                "~38 MB",
                state.net11_installed,
                false,
                &state.s_net11_desc,
            ));
        }

        let has_err = !state.s_net_error.is_empty();
        let choice_h = 74.0 * dp;
        let card_h = (pad * 2.0
            + 28.0 * dp
            + 44.0 * dp
            + (choices.len() as f32) * (choice_h + 10.0 * dp)
            + if has_err { 28.0 * dp } else { 0.0 }
            + 52.0 * dp)
            .min(height - 24.0 * dp);
        let card = Rect::new(
            (width - card_w) * 0.5,
            (height - card_h) * 0.5,
            card_w,
            card_h,
        );
        self.push_hit(501, card, "", true);
        list.glass(glass_spec(
            state,
            palette,
            card,
            if liquid { 28.0 * dp } else { 18.0 * dp },
            if liquid { 4.0 } else { 2.0 },
            1.0,
            palette
                .surface
                .with_alpha(if state.dark { 0.68 } else { 0.82 }),
            0.0,
        ));

        let mut y = card.y + pad;
        list.text(
            atlas,
            &state.s_net_modal_title,
            card.x + pad,
            y,
            18.0 * dp,
            true,
            inner_w,
            1,
            0,
            palette.on_surface,
        );
        y += 28.0 * dp;
        list.text(
            atlas,
            &state.s_net_modal_intro,
            card.x + pad,
            y,
            12.5 * dp,
            false,
            inner_w,
            3,
            0,
            palette.on_surface_variant,
        );
        y += 42.0 * dp;

        for (i, &(major, title, size_lbl, installed, recommended, desc)) in
            choices.iter().enumerate()
        {
            let selected = self.selected_dotnet_major == major;
            let r = Rect::new(card.x + pad, y, inner_w, choice_h);
            self.push_hit(
                520 + i as u32,
                r,
                if major == 11 {
                    "net.select:11"
                } else {
                    "net.select:10"
                },
                !state.busy,
            );

            let fill = if selected {
                palette
                    .primary
                    .with_alpha(if state.dark { 0.22 } else { 0.13 })
            } else {
                palette
                    .on_surface
                    .with_alpha(if state.dark { 0.06 } else { 0.04 })
            };
            let stroke = if selected {
                palette.primary.with_alpha(0.65)
            } else {
                palette.outline.with_alpha(0.65)
            };
            list.rect_bordered(
                r,
                if liquid { 16.0 * dp } else { 12.0 * dp },
                if liquid { 4.0 } else { 2.0 },
                fill,
                stroke,
                if selected { 1.5 * dp } else { 1.0 * dp },
            );

            let radio_sz = 20.0 * dp;
            let radio_r = Rect::new(
                r.x + 14.0 * dp,
                r.y + (r.h - radio_sz) * 0.5,
                radio_sz,
                radio_sz,
            );
            list.rect_bordered(
                radio_r,
                radio_sz * 0.5,
                2.0,
                Rgba::TRANSPARENT,
                if selected {
                    palette.primary
                } else {
                    palette.on_surface_variant.with_alpha(0.55)
                },
                2.0 * dp,
            );
            if selected {
                list.rect_rounded(
                    radio_r.inset(5.0 * dp, 5.0 * dp),
                    5.0 * dp,
                    2.0,
                    palette.primary,
                );
            }

            let tx = radio_r.right() + 12.0 * dp;
            let tw = (r.right() - 12.0 * dp - tx).max(80.0 * dp);
            let (title_w, _) = list.text(
                atlas,
                title,
                tx,
                r.y + 10.0 * dp,
                14.0 * dp,
                true,
                tw * 0.65,
                1,
                0,
                palette.on_surface,
            );

            let pill_h = 18.0 * dp;
            let sz_pill = Rect::new(tx + title_w + 6.0 * dp, r.y + 10.0 * dp, 50.0 * dp, pill_h);
            draw_badge(
                sz_pill,
                size_lbl,
                palette
                    .on_surface
                    .with_alpha(if state.dark { 0.12 } else { 0.08 }),
                palette.on_surface_variant,
                10.0 * dp,
                false,
                atlas,
                list,
            );

            if installed || recommended {
                let b_txt = if installed {
                    &state.s_net_badge_installed
                } else {
                    &state.s_net_badge_recommended
                };
                let bw = 54.0 * dp;
                let br = Rect::new(
                    (sz_pill.right() + 6.0 * dp).min(r.right() - bw - 8.0 * dp),
                    r.y + 10.0 * dp,
                    bw,
                    pill_h,
                );
                let (bfill, bcol) = if installed {
                    (Rgba::from_rgb_hex(0x86bc75, 0.24), palette.success)
                } else {
                    (
                        palette
                            .primary
                            .with_alpha(if state.dark { 0.24 } else { 0.15 }),
                        palette.primary,
                    )
                };
                draw_badge(br, b_txt, bfill, bcol, 10.0 * dp, true, atlas, list);
            }
            list.text(
                atlas,
                desc,
                tx,
                r.y + 33.0 * dp,
                11.5 * dp,
                false,
                tw,
                2,
                0,
                palette.on_surface_variant,
            );
            y += choice_h + 10.0 * dp;
        }

        if has_err {
            list.text(
                atlas,
                &state.s_net_error,
                card.x + pad,
                y,
                12.0 * dp,
                false,
                inner_w,
                2,
                0,
                palette.error,
            );
        }

        let btn_h = 40.0 * dp;
        let btn_y = card.bottom() - pad - btn_h;
        let confirm_txt = if self.selected_dotnet_major == 11 {
            &state.s_net_confirm_11
        } else {
            &state.s_net_confirm_10
        };
        let conf_w = measure_pill_w(atlas, confirm_txt, 13.0 * dp, false, dp).max(124.0 * dp);
        let conf_r = Rect::new(card.right() - pad - conf_w, btn_y, conf_w, btn_h);
        let p_conf = self.push_hit(530, conf_r, "net.confirm", !state.busy);
        draw_pill_button(
            state,
            palette,
            conf_r,
            confirm_txt,
            None,
            PillStyle::Primary,
            !state.busy,
            p_conf,
            dp,
            atlas,
            list,
        );

        let later_w = measure_pill_w(atlas, &state.s_net_later, 13.0 * dp, false, dp);
        let later_r = Rect::new(conf_r.x - 10.0 * dp - later_w, btn_y, later_w, btn_h);
        let p_later = self.push_hit(531, later_r, "runtime.dismissSetup", !state.busy);
        draw_pill_button(
            state,
            palette,
            later_r,
            &state.s_net_later,
            None,
            PillStyle::Normal,
            !state.busy,
            p_later,
            dp,
            atlas,
            list,
        );
    }

    #[allow(clippy::too_many_arguments)]
    fn draw_open_dropdown(
        &mut self,
        state: &UiState,
        palette: &ThemePalette,
        width: f32,
        height: f32,
        dp: f32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) {
        let Some(dd) = self.active_dropdown.clone() else {
            return;
        };
        if dd.items.is_empty() {
            return;
        }
        let liquid = state.skin == Skin::Liquid;
        let anim = self.dropdown_anim.clamp(0.0, 1.0);
        self.hit_clip = None;

        // Subtle backdrop scrim + full-screen click-outside dismiss hit
        list.rect_rounded(
            Rect::new(0.0, 0.0, width, height),
            0.0,
            2.0,
            Rgba(0.0, 0.0, 0.0, (if state.dark { 0.22 } else { 0.10 }) * anim),
        );
        self.push_hit(
            9100,
            Rect::new(0.0, 0.0, width, height),
            "dropdown.close",
            true,
        );

        let max_menu_w = (width - 24.0 * dp).min(320.0 * dp).max(160.0 * dp);
        let mut widest = dd.anchor.w.max(156.0 * dp);
        for item in &dd.items {
            let (tw, _) = measure_text_w(
                atlas,
                &item.label,
                12.5 * dp,
                item.selected,
                max_menu_w - 46.0 * dp,
            );
            widest = widest.max(tw + 48.0 * dp);
        }
        let menu_w = widest.min(max_menu_w);

        let pad = 6.0 * dp;
        let max_menu_h = (height - 28.0 * dp).max(120.0 * dp);
        let raw_item_h = 38.0 * dp;
        let item_h = ((max_menu_h - pad * 2.0) / (dd.items.len() as f32))
            .min(raw_item_h)
            .max(28.0 * dp);
        let menu_h = (dd.items.len() as f32 * item_h + pad * 2.0).min(max_menu_h);

        let menu_x = (dd.anchor.right() - menu_w)
            .clamp(10.0 * dp, (width - menu_w - 10.0 * dp).max(10.0 * dp));
        let below_y = dd.anchor.bottom() + 6.0 * dp;
        let above_y = dd.anchor.y - 6.0 * dp - menu_h;
        let (base_y, open_up) = if below_y + menu_h <= height - 12.0 * dp {
            (below_y, false)
        } else if above_y >= 12.0 * dp {
            (above_y, true)
        } else {
            (
                below_y.clamp(10.0 * dp, (height - menu_h - 10.0 * dp).max(10.0 * dp)),
                false,
            )
        };

        let slide = (1.0 - anim) * (if open_up { 6.0 * dp } else { -6.0 * dp });
        let scale = 0.94 + 0.06 * anim;
        let menu_r = Rect::new(menu_x, base_y + slide, menu_w, menu_h).scale_centered(scale);
        let rad = if liquid { 18.0 * dp } else { 12.0 * dp };

        // Elevated shadow + frosted Liquid Glass dropdown card
        list.rect_rounded(
            Rect::new(menu_r.x, menu_r.y + 4.0 * dp, menu_r.w, menu_r.h),
            rad,
            if liquid { 4.0 } else { 2.0 },
            Rgba(0.0, 0.0, 0.0, (if state.dark { 0.34 } else { 0.14 }) * anim),
        );
        if liquid {
            let tint = palette
                .surface
                .with_alpha(if state.dark { 0.56 } else { 0.68 });
            list.glass(glass_spec(
                state, palette, menu_r, rad, 4.0, 1.35, tint, 0.20,
            ));
        } else {
            list.rect_bordered(menu_r, rad, 2.0, palette.surface, palette.outline, 1.0 * dp);
        }

        list.push_scissor(menu_r);
        let mut ry = menu_r.y + pad;
        let row_x = menu_r.x + pad;
        let row_w = (menu_r.w - pad * 2.0).max(40.0 * dp);
        let row_rad = if liquid { 12.0 * dp } else { 8.0 * dp };
        for (i, item) in dd.items.iter().enumerate() {
            let row_r = Rect::new(row_x, ry, row_w, item_h);
            let hid = 9101 + i as u32;
            let (p, row_d) = self.push_hit_bounced(
                hid,
                row_r,
                format!("dropdown.pick:{}", item.action),
                item.enabled,
            );
            if item.selected {
                let sel_fill = palette
                    .primary
                    .with_alpha(if state.dark { 0.24 } else { 0.15 });
                list.rect_rounded(row_d, row_rad, 2.0, sel_fill);
            } else if p > 0.01 {
                list.rect_rounded(row_d, row_rad, 2.0, palette.on_surface.with_alpha(0.08));
            }

            let fg = if !item.enabled {
                palette.on_surface_variant.with_alpha(0.45)
            } else if item.selected {
                palette.primary
            } else {
                palette.on_surface
            };
            let check_space = 24.0 * dp;
            let tw = (row_d.w - 20.0 * dp - check_space).max(40.0 * dp);
            let (_, th) = measure_text_w(atlas, &item.label, 12.5 * dp, item.selected, tw);
            list.text(
                atlas,
                &item.label,
                row_d.x + 12.0 * dp,
                row_d.y + (row_d.h - th) * 0.5,
                12.5 * dp,
                item.selected,
                tw,
                1,
                0,
                fg,
            );
            if item.selected {
                let ico_sz = 15.0 * dp;
                list.icon(
                    Rect::new(
                        row_d.right() - 10.0 * dp - ico_sz,
                        row_d.y + (row_d.h - ico_sz) * 0.5,
                        ico_sz,
                        ico_sz,
                    ),
                    icon_id::CHECK,
                    palette.primary,
                );
            }
            if i + 1 < dd.items.len() {
                list.rect_rounded(
                    Rect::new(
                        row_x + 10.0 * dp,
                        ry + item_h - 0.5 * dp,
                        (row_w - 20.0 * dp).max(10.0),
                        0.75 * dp,
                    ),
                    0.0,
                    2.0,
                    palette
                        .on_surface
                        .with_alpha(if state.dark { 0.08 } else { 0.06 }),
                );
            }
            ry += item_h;
        }
        list.pop_scissor();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{SettingBlock, SettingPanel, SettingsState, WorkshopState};

    #[test]
    fn translation_window_reports_only_changes_and_preserves_gaps() {
        let mut ctrl = UiController::new();
        ctrl.translation_rows.extend([4, 6]);
        ctrl.publish_translation_rows("downloads");
        ctrl.publish_translation_rows("downloads");
        ctrl.publish_translation_rows("textures");
        ctrl.translation_rows.clear();
        ctrl.publish_translation_rows("textures");
        assert_eq!(ctrl.actions.len(), 3);
        assert_eq!(ctrl.actions[0], "translation.visible:downloads:4,6");
        assert_eq!(ctrl.actions[1], "translation.visible:textures:4,6");
        assert_eq!(ctrl.actions[2], "translation.visible:textures:");
    }

    #[test]
    fn workshop_tabs_stay_put_across_back_button_and_translation_changes() {
        for (width, height) in [(2400.0, 1080.0), (1080.0, 2400.0)] {
            let mut ctrl = UiController::new();
            ctrl.state.motion = false;
            ctrl.state.screen_mode = ScreenMode::Workshop;
            ctrl.state.library = LibraryPayload::Workshop(WorkshopState::default());
            ctrl.state.page_title = "Mods".into();
            let mut atlas = TextureAtlas::new();
            let mut list = DrawList::new();
            let mut baseline = None;
            for (resources, label) in [
                (false, ""),
                (true, "Translating"),
                (false, "Show original"),
                (true, "Show translation"),
            ] {
                ctrl.state.can_go_back = resources;
                ctrl.state.top_tabs = [
                    ("nav:mods", "Mods", !resources),
                    ("nav:workshop-resources", "Resources", resources),
                    ("nav:mod-projects", "Develop mods", false),
                    ("translation.view", label, false),
                ]
                .into_iter()
                .map(|(action, text, selected)| TopTabItem {
                    action: action.into(),
                    label: text.into(),
                    selected,
                })
                .collect();
                ctrl.build_frame(width, height, 3.0, 0.016, &mut atlas, &mut list);
                let hit = |action: &str| ctrl.hits.iter().find(|h| h.action == action);
                assert_eq!(hit("sys.back").is_some(), resources);
                assert_eq!(hit("translation.view").is_some(), !label.is_empty());
                let bounds = [
                    "noop:bounce",
                    "nav:mods",
                    "nav:workshop-resources",
                    "nav:mod-projects",
                ]
                .map(|action| {
                    let r = hit(action).unwrap().rect;
                    (r.x, r.y, r.w, r.h)
                });
                assert_eq!(*baseline.get_or_insert(bounds), bounds);
            }
        }
    }

    fn languages() -> Vec<SettingChip> {
        ["English", "German"]
            .into_iter()
            .map(|label| SettingChip {
                label: label.into(),
                action: format!("language:{label}"),
                selected: label == "English",
                enabled: true,
                progress: -1,
            })
            .collect()
    }

    fn tap(ctrl: &mut UiController, action: &str, dp: f32) {
        let r = ctrl
            .hits
            .iter()
            .find(|h| h.action.starts_with(action))
            .unwrap()
            .rect;
        for event in [0, 1] {
            ctrl.on_touch(event, r.x + r.w * 0.5, r.y + r.h * 0.5, dp);
        }
    }

    #[test]
    fn stacked_settings_dropdown_opens_and_selects_across_the_width_cap() {
        for width in [340.0, 380.0, 390.0] {
            let dp = 3.0;
            let mut ctrl = UiController::new();
            ctrl.state.motion = false;
            ctrl.state.screen_mode = ScreenMode::Settings;
            ctrl.state.library = LibraryPayload::Settings(SettingsState {
                panels: vec![SettingPanel {
                    blocks: vec![SettingBlock::ChipsRow {
                        title: "Language".into(),
                        detail: String::new(),
                        warning: String::new(),
                        chips: languages(),
                    }],
                    ..Default::default()
                }],
                ..Default::default()
            });
            let mut atlas = TextureAtlas::new();
            let mut list = DrawList::new();
            let mut frame = |ctrl: &mut UiController| {
                ctrl.step_animations(0.016);
                ctrl.build_frame(width * dp, 800.0 * dp, dp, 0.016, &mut atlas, &mut list);
            };
            frame(&mut ctrl);
            tap(&mut ctrl, "dropdown.toggle:", dp);
            frame(&mut ctrl);
            let anchor = ctrl.active_dropdown.as_ref().unwrap().anchor;
            assert_eq!(anchor.w, (width - 60.0) * dp);
            let row = ctrl
                .hits
                .iter()
                .find(|h| h.action.starts_with("dropdown.pick:"))
                .unwrap()
                .rect;
            assert_eq!(row.w + 12.0 * dp, anchor.w.min(320.0 * dp));
            tap(&mut ctrl, "dropdown.pick:language:German", dp);
            assert_eq!(ctrl.actions.pop_front().as_deref(), Some("language:German"));
            assert!(ctrl.open_dropdown_id.is_none());
        }
    }

    #[test]
    fn wide_picker_stays_inside_the_window() {
        let mut ctrl = UiController::new();
        ctrl.dropdown_anim = 1.0;
        let state = UiState::default();
        let palette = ThemePalette::for_skin(state.skin, state.dark);
        for width in [800.0, 1440.0] {
            ctrl.hits.clear();
            ctrl.active_dropdown = Some(OpenDropdown {
                anchor: Rect::new(width - 672.0, 80.0, 648.0, 36.0),
                items: languages(),
            });
            ctrl.draw_open_dropdown(
                &state,
                &palette,
                width,
                480.0,
                1.0,
                &mut TextureAtlas::new(),
                &mut DrawList::new(),
            );
            let row = ctrl
                .hits
                .iter()
                .find(|h| h.action.starts_with("dropdown.pick:"))
                .unwrap()
                .rect;
            assert_eq!(row.w + 12.0, 320.0);
            assert_eq!(row.right() + 6.0, width - 24.0);
        }
    }
}
