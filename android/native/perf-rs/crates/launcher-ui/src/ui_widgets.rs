//! Reusable Optical Liquid Glass UI primitives and shared interaction state for `tml-launcher-ui-rs`.

use crate::atlas::TextureAtlas;
use crate::renderer::{DrawList, GlassSpec, Rect};
use crate::state::{icon_id, Rgba, Skin, ThemePalette, UiState};

#[derive(Clone, Debug)]
pub struct HitRegion {
    pub id: u32,
    pub rect: Rect,
    pub action: String,
    pub enabled: bool,
}

#[derive(Clone, Debug)]
pub struct SliderRegion {
    pub id: u32,
    pub track_rect: Rect,
    pub hit_rect: Rect,
    pub min: i32,
    pub max: i32,
    pub step: i32,
    pub action_prefix: String,
}

impl SliderRegion {
    pub fn value_for_x(&self, x: f32) -> i32 {
        if self.max <= self.min || self.track_rect.w <= 1.0 {
            return self.min;
        }
        let t = ((x - self.track_rect.x) / self.track_rect.w).clamp(0.0, 1.0);
        let raw = self.min as f32 + t * ((self.max - self.min) as f32);
        let step = self.step.max(1) as f32;
        let snapped = ((raw - self.min as f32) / step).round() * step + self.min as f32;
        (snapped.round() as i32).clamp(self.min, self.max)
    }
}

/// Built-in Rust confirmation or info modal (zero round-trip until user confirms).
#[derive(Clone, Debug)]
pub struct LocalConfirmModal {
    pub title: String,
    pub body: String,
    pub confirm_label: String,
    pub cancel_label: String,
    pub confirm_action: String, // empty => info/details modal with single Close button
    pub destructive: bool,
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum PillStyle {
    Normal,
    Selected,
    Primary,
    Destructive,
}

/// Damped harmonic spring for tactile Liquid Glass press/release bounce feedback.
#[derive(Copy, Clone, Debug)]
pub struct BounceSpring {
    pub scale: f32,
    pub vel: f32,
    pub target: f32,
}

impl Default for BounceSpring {
    fn default() -> Self {
        Self {
            scale: 1.0,
            vel: 0.0,
            target: 1.0,
        }
    }
}

impl BounceSpring {
    pub fn press(&mut self, down_scale: f32) {
        self.target = down_scale;
    }

    pub fn release_bounce(&mut self, impulse: f32) {
        self.target = 1.0;
        if self.scale > 0.985 {
            self.scale = 0.94;
        }
        self.vel += impulse;
    }

    pub fn cancel(&mut self) {
        self.target = 1.0;
    }

    pub fn is_bouncing(&self) -> bool {
        (self.scale - 1.0).abs() > 0.006 || self.vel.abs() > 0.05
    }

    pub fn step(&mut self, dt: f32, animated: bool) -> bool {
        if !animated {
            self.scale = self.target;
            self.vel = 0.0;
            return (self.scale - 1.0).abs() > 0.001;
        }
        let h = dt.clamp(0.0, 0.033);
        let acc = 420.0 * (self.target - self.scale) - 19.0 * self.vel;
        self.vel += acc * h;
        self.scale = (self.scale + self.vel * h).clamp(0.85, 1.15);
        let active = (self.scale - self.target).abs() > 0.0008 || self.vel.abs() > 0.006;
        if !active {
            self.scale = self.target;
            self.vel = 0.0;
        }
        active || (self.scale - 1.0).abs() > 0.0008
    }
}

pub fn glass_spec(
    state: &UiState,
    palette: &ThemePalette,
    rect: Rect,
    radius: f32,
    power: f32,
    blur_factor: f32,
    tint_override: Rgba,
    press_boost: f32,
) -> GlassSpec {
    let flat_fill = if tint_override.3 > 0.01 {
        tint_override
    } else {
        palette.surface.with_alpha(0.94)
    };
    let flat_border = if state.skin == Skin::Tml && !state.dark {
        Rgba::from_rgb_hex(0x8b9bb6, 1.0)
    } else {
        palette.outline
    };
    let flat_border_w = if state.skin == Skin::Tml { 2.0 } else { 1.0 };
    GlassSpec {
        rect,
        radius,
        power,
        blur_factor,
        tint_override,
        press_boost,
        flat_fill,
        flat_border,
        flat_border_w,
    }
}

pub fn center_square(r: Rect, sz: f32) -> Rect {
    Rect::new(r.x + (r.w - sz) * 0.5, r.y + (r.h - sz) * 0.5, sz, sz)
}

pub fn boost_col(c: Rgba, press: f32) -> Rgba {
    if press <= 0.01 {
        return c;
    }
    Rgba(
        (c.0 + 0.10 * press).min(1.0),
        (c.1 + 0.10 * press).min(1.0),
        (c.2 + 0.10 * press).min(1.0),
        c.3,
    )
}

pub fn estimate_text_size(text: &str, font_px: f32, max_w: f32, max_lines: i32) -> (f32, f32) {
    if text.is_empty() {
        return (0.0, 0.0);
    }
    let mw = max_w.max(font_px);
    let mut lines: f32 = 0.0;
    let mut widest: f32 = 0.0;
    for seg in text.split('\n') {
        let seg_w: f32 = seg
            .chars()
            .map(|c| {
                if c.is_ascii() {
                    font_px * 0.56
                } else {
                    font_px * 1.02
                }
            })
            .sum();
        widest = widest.max(seg_w.min(mw));
        lines += (seg_w / mw).ceil().max(1.0);
    }
    let clamped_lines = lines.clamp(1.0, max_lines.max(1) as f32);
    (widest.max(1.0), clamped_lines * font_px * 1.35)
}

/// Read-only cached text measurement (NEVER queues GPU rasterization). Used for off-screen layout sizing.
pub fn measure_text_cached_or_est(
    atlas: &TextureAtlas,
    text: &str,
    font_px: f32,
    bold: bool,
    max_w: f32,
    max_lines: i32,
) -> (f32, f32) {
    if text.is_empty() {
        return (0.0, 0.0);
    }
    if let Some(e) = atlas.lookup_cached(
        text,
        font_px,
        bold,
        max_w.ceil().max(1.0) as i32,
        max_lines,
        0,
    ) {
        (e.width, e.height)
    } else {
        estimate_text_size(text, font_px, max_w, max_lines)
    }
}

pub fn measure_text_w(
    atlas: &mut TextureAtlas,
    label: &str,
    font_px: f32,
    bold: bool,
    max_w: f32,
) -> (f32, f32) {
    if label.is_empty() {
        return (0.0, 0.0);
    }
    if let Some(e) =
        atlas.lookup_or_request(label, font_px, bold, max_w.ceil().max(1.0) as i32, 1, 0)
    {
        (e.width, e.height)
    } else {
        estimate_text_size(label, font_px, max_w, 1)
    }
}

pub fn measure_text_multiline(
    atlas: &mut TextureAtlas,
    text: &str,
    font_px: f32,
    bold: bool,
    max_w: f32,
    max_lines: i32,
) -> (f32, f32) {
    if text.is_empty() {
        return (0.0, 0.0);
    }
    if let Some(e) = atlas.lookup_or_request(
        text,
        font_px,
        bold,
        max_w.ceil().max(1.0) as i32,
        max_lines,
        0,
    ) {
        (e.width, e.height)
    } else {
        estimate_text_size(text, font_px, max_w, max_lines)
    }
}

pub fn measure_pill_w_cached(
    atlas: &TextureAtlas,
    label: &str,
    font_px: f32,
    has_icon: bool,
    dp: f32,
) -> f32 {
    let (tw, _) = measure_text_cached_or_est(atlas, label, font_px, false, 240.0 * dp, 1);
    let icon_extra = if has_icon { 20.0 * dp } else { 0.0 };
    (tw + 26.0 * dp + icon_extra).max(58.0 * dp)
}

pub fn measure_pill_w(
    atlas: &mut TextureAtlas,
    label: &str,
    font_px: f32,
    has_icon: bool,
    dp: f32,
) -> f32 {
    let (tw, _) = measure_text_w(atlas, label, font_px, false, 240.0 * dp);
    let icon_extra = if has_icon { 20.0 * dp } else { 0.0 };
    (tw + 26.0 * dp + icon_extra).max(58.0 * dp)
}

#[allow(clippy::too_many_arguments)]
pub fn draw_pill_button(
    state: &UiState,
    palette: &ThemePalette,
    rect: Rect,
    label: &str,
    icon: Option<u8>,
    style: PillStyle,
    enabled: bool,
    press: f32,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) {
    let liquid = state.skin == Skin::Liquid;
    let r = if liquid { rect.h * 0.5 } else { 10.0 * dp };
    let alpha = if enabled { 1.0 } else { 0.44 };
    let font_px = 12.0 * dp;

    let (fill, border, text_col) = match style {
        PillStyle::Primary => (
            boost_col(palette.primary, press).with_alpha(if liquid { 0.88 * alpha } else { alpha }),
            Rgba::TRANSPARENT,
            palette.on_primary.with_alpha(alpha),
        ),
        PillStyle::Selected => (
            palette
                .primary
                .with_alpha((if state.dark { 0.24 } else { 0.14 }) * alpha),
            if liquid {
                palette.primary.with_alpha(if press > 0.01 {
                    0.72 * alpha
                } else {
                    0.36 * alpha
                })
            } else {
                palette.primary.with_alpha(0.65 * alpha)
            },
            palette.primary.with_alpha(alpha),
        ),
        PillStyle::Destructive => (
            palette
                .error
                .with_alpha((if state.dark { 0.18 } else { 0.12 }) * alpha),
            palette.error.with_alpha(0.42 * alpha),
            palette.error.with_alpha(alpha),
        ),
        PillStyle::Normal => (
            palette
                .on_surface
                .with_alpha((if state.dark { 0.085 } else { 0.055 }) * alpha),
            if liquid {
                Rgba::WHITE.with_alpha((if state.dark { 0.12 } else { 0.45 }) * alpha)
            } else {
                palette.outline.with_alpha(0.50 * alpha)
            },
            palette.on_surface.with_alpha(alpha),
        ),
    };

    if liquid {
        // Keep all Liquid Glass buttons persistently in Liquid Glass form at rest and on press.
        let blur_f = match style {
            PillStyle::Primary => 0.72,
            PillStyle::Selected => 0.68,
            _ => 0.65,
        };
        list.glass(glass_spec(
            state, palette, rect, r, 2.0, blur_f, fill, press,
        ));
        if border.3 > 0.01 {
            list.rect_bordered(rect, r, 2.0, Rgba::TRANSPARENT, border, 1.0 * dp);
        }
    } else {
        list.rect_bordered(rect, r, 2.0, boost_col(fill, press), border, 1.0 * dp);
    }

    let bold = style == PillStyle::Primary || style == PillStyle::Selected;
    let max_tw = (rect.w - 16.0 * dp - if icon.is_some() { 18.0 * dp } else { 0.0 }).max(12.0 * dp);
    let (tw, th) = measure_text_w(atlas, label, font_px, bold, max_tw);
    let content_w = tw + if icon.is_some() { 18.0 * dp } else { 0.0 };
    let mut cx = rect.x + ((rect.w - content_w) * 0.5).max(8.0 * dp);
    if let Some(ico) = icon {
        let isz = 14.0 * dp;
        list.icon(
            Rect::new(cx, rect.y + (rect.h - isz) * 0.5, isz, isz),
            ico,
            text_col,
        );
        cx += 18.0 * dp;
    }
    list.text(
        atlas,
        label,
        cx,
        rect.y + (rect.h - th) * 0.5,
        font_px,
        bold,
        max_tw,
        1,
        0,
        text_col,
    );
}

/// Seamless themed inline search pill (opens soft keyboard directly, shows live text, blinking caret & inline clear).
/// Returns the optional inline `×` clear-button hit rect when `!query.is_empty()`.
#[allow(clippy::too_many_arguments)]
pub fn draw_search_bar(
    state: &UiState,
    palette: &ThemePalette,
    rect: Rect,
    query: &str,
    placeholder: &str,
    suffix: &str,
    focused: bool,
    ui_time: f32,
    press: f32,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> Option<Rect> {
    let liquid = state.skin == Skin::Liquid;
    let r = if liquid { rect.h * 0.5 } else { 10.0 * dp };
    let has_text = !query.is_empty();

    if liquid {
        let tint = if focused {
            palette
                .primary
                .with_alpha(if state.dark { 0.18 } else { 0.11 })
        } else if has_text {
            palette
                .primary
                .with_alpha(if state.dark { 0.12 } else { 0.08 })
        } else {
            palette
                .on_surface
                .with_alpha(if state.dark { 0.07 } else { 0.045 })
        };
        list.glass(glass_spec(
            state,
            palette,
            rect,
            r,
            2.0,
            if focused { 0.85 } else { 0.65 },
            tint,
            if focused { 0.35 } else { press },
        ));
        let border_col = if focused {
            palette.primary.with_alpha(0.85)
        } else if has_text {
            palette.primary.with_alpha(0.45)
        } else {
            Rgba::WHITE.with_alpha(if state.dark { 0.14 } else { 0.55 })
        };
        list.rect_bordered(
            rect,
            r,
            2.0,
            Rgba::TRANSPARENT,
            border_col,
            if focused { 1.5 * dp } else { 1.0 * dp },
        );
    } else {
        let fill = if focused {
            palette.selected
        } else {
            palette
                .on_surface
                .with_alpha(if state.dark { 0.08 } else { 0.05 })
        };
        let border = if focused || has_text {
            palette.primary
        } else {
            palette.outline
        };
        list.rect_bordered(
            rect,
            r,
            2.0,
            fill,
            border,
            if focused { 1.6 * dp } else { 1.0 * dp },
        );
    }

    let ico_sz = 14.0 * dp;
    let ico_x = rect.x + 12.0 * dp;
    let ico_col = if focused || has_text {
        palette.primary
    } else {
        palette.on_surface_variant
    };
    list.icon(
        Rect::new(ico_x, rect.y + (rect.h - ico_sz) * 0.5, ico_sz, ico_sz),
        icon_id::SEARCH,
        ico_col,
    );

    let clear_rect = if has_text {
        let csz = (rect.h - 10.0 * dp).clamp(20.0 * dp, 24.0 * dp);
        let cr = Rect::new(
            rect.right() - 7.0 * dp - csz,
            rect.y + (rect.h - csz) * 0.5,
            csz,
            csz,
        );
        list.rect_rounded(
            cr,
            csz * 0.5,
            2.0,
            palette
                .on_surface
                .with_alpha(if state.dark { 0.16 } else { 0.10 }),
        );
        let (_, xh) = measure_text_w(atlas, "×", 12.5 * dp, true, csz);
        list.text(
            atlas,
            "×",
            cr.x,
            cr.y + (cr.h - xh) * 0.5 - 0.5 * dp,
            12.5 * dp,
            true,
            csz,
            1,
            1,
            palette.on_surface,
        );
        Some(cr.inset(-4.0 * dp, -4.0 * dp))
    } else {
        None
    };

    let tx = ico_x + ico_sz + 8.0 * dp;
    let right_limit = if let Some(cr) = clear_rect {
        cr.x - 4.0 * dp
    } else {
        rect.right() - 12.0 * dp
    };
    let max_tw = (right_limit - tx).max(20.0 * dp);
    let font_px = 12.0 * dp;

    let caret_on = focused && ((ui_time * 1.9) % 1.0 < 0.55);
    if has_text {
        let display = if !focused && !suffix.is_empty() {
            format!("{query}  ({suffix})")
        } else {
            query.to_owned()
        };
        let (tw, th) = measure_text_w(
            atlas,
            &display,
            font_px,
            false,
            max_tw - if focused { 4.0 * dp } else { 0.0 },
        );
        let ty = rect.y + (rect.h - th) * 0.5;
        list.text(
            atlas,
            &display,
            tx,
            ty,
            font_px,
            false,
            max_tw - if focused { 4.0 * dp } else { 0.0 },
            1,
            0,
            palette.on_surface,
        );
        if caret_on {
            let cx = (tx + tw + 1.5 * dp).min(right_limit - 2.0 * dp);
            let ch = (font_px * 1.25).min(rect.h - 10.0 * dp);
            list.rect_rounded(
                Rect::new(cx, rect.y + (rect.h - ch) * 0.5, 1.8 * dp, ch),
                0.9 * dp,
                2.0,
                palette.primary,
            );
        }
    } else {
        let ph = if !suffix.is_empty() {
            format!("{placeholder}  ({suffix})")
        } else {
            placeholder.to_owned()
        };
        if caret_on {
            let ch = (font_px * 1.25).min(rect.h - 10.0 * dp);
            list.rect_rounded(
                Rect::new(tx, rect.y + (rect.h - ch) * 0.5, 1.8 * dp, ch),
                0.9 * dp,
                2.0,
                palette.primary,
            );
        }
        let ph_x = if focused { tx + 5.0 * dp } else { tx };
        let (_, th) = measure_text_w(
            atlas,
            &ph,
            font_px,
            false,
            (right_limit - ph_x).max(16.0 * dp),
        );
        list.text(
            atlas,
            &ph,
            ph_x,
            rect.y + (rect.h - th) * 0.5,
            font_px,
            false,
            (right_limit - ph_x).max(16.0 * dp),
            1,
            0,
            palette
                .on_surface_variant
                .with_alpha(if focused { 0.65 } else { 0.88 }),
        );
    }

    clear_rect
}

/// iOS 26 / shayann07/liquidglass measured pill switch:
/// Resting opaque oblong knob that transforms into a clear refractive Liquid Glass lens on press.
#[allow(clippy::too_many_arguments)]
pub fn draw_toggle_switch(
    state: &UiState,
    palette: &ThemePalette,
    rect: Rect,
    checked: bool,
    enabled: bool,
    press: f32,
    dp: f32,
    list: &mut DrawList,
) {
    let liquid = state.skin == Skin::Liquid;
    let alpha = if enabled { 1.0 } else { 0.45 };
    let track_fill = if checked {
        if liquid {
            Rgba::from_rgb_hex(0x34c759, alpha)
        } else {
            palette.primary.with_alpha(alpha)
        }
    } else if liquid {
        palette
            .on_surface
            .with_alpha((if state.dark { 0.20 } else { 0.16 }) * alpha)
    } else {
        Rgba::from_argb_hex(0xb30f172a).with_alpha(0.70 * alpha)
    };
    let track_border = if liquid {
        if checked {
            Rgba::TRANSPARENT
        } else {
            Rgba::WHITE.with_alpha((if state.dark { 0.12 } else { 0.40 }) * alpha)
        }
    } else if checked {
        palette.primary.with_alpha(alpha)
    } else {
        Rgba::WHITE.with_alpha(0.28 * alpha)
    };
    list.rect_bordered(rect, rect.h * 0.5, 2.0, track_fill, track_border, 1.0 * dp);

    let pad = 2.5 * dp;
    let knob_h = (rect.h - pad * 2.0).max(10.0 * dp);
    let knob_w = if liquid {
        (rect.w * 0.58).max(knob_h)
    } else {
        knob_h
    };
    let kx = if checked {
        rect.right() - pad - knob_w
    } else {
        rect.x + pad
    };
    let base_knob = Rect::new(kx, rect.y + pad, knob_w, knob_h);

    if liquid && press > 0.01 && enabled {
        // shayann07/liquidglass #205: pressed switch knob morphs into a larger clear glass lens
        let lens = base_knob.scale_xy(1.26, 1.22);
        list.glass(glass_spec(
            state,
            palette,
            lens,
            lens.h * 0.5,
            2.0,
            0.55,
            Rgba::WHITE.with_alpha(0.14),
            0.85,
        ));
    } else {
        let knob_col = if liquid || checked {
            Rgba::WHITE.with_alpha(alpha)
        } else {
            Rgba::from_rgb_hex(0x94a3b8, alpha)
        };
        if liquid {
            let shadow = Rect::new(
                base_knob.x,
                base_knob.y + 1.0 * dp,
                base_knob.w,
                base_knob.h,
            );
            list.rect_rounded(
                shadow,
                shadow.h * 0.5,
                2.0,
                Rgba(0.0, 0.0, 0.0, 0.18 * alpha),
            );
        }
        list.rect_rounded(base_knob, base_knob.h * 0.5, 2.0, knob_col);
    }
}

#[allow(clippy::too_many_arguments)]
pub fn draw_badge(
    rect: Rect,
    label: &str,
    fill: Rgba,
    text_col: Rgba,
    font_px: f32,
    bold: bool,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) {
    list.rect_rounded(rect, rect.h * 0.5, 2.0, fill);
    let (_, th) = measure_text_w(atlas, label, font_px, bold, rect.w);
    list.text(
        atlas,
        label,
        rect.x,
        rect.y + (rect.h - th) * 0.5,
        font_px,
        bold,
        rect.w,
        1,
        1,
        text_col,
    );
}

#[allow(clippy::too_many_arguments)]
pub fn draw_empty_state(
    state: &UiState,
    palette: &ThemePalette,
    rect: Rect,
    icon: u8,
    title: &str,
    desc: &str,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) {
    let liquid = state.skin == Skin::Liquid;
    let r = if liquid { 24.0 * dp } else { 14.0 * dp };
    list.glass(glass_spec(
        state,
        palette,
        rect,
        r,
        if liquid { 4.0 } else { 2.0 },
        1.0,
        Rgba::TRANSPARENT,
        0.0,
    ));

    let ico_box_sz = 52.0 * dp;
    let mut y = rect.y + (rect.h - 110.0 * dp).max(20.0 * dp) * 0.5;
    let ib = Rect::new(
        rect.x + (rect.w - ico_box_sz) * 0.5,
        y,
        ico_box_sz,
        ico_box_sz,
    );
    list.rect_rounded(ib, 16.0 * dp, 4.0, palette.selected.with_alpha(0.75));
    list.icon(center_square(ib, 24.0 * dp), icon, palette.primary);
    y += ico_box_sz + 14.0 * dp;

    let inner_w = (rect.w - 32.0 * dp).max(80.0 * dp);
    let (_, th) = list.text(
        atlas,
        title,
        rect.x + 16.0 * dp,
        y,
        15.0 * dp,
        true,
        inner_w,
        2,
        1,
        palette.on_surface,
    );
    y += th.max(20.0 * dp) + 6.0 * dp;
    if !desc.is_empty() {
        list.text(
            atlas,
            desc,
            rect.x + 16.0 * dp,
            y,
            12.0 * dp,
            false,
            inner_w,
            3,
            1,
            palette.on_surface_variant,
        );
    }
}

/// Interactive Liquid Glass slider track + oblong pill thumb (shayann07/liquidglass docs/material3.md & #205).
#[allow(clippy::too_many_arguments)]
pub fn draw_slider_track(
    state: &UiState,
    palette: &ThemePalette,
    track_rect: Rect,
    value: i32,
    min: i32,
    max: i32,
    dragging: bool,
    dp: f32,
    list: &mut DrawList,
) {
    let liquid = state.skin == Skin::Liquid;
    let frac = if max > min {
        ((value - min) as f32 / (max - min) as f32).clamp(0.0, 1.0)
    } else {
        0.0
    };
    // Measured thin continuous 4dp track running smoothly underneath the thumb's full travel
    let tr_h = if liquid { 4.5 * dp } else { 6.0 * dp };
    let tr_y = track_rect.y + (track_rect.h - tr_h) * 0.5;
    let bg_r = Rect::new(track_rect.x, tr_y, track_rect.w, tr_h);
    list.rect_rounded(
        bg_r,
        tr_h * 0.5,
        2.0,
        palette
            .on_surface
            .with_alpha(if state.dark { 0.18 } else { 0.14 }),
    );
    let fill_w = (track_rect.w * frac).max(tr_h);
    if frac > 0.001 {
        list.rect_rounded(
            Rect::new(track_rect.x, tr_y, fill_w.min(track_rect.w), tr_h),
            tr_h * 0.5,
            2.0,
            palette.primary,
        );
    }

    let cx = track_rect.x + track_rect.w * frac;
    let cy = track_rect.y + track_rect.h * 0.5;
    if liquid {
        // Measured oblong pill thumb (26x17dp at rest, expanding into clear refractive glass capsule while dragged)
        let (tw, th) = if dragging {
            (34.0 * dp, 22.0 * dp)
        } else {
            (26.0 * dp, 17.0 * dp)
        };
        let thumb_r = Rect::new(cx - tw * 0.5, cy - th * 0.5, tw, th);
        if dragging {
            list.glass(glass_spec(
                state,
                palette,
                thumb_r,
                th * 0.5,
                2.0,
                0.50,
                Rgba::WHITE.with_alpha(0.12),
                0.85,
            ));
        } else {
            let shadow = Rect::new(thumb_r.x, thumb_r.y + 1.2 * dp, thumb_r.w, thumb_r.h);
            list.rect_rounded(
                shadow,
                th * 0.5,
                2.0,
                Rgba(0.0, 0.0, 0.0, if state.dark { 0.30 } else { 0.16 }),
            );
            list.rect_bordered(
                thumb_r,
                th * 0.5,
                2.0,
                Rgba::WHITE,
                Rgba(0.0, 0.0, 0.0, 0.08),
                0.75 * dp,
            );
        }
    } else {
        let thumb_sz = if dragging { 22.0 * dp } else { 18.0 * dp };
        let thumb_r = Rect::new(cx - thumb_sz * 0.5, cy - thumb_sz * 0.5, thumb_sz, thumb_sz);
        if dragging {
            let glow_r = thumb_r.inset(-5.0 * dp, -5.0 * dp);
            list.rect_rounded(
                glow_r,
                glow_r.h * 0.5,
                2.0,
                palette.primary.with_alpha(0.28),
            );
        }
        list.rect_bordered(
            thumb_r,
            thumb_sz * 0.5,
            2.0,
            if state.dark {
                Rgba::WHITE
            } else {
                palette.surface
            },
            palette.primary,
            2.2 * dp,
        );
    }
}
