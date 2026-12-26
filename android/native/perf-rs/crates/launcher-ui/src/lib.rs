//! Native Rust OpenGL ES 3.0 Launcher UI Engine (`tml-launcher-ui-rs`).
//! Zero external dependencies; renders Optical Liquid Glass and Phase 1 screens
//! directly onto an Android `SurfaceView` via `ANativeWindow`.

mod atlas;
mod ffi_gl;
mod renderer;
mod shaders;
mod state;
mod ui_home;
mod ui_library;
mod ui_saves;
mod ui_settings;
mod ui_steam;
mod ui_store;
mod ui_widgets;

use core::ffi::c_void;

use atlas::{TextKey, TextureAtlas};
use renderer::{DrawList, GlRenderer};
use state::UiState;
use ui_home::UiController;

pub struct RustUiEngine {
    renderer: GlRenderer,
    atlas: TextureAtlas,
    controller: UiController,
    draw_list: DrawList,
}

impl RustUiEngine {
    fn new(density: f32) -> Self {
        Self {
            renderer: GlRenderer::new(density),
            atlas: TextureAtlas::new(),
            controller: UiController::new(),
            draw_list: DrawList::new(),
        }
    }
}

#[no_mangle]
pub extern "C" fn tml_ui_create(density: f32) -> *mut RustUiEngine {
    Box::into_raw(Box::new(RustUiEngine::new(density)))
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_destroy(engine: *mut RustUiEngine) {
    if engine.is_null() {
        return;
    }
    let mut boxed = Box::from_raw(engine);
    boxed.renderer.destroy(&mut boxed.atlas);
}

/// Transfers ownership of `native_window` (`ANativeWindow*`, or null to detach surface).
#[no_mangle]
pub unsafe extern "C" fn tml_ui_set_window(
    engine: *mut RustUiEngine,
    native_window: *mut c_void,
) -> i32 {
    if engine.is_null() {
        return 0;
    }
    let e = &mut *engine;
    if e.renderer.set_window(native_window, &mut e.atlas) {
        1
    } else {
        0
    }
}

#[no_mangle]
#[cfg(target_os = "android")]
pub unsafe extern "C" fn tml_ui_set_wallpaper(
    engine: *mut RustUiEngine,
    texture: u32,
    aspect: f32,
    transform: *const f32,
) -> i32 {
    (!engine.is_null() && (*engine).renderer.set_wallpaper(texture, aspect, transform)) as i32
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_resize(
    engine: *mut RustUiEngine,
    width: i32,
    height: i32,
    density: f32,
) {
    if engine.is_null() {
        return;
    }
    (*engine).renderer.resize(width, height, density);
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_upload_icon(
    engine: *mut RustUiEngine,
    icon_id: u8,
    width: i32,
    height: i32,
    rgba: *const u8,
    len: i32,
) {
    if engine.is_null() || rgba.is_null() || len <= 0 {
        return;
    }
    let slice = core::slice::from_raw_parts(rgba, len as usize);
    #[cfg(target_os = "android")]
    (*engine).atlas.upload_icon(icon_id, width, height, slice);
    #[cfg(not(target_os = "android"))]
    let _ = (icon_id, width, height, slice);
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_upload_thumb(
    engine: *mut RustUiEngine,
    thumb_id: u64,
    width: i32,
    height: i32,
    rgba: *const u8,
    len: i32,
) {
    if engine.is_null() || thumb_id == 0 || rgba.is_null() || len <= 0 {
        return;
    }
    let slice = core::slice::from_raw_parts(rgba, len as usize);
    (*engine).atlas.upload_thumb(thumb_id, width, height, slice);
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_set_state(
    engine: *mut RustUiEngine,
    data: *const u8,
    len: i32,
) -> i32 {
    if engine.is_null() || data.is_null() || len <= 0 {
        return 0;
    }
    let slice = core::slice::from_raw_parts(data, len as usize);
    if let Some(state) = UiState::decode(slice) {
        let e = &mut *engine;
        if e.controller.state.font_key != state.font_key {
            e.atlas.reset_text_cache();
        }
        let screen_changed = state.screen_mode != e.controller.state.screen_mode;
        e.atlas.recheck_map = true;
        e.controller.apply_state(state);
        if screen_changed {
            e.atlas.maybe_reset_before_frame(50);
        }
        1
    } else {
        0
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_touch(engine: *mut RustUiEngine, action: i32, x: f32, y: f32) {
    if engine.is_null() {
        return;
    }
    let e = &mut *engine;
    let d = e.renderer.density;
    e.controller.on_touch(action, x, y, d);
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_back(engine: *mut RustUiEngine) -> i32 {
    if engine.is_null() {
        return 0;
    }
    if (*engine).controller.on_back() {
        1
    } else {
        0
    }
}

/// Phase A of a frame: advance animations & build layout/draw list.
/// Returns `1` if missing text glyphs were queued for synchronous rasterization, `0` otherwise.
#[no_mangle]
pub unsafe extern "C" fn tml_ui_prepare_frame(engine: *mut RustUiEngine, dt_secs: f32) -> i32 {
    if engine.is_null() {
        return 0;
    }
    let e = &mut *engine;
    if !e.renderer.is_ready() {
        return 0;
    }
    e.atlas.maybe_reset_before_frame(78);
    e.controller.step_animations(dt_secs);
    let w = e.renderer.width as f32;
    let h = e.renderer.height as f32;
    let d = e.renderer.density;
    e.controller
        .build_frame(w, h, d, dt_secs, &mut e.atlas, &mut e.draw_list);
    if e.atlas.has_pending_requests() {
        1
    } else {
        0
    }
}

/// Returns `1` if the UI has active animations or pending work requiring another VSync frame,
/// or `0` when completely static/idle so the host Choreographer can pause.
#[no_mangle]
pub unsafe extern "C" fn tml_ui_needs_redraw(engine: *mut RustUiEngine) -> i32 {
    if engine.is_null() {
        return 0;
    }
    let e = &*engine;
    if e.atlas.has_pending_requests() || e.controller.needs_continuous_redraw() {
        1
    } else {
        0
    }
}

/// Rebuilds the draw list after synchronous text-glyph upload and renders + swaps buffers.
#[no_mangle]
pub unsafe extern "C" fn tml_ui_render_frame(engine: *mut RustUiEngine, rebuild_layout: i32) {
    if engine.is_null() {
        return;
    }
    let e = &mut *engine;
    if !e.renderer.is_ready() {
        return;
    }
    if rebuild_layout != 0 {
        let w = e.renderer.width as f32;
        let h = e.renderer.height as f32;
        let d = e.renderer.density;
        e.controller
            .build_frame(w, h, d, 0.0, &mut e.atlas, &mut e.draw_list);
    }
    e.renderer.render_frame(
        &e.controller.state,
        &e.atlas,
        &e.draw_list,
        e.controller.flow_time_nanos,
        (
            e.controller.press_glow_pos.0,
            e.controller.press_glow_pos.1,
            e.controller.press_glow_strength,
        ),
    );
}

/// Pops one pending text rasterization request into `out_buf` as:
/// `[hash:u64, font_px_q:u16, bold:u8, max_width_q:u16, max_lines:u8, align:u8, font_px:f32, text_len:u32, utf8...]`.
/// Returns bytes written, or `0` if none pending.
#[no_mangle]
pub unsafe extern "C" fn tml_ui_poll_text_request(
    engine: *mut RustUiEngine,
    out_buf: *mut u8,
    capacity: i32,
) -> i32 {
    if engine.is_null() || out_buf.is_null() || capacity < 24 {
        return 0;
    }
    let Some(req) = (*engine).atlas.pop_pending_request() else {
        return 0;
    };
    let header_len = 8 + 2 + 1 + 2 + 1 + 1 + 4 + 4; // 23 bytes
    let max_text = (capacity as usize).saturating_sub(header_len);
    let mut text_bytes = req.text.as_bytes();
    if text_bytes.len() > max_text {
        // Safely truncate on a UTF-8 char boundary instead of halting the queue.
        let mut end = max_text;
        while end > 0 && !req.text.is_char_boundary(end) {
            end -= 1;
        }
        text_bytes = &text_bytes[..end];
    }
    let total = header_len + text_bytes.len();
    let out = core::slice::from_raw_parts_mut(out_buf, total);
    out[0..8].copy_from_slice(&req.key.hash.to_le_bytes());
    out[8..10].copy_from_slice(&req.key.font_px_q.to_le_bytes());
    out[10] = if req.key.bold { 1 } else { 0 };
    out[11..13].copy_from_slice(&req.key.max_width_q.to_le_bytes());
    out[13] = req.key.max_lines;
    out[14] = req.key.align;
    out[15..19].copy_from_slice(&req.font_px.to_le_bytes());
    out[19..23].copy_from_slice(&(text_bytes.len() as u32).to_le_bytes());
    out[23..total].copy_from_slice(text_bytes);
    total as i32
}

#[no_mangle]
pub unsafe extern "C" fn tml_ui_upload_text_glyph(
    engine: *mut RustUiEngine,
    hash: u64,
    font_px_q: i32,
    bold: i32,
    max_width_q: i32,
    max_lines: i32,
    align: i32,
    width: i32,
    height: i32,
    alpha: *const u8,
    alpha_len: i32,
) {
    if engine.is_null() {
        return;
    }
    let key = TextKey {
        hash,
        font_px_q: font_px_q as u16,
        bold: bold != 0,
        max_width_q: max_width_q as u16,
        max_lines: max_lines as u8,
        align: align as u8,
    };
    let slice = if alpha.is_null() || alpha_len <= 0 {
        &[][..]
    } else {
        core::slice::from_raw_parts(alpha, alpha_len as usize)
    };
    (*engine).atlas.upload_text_glyph(key, width, height, slice);
}

/// Pops the next queued UI action string into `out_buf`. Returns bytes written, or `0` if empty.
#[no_mangle]
pub unsafe extern "C" fn tml_ui_poll_action(
    engine: *mut RustUiEngine,
    out_buf: *mut u8,
    capacity: i32,
) -> i32 {
    if engine.is_null() || out_buf.is_null() || capacity <= 0 {
        return 0;
    }
    let Some(act) = (*engine).controller.actions.pop_front() else {
        return 0;
    };
    let bytes = act.as_bytes();
    let n = bytes.len().min(capacity as usize);
    core::ptr::copy_nonoverlapping(bytes.as_ptr(), out_buf, n);
    n as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_builds_home_and_dotnet_frames_cleanly() {
        let mut engine = RustUiEngine::new(3.0);
        unsafe {
            engine.renderer.resize(2400, 1080, 3.0);
        }
        engine.controller.build_frame(
            2400.0,
            1080.0,
            3.0,
            0.016,
            &mut engine.atlas,
            &mut engine.draw_list,
        );
        assert!(!engine.draw_list.ops.is_empty());
        assert!(engine.atlas.has_pending_requests());

        engine.controller.state.screen_mode = state::ScreenMode::DotnetDownload;
        engine.controller.state.download_progress = 42;
        engine.controller.build_frame(
            1080.0,
            2400.0,
            3.0,
            0.016,
            &mut engine.atlas,
            &mut engine.draw_list,
        );
        assert!(!engine.draw_list.ops.is_empty());
    }

    #[test]
    fn idle_redraw_pauses_when_static_and_wakes_on_animation() {
        let mut engine = RustUiEngine::new(3.0);
        // Default Liquid skin with motion enabled keeps redrawing for flowing orbs.
        engine.controller.state.skin = state::Skin::Liquid;
        engine.controller.state.motion = true;
        engine.controller.state.flow_speed = 100;
        engine.controller.state.flow_fade = 0;
        assert!(engine.controller.needs_continuous_redraw());

        // Static skin (or motion disabled) settles to idle -> 0 VSync frames.
        engine.controller.state.skin = state::Skin::Tml;
        engine.controller.state.motion = false;
        engine.controller.step_animations(0.016);
        assert!(!engine.controller.needs_continuous_redraw());

        // Active search caret wakes redraw.
        engine.controller.state.active_search_key = "settings".to_owned();
        assert!(engine.controller.needs_continuous_redraw());
        engine.controller.state.active_search_key.clear();
        assert!(!engine.controller.needs_continuous_redraw());

        // Pointer press wakes redraw; releasing without motion settles back to idle.
        engine.controller.pointer_down = true;
        assert!(engine.controller.needs_continuous_redraw());
        engine.controller.pointer_down = false;
        assert!(!engine.controller.needs_continuous_redraw());
    }

    #[test]
    fn ui_batcher_merges_compatible_quads_and_splits_on_state_boundaries() {
        let mut atlas = TextureAtlas::new();
        atlas.text_tex = 42;
        atlas.icons[0] = atlas::IconTex {
            tex: 7,
            width: 32,
            height: 32,
        };
        atlas.icons[1] = atlas::IconTex {
            tex: 8,
            width: 32,
            height: 32,
        };

        let mut list = DrawList::new();
        list.rect_rounded(
            renderer::Rect::new(0.0, 0.0, 100.0, 40.0),
            8.0,
            2.0,
            state::Rgba::WHITE,
        );
        list.ops.push(renderer::DrawOp::Text {
            rect: renderer::Rect::new(10.0, 10.0, 50.0, 16.0),
            u0: 0.0,
            v0: 0.0,
            u1: 0.5,
            v1: 0.5,
            color: state::Rgba::WHITE,
        });
        list.ops.push(renderer::DrawOp::Text {
            rect: renderer::Rect::new(60.0, 10.0, 30.0, 16.0),
            u0: 0.5,
            v0: 0.0,
            u1: 1.0,
            v1: 0.5,
            color: state::Rgba::WHITE,
        });
        // Different texture forces a new batch.
        list.icon(
            renderer::Rect::new(0.0, 50.0, 24.0, 24.0),
            0,
            state::Rgba::WHITE,
        );
        list.icon(
            renderer::Rect::new(30.0, 50.0, 24.0, 24.0),
            0,
            state::Rgba::WHITE,
        );
        list.icon(
            renderer::Rect::new(60.0, 50.0, 24.0, 24.0),
            1,
            state::Rgba::WHITE,
        );
        // Scissor splits batches.
        list.push_scissor(renderer::Rect::new(0.0, 0.0, 200.0, 200.0));
        list.rect_rounded(
            renderer::Rect::new(5.0, 5.0, 20.0, 20.0),
            4.0,
            2.0,
            state::Rgba::WHITE,
        );
        list.pop_scissor();

        let mut verts = Vec::new();
        let mut cmds = Vec::new();
        renderer::build_ui_render_cmds(&list.ops, &atlas, &mut verts, &mut cmds);

        // Expect: [UiBatch(3 quads=18v), UiBatch(2 icons=12v), UiBatch(1 icon=6v), PushScissor, UiBatch(1 rect=6v), PopScissor]
        assert_eq!(verts.len(), 7 * 6);
        assert_eq!(cmds.len(), 6);
        match cmds[0] {
            renderer::RenderCmd::UiBatch(b) => {
                assert_eq!(b.start_vert, 0);
                assert_eq!(b.vert_count, 18);
                assert_eq!(b.tex, 42);
            }
            _ => panic!("expected merged rect+text UiBatch"),
        }
        match cmds[1] {
            renderer::RenderCmd::UiBatch(b) => {
                assert_eq!(b.start_vert, 18);
                assert_eq!(b.vert_count, 12);
                assert_eq!(b.tex, 7);
            }
            _ => panic!("expected merged same-icon UiBatch"),
        }
        match cmds[2] {
            renderer::RenderCmd::UiBatch(b) => {
                assert_eq!(b.start_vert, 30);
                assert_eq!(b.vert_count, 6);
                assert_eq!(b.tex, 8);
            }
            _ => panic!("expected second icon UiBatch"),
        }
    }
}
