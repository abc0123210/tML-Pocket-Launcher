//! OpenGL ES 3.0 renderer & Immediate-Mode draw list for `tml-launcher-ui-rs`.
//!
//! Pipeline per frame:
//! 1. Render animated Flowing Liquid Glass / themed backdrop into `backdrop_fbo`.
//! 2. Blit `backdrop_fbo` to default framebuffer.
//! 3. Execute ordered `DrawOp` stream:
//!    - `GlassPanel`: runs Optical Liquid Glass shader directly sampling `backdrop_fbo`
//!    - `SdfRect` / `Gradient3` / `VerticalScrim` / `Image` / `Text`: batched UI shader
//!    - `PushScissor` / `PopScissor`: hardware `glScissor` clipping

#![cfg_attr(not(target_os = "android"), allow(dead_code, unused_imports))]

use core::ffi::{c_char, c_void};

use crate::atlas::TextureAtlas;
use crate::ffi_gl::*;
use crate::shaders;
use crate::state::{Rgba, Skin, ThemePalette, UiState};

#[derive(Copy, Clone, Debug, Default)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

impl Rect {
    pub const fn new(x: f32, y: f32, w: f32, h: f32) -> Self {
        Self { x, y, w, h }
    }
    pub fn right(self) -> f32 {
        self.x + self.w
    }
    pub fn bottom(self) -> f32 {
        self.y + self.h
    }
    pub fn contains(self, px: f32, py: f32) -> bool {
        px >= self.x && px <= self.x + self.w && py >= self.y && py <= self.y + self.h
    }
    pub fn inset(self, dx: f32, dy: f32) -> Self {
        Self {
            x: self.x + dx,
            y: self.y + dy,
            w: (self.w - dx * 2.0).max(0.0),
            h: (self.h - dy * 2.0).max(0.0),
        }
    }
    pub fn scale_centered(self, s: f32) -> Self {
        if (s - 1.0).abs() < 0.0005 {
            return self;
        }
        let nw = self.w * s;
        let nh = self.h * s;
        Self {
            x: self.x + (self.w - nw) * 0.5,
            y: self.y + (self.h - nh) * 0.5,
            w: nw,
            h: nh,
        }
    }
    pub fn scale_xy(self, sx: f32, sy: f32) -> Self {
        if (sx - 1.0).abs() < 0.0005 && (sy - 1.0).abs() < 0.0005 {
            return self;
        }
        let nw = self.w * sx;
        let nh = self.h * sy;
        Self {
            x: self.x + (self.w - nw) * 0.5,
            y: self.y + (self.h - nh) * 0.5,
            w: nw,
            h: nh,
        }
    }
}

#[derive(Copy, Clone, Debug)]
pub struct GlassSpec {
    pub rect: Rect,
    pub radius: f32,
    pub power: f32,       // 4.0 squircle, 2.0 capsule/roundrect
    pub blur_factor: f32, // 0.55..1.15
    pub tint_override: Rgba,
    pub press_boost: f32,
    pub flat_fill: Rgba,
    pub flat_border: Rgba,
    pub flat_border_w: f32,
}

#[derive(Copy, Clone, Debug)]
pub enum DrawOp {
    PushScissor(Rect),
    PopScissor,
    Glass(GlassSpec),
    SdfRect {
        rect: Rect,
        radius: f32,
        power: f32,
        fill: Rgba,
        border: Rgba,
        border_w: f32,
    },
    Gradient3 {
        rect: Rect,
        radius: f32,
        c0: Rgba,
        c1: Rgba,
        c2: Rgba,
        alpha: f32,
    },
    SplitGradient {
        rect: Rect,
        intro: Rect,
        radius: f32,
        start: Rgba,
        end: Rgba,
        background: Rgba,
    },
    VerticalScrim {
        rect: Rect,
        radius: f32,
        power: f32,
        top: Rgba,
        bottom: Rgba,
    },
    Icon {
        rect: Rect,
        icon_id: u8,
        tint: Rgba,
        radius: f32,
        power: f32,
        crop_cover: bool,
    },
    Thumb {
        rect: Rect,
        thumb_id: u64,
        uv: Option<[f32; 4]>,
        tint: Rgba,
        radius: f32,
        power: f32,
        crop_cover: bool,
    },
    Text {
        rect: Rect,
        u0: f32,
        v0: f32,
        u1: f32,
        v1: f32,
        color: Rgba,
    },
}

pub struct DrawList {
    pub ops: Vec<DrawOp>,
}

impl DrawList {
    pub fn new() -> Self {
        Self {
            ops: Vec::with_capacity(256),
        }
    }

    pub fn clear(&mut self) {
        self.ops.clear();
    }

    pub fn push_scissor(&mut self, rect: Rect) {
        self.ops.push(DrawOp::PushScissor(rect));
    }

    pub fn pop_scissor(&mut self) {
        self.ops.push(DrawOp::PopScissor);
    }

    pub fn glass(&mut self, spec: GlassSpec) {
        self.ops.push(DrawOp::Glass(spec));
    }

    pub fn rect_rounded(&mut self, rect: Rect, radius: f32, power: f32, fill: Rgba) {
        self.ops.push(DrawOp::SdfRect {
            rect,
            radius,
            power,
            fill,
            border: Rgba::TRANSPARENT,
            border_w: 0.0,
        });
    }

    pub fn rect_bordered(
        &mut self,
        rect: Rect,
        radius: f32,
        power: f32,
        fill: Rgba,
        border: Rgba,
        border_w: f32,
    ) {
        self.ops.push(DrawOp::SdfRect {
            rect,
            radius,
            power,
            fill,
            border,
            border_w,
        });
    }

    pub fn gradient3(&mut self, rect: Rect, radius: f32, c0: Rgba, c1: Rgba, c2: Rgba, alpha: f32) {
        self.ops.push(DrawOp::Gradient3 {
            rect,
            radius,
            c0,
            c1,
            c2,
            alpha,
        });
    }

    pub fn split_gradient(
        &mut self,
        rect: Rect,
        intro: Rect,
        radius: f32,
        start: Rgba,
        end: Rgba,
        background: Rgba,
    ) {
        self.ops.push(DrawOp::SplitGradient {
            rect,
            intro,
            radius,
            start,
            end,
            background,
        });
    }

    pub fn vertical_scrim(&mut self, rect: Rect, radius: f32, power: f32, top: Rgba, bottom: Rgba) {
        self.ops.push(DrawOp::VerticalScrim {
            rect,
            radius,
            power,
            top,
            bottom,
        });
    }

    pub fn icon(&mut self, rect: Rect, icon_id: u8, tint: Rgba) {
        self.ops.push(DrawOp::Icon {
            rect,
            icon_id,
            tint,
            radius: 0.0,
            power: 2.0,
            crop_cover: false,
        });
    }

    pub fn image_cover(&mut self, rect: Rect, icon_id: u8, radius: f32, power: f32) {
        self.ops.push(DrawOp::Icon {
            rect,
            icon_id,
            tint: Rgba::WHITE,
            radius,
            power,
            crop_cover: true,
        });
    }

    pub fn thumb(
        &mut self,
        rect: Rect,
        thumb_id: u64,
        tint: Rgba,
        radius: f32,
        power: f32,
        crop_cover: bool,
    ) {
        self.ops.push(DrawOp::Thumb {
            rect,
            thumb_id,
            uv: None,
            tint,
            radius,
            power,
            crop_cover,
        });
    }

    pub fn sprite_frame(&mut self, rect: Rect, thumb_id: u64, uv: [f32; 4], tint: Rgba) {
        self.ops.push(DrawOp::Thumb {
            rect,
            thumb_id,
            uv: Some(uv),
            tint,
            radius: 0.0,
            power: 2.0,
            crop_cover: false,
        });
    }

    /// Looks up text in `atlas` (queueing rasterization if absent) and emits a draw quad if cached.
    /// Returns `(measured_w, measured_h)` (or an estimate if pending on frame 0).
    #[allow(clippy::too_many_arguments)]
    pub fn text(
        &mut self,
        atlas: &mut TextureAtlas,
        text: &str,
        x: f32,
        y: f32,
        font_px: f32,
        bold: bool,
        max_width: f32,
        max_lines: i32,
        align: u8,
        color: Rgba,
    ) -> (f32, f32) {
        if text.is_empty() {
            return (0.0, 0.0);
        }
        let max_w_i = max_width.ceil().max(1.0) as i32;
        if let Some(entry) = atlas.lookup_or_request(text, font_px, bold, max_w_i, max_lines, align)
        {
            if entry.width > 0.0 && entry.height > 0.0 {
                let draw_x = match align {
                    1 => x + ((max_width - entry.width) * 0.5).max(0.0),
                    2 => x + (max_width - entry.width).max(0.0),
                    _ => x,
                };
                self.ops.push(DrawOp::Text {
                    rect: Rect::new(draw_x.round(), y.round(), entry.width, entry.height),
                    u0: entry.u0,
                    v0: entry.v0,
                    u1: entry.u1,
                    v1: entry.v1,
                    color,
                });
            }
            (entry.width, entry.height)
        } else {
            // Reasonable height estimate before first-frame synchronous glyph rasterization completes.
            (
                max_width.min(text.len() as f32 * font_px * 0.55),
                font_px * 1.35,
            )
        }
    }
}

#[repr(C)]
#[derive(Copy, Clone)]
pub(crate) struct UiVertex {
    pos: [f32; 2],
    uv: [f32; 2],
    color: [f32; 4],
    rect: [f32; 4],
    params: [f32; 4],
}

#[derive(Copy, Clone, Debug)]
pub(crate) struct UiBatch {
    pub start_vert: usize,
    pub vert_count: usize,
    pub tex: GLuint,
    pub uses_border: bool,
    pub border: Rgba,
    pub uses_grad: bool,
    pub g0: Rgba,
    pub g1: Rgba,
    pub g2: Rgba,
}

#[derive(Copy, Clone, Debug)]
pub(crate) enum RenderCmd {
    PushScissor(Rect),
    PopScissor,
    Glass(GlassSpec),
    UiBatch(UiBatch),
}

#[inline]
fn rgba_eq(a: Rgba, b: Rgba) -> bool {
    a.0.to_bits() == b.0.to_bits()
        && a.1.to_bits() == b.1.to_bits()
        && a.2.to_bits() == b.2.to_bits()
        && a.3.to_bits() == b.3.to_bits()
}

pub(crate) fn build_ui_render_cmds(
    ops: &[DrawOp],
    atlas: &TextureAtlas,
    verts: &mut Vec<UiVertex>,
    cmds: &mut Vec<RenderCmd>,
) {
    verts.clear();
    cmds.clear();
    let mut open_batch: Option<UiBatch> = None;

    let flush = |open: &mut Option<UiBatch>, out_cmds: &mut Vec<RenderCmd>| {
        if let Some(b) = open.take() {
            if b.vert_count > 0 {
                out_cmds.push(RenderCmd::UiBatch(b));
            }
        }
    };

    #[allow(clippy::too_many_arguments)]
    let push_quad = |open: &mut Option<UiBatch>,
                     out_verts: &mut Vec<UiVertex>,
                     out_cmds: &mut Vec<RenderCmd>,
                     rect: Rect,
                     uv: [f32; 4],
                     color: Rgba,
                     mode: f32,
                     radius: f32,
                     border_w: f32,
                     power: f32,
                     tex: GLuint,
                     uses_border: bool,
                     border: Rgba,
                     uses_grad: bool,
                     g0: Rgba,
                     g1: Rgba,
                     g2: Rgba| {
        if rect.w <= 0.0 || rect.h <= 0.0 {
            return;
        }
        let can_merge = if let Some(b) = open.as_ref() {
            let tex_ok = b.tex == 0 || tex == 0 || b.tex == tex;
            let border_ok = !uses_border || !b.uses_border || rgba_eq(b.border, border);
            let grad_ok = !uses_grad
                || !b.uses_grad
                || (rgba_eq(b.g0, g0) && rgba_eq(b.g1, g1) && rgba_eq(b.g2, g2));
            tex_ok && border_ok && grad_ok
        } else {
            false
        };

        if !can_merge {
            if let Some(b) = open.take() {
                if b.vert_count > 0 {
                    out_cmds.push(RenderCmd::UiBatch(b));
                }
            }
            *open = Some(UiBatch {
                start_vert: out_verts.len(),
                vert_count: 0,
                tex,
                uses_border,
                border,
                uses_grad,
                g0,
                g1,
                g2,
            });
        } else if let Some(b) = open.as_mut() {
            if b.tex == 0 && tex != 0 {
                b.tex = tex;
            }
            if !b.uses_border && uses_border {
                b.uses_border = true;
                b.border = border;
            }
            if !b.uses_grad && uses_grad {
                b.uses_grad = true;
                b.g0 = g0;
                b.g1 = g1;
                b.g2 = g2;
            }
        }

        let cx = rect.x + rect.w * 0.5;
        let cy = rect.y + rect.h * 0.5;
        let hw = rect.w * 0.5;
        let hh = rect.h * 0.5;
        let rvec = [cx, cy, hw, hh];
        let pvec = [mode, radius, border_w, power];
        let cvec = color.to_array();
        let x0 = rect.x;
        let y0 = rect.y;
        let x1 = rect.right();
        let y1 = rect.bottom();

        out_verts.extend_from_slice(&[
            UiVertex {
                pos: [x0, y0],
                uv: [uv[0], uv[1]],
                color: cvec,
                rect: rvec,
                params: pvec,
            },
            UiVertex {
                pos: [x1, y0],
                uv: [uv[2], uv[1]],
                color: cvec,
                rect: rvec,
                params: pvec,
            },
            UiVertex {
                pos: [x0, y1],
                uv: [uv[0], uv[3]],
                color: cvec,
                rect: rvec,
                params: pvec,
            },
            UiVertex {
                pos: [x1, y0],
                uv: [uv[2], uv[1]],
                color: cvec,
                rect: rvec,
                params: pvec,
            },
            UiVertex {
                pos: [x1, y1],
                uv: [uv[2], uv[3]],
                color: cvec,
                rect: rvec,
                params: pvec,
            },
            UiVertex {
                pos: [x0, y1],
                uv: [uv[0], uv[3]],
                color: cvec,
                rect: rvec,
                params: pvec,
            },
        ]);
        if let Some(b) = open.as_mut() {
            b.vert_count += 6;
        }
    };

    for op in ops {
        match *op {
            DrawOp::PushScissor(r) => {
                flush(&mut open_batch, cmds);
                cmds.push(RenderCmd::PushScissor(r));
            }
            DrawOp::PopScissor => {
                flush(&mut open_batch, cmds);
                cmds.push(RenderCmd::PopScissor);
            }
            DrawOp::Glass(spec) => {
                flush(&mut open_batch, cmds);
                cmds.push(RenderCmd::Glass(spec));
            }
            DrawOp::SdfRect {
                rect,
                radius,
                power,
                fill,
                border,
                border_w,
            } => {
                push_quad(
                    &mut open_batch,
                    verts,
                    cmds,
                    rect,
                    [0.0, 0.0, 1.0, 1.0],
                    fill,
                    0.0,
                    radius,
                    border_w,
                    power,
                    0,
                    border_w > 0.01,
                    border,
                    false,
                    Rgba::TRANSPARENT,
                    Rgba::TRANSPARENT,
                    Rgba::TRANSPARENT,
                );
            }
            DrawOp::Gradient3 {
                rect,
                radius,
                c0,
                c1,
                c2,
                alpha,
            } => {
                push_quad(
                    &mut open_batch,
                    verts,
                    cmds,
                    rect,
                    [0.0, 0.0, 1.0, 1.0],
                    Rgba(1.0, 1.0, 1.0, alpha),
                    3.0,
                    radius,
                    0.0,
                    2.0,
                    0,
                    false,
                    Rgba::TRANSPARENT,
                    true,
                    c0,
                    c1,
                    c2,
                );
            }
            DrawOp::SplitGradient {
                rect,
                intro,
                radius,
                start,
                end,
                background,
            } => {
                push_quad(
                    &mut open_batch,
                    verts,
                    cmds,
                    rect,
                    [0.0, 0.0, 1.0, 1.0],
                    Rgba::WHITE,
                    5.0,
                    radius,
                    0.0,
                    2.0,
                    0,
                    true,
                    Rgba(intro.x, intro.y, intro.w, intro.h),
                    true,
                    start,
                    end,
                    background,
                );
            }
            DrawOp::VerticalScrim {
                rect,
                radius,
                power,
                top,
                bottom,
            } => {
                push_quad(
                    &mut open_batch,
                    verts,
                    cmds,
                    rect,
                    [0.0, 0.0, 1.0, 1.0],
                    Rgba::WHITE,
                    4.0,
                    radius,
                    0.0,
                    power,
                    0,
                    false,
                    Rgba::TRANSPARENT,
                    true,
                    top,
                    bottom,
                    bottom,
                );
            }
            DrawOp::Icon {
                rect,
                icon_id,
                tint,
                radius,
                power,
                crop_cover,
            } => {
                let slot = atlas
                    .icons
                    .get(icon_id as usize)
                    .copied()
                    .unwrap_or_default();
                if slot.tex != 0 {
                    let uv = compute_uv(slot.width, slot.height, rect, crop_cover);
                    push_quad(
                        &mut open_batch,
                        verts,
                        cmds,
                        rect,
                        uv,
                        tint,
                        1.0,
                        radius,
                        0.0,
                        power,
                        slot.tex,
                        false,
                        Rgba::TRANSPARENT,
                        false,
                        Rgba::TRANSPARENT,
                        Rgba::TRANSPARENT,
                        Rgba::TRANSPARENT,
                    );
                }
            }
            DrawOp::Thumb {
                rect,
                thumb_id,
                uv,
                tint,
                radius,
                power,
                crop_cover,
            } => {
                if let Some(&slot) = atlas.thumbs.get(&thumb_id) {
                    if slot.tex != 0 {
                        let uv = uv.unwrap_or_else(|| {
                            compute_uv(slot.width, slot.height, rect, crop_cover)
                        });
                        push_quad(
                            &mut open_batch,
                            verts,
                            cmds,
                            rect,
                            uv,
                            tint,
                            1.0,
                            radius,
                            0.0,
                            power,
                            slot.tex,
                            false,
                            Rgba::TRANSPARENT,
                            false,
                            Rgba::TRANSPARENT,
                            Rgba::TRANSPARENT,
                            Rgba::TRANSPARENT,
                        );
                    }
                }
            }
            DrawOp::Text {
                rect,
                u0,
                v0,
                u1,
                v1,
                color,
            } => {
                if atlas.text_tex != 0 {
                    push_quad(
                        &mut open_batch,
                        verts,
                        cmds,
                        rect,
                        [u0, v0, u1, v1],
                        color,
                        2.0,
                        0.0,
                        0.0,
                        2.0,
                        atlas.text_tex,
                        false,
                        Rgba::TRANSPARENT,
                        false,
                        Rgba::TRANSPARENT,
                        Rgba::TRANSPARENT,
                        Rgba::TRANSPARENT,
                    );
                }
            }
        }
    }

    flush(&mut open_batch, cmds);
}

#[cfg(target_os = "android")]
struct BackdropProgram {
    prog: GLuint,
    u_mode: GLint,
    u_base: GLint,
    u_secondary: GLint,
    u_orb_centers: GLint,
    u_orb_colors: GLint,
}

#[cfg(target_os = "android")]
struct WallpaperProgram {
    prog: GLuint,
    u_video: GLint,
    u_transform: GLint,
    u_crop: GLint,
}

#[cfg(any(target_os = "android", test))]
fn cover_crop(video_aspect: f32, screen_aspect: f32) -> (f32, f32) {
    let ratio = screen_aspect / video_aspect;
    (ratio.min(1.0), ratio.recip().min(1.0))
}

#[test]
fn wallpaper_covers_the_viewport_without_stretching() {
    for (video, screen) in [
        (16.0 / 9.0, 16.0 / 9.0),
        (9.0 / 16.0, 2.2),
        (2.4, 1.5),
        (1.0, 0.6),
    ] {
        let (u, v) = cover_crop(video, screen);
        assert!(u > 0.0 && v > 0.0 && u.max(v) == 1.0);
        assert!((video * u / v - screen).abs() < 1e-5);
    }
}

#[cfg(target_os = "android")]
struct BlitProgram {
    prog: GLuint,
    u_tex: GLint,
}

#[cfg(target_os = "android")]
struct GlassProgram {
    prog: GLuint,
    u_backdrop: GLint,
    u_viewport: GLint,
    u_rect: GLint,
    u_pad: GLint,
    u_radius: GLint,
    u_power: GLint,
    u_blur_factor: GLint,
    u_density: GLint,
    u_is_clear: GLint,
    u_is_dark: GLint,
    u_blur_scale: GLint,
    u_highlight_scale: GLint,
    u_reduce_transparency: GLint,
    u_tint_amount: GLint,
    u_tint_override: GLint,
    u_pointer: GLint,
    u_press_boost: GLint,
    u_skin_mode: GLint,
    u_flat_fill: GLint,
    u_flat_border: GLint,
    u_flat_border_w: GLint,
}

#[cfg(target_os = "android")]
struct UiProgram {
    prog: GLuint,
    u_viewport: GLint,
    u_tex: GLint,
    u_border_color: GLint,
    u_grad_c0: GLint,
    u_grad_c1: GLint,
    u_grad_c2: GLint,
}

pub struct GlRenderer {
    pub width: i32,
    pub height: i32,
    pub density: f32,
    #[cfg(target_os = "android")]
    display: EGLDisplay,
    #[cfg(target_os = "android")]
    config: EGLConfig,
    #[cfg(target_os = "android")]
    context: EGLContext,
    #[cfg(target_os = "android")]
    surface: EGLSurface,
    #[cfg(target_os = "android")]
    window: *mut c_void,
    #[cfg(target_os = "android")]
    backdrop_fbo: GLuint,
    #[cfg(target_os = "android")]
    backdrop_tex: GLuint,
    #[cfg(target_os = "android")]
    backdrop_w: i32,
    #[cfg(target_os = "android")]
    backdrop_h: i32,
    #[cfg(target_os = "android")]
    empty_vao: GLuint,
    #[cfg(target_os = "android")]
    ui_vao: GLuint,
    #[cfg(target_os = "android")]
    ui_vbo: GLuint,
    #[cfg(target_os = "android")]
    ui_vbo_cap_verts: usize,
    #[cfg(target_os = "android")]
    ui_verts: Vec<UiVertex>,
    #[cfg(target_os = "android")]
    render_cmds: Vec<RenderCmd>,
    #[cfg(target_os = "android")]
    backdrop_prog: Option<BackdropProgram>,
    #[cfg(target_os = "android")]
    wallpaper_prog: Option<WallpaperProgram>,
    // Borrowed GL name. The Android render thread owns and releases the texture.
    #[cfg(target_os = "android")]
    wallpaper: Option<(GLuint, f32, [f32; 16])>,
    #[cfg(target_os = "android")]
    blit_prog: Option<BlitProgram>,
    #[cfg(target_os = "android")]
    glass_prog: Option<GlassProgram>,
    #[cfg(target_os = "android")]
    ui_prog: Option<UiProgram>,
}

impl GlRenderer {
    pub fn new(density: f32) -> Self {
        Self {
            width: 0,
            height: 0,
            density: density.max(0.75),
            #[cfg(target_os = "android")]
            display: EGL_NO_DISPLAY,
            #[cfg(target_os = "android")]
            config: core::ptr::null_mut(),
            #[cfg(target_os = "android")]
            context: EGL_NO_CONTEXT,
            #[cfg(target_os = "android")]
            surface: EGL_NO_SURFACE,
            #[cfg(target_os = "android")]
            window: core::ptr::null_mut(),
            #[cfg(target_os = "android")]
            backdrop_fbo: 0,
            #[cfg(target_os = "android")]
            backdrop_tex: 0,
            #[cfg(target_os = "android")]
            backdrop_w: 0,
            #[cfg(target_os = "android")]
            backdrop_h: 0,
            #[cfg(target_os = "android")]
            empty_vao: 0,
            #[cfg(target_os = "android")]
            ui_vao: 0,
            #[cfg(target_os = "android")]
            ui_vbo: 0,
            #[cfg(target_os = "android")]
            ui_vbo_cap_verts: 0,
            #[cfg(target_os = "android")]
            ui_verts: Vec::with_capacity(1024),
            #[cfg(target_os = "android")]
            render_cmds: Vec::with_capacity(128),
            #[cfg(target_os = "android")]
            backdrop_prog: None,
            #[cfg(target_os = "android")]
            wallpaper_prog: None,
            #[cfg(target_os = "android")]
            wallpaper: None,
            #[cfg(target_os = "android")]
            blit_prog: None,
            #[cfg(target_os = "android")]
            glass_prog: None,
            #[cfg(target_os = "android")]
            ui_prog: None,
        }
    }

    pub fn is_ready(&self) -> bool {
        #[cfg(target_os = "android")]
        {
            self.surface != EGL_NO_SURFACE
                && self.context != EGL_NO_CONTEXT
                && self.width > 0
                && self.height > 0
        }
        #[cfg(not(target_os = "android"))]
        {
            self.width > 0 && self.height > 0
        }
    }

    #[cfg(target_os = "android")]
    pub unsafe fn set_window(&mut self, window: *mut c_void, atlas: &mut TextureAtlas) -> bool {
        self.wallpaper = None;
        self.destroy_surface_only();
        if !self.window.is_null() {
            ANativeWindow_release(self.window);
            self.window = core::ptr::null_mut();
        }
        if window.is_null() {
            return true;
        }
        if !self.attach_window(window, atlas) {
            self.destroy_surface_only();
            ANativeWindow_release(window);
            return false;
        }
        self.window = window;
        true
    }

    #[cfg(target_os = "android")]
    unsafe fn attach_window(&mut self, window: *mut c_void, atlas: &mut TextureAtlas) -> bool {
        if self.display == EGL_NO_DISPLAY {
            // Commit the EGL handles together. A failed attach must be retryable.
            let display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
            if display == EGL_NO_DISPLAY {
                log_msg(ANDROID_LOG_ERROR, "eglGetDisplay failed");
                return false;
            }
            let mut maj = 0;
            let mut min = 0;
            if eglInitialize(display, &mut maj, &mut min) == EGL_FALSE {
                log_msg(ANDROID_LOG_ERROR, "eglInitialize failed");
                return false;
            }
            let attribs: [EGLint; 15] = [
                EGL_SURFACE_TYPE,
                EGL_WINDOW_BIT,
                EGL_RENDERABLE_TYPE,
                EGL_OPENGL_ES3_BIT,
                EGL_RED_SIZE,
                8,
                EGL_GREEN_SIZE,
                8,
                EGL_BLUE_SIZE,
                8,
                EGL_ALPHA_SIZE,
                8,
                EGL_DEPTH_SIZE,
                0,
                EGL_NONE,
            ];
            let mut num = 0;
            let mut config = core::ptr::null_mut();
            if eglChooseConfig(display, attribs.as_ptr(), &mut config, 1, &mut num) == EGL_FALSE
                || num < 1
                || config.is_null()
            {
                eglTerminate(display);
                log_msg(ANDROID_LOG_ERROR, "eglChooseConfig ES3 failed");
                return false;
            }
            let ctx_attribs: [EGLint; 3] = [EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE];
            let context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx_attribs.as_ptr());
            if context == EGL_NO_CONTEXT {
                eglTerminate(display);
                log_msg(ANDROID_LOG_ERROR, "eglCreateContext ES3 failed");
                return false;
            }
            self.display = display;
            self.config = config;
            self.context = context;
        }

        self.surface = eglCreateWindowSurface(self.display, self.config, window, core::ptr::null());
        if self.surface == EGL_NO_SURFACE {
            log_msg(ANDROID_LOG_ERROR, "eglCreateWindowSurface failed");
            return false;
        }
        if eglMakeCurrent(self.display, self.surface, self.surface, self.context) == EGL_FALSE {
            log_msg(ANDROID_LOG_ERROR, "eglMakeCurrent failed");
            return false;
        }
        eglSwapInterval(self.display, 1);

        let mut w = 0;
        let mut h = 0;
        if eglQuerySurface(self.display, self.surface, EGL_WIDTH, &mut w) == EGL_FALSE
            || eglQuerySurface(self.display, self.surface, EGL_HEIGHT, &mut h) == EGL_FALSE
        {
            log_msg(ANDROID_LOG_ERROR, "eglQuerySurface failed");
            return false;
        }

        if self.backdrop_prog.is_none() && !self.init_gl_objects() {
            // Roll back while the new surface's context is still current.
            self.destroy_gl_objects();
            log_msg(ANDROID_LOG_ERROR, "init_gl_objects failed");
            return false;
        }
        self.width = w;
        self.height = h;
        atlas.init_gl();
        self.ensure_backdrop_fbo(w, h);
        log_msg(
            ANDROID_LOG_INFO,
            "Rust OpenGL ES 3.0 Liquid Glass UI surface ready",
        );
        true
    }

    #[cfg(not(target_os = "android"))]
    pub unsafe fn set_window(&mut self, _window: *mut c_void, _atlas: &mut TextureAtlas) -> bool {
        true
    }

    #[cfg(target_os = "android")]
    unsafe fn init_gl_objects(&mut self) -> bool {
        let Some(bp) = compile_program(shaders::FULLSCREEN_VS, shaders::BACKDROP_FS) else {
            return false;
        };

        self.backdrop_prog = Some(BackdropProgram {
            prog: bp,
            u_mode: loc(bp, b"uMode\0"),
            u_base: loc(bp, b"uBaseColor\0"),
            u_secondary: loc(bp, b"uSecondaryColor\0"),
            u_orb_centers: loc(bp, b"uOrbCenters\0"),
            u_orb_colors: loc(bp, b"uOrbColors\0"),
        });

        let Some(blp) = compile_program(shaders::FULLSCREEN_VS, shaders::BLIT_FS) else {
            return false;
        };
        self.blit_prog = Some(BlitProgram {
            prog: blp,
            u_tex: loc(blp, b"uTex\0"),
        });

        let Some(gp) = compile_program(shaders::GLASS_VS, shaders::GLASS_FS) else {
            return false;
        };
        self.glass_prog = Some(GlassProgram {
            prog: gp,
            u_backdrop: loc(gp, b"uBackdrop\0"),
            u_viewport: loc(gp, b"uViewport\0"),
            u_rect: loc(gp, b"uRect\0"),
            u_pad: loc(gp, b"uPad\0"),
            u_radius: loc(gp, b"uRadius\0"),
            u_power: loc(gp, b"uPower\0"),
            u_blur_factor: loc(gp, b"uBlurFactor\0"),
            u_density: loc(gp, b"uDensity\0"),
            u_is_clear: loc(gp, b"uIsClear\0"),
            u_is_dark: loc(gp, b"uIsDark\0"),
            u_blur_scale: loc(gp, b"uBlurScale\0"),
            u_highlight_scale: loc(gp, b"uHighlightScale\0"),
            u_reduce_transparency: loc(gp, b"uReduceTransparency\0"),
            u_tint_amount: loc(gp, b"uTintAmount\0"),
            u_tint_override: loc(gp, b"uTintOverride\0"),
            u_pointer: loc(gp, b"uPointer\0"),
            u_press_boost: loc(gp, b"uPressBoost\0"),
            u_skin_mode: loc(gp, b"uSkinMode\0"),
            u_flat_fill: loc(gp, b"uFlatFill\0"),
            u_flat_border: loc(gp, b"uFlatBorder\0"),
            u_flat_border_w: loc(gp, b"uFlatBorderWidth\0"),
        });

        let Some(up) = compile_program(shaders::UI_VS, shaders::UI_FS) else {
            return false;
        };
        self.ui_prog = Some(UiProgram {
            prog: up,
            u_viewport: loc(up, b"uViewport\0"),
            u_tex: loc(up, b"uTex\0"),
            u_border_color: loc(up, b"uBorderColor\0"),
            u_grad_c0: loc(up, b"uGradC0\0"),
            u_grad_c1: loc(up, b"uGradC1\0"),
            u_grad_c2: loc(up, b"uGradC2\0"),
        });

        glGenVertexArrays(1, &mut self.empty_vao);
        glGenVertexArrays(1, &mut self.ui_vao);
        glGenBuffers(1, &mut self.ui_vbo);
        if self.empty_vao == 0 || self.ui_vao == 0 || self.ui_vbo == 0 {
            return false;
        }
        glBindVertexArray(self.ui_vao);
        glBindBuffer(GL_ARRAY_BUFFER, self.ui_vbo);
        let stride = core::mem::size_of::<UiVertex>() as GLsizei;
        let initial_verts: usize = 512 * 6;
        glBufferData(
            GL_ARRAY_BUFFER,
            (stride as isize) * (initial_verts as isize),
            core::ptr::null(),
            GL_STREAM_DRAW,
        );
        self.ui_vbo_cap_verts = initial_verts;
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, stride, 0 as *const c_void);
        glEnableVertexAttribArray(1);
        glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, stride, 8 as *const c_void);
        glEnableVertexAttribArray(2);
        glVertexAttribPointer(2, 4, GL_FLOAT, GL_FALSE, stride, 16 as *const c_void);
        glEnableVertexAttribArray(3);
        glVertexAttribPointer(3, 4, GL_FLOAT, GL_FALSE, stride, 32 as *const c_void);
        glEnableVertexAttribArray(4);
        glVertexAttribPointer(4, 4, GL_FLOAT, GL_FALSE, stride, 48 as *const c_void);
        glBindVertexArray(0);
        true
    }

    #[cfg(target_os = "android")]
    pub unsafe fn set_wallpaper(
        &mut self,
        texture: GLuint,
        aspect: f32,
        transform: *const f32,
    ) -> bool {
        if texture == 0 {
            self.wallpaper = None;
            return true;
        }
        if !self.is_ready() || !aspect.is_finite() || aspect <= 0.0 || transform.is_null() {
            return false;
        }
        // Keep external-texture support optional for devices without the ESSL3 extension.
        if self.wallpaper_prog.is_none() {
            let Some(prog) = compile_program(shaders::FULLSCREEN_VS, shaders::WALLPAPER_FS) else {
                return false;
            };
            self.wallpaper_prog = Some(WallpaperProgram {
                prog,
                u_video: loc(prog, b"uVideo\0"),
                u_transform: loc(prog, b"uTransform\0"),
                u_crop: loc(prog, b"uCrop\0"),
            });
        }
        self.wallpaper = Some((texture, aspect, *(transform as *const [f32; 16])));
        true
    }

    #[cfg(target_os = "android")]
    unsafe fn ensure_backdrop_fbo(&mut self, w: i32, h: i32) {
        if w <= 0 || h <= 0 {
            return;
        }
        // Half-res backdrop texture looks silky smooth for Liquid Glass scatter while saving 75% fillrate!
        let bw = (w / 2).max(256);
        let bh = (h / 2).max(256);
        if self.backdrop_fbo != 0 && self.backdrop_w == bw && self.backdrop_h == bh {
            return;
        }
        if self.backdrop_fbo != 0 {
            glDeleteFramebuffers(1, &self.backdrop_fbo);
            self.backdrop_fbo = 0;
        }
        if self.backdrop_tex != 0 {
            glDeleteTextures(1, &self.backdrop_tex);
            self.backdrop_tex = 0;
        }
        glGenTextures(1, &mut self.backdrop_tex);
        glBindTexture(GL_TEXTURE_2D, self.backdrop_tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(
            GL_TEXTURE_2D,
            0,
            GL_RGBA8,
            bw,
            bh,
            0,
            GL_RGBA,
            GL_UNSIGNED_BYTE,
            core::ptr::null(),
        );
        glGenFramebuffers(1, &mut self.backdrop_fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, self.backdrop_fbo);
        glFramebufferTexture2D(
            GL_FRAMEBUFFER,
            GL_COLOR_ATTACHMENT0,
            GL_TEXTURE_2D,
            self.backdrop_tex,
            0,
        );
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        self.backdrop_w = bw;
        self.backdrop_h = bh;
    }

    #[cfg(target_os = "android")]
    pub unsafe fn resize(&mut self, w: i32, h: i32, density: f32) {
        self.width = w;
        self.height = h;
        if density > 0.5 {
            self.density = density;
        }
        if self.surface != EGL_NO_SURFACE && self.context != EGL_NO_CONTEXT {
            eglMakeCurrent(self.display, self.surface, self.surface, self.context);
            self.ensure_backdrop_fbo(w, h);
        }
    }

    #[cfg(not(target_os = "android"))]
    pub unsafe fn resize(&mut self, w: i32, h: i32, density: f32) {
        self.width = w;
        self.height = h;
        if density > 0.5 {
            self.density = density;
        }
    }

    #[cfg(target_os = "android")]
    unsafe fn destroy_gl_objects(&mut self) {
        if self.empty_vao != 0 {
            glDeleteVertexArrays(1, &self.empty_vao);
        }
        if self.ui_vao != 0 {
            glDeleteVertexArrays(1, &self.ui_vao);
        }
        if self.ui_vbo != 0 {
            glDeleteBuffers(1, &self.ui_vbo);
        }
        if let Some(p) = self.backdrop_prog.take() {
            glDeleteProgram(p.prog);
        }
        if let Some(p) = self.wallpaper_prog.take() {
            glDeleteProgram(p.prog);
        }
        if let Some(p) = self.blit_prog.take() {
            glDeleteProgram(p.prog);
        }
        if let Some(p) = self.glass_prog.take() {
            glDeleteProgram(p.prog);
        }
        if let Some(p) = self.ui_prog.take() {
            glDeleteProgram(p.prog);
        }
        self.empty_vao = 0;
        self.ui_vao = 0;
        self.ui_vbo = 0;
        self.ui_vbo_cap_verts = 0;
    }

    #[cfg(target_os = "android")]
    unsafe fn destroy_surface_only(&mut self) {
        self.width = 0;
        self.height = 0;
        if self.display != EGL_NO_DISPLAY {
            eglMakeCurrent(self.display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if self.surface != EGL_NO_SURFACE {
                eglDestroySurface(self.display, self.surface);
                self.surface = EGL_NO_SURFACE;
            }
        }
    }

    #[cfg(target_os = "android")]
    pub unsafe fn destroy(&mut self, atlas: &mut TextureAtlas) {
        if self.display != EGL_NO_DISPLAY && self.context != EGL_NO_CONTEXT {
            if self.surface != EGL_NO_SURFACE {
                eglMakeCurrent(self.display, self.surface, self.surface, self.context);
                atlas.destroy_gl();
                if self.backdrop_fbo != 0 {
                    glDeleteFramebuffers(1, &self.backdrop_fbo);
                }
                if self.backdrop_tex != 0 {
                    glDeleteTextures(1, &self.backdrop_tex);
                }
                self.destroy_gl_objects();
            }
            self.destroy_surface_only();
            eglDestroyContext(self.display, self.context);
            self.context = EGL_NO_CONTEXT;
            eglTerminate(self.display);
            self.display = EGL_NO_DISPLAY;
        }
        if !self.window.is_null() {
            ANativeWindow_release(self.window);
            self.window = core::ptr::null_mut();
        }
    }

    #[cfg(not(target_os = "android"))]
    pub unsafe fn destroy(&mut self, _atlas: &mut TextureAtlas) {}

    #[cfg(target_os = "android")]
    pub unsafe fn render_frame(
        &mut self,
        state: &UiState,
        atlas: &TextureAtlas,
        list: &DrawList,
        flow_time_nanos: u64,
        pointer_glow: (f32, f32, f32),
    ) {
        if !self.is_ready() {
            return;
        }
        if eglMakeCurrent(self.display, self.surface, self.surface, self.context) == EGL_FALSE {
            return;
        }
        self.ensure_backdrop_fbo(self.width, self.height);

        let palette = ThemePalette::for_skin(state.skin, state.dark);
        let vw = self.width as f32;
        let vh = self.height as f32;

        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        glDisable(GL_SCISSOR_TEST);

        // Pass 1: both the screen blit and refractive panels sample this same backdrop.
        glBindFramebuffer(GL_FRAMEBUFFER, self.backdrop_fbo);
        glViewport(0, 0, self.backdrop_w, self.backdrop_h);
        glDisable(GL_BLEND);
        if let (Some(wp), Some((texture, aspect, matrix))) = (&self.wallpaper_prog, &self.wallpaper)
        {
            let (sx, sy) = cover_crop(*aspect, vw / vh);
            glUseProgram(wp.prog);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, *texture);
            glUniform1i(wp.u_video, 0);
            glUniform2f(wp.u_crop, sx, sy);
            glUniformMatrix4fv(wp.u_transform, 1, GL_FALSE, matrix.as_ptr());
            glBindVertexArray(self.empty_vao);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        } else if let Some(bp) = &self.backdrop_prog {
            glUseProgram(bp.prog);

            let mode = match state.skin {
                Skin::Liquid => 0,
                Skin::Tml => 1,
                Skin::Default => 2,
            };
            glUniform1i(bp.u_mode, mode);

            let base = if state.skin == Skin::Liquid {
                if state.dark {
                    Rgba::from_rgb_hex(0x101728, 1.0)
                } else {
                    Rgba::from_rgb_hex(0xedf0fa, 1.0)
                }
            } else {
                palette.bg
            };
            let secondary = if state.dark {
                Rgba::from_rgb_hex(0x1d2b53, 1.0)
            } else {
                Rgba::from_rgb_hex(0xcfe0f7, 1.0)
            };
            glUniform4f(bp.u_base, base.0, base.1, base.2, base.3);
            glUniform4f(
                bp.u_secondary,
                secondary.0,
                secondary.1,
                secondary.2,
                secondary.3,
            );

            // Exact harmonic orbits from FlowingGlassBackdrop.kt (28s period).
            const PERIOD: f64 = 28_000_000_000.0;
            let a = core::f64::consts::TAU * ((flow_time_nanos as f64) % PERIOD) / PERIOD;
            let mut centers = [0.0f32; 8];
            for i in 0..4 {
                let p = (i as f64) * core::f64::consts::FRAC_PI_2;
                centers[i * 2] = (0.5 + 0.37 * (a + p).cos() + 0.09 * (2.0 * a - p).sin()) as f32;
                centers[i * 2 + 1] =
                    (0.5 + 0.39 * (a + p).sin() + 0.07 * (2.0 * a + p).cos()) as f32;
            }
            glUniform2fv(bp.u_orb_centers, 4, centers.as_ptr());

            let defaults: [u32; 4] = if state.dark {
                [0xb0368099, 0xa982468f, 0x91695792, 0x868c6659]
            } else {
                [0xb182d8e6, 0xb1e5abdb, 0xaeb4a9ed, 0xb3ffd39f]
            };
            let fade_mul = 1.0 - (state.flow_fade.clamp(0, 100) as f32) / 100.0;
            let mut orb_cols = [0.0f32; 16];
            for i in 0..4 {
                let def = Rgba::from_argb_hex(defaults[i]);
                let col = if state.flow_colors[i] != 0 {
                    Rgba::from_rgb_hex(state.flow_colors[i], def.3 * fade_mul)
                } else {
                    def.with_alpha(def.3 * fade_mul)
                };
                orb_cols[i * 4] = col.0;
                orb_cols[i * 4 + 1] = col.1;
                orb_cols[i * 4 + 2] = col.2;
                orb_cols[i * 4 + 3] = col.3;
            }
            glUniform4fv(bp.u_orb_colors, 4, orb_cols.as_ptr());

            glBindVertexArray(self.empty_vao);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }

        // Pass 2: Blit backdrop FBO to screen 0.
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, self.width, self.height);
        glDisable(GL_BLEND);
        if let Some(blp) = &self.blit_prog {
            glUseProgram(blp.prog);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, self.backdrop_tex);
            glUniform1i(blp.u_tex, 0);
            glBindVertexArray(self.empty_vao);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }

        // Pass 3: Render ordered DrawList (Glass panels + UI primitives + Text).
        glEnable(GL_BLEND);
        glBlendFuncSeparate(
            GL_SRC_ALPHA,
            GL_ONE_MINUS_SRC_ALPHA,
            GL_ONE,
            GL_ONE_MINUS_SRC_ALPHA,
        );

        let transparency = state.liquid_transparency.clamp(0, 100) as f32;
        let reduce_transparency = ((48.0 - transparency) / 48.0).clamp(0.0, 1.0);
        let tint_amount = (100.0 - transparency).clamp(0.0, 100.0);
        let blur_scale = (state.liquid_blur.clamp(0, 32) as f32 / 18.0).max(0.0);
        let highlight_scale = (state.liquid_highlight.clamp(0, 100) as f32 / 65.0).max(0.0);
        let (ptr_x, ptr_y, ptr_strength) = if state.motion {
            pointer_glow
        } else {
            (-9999.0, -9999.0, 0.0)
        };
        let skin_mode = if state.skin == Skin::Liquid { 0 } else { 1 };

        build_ui_render_cmds(&list.ops, atlas, &mut self.ui_verts, &mut self.render_cmds);

        // Orphan and upload the entire frame's batched UI vertices in a single VBO transfer.
        if !self.ui_verts.is_empty() {
            let needed = self.ui_verts.len();
            if needed > self.ui_vbo_cap_verts {
                self.ui_vbo_cap_verts = needed.next_power_of_two().max(512 * 6);
            }
            let cap_bytes =
                (self.ui_vbo_cap_verts * core::mem::size_of::<UiVertex>()) as GLsizeiptr;
            let used_bytes = (needed * core::mem::size_of::<UiVertex>()) as GLsizeiptr;
            glBindBuffer(GL_ARRAY_BUFFER, self.ui_vbo);
            glBufferData(
                GL_ARRAY_BUFFER,
                cap_bytes,
                core::ptr::null(),
                GL_STREAM_DRAW,
            );
            glBufferSubData(
                GL_ARRAY_BUFFER,
                0,
                used_bytes,
                self.ui_verts.as_ptr() as *const c_void,
            );
        }

        let mut scissor_stack: Vec<Rect> = Vec::with_capacity(8);
        let mut active_prog: u8 = 0; // 1 = glass, 2 = ui
        let mut bound_ui_tex: GLuint = 0;

        for cmd in &self.render_cmds {
            match *cmd {
                RenderCmd::PushScissor(r) => {
                    let clipped = if let Some(prev) = scissor_stack.last().copied() {
                        let x0 = prev.x.max(r.x);
                        let y0 = prev.y.max(r.y);
                        let x1 = prev.right().min(r.right());
                        let y1 = prev.bottom().min(r.bottom());
                        Rect::new(x0, y0, (x1 - x0).max(0.0), (y1 - y0).max(0.0))
                    } else {
                        r
                    };
                    scissor_stack.push(clipped);
                    apply_scissor(clipped, self.height);
                }
                RenderCmd::PopScissor => {
                    scissor_stack.pop();
                    if let Some(&top) = scissor_stack.last() {
                        apply_scissor(top, self.height);
                    } else {
                        glDisable(GL_SCISSOR_TEST);
                    }
                }
                RenderCmd::Glass(spec) => {
                    if let Some(gp) = &self.glass_prog {
                        if active_prog != 1 {
                            glUseProgram(gp.prog);
                            glActiveTexture(GL_TEXTURE0);
                            glBindTexture(GL_TEXTURE_2D, self.backdrop_tex);
                            glUniform1i(gp.u_backdrop, 0);
                            glUniform2f(gp.u_viewport, vw, vh);
                            glUniform1f(gp.u_pad, 2.0 * self.density);
                            glUniform1f(gp.u_density, self.density);
                            glUniform1f(gp.u_is_clear, if state.liquid_clear { 1.0 } else { 0.0 });
                            glUniform1f(gp.u_is_dark, if state.dark { 1.0 } else { 0.0 });
                            glUniform1f(gp.u_blur_scale, blur_scale);
                            glUniform1f(gp.u_highlight_scale, highlight_scale);
                            glUniform1f(gp.u_reduce_transparency, reduce_transparency);
                            glUniform1f(gp.u_tint_amount, tint_amount);
                            glUniform3f(gp.u_pointer, ptr_x, ptr_y, ptr_strength);
                            glUniform1i(gp.u_skin_mode, skin_mode);
                            glBindVertexArray(self.empty_vao);
                            active_prog = 1;
                            bound_ui_tex = 0;
                        }
                        glUniform4f(
                            gp.u_rect,
                            spec.rect.x,
                            spec.rect.y,
                            spec.rect.right(),
                            spec.rect.bottom(),
                        );
                        glUniform1f(gp.u_radius, spec.radius);
                        glUniform1f(gp.u_power, spec.power);
                        glUniform1f(gp.u_blur_factor, spec.blur_factor);
                        glUniform4f(
                            gp.u_tint_override,
                            spec.tint_override.0,
                            spec.tint_override.1,
                            spec.tint_override.2,
                            spec.tint_override.3,
                        );
                        glUniform1f(gp.u_press_boost, spec.press_boost);
                        glUniform4f(
                            gp.u_flat_fill,
                            spec.flat_fill.0,
                            spec.flat_fill.1,
                            spec.flat_fill.2,
                            spec.flat_fill.3,
                        );
                        glUniform4f(
                            gp.u_flat_border,
                            spec.flat_border.0,
                            spec.flat_border.1,
                            spec.flat_border.2,
                            spec.flat_border.3,
                        );
                        glUniform1f(gp.u_flat_border_w, spec.flat_border_w);
                        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
                    }
                }
                RenderCmd::UiBatch(batch) => {
                    if let Some(up) = &self.ui_prog {
                        if active_prog != 2 {
                            glUseProgram(up.prog);
                            glUniform2f(up.u_viewport, vw, vh);
                            glBindVertexArray(self.ui_vao);
                            active_prog = 2;
                            bound_ui_tex = 0;
                        }
                        if batch.uses_border {
                            glUniform4f(
                                up.u_border_color,
                                batch.border.0,
                                batch.border.1,
                                batch.border.2,
                                batch.border.3,
                            );
                        }
                        if batch.uses_grad {
                            glUniform4f(
                                up.u_grad_c0,
                                batch.g0.0,
                                batch.g0.1,
                                batch.g0.2,
                                batch.g0.3,
                            );
                            glUniform4f(
                                up.u_grad_c1,
                                batch.g1.0,
                                batch.g1.1,
                                batch.g1.2,
                                batch.g1.3,
                            );
                            glUniform4f(
                                up.u_grad_c2,
                                batch.g2.0,
                                batch.g2.1,
                                batch.g2.2,
                                batch.g2.3,
                            );
                        }
                        if batch.tex != 0 && batch.tex != bound_ui_tex {
                            glActiveTexture(GL_TEXTURE0);
                            glBindTexture(GL_TEXTURE_2D, batch.tex);
                            glUniform1i(up.u_tex, 0);
                            bound_ui_tex = batch.tex;
                        }
                        glDrawArrays(
                            GL_TRIANGLES,
                            batch.start_vert as GLint,
                            batch.vert_count as GLsizei,
                        );
                    }
                }
            }
        }

        glDisable(GL_SCISSOR_TEST);
        eglSwapBuffers(self.display, self.surface);
    }

    #[cfg(not(target_os = "android"))]
    pub unsafe fn render_frame(
        &mut self,
        _state: &UiState,
        _atlas: &TextureAtlas,
        _list: &DrawList,
        _flow_time_nanos: u64,
        _pointer_glow: (f32, f32, f32),
    ) {
    }
}

fn compute_uv(tex_w: i32, tex_h: i32, rect: Rect, crop_cover: bool) -> [f32; 4] {
    if crop_cover && tex_w > 0 && tex_h > 0 && rect.w > 1.0 && rect.h > 1.0 {
        let tex_ar = tex_w as f32 / tex_h as f32;
        let box_ar = rect.w / rect.h;
        if tex_ar > box_ar {
            let span = box_ar / tex_ar;
            let pad = (1.0 - span) * 0.5;
            [pad, 0.0, 1.0 - pad, 1.0]
        } else {
            let span = tex_ar / box_ar;
            let pad = (1.0 - span) * 0.5;
            [0.0, pad, 1.0, 1.0 - pad]
        }
    } else {
        [0.0, 0.0, 1.0, 1.0]
    }
}

#[cfg(target_os = "android")]
unsafe fn apply_scissor(r: Rect, fb_height: i32) {
    glEnable(GL_SCISSOR_TEST);
    let sx = r.x.floor().max(0.0) as GLint;
    let sy_top = r.y.floor().max(0.0) as GLint;
    let sw = r.w.ceil().max(0.0) as GLsizei;
    let sh = r.h.ceil().max(0.0) as GLsizei;
    let sy_gl = (fb_height - (sy_top + sh)).max(0);
    glScissor(sx, sy_gl, sw, sh);
}

#[cfg(target_os = "android")]
unsafe fn loc(prog: GLuint, name: &[u8]) -> GLint {
    glGetUniformLocation(prog, name.as_ptr() as *const c_char)
}

#[cfg(target_os = "android")]
unsafe fn compile_shader(ty: GLenum, src: &str) -> Option<GLuint> {
    let sh = glCreateShader(ty);
    if sh == 0 {
        return None;
    }
    let ptr = src.as_ptr() as *const GLchar;
    let len = src.len() as GLint;
    glShaderSource(sh, 1, &ptr, &len);
    glCompileShader(sh);
    let mut ok = 0;
    glGetShaderiv(sh, GL_COMPILE_STATUS, &mut ok);
    if ok == 0 {
        let mut buf = [0u8; 512];
        let mut out_len = 0;
        glGetShaderInfoLog(sh, 511, &mut out_len, buf.as_mut_ptr() as *mut GLchar);
        let msg = core::str::from_utf8(&buf[..out_len.max(0) as usize]).unwrap_or("shader err");
        log_msg(ANDROID_LOG_ERROR, msg);
        glDeleteShader(sh);
        return None;
    }
    Some(sh)
}

#[cfg(target_os = "android")]
unsafe fn compile_program(vs_src: &str, fs_src: &str) -> Option<GLuint> {
    let vs = compile_shader(GL_VERTEX_SHADER, vs_src)?;
    let Some(fs) = compile_shader(GL_FRAGMENT_SHADER, fs_src) else {
        glDeleteShader(vs);
        return None;
    };
    let prog = glCreateProgram();
    if prog == 0 {
        glDeleteShader(vs);
        glDeleteShader(fs);
        return None;
    }
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    let mut ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &mut ok);
    if ok == 0 {
        let mut buf = [0u8; 512];
        let mut out_len = 0;
        glGetProgramInfoLog(prog, 511, &mut out_len, buf.as_mut_ptr() as *mut GLchar);
        let msg = core::str::from_utf8(&buf[..out_len.max(0) as usize]).unwrap_or("link err");
        log_msg(ANDROID_LOG_ERROR, msg);
        glDeleteProgram(prog);
        return None;
    }
    Some(prog)
}
