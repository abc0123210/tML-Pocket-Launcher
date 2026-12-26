//! Phase 2 Native Rust OpenGL ES 3.0 Library Screens:
//! - Games (Terraria Editions 3-card grid + tModLoader Overview & Release Catalog)
//! - Versions & Installed Versions
//! - Game Instances
//! - Local Mod Manager (Sticky toolbar + Cards/Compact grid + dynamic `.tmod` icons + live toggles)
//! - Mod Packs
//! - Save Manager (Players & Worlds with dynamic preview thumbnails & multi-select)
//! - Local Resource Packs (Textures)
//! - Save Backups
//! - File Import Hub
//! - Game & Mod Patches

use crate::atlas::TextureAtlas;
use crate::renderer::{DrawList, Rect};
use crate::state::*;
use crate::ui_home::UiController;
use crate::ui_settings;
use crate::ui_store;
use crate::ui_widgets::*;

/// Helper for wrapping horizontal flow rows of pill buttons cleanly inside a card.
struct FlowRow {
    start_x: f32,
    max_x: f32,
    x: f32,
    y: f32,
    row_h: f32,
    gap_x: f32,
    gap_y: f32,
}

impl FlowRow {
    fn new(start_x: f32, max_x: f32, y: f32, row_h: f32, gap_x: f32, gap_y: f32) -> Self {
        Self {
            start_x,
            max_x,
            x: start_x,
            y,
            row_h,
            gap_x,
            gap_y,
        }
    }

    fn place(&mut self, w: f32) -> Rect {
        let clamped_w = w.min((self.max_x - self.start_x).max(40.0));
        if self.x > self.start_x + 0.5 && self.x + clamped_w > self.max_x + 0.5 {
            self.x = self.start_x;
            self.y += self.row_h + self.gap_y;
        }
        let r = Rect::new(self.x, self.y, clamped_w, self.row_h);
        self.x += clamped_w + self.gap_x;
        r
    }

    fn bottom(&self) -> f32 {
        self.y + self.row_h
    }
}

fn is_visible_y(y: f32, h: f32, viewport: Rect, dp: f32) -> bool {
    let margin = 120.0 * dp;
    y + h >= viewport.y - margin && y <= viewport.bottom() + margin
}

/// Renders the active Phase 2 Library page inside `body_rect` and returns the total content height.
#[allow(clippy::too_many_arguments)]
pub fn build_library_body(
    ctrl: &mut UiController,
    state: &UiState,
    palette: &ThemePalette,
    body_rect: Rect,
    portrait: bool,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    match &state.library {
        LibraryPayload::Games(g) => build_games(
            ctrl, state, g, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::Catalog(c) => build_catalog(
            ctrl, state, c, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::InstalledVersions(iv) => {
            build_installed_versions(ctrl, state, iv, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Instances(ins) => {
            build_instances(ctrl, state, ins, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Mods(m) => build_mods(
            ctrl, state, m, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::Packs(p) => {
            build_packs(ctrl, state, p, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Saves(s) => {
            crate::ui_saves::cards(ctrl, state, s, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Textures(t) => {
            build_textures(ctrl, state, t, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Backups(b) => {
            build_backups(ctrl, state, b, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Files(f) => build_files(
            ctrl, state, f, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::Patches(pa) => {
            build_patches(ctrl, state, pa, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Settings(se) => ui_settings::build_settings(
            ctrl, state, se, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::Controls(co) => ui_settings::build_controls(
            ctrl, state, co, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::Logs(lo) => {
            ui_settings::build_logs(ctrl, state, lo, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Activity(ac) => {
            ui_settings::build_activity(ctrl, state, ac, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::News(nw) => {
            ui_settings::build_news(ctrl, state, nw, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Gog(gog) => {
            crate::ui_steam::build_gog(ctrl, state, gog, body_rect, dp, atlas, list)
        }
        LibraryPayload::Steam(steam) => {
            crate::ui_steam::build(ctrl, state, steam, body_rect, dp, atlas, list)
        }
        LibraryPayload::Workshop(ws) => ui_store::build_workshop(
            ctrl, state, ws, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::Downloads(dl) => ui_store::build_downloads(
            ctrl, state, dl, palette, body_rect, portrait, dp, atlas, list,
        ),
        LibraryPayload::ModProjects(mp) => {
            ui_store::build_mod_projects(ctrl, state, mp, palette, body_rect, dp, atlas, list)
        }
        LibraryPayload::Notice(_) | LibraryPayload::None => 0.0,
    }
}

// ---------------------------------------------------------------------------
// 1. Games (Terraria Editions + tModLoader Overview / Inline Catalog)
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_games(
    ctrl: &mut UiController,
    state: &UiState,
    games: &GamesState,
    palette: &ThemePalette,
    body_rect: Rect,
    portrait: bool,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    if games.game_tab == 1 {
        if games.catalog_expanded {
            return build_catalog(
                ctrl,
                state,
                &games.catalog,
                palette,
                body_rect,
                portrait,
                dp,
                atlas,
                list,
            );
        }
        return build_tml_overview(ctrl, state, games, palette, body_rect, dp, atlas, list);
    }

    // Terraria Editions: 3-column grid on landscape / wide, 1-column stack on portrait
    let cols = if portrait {
        1
    } else if body_rect.w >= 620.0 * dp {
        3
    } else if body_rect.w >= 410.0 * dp {
        2
    } else {
        1
    };
    let gap = 10.0 * dp;
    let card_w = (body_rect.w - gap * ((cols - 1) as f32)) / (cols as f32);
    let card_h = if portrait {
        216.0 * dp
    } else {
        (body_rect.h * 0.62).clamp(252.0 * dp, 340.0 * dp)
    };
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 24.0 * dp } else { 14.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;

    let mut max_bottom = start_y;
    for (i, ed) in games.editions.iter().enumerate() {
        let col = i % cols;
        let row = i / cols;
        let cx = body_rect.x + (col as f32) * (card_w + gap);
        let cy = start_y + (row as f32) * (card_h + gap);
        let cr = Rect::new(cx, cy, card_w, card_h);
        max_bottom = max_bottom.max(cr.bottom());
        if !is_visible_y(cy, card_h, body_rect, dp) {
            continue;
        }

        list.glass(glass_spec(
            state,
            palette,
            cr,
            card_r,
            power,
            1.05,
            Rgba::TRANSPARENT,
            0.0,
        ));

        let pad = 12.0 * dp;
        let accent = Rgba::from_rgb_hex(ed.accent_rgb, 1.0);
        let header_h = (card_h * 0.42).max(88.0 * dp);
        let header_r = Rect::new(cr.x + pad, cr.y + pad, cr.w - pad * 2.0, header_h);
        let header_fill = if state.dark {
            palette.surface.with_alpha(0.55)
        } else {
            accent.with_alpha(0.11)
        };
        list.rect_rounded(header_r, 14.0 * dp, power, header_fill);

        // Brand icon + title
        let ico_r = Rect::new(
            header_r.x + 12.0 * dp,
            header_r.y + 12.0 * dp,
            30.0 * dp,
            30.0 * dp,
        );
        let ico_tint = if ed.is_android {
            Rgba::WHITE
        } else if state.dark {
            Rgba::WHITE
        } else {
            accent
        };
        list.icon(ico_r, ed.icon_id, ico_tint);
        let title_col = if state.dark { Rgba::WHITE } else { accent };
        list.text(
            atlas,
            &ed.label,
            ico_r.right() + 8.0 * dp,
            ico_r.y + 3.0 * dp,
            18.0 * dp,
            true,
            (header_r.right() - ico_r.right() - 18.0 * dp).max(40.0 * dp),
            1,
            0,
            title_col,
        );

        // Version pill + Manage/Install pill button
        let row2_y = header_r.bottom() - 36.0 * dp;
        let mg_w =
            measure_pill_w(atlas, &ed.manage_label, 11.5 * dp, false, dp).min(header_r.w * 0.48);
        let mg_r = Rect::new(header_r.right() - 10.0 * dp - mg_w, row2_y, mg_w, 28.0 * dp);
        let p_mg = ctrl.push_hit(
            1000 + i as u32 * 4,
            mg_r,
            format!("edition.manage:{}", ed.source_id),
            ed.manage_enabled,
        );
        draw_pill_button(
            state,
            palette,
            mg_r,
            &ed.manage_label,
            None,
            PillStyle::Normal,
            ed.manage_enabled,
            p_mg,
            dp,
            atlas,
            list,
        );

        let ver_max_w = (mg_r.x - header_r.x - 18.0 * dp).max(44.0 * dp);
        let (vw, _) = measure_text_w(
            atlas,
            &ed.version_pill,
            11.5 * dp,
            false,
            ver_max_w - 14.0 * dp,
        );
        let ver_r = Rect::new(
            header_r.x + 10.0 * dp,
            row2_y + 2.0 * dp,
            (vw + 16.0 * dp).min(ver_max_w),
            24.0 * dp,
        );
        draw_badge(
            ver_r,
            &ed.version_pill,
            palette.selected.with_alpha(0.75),
            palette.on_surface_variant,
            11.0 * dp,
            false,
            atlas,
            list,
        );

        // Primary action button + Secondary action button
        let btn_top = header_r.bottom() + 9.0 * dp;
        let btn_gap = 8.0 * dp;
        let btn_h = ((cr.bottom() - pad - btn_top - btn_gap) * 0.5).max(38.0 * dp);
        let r1 = Rect::new(cr.x + pad, btn_top, cr.w - pad * 2.0, btn_h);
        let r2 = Rect::new(cr.x + pad, r1.bottom() + btn_gap, cr.w - pad * 2.0, btn_h);

        let p1 = ctrl.push_hit(
            1001 + i as u32 * 4,
            r1,
            format!("edition.primary:{}", ed.source_id),
            ed.primary_enabled,
        );
        let pri_icon = if ed.is_android {
            if ed.android_unlocked {
                icon_id::UNLOCK
            } else {
                icon_id::LOCK
            }
        } else {
            icon_id::USER
        };
        let use_accent_fill = !ed.is_android || ed.android_unlocked;
        let r1_fill = if use_accent_fill {
            boost_col(accent, p1).with_alpha(if ed.primary_enabled { 0.92 } else { 0.42 })
        } else {
            palette
                .on_surface
                .with_alpha(if state.dark { 0.08 } else { 0.05 })
        };
        list.rect_bordered(
            r1,
            12.0 * dp,
            power,
            r1_fill,
            if ed.primary_enabled {
                Rgba::TRANSPARENT
            } else {
                palette.outline.with_alpha(0.55)
            },
            1.0 * dp,
        );
        let r1_ink = if use_accent_fill {
            Rgba::WHITE.with_alpha(if ed.primary_enabled { 1.0 } else { 0.65 })
        } else {
            palette.on_surface_variant
        };
        let isz = 17.0 * dp;
        list.icon(
            Rect::new(r1.x + 14.0 * dp, r1.y + (btn_h - isz) * 0.5, isz, isz),
            pri_icon,
            r1_ink,
        );
        let (_, t1h) = measure_text_w(atlas, &ed.primary_label, 13.5 * dp, true, r1.w - 46.0 * dp);
        list.text(
            atlas,
            &ed.primary_label,
            r1.x + 38.0 * dp,
            r1.y + (btn_h - t1h) * 0.5,
            13.5 * dp,
            true,
            r1.w - 48.0 * dp,
            1,
            0,
            r1_ink,
        );

        let p2 = ctrl.push_hit(
            1002 + i as u32 * 4,
            r2,
            format!("edition.secondary:{}", ed.source_id),
            ed.secondary_enabled,
        );
        let r2_fill = palette.on_surface.with_alpha(if p2 > 0.0 {
            if state.dark {
                0.16
            } else {
                0.10
            }
        } else if state.dark {
            0.09
        } else {
            0.05
        });
        list.rect_bordered(
            r2,
            12.0 * dp,
            power,
            r2_fill,
            palette.outline.with_alpha(0.35),
            1.0 * dp,
        );
        if !ed.is_android {
            list.icon(
                Rect::new(r2.x + 14.0 * dp, r2.y + (btn_h - isz) * 0.5, isz, isz),
                icon_id::FOLDER,
                palette
                    .on_surface
                    .with_alpha(if ed.secondary_enabled { 1.0 } else { 0.45 }),
            );
            let (_, t2h) = measure_text_w(
                atlas,
                &ed.secondary_label,
                13.0 * dp,
                false,
                r2.w - 46.0 * dp,
            );
            list.text(
                atlas,
                &ed.secondary_label,
                r2.x + 38.0 * dp,
                r2.y + (btn_h - t2h) * 0.5,
                13.0 * dp,
                false,
                r2.w - 48.0 * dp,
                1,
                0,
                palette
                    .on_surface
                    .with_alpha(if ed.secondary_enabled { 1.0 } else { 0.45 }),
            );
        } else {
            let (_, t2h) = measure_text_multiline(
                atlas,
                &ed.secondary_label,
                12.0 * dp,
                false,
                r2.w - 20.0 * dp,
                2,
            );
            list.text(
                atlas,
                &ed.secondary_label,
                r2.x + 10.0 * dp,
                r2.y + (btn_h - t2h) * 0.5,
                12.0 * dp,
                false,
                r2.w - 20.0 * dp,
                2,
                1,
                palette.on_surface_variant,
            );
        }
    }

    (max_bottom - start_y + 12.0 * dp).max(0.0)
}

#[allow(clippy::too_many_arguments)]
fn build_tml_overview(
    ctrl: &mut UiController,
    state: &UiState,
    games: &GamesState,
    palette: &ThemePalette,
    body_rect: Rect,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 24.0 * dp } else { 14.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    // Card 1: Current tModLoader version
    let c1_h = 114.0 * dp;
    let c1 = Rect::new(body_rect.x, y, body_rect.w, c1_h);
    list.glass(glass_spec(
        state,
        palette,
        c1,
        card_r,
        power,
        1.1,
        Rgba::TRANSPARENT,
        0.0,
    ));
    let pad = 16.0 * dp;
    list.text(
        atlas,
        &games.tml_panel_title,
        c1.x + pad,
        c1.y + 12.0 * dp,
        13.0 * dp,
        true,
        c1.w - pad * 2.0,
        1,
        0,
        palette.on_surface_variant,
    );

    let logo_r = Rect::new(c1.x + pad, c1.y + 40.0 * dp, 56.0 * dp, 56.0 * dp);
    list.icon(logo_r, icon_id::TML_LOGO, Rgba::WHITE);

    let manage_w = measure_pill_w(atlas, &games.tml_manage_label, 12.0 * dp, false, dp);
    let mut right_x = c1.right() - pad;
    let mg_r = Rect::new(right_x - manage_w, c1.y + 50.0 * dp, manage_w, 36.0 * dp);
    let mg_act = if games.tml_has_installed {
        "nav:installed-versions"
    } else {
        "import:tml"
    };
    let p_mg = ctrl.push_hit(1101, mg_r, mg_act, true);
    draw_pill_button(
        state,
        palette,
        mg_r,
        &games.tml_manage_label,
        None,
        PillStyle::Primary,
        true,
        p_mg,
        dp,
        atlas,
        list,
    );
    right_x = mg_r.x - 8.0 * dp;

    if games.tml_can_switch {
        let sw_w = measure_pill_w(atlas, &games.tml_switch_label, 12.0 * dp, false, dp);
        let sw_r = Rect::new(right_x - sw_w, c1.y + 50.0 * dp, sw_w, 36.0 * dp);
        let p_sw = ctrl.push_hit(1102, sw_r, "nav:installed-versions", true);
        draw_pill_button(
            state,
            palette,
            sw_r,
            &games.tml_switch_label,
            None,
            PillStyle::Normal,
            true,
            p_sw,
            dp,
            atlas,
            list,
        );
        right_x = sw_r.x - 8.0 * dp;
    }

    let tx = logo_r.right() + 12.0 * dp;
    let tw = (right_x - tx).max(60.0 * dp);
    list.text(
        atlas,
        &games.tml_current_title,
        tx,
        c1.y + 44.0 * dp,
        15.0 * dp,
        true,
        tw,
        1,
        0,
        palette.on_surface,
    );
    if !games.tml_current_sub.is_empty() {
        list.text(
            atlas,
            &games.tml_current_sub,
            tx,
            c1.y + 68.0 * dp,
            12.0 * dp,
            false,
            tw,
            2,
            0,
            palette.on_surface_variant,
        );
    }
    y += c1_h + 10.0 * dp;

    // Card 2: Expand official tModLoader releases catalog
    let c2_h = 68.0 * dp;
    let c2 = Rect::new(body_rect.x, y, body_rect.w, c2_h);
    list.glass(glass_spec(
        state,
        palette,
        c2,
        card_r,
        power,
        1.1,
        Rgba::TRANSPARENT,
        0.0,
    ));
    let exp_w = measure_pill_w(atlas, &games.tml_expand_label, 12.0 * dp, true, dp);
    let exp_r = Rect::new(
        c2.right() - pad - exp_w,
        c2.y + (c2_h - 36.0 * dp) * 0.5,
        exp_w,
        36.0 * dp,
    );
    let p_exp = ctrl.push_hit(1103, exp_r, "catalog.expand", true);
    draw_pill_button(
        state,
        palette,
        exp_r,
        &games.tml_expand_label,
        Some(icon_id::DOWNLOAD),
        PillStyle::Selected,
        true,
        p_exp,
        dp,
        atlas,
        list,
    );
    list.text(
        atlas,
        &games.tml_releases_title,
        c2.x + pad,
        c2.y + (c2_h - 19.0 * dp) * 0.5,
        15.0 * dp,
        true,
        (exp_r.x - c2.x - pad - 12.0 * dp).max(60.0 * dp),
        1,
        0,
        palette.on_surface,
    );
    y += c2_h + 12.0 * dp;

    y - start_y
}

// ---------------------------------------------------------------------------
// 2. tModLoader Official Releases Catalog (Games->tML expanded OR Versions)
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_catalog(
    ctrl: &mut UiController,
    state: &UiState,
    cat: &CatalogState,
    palette: &ThemePalette,
    body_rect: Rect,
    _portrait: bool,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    // Header + Filter/Sort/Source Toolbar Panel
    let pad = 12.0 * dp;
    let mut flow = FlowRow::new(
        body_rect.x + pad,
        body_rect.right() - pad,
        y + 54.0 * dp,
        32.0 * dp,
        6.0 * dp,
        6.0 * dp,
    );

    // Pre-measure toolbar buttons to compute exact panel height
    let search_txt = if cat.query.is_empty() {
        cat.s_search_hint.as_str()
    } else {
        cat.query.as_str()
    };
    let w_search =
        measure_pill_w(atlas, search_txt, 12.0 * dp, true, dp).clamp(112.0 * dp, 180.0 * dp);
    let w_all = measure_pill_w(atlas, &cat.s_all, 12.0 * dp, false, dp);
    let w_stable = measure_pill_w(atlas, &cat.s_stable, 12.0 * dp, false, dp);
    let w_preview = measure_pill_w(atlas, &cat.s_preview, 12.0 * dp, false, dp);
    let w_sort = measure_pill_w(atlas, &cat.s_sort_label, 12.0 * dp, false, dp);
    let w_source = measure_pill_w(atlas, &cat.s_source_label, 12.0 * dp, false, dp);
    let w_ver = measure_pill_w(atlas, &cat.s_versions_btn, 12.0 * dp, false, dp);
    let w_imp = measure_pill_w(atlas, &cat.s_import_zip, 12.0 * dp, false, dp);

    let r_search = flow.place(w_search);
    let r_all = flow.place(w_all);
    let r_stable = flow.place(w_stable);
    let r_preview = flow.place(w_preview);
    let r_sort = flow.place(w_sort);
    let r_source = flow.place(w_source);
    let r_ver = flow.place(w_ver);
    let r_imp = flow.place(w_imp);

    let panel_h = (flow.bottom() - y) + pad;
    let panel_r = Rect::new(body_rect.x, y, body_rect.w, panel_h);
    if is_visible_y(y, panel_h, body_rect, dp) {
        list.glass(glass_spec(
            state,
            palette,
            panel_r,
            card_r,
            power,
            1.1,
            Rgba::TRANSPARENT,
            0.0,
        ));

        // Top row of toolbar: title + summary + refresh + optional collapse
        let mut rx = panel_r.right() - pad;
        if cat.can_collapse {
            let cw = measure_pill_w(atlas, &cat.s_collapse_btn, 11.5 * dp, false, dp);
            let cr = Rect::new(rx - cw, panel_r.y + 10.0 * dp, cw, 32.0 * dp);
            let p = ctrl.push_hit(1200, cr, "catalog.collapse", true);
            draw_pill_button(
                state,
                palette,
                cr,
                &cat.s_collapse_btn,
                None,
                PillStyle::Normal,
                true,
                p,
                dp,
                atlas,
                list,
            );
            rx = cr.x - 6.0 * dp;
        }
        let ref_r = Rect::new(rx - 34.0 * dp, panel_r.y + 10.0 * dp, 34.0 * dp, 32.0 * dp);
        let p_ref = ctrl.push_hit(1201, ref_r, "catalog.refresh", !cat.loading);
        draw_pill_button(
            state,
            palette,
            ref_r,
            "",
            Some(icon_id::RESET),
            PillStyle::Normal,
            !cat.loading,
            p_ref,
            dp,
            atlas,
            list,
        );
        let title_w = (ref_r.x - panel_r.x - pad - 8.0 * dp).max(80.0 * dp);
        list.text(
            atlas,
            &cat.title,
            panel_r.x + pad,
            panel_r.y + 10.0 * dp,
            15.0 * dp,
            true,
            title_w,
            1,
            0,
            palette.on_surface,
        );
        list.text(
            atlas,
            &cat.summary,
            panel_r.x + pad,
            panel_r.y + 30.0 * dp,
            11.5 * dp,
            false,
            title_w,
            1,
            0,
            palette.on_surface_variant,
        );

        let (p_srch, srch_d) = ctrl.push_hit_bounced(1202, r_search, "prompt:catalog.search", true);
        if let Some(clr_r) = draw_search_bar(
            state,
            palette,
            srch_d,
            &cat.query,
            &cat.s_search_hint,
            "",
            state.active_search_key == "catalog",
            ctrl.ui_time,
            p_srch,
            dp,
            atlas,
            list,
        ) {
            ctrl.push_hit(1209, clr_r, "search.clear:catalog", true);
        }
        let (p_all, all_d) = ctrl.push_hit_bounced(1203, r_all, "catalog.channel:all", true);
        draw_pill_button(
            state,
            palette,
            all_d,
            &cat.s_all,
            None,
            if cat.channel == 0 {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p_all,
            dp,
            atlas,
            list,
        );
        let (p_st, st_d) = ctrl.push_hit_bounced(1204, r_stable, "catalog.channel:stable", true);
        draw_pill_button(
            state,
            palette,
            st_d,
            &cat.s_stable,
            None,
            if cat.channel == 1 {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p_st,
            dp,
            atlas,
            list,
        );
        let (p_pr, pr_d) = ctrl.push_hit_bounced(1205, r_preview, "catalog.channel:preview", true);
        draw_pill_button(
            state,
            palette,
            pr_d,
            &cat.s_preview,
            None,
            if cat.channel == 2 {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p_pr,
            dp,
            atlas,
            list,
        );
        let p_so = ctrl.push_hit(1206, r_sort, "catalog.sort.cycle", true);
        draw_pill_button(
            state,
            palette,
            r_sort,
            &cat.s_sort_label,
            None,
            PillStyle::Normal,
            true,
            p_so,
            dp,
            atlas,
            list,
        );
        let p_src = ctrl.push_hit(1207, r_source, "catalog.source.cycle", true);
        draw_pill_button(
            state,
            palette,
            r_source,
            &cat.s_source_label,
            None,
            PillStyle::Normal,
            true,
            p_src,
            dp,
            atlas,
            list,
        );
        let p_ver = ctrl.push_hit(1208, r_ver, "nav:installed-versions", true);
        draw_pill_button(
            state,
            palette,
            r_ver,
            &cat.s_versions_btn,
            None,
            PillStyle::Normal,
            true,
            p_ver,
            dp,
            atlas,
            list,
        );
        let p_imp = ctrl.push_hit(1209, r_imp, "import:tml", !cat.busy);
        draw_pill_button(
            state,
            palette,
            r_imp,
            &cat.s_import_zip,
            None,
            PillStyle::Normal,
            !cat.busy,
            p_imp,
            dp,
            atlas,
            list,
        );
    }
    y += panel_h + 8.0 * dp;

    if cat.pinned && !cat.s_pinned_hint.is_empty() {
        list.text(
            atlas,
            &cat.s_pinned_hint,
            body_rect.x + 6.0 * dp,
            y,
            12.0 * dp,
            false,
            body_rect.w - 12.0 * dp,
            2,
            0,
            palette.on_surface_variant,
        );
        y += 24.0 * dp;
    }
    if cat.loading {
        list.text(
            atlas,
            &cat.s_loading,
            body_rect.x + 6.0 * dp,
            y,
            12.5 * dp,
            true,
            body_rect.w - 12.0 * dp,
            1,
            0,
            palette.primary,
        );
        y += 26.0 * dp;
    }
    if !cat.error.is_empty() {
        list.text(
            atlas,
            &cat.error,
            body_rect.x + 6.0 * dp,
            y,
            12.0 * dp,
            false,
            body_rect.w - 100.0 * dp,
            2,
            0,
            palette.error,
        );
        let rw = measure_pill_w(atlas, &cat.s_retry, 12.0 * dp, false, dp);
        let rr = Rect::new(body_rect.right() - rw, y, rw, 30.0 * dp);
        let p = ctrl.push_hit(1210, rr, "catalog.refresh", !cat.loading);
        draw_pill_button(
            state,
            palette,
            rr,
            &cat.s_retry,
            None,
            PillStyle::Normal,
            !cat.loading,
            p,
            dp,
            atlas,
            list,
        );
        y += 38.0 * dp;
    }

    if cat.items.is_empty() && !cat.loading && cat.error.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 160.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::DOWNLOAD,
            &cat.s_empty,
            "",
            dp,
            atlas,
            list,
        );
        y += 170.0 * dp;
    } else {
        let stable_col = if state.dark {
            Rgba::from_rgb_hex(0x81c784, 1.0)
        } else {
            Rgba::from_rgb_hex(0x256b30, 1.0)
        };
        let preview_col = if state.dark {
            Rgba::from_rgb_hex(0xffb74d, 1.0)
        } else {
            Rgba::from_rgb_hex(0x985500, 1.0)
        };

        for (i, item) in cat.items.iter().enumerate() {
            let item_h = 74.0 * dp;
            let r = Rect::new(body_rect.x, y, body_rect.w, item_h);
            if is_visible_y(y, item_h, body_rect, dp) {
                list.glass(glass_spec(
                    state,
                    palette,
                    r,
                    card_r,
                    power,
                    0.9,
                    Rgba::TRANSPARENT,
                    0.0,
                ));

                let active = !item.task_status.is_empty();
                let label = if active {
                    &item.task_status
                } else {
                    &cat.s_download_btn
                };
                let dl_w = measure_pill_w(atlas, label, 12.0 * dp, true, dp)
                    + if active { 0.0 } else { 18.0 * dp };
                let dl_r = Rect::new(
                    r.right() - 14.0 * dp - dl_w,
                    r.y + (item_h - 36.0 * dp) * 0.5,
                    dl_w,
                    36.0 * dp,
                );
                let p_dl = ctrl.push_hit(
                    1300 + i as u32,
                    dl_r,
                    if active {
                        String::from("nav:downloads")
                    } else {
                        format!(
                            "confirm:catalog.download:{}\x1ftModLoader {}\x1f{}\x1f{}\x1f0",
                            item.id, item.tag, item.confirm_msg, cat.s_download_btn
                        )
                    },
                    true,
                );
                draw_pill_button(
                    state,
                    palette,
                    dl_r,
                    label,
                    if active {
                        None
                    } else {
                        Some(icon_id::DOWNLOAD)
                    },
                    PillStyle::Primary,
                    true,
                    p_dl,
                    dp,
                    atlas,
                    list,
                );
                if active && item.task_percent >= 0 {
                    let w = (r.w - 28.0 * dp) * item.task_percent.clamp(0, 100) as f32 / 100.0;
                    list.rect_rounded(
                        Rect::new(r.x + 14.0 * dp, r.bottom() - 5.0 * dp, w, 3.0 * dp),
                        dp,
                        2.0,
                        palette.primary,
                    );
                }

                let tx = r.x + 14.0 * dp;
                let max_tw = (dl_r.x - tx - 10.0 * dp).max(80.0 * dp);
                let (tw, _) = list.text(
                    atlas,
                    &item.name,
                    tx,
                    r.y + 12.0 * dp,
                    14.0 * dp,
                    true,
                    max_tw * 0.68,
                    1,
                    0,
                    palette.on_surface,
                );

                if !item.badge.is_empty() {
                    let bcol = if item.is_preview {
                        preview_col
                    } else {
                        stable_col
                    };
                    let (bw, _) = measure_text_w(atlas, &item.badge, 10.5 * dp, true, 120.0 * dp);
                    let br = Rect::new(
                        (tx + tw + 8.0 * dp).min(dl_r.x - bw - 22.0 * dp),
                        r.y + 11.0 * dp,
                        bw + 14.0 * dp,
                        20.0 * dp,
                    );
                    draw_badge(
                        br,
                        &item.badge,
                        bcol.with_alpha(0.18),
                        bcol,
                        10.5 * dp,
                        true,
                        atlas,
                        list,
                    );
                }

                list.text(
                    atlas,
                    &item.subtitle,
                    tx,
                    r.y + 38.0 * dp,
                    11.5 * dp,
                    false,
                    max_tw,
                    2,
                    0,
                    palette.on_surface_variant,
                );
            }
            y += item_h + 7.0 * dp;
        }
    }

    if cat.has_more && cat.error.is_empty() {
        let mw = measure_pill_w(atlas, &cat.s_load_more, 12.5 * dp, false, dp).max(140.0 * dp);
        let mr = Rect::new(
            body_rect.x + (body_rect.w - mw) * 0.5,
            y + 4.0 * dp,
            mw,
            36.0 * dp,
        );
        let p = ctrl.push_hit(1211, mr, "catalog.more", !cat.loading);
        draw_pill_button(
            state,
            palette,
            mr,
            &cat.s_load_more,
            None,
            PillStyle::Normal,
            !cat.loading,
            p,
            dp,
            atlas,
            list,
        );
        y += 48.0 * dp;
    }

    y - start_y + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 3. Installed Versions
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_installed_versions(
    ctrl: &mut UiController,
    state: &UiState,
    iv: &InstalledVersionsState,
    palette: &ThemePalette,
    body_rect: Rect,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    let mut flow = FlowRow::new(
        body_rect.x,
        body_rect.right(),
        y,
        36.0 * dp,
        8.0 * dp,
        6.0 * dp,
    );
    let r_rel = flow.place(measure_pill_w(
        atlas,
        &iv.s_releases_btn,
        12.0 * dp,
        true,
        dp,
    ));
    let r_imp = flow.place(measure_pill_w(atlas, &iv.s_import_zip, 12.0 * dp, true, dp));
    let p_rel = ctrl.push_hit(1400, r_rel, "nav:versions", true);
    draw_pill_button(
        state,
        palette,
        r_rel,
        &iv.s_releases_btn,
        Some(icon_id::DOWNLOAD),
        PillStyle::Selected,
        true,
        p_rel,
        dp,
        atlas,
        list,
    );
    let p_imp = ctrl.push_hit(1401, r_imp, "import:tml", iv.ready);
    draw_pill_button(
        state,
        palette,
        r_imp,
        &iv.s_import_zip,
        Some(icon_id::FOLDER),
        PillStyle::Normal,
        iv.ready,
        p_imp,
        dp,
        atlas,
        list,
    );
    y = flow.bottom() + 10.0 * dp;

    if iv.items.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 160.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::GAME,
            &iv.s_empty,
            "",
            dp,
            atlas,
            list,
        );
        y += 170.0 * dp;
    } else {
        for (i, v) in iv.items.iter().enumerate() {
            let item_h = 98.0 * dp;
            let r = Rect::new(body_rect.x, y, body_rect.w, item_h);
            if is_visible_y(y, item_h, body_rect, dp) {
                let tint = if v.active {
                    palette
                        .primary
                        .with_alpha(if state.dark { 0.14 } else { 0.08 })
                } else {
                    Rgba::TRANSPARENT
                };
                list.glass(glass_spec(
                    state, palette, r, card_r, power, 0.95, tint, 0.0,
                ));
                list.text(
                    atlas,
                    &v.version,
                    r.x + 14.0 * dp,
                    r.y + 12.0 * dp,
                    15.0 * dp,
                    true,
                    r.w - 28.0 * dp,
                    1,
                    0,
                    palette.on_surface,
                );
                list.text(
                    atlas,
                    &v.subtitle,
                    r.x + 14.0 * dp,
                    r.y + 33.0 * dp,
                    11.5 * dp,
                    false,
                    r.w - 28.0 * dp,
                    1,
                    0,
                    palette.on_surface_variant,
                );

                let btn_y = r.bottom() - 44.0 * dp;
                let act_lbl = if v.active {
                    &iv.s_active_lbl
                } else {
                    &iv.s_set_active
                };
                let aw = measure_pill_w(atlas, act_lbl, 12.0 * dp, v.active, dp);
                let ar = Rect::new(r.x + 14.0 * dp, btn_y, aw, 32.0 * dp);
                let can_sel = iv.ready && v.available && !v.active;
                let p_sel = ctrl.push_hit(
                    1420 + i as u32 * 2,
                    ar,
                    format!("versions.select:{}", v.id),
                    can_sel,
                );
                draw_pill_button(
                    state,
                    palette,
                    ar,
                    act_lbl,
                    if v.active { Some(icon_id::CHECK) } else { None },
                    if v.active {
                        PillStyle::Selected
                    } else {
                        PillStyle::Primary
                    },
                    can_sel || v.active,
                    p_sel,
                    dp,
                    atlas,
                    list,
                );

                let uw = measure_pill_w(atlas, &iv.s_uninstall, 12.0 * dp, false, dp);
                let ur = Rect::new(ar.right() + 8.0 * dp, btn_y, uw, 32.0 * dp);
                let p_un = ctrl.push_hit(
                    1421 + i as u32 * 2,
                    ur,
                    format!(
                        "confirm:versions.uninstall:{}\x1f{}\x1f{}\x1f{}\x1f1",
                        v.id, v.confirm_title, v.confirm_msg, iv.s_uninstall
                    ),
                    iv.ready,
                );
                draw_pill_button(
                    state,
                    palette,
                    ur,
                    &iv.s_uninstall,
                    None,
                    PillStyle::Destructive,
                    iv.ready,
                    p_un,
                    dp,
                    atlas,
                    list,
                );
            }
            y += item_h + 8.0 * dp;
        }
    }

    y - start_y + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 4. Game Instances
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_instances(
    ctrl: &mut UiController,
    state: &UiState,
    ins: &InstancesState,
    palette: &ThemePalette,
    body_rect: Rect,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    let mut flow = FlowRow::new(
        body_rect.x,
        body_rect.right(),
        y,
        36.0 * dp,
        8.0 * dp,
        6.0 * dp,
    );
    let r_cr = flow.place(measure_pill_w(
        atlas,
        &ins.s_create_btn,
        12.0 * dp,
        true,
        dp,
    ));
    let r_bk = flow.place(measure_pill_w(
        atlas,
        &ins.s_backups_btn,
        12.0 * dp,
        false,
        dp,
    ));
    let p_cr = ctrl.push_hit(1500, r_cr, "prompt:instances.create", ins.ready);
    draw_pill_button(
        state,
        palette,
        r_cr,
        &ins.s_create_btn,
        Some(icon_id::PLUS),
        PillStyle::Primary,
        ins.ready,
        p_cr,
        dp,
        atlas,
        list,
    );
    let p_bk = ctrl.push_hit(1501, r_bk, "nav:backups", true);
    draw_pill_button(
        state,
        palette,
        r_bk,
        &ins.s_backups_btn,
        None,
        PillStyle::Normal,
        true,
        p_bk,
        dp,
        atlas,
        list,
    );
    y = flow.bottom() + 10.0 * dp;

    for (i, item) in ins.items.iter().enumerate() {
        let editable = ins.ready && !item.deleting;
        let mut btn_flow = FlowRow::new(
            body_rect.x + 14.0 * dp,
            body_rect.right() - 14.0 * dp,
            y + 54.0 * dp,
            32.0 * dp,
            7.0 * dp,
            6.0 * dp,
        );
        let r_sw = if !item.active && !item.archived {
            Some(btn_flow.place(measure_pill_w(atlas, &ins.s_switch, 11.5 * dp, false, dp)))
        } else {
            None
        };
        let r_ren = btn_flow.place(measure_pill_w(atlas, &ins.s_rename, 11.5 * dp, false, dp));
        let r_arc = if !item.is_default {
            let lbl = if item.archived {
                &ins.s_unarchive
            } else {
                &ins.s_archive
            };
            Some(btn_flow.place(measure_pill_w(atlas, lbl, 11.5 * dp, false, dp)))
        } else {
            None
        };
        let r_del = if !item.is_default {
            let lbl = if item.deleting {
                &ins.s_continue_delete
            } else {
                &ins.s_delete
            };
            Some(btn_flow.place(measure_pill_w(atlas, lbl, 11.5 * dp, false, dp)))
        } else {
            None
        };

        let card_h = (btn_flow.bottom() - y) + 12.0 * dp;
        let r = Rect::new(body_rect.x, y, body_rect.w, card_h);
        if is_visible_y(y, card_h, body_rect, dp) {
            let tint = if item.active {
                palette
                    .primary
                    .with_alpha(if state.dark { 0.14 } else { 0.08 })
            } else {
                Rgba::TRANSPARENT
            };
            list.glass(glass_spec(
                state, palette, r, card_r, power, 0.95, tint, 0.0,
            ));
            list.text(
                atlas,
                &item.title,
                r.x + 14.0 * dp,
                r.y + 11.0 * dp,
                14.5 * dp,
                true,
                r.w - 28.0 * dp,
                1,
                0,
                palette.on_surface,
            );
            list.text(
                atlas,
                &item.detail,
                r.x + 14.0 * dp,
                r.y + 32.0 * dp,
                11.5 * dp,
                false,
                r.w - 28.0 * dp,
                1,
                0,
                palette.on_surface_variant,
            );

            let base_id = 1520 + i as u32 * 4;
            if let Some(rr) = r_sw {
                let p = ctrl.push_hit(
                    base_id,
                    rr,
                    format!("instances.select:{}", item.id),
                    editable,
                );
                draw_pill_button(
                    state,
                    palette,
                    rr,
                    &ins.s_switch,
                    None,
                    PillStyle::Primary,
                    editable,
                    p,
                    dp,
                    atlas,
                    list,
                );
            }
            let p_ren = ctrl.push_hit(
                base_id + 1,
                r_ren,
                format!("prompt:instances.rename:{}|{}", item.id, item.title),
                editable,
            );
            draw_pill_button(
                state,
                palette,
                r_ren,
                &ins.s_rename,
                None,
                PillStyle::Normal,
                editable,
                p_ren,
                dp,
                atlas,
                list,
            );
            if let Some(rr) = r_arc {
                let lbl = if item.archived {
                    &ins.s_unarchive
                } else {
                    &ins.s_archive
                };
                let act = format!(
                    "instances.archive:{}|{}",
                    item.id,
                    if item.archived { 0 } else { 1 }
                );
                let p = ctrl.push_hit(base_id + 2, rr, act, editable);
                draw_pill_button(
                    state,
                    palette,
                    rr,
                    lbl,
                    None,
                    PillStyle::Normal,
                    editable,
                    p,
                    dp,
                    atlas,
                    list,
                );
            }
            if let Some(rr) = r_del {
                let lbl = if item.deleting {
                    &ins.s_continue_delete
                } else {
                    &ins.s_delete
                };
                let p = ctrl.push_hit(
                    base_id + 3,
                    rr,
                    format!(
                        "confirm:instances.delete:{}\x1f{}\x1f{}\x1f{}\x1f1",
                        item.id, item.title, ins.s_delete_msg, lbl
                    ),
                    ins.ready,
                );
                draw_pill_button(
                    state,
                    palette,
                    rr,
                    lbl,
                    None,
                    PillStyle::Destructive,
                    ins.ready,
                    p,
                    dp,
                    atlas,
                    list,
                );
            }
        }
        y += card_h + 8.0 * dp;
    }

    y - start_y + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 5. Local Mod Manager (Flagship Phase 2 Screen!)
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_mods(
    ctrl: &mut UiController,
    state: &UiState,
    mods: &ModsState,
    palette: &ThemePalette,
    body_rect: Rect,
    _portrait: bool,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 20.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    // Toolbar Panel (Mods|Resources switcher, Search, Filters, Sort, Update, Enable/Disable All, View Toggle)
    let pad = 10.0 * dp;
    let mut flow = FlowRow::new(
        body_rect.x + pad,
        body_rect.right() - pad,
        y + pad,
        32.0 * dp,
        6.0 * dp,
        6.0 * dp,
    );

    let r_tab_m = flow.place(measure_pill_w(
        atlas,
        &mods.s_tab_mods,
        12.0 * dp,
        false,
        dp,
    ));
    let r_tab_r = flow.place(measure_pill_w(
        atlas,
        &mods.s_tab_resources,
        12.0 * dp,
        false,
        dp,
    ));
    let search_txt = if mods.query.is_empty() {
        mods.s_search_hint.as_str()
    } else {
        mods.query.as_str()
    };
    let r_search = flow.place(
        measure_pill_w(atlas, search_txt, 12.0 * dp, true, dp).clamp(112.0 * dp, 190.0 * dp),
    );
    let r_f_all = flow.place(measure_pill_w(
        atlas,
        &mods.s_filter_all,
        11.5 * dp,
        false,
        dp,
    ));
    let r_f_on = flow.place(measure_pill_w(
        atlas,
        &mods.s_filter_on,
        11.5 * dp,
        false,
        dp,
    ));
    let r_f_off = flow.place(measure_pill_w(
        atlas,
        &mods.s_filter_off,
        11.5 * dp,
        false,
        dp,
    ));
    let r_f_upd = flow.place(measure_pill_w(
        atlas,
        &mods.s_filter_updates,
        11.5 * dp,
        false,
        dp,
    ));
    let r_sort = flow.place(measure_pill_w(
        atlas,
        &mods.s_sort_label,
        11.5 * dp,
        false,
        dp,
    ));
    let r_upd = flow.place(measure_pill_w(
        atlas,
        &mods.s_update_btn,
        11.5 * dp,
        true,
        dp,
    ));
    let r_en_all = flow.place(measure_pill_w(
        atlas,
        &mods.s_enable_all,
        11.5 * dp,
        false,
        dp,
    ));
    let r_dis_all = flow.place(measure_pill_w(
        atlas,
        &mods.s_disable_all,
        11.5 * dp,
        false,
        dp,
    ));
    let r_view = flow.place(measure_pill_w(
        atlas,
        &mods.s_view_toggle,
        11.5 * dp,
        false,
        dp,
    ));

    let tb_h = (flow.bottom() - y) + pad;
    let tb_r = Rect::new(body_rect.x, y, body_rect.w, tb_h);
    if is_visible_y(y, tb_h, body_rect, dp) {
        list.glass(glass_spec(
            state,
            palette,
            tb_r,
            card_r,
            power,
            1.05,
            Rgba::TRANSPARENT,
            0.0,
        ));

        let (p, tm_d) = ctrl.push_hit_bounced(2000, r_tab_m, "noop:bounce", true);
        draw_pill_button(
            state,
            palette,
            tm_d,
            &mods.s_tab_mods,
            None,
            PillStyle::Selected,
            true,
            p,
            dp,
            atlas,
            list,
        );
        let (p, tr_d) = ctrl.push_hit_bounced(2001, r_tab_r, "nav:textures", true);
        draw_pill_button(
            state,
            palette,
            tr_d,
            &mods.s_tab_resources,
            None,
            PillStyle::Normal,
            true,
            p,
            dp,
            atlas,
            list,
        );
        let (p, sr_d) = ctrl.push_hit_bounced(2002, r_search, "prompt:mods.search", true);
        if let Some(clr_r) = draw_search_bar(
            state,
            palette,
            sr_d,
            &mods.query,
            &mods.s_search_hint,
            "",
            state.active_search_key == "mods",
            ctrl.ui_time,
            p,
            dp,
            atlas,
            list,
        ) {
            ctrl.push_hit(2019, clr_r, "search.clear:mods", true);
        }
        let (p, fa_d) = ctrl.push_hit_bounced(2003, r_f_all, "mods.filter:all", true);
        draw_pill_button(
            state,
            palette,
            fa_d,
            &mods.s_filter_all,
            None,
            if mods.filter == 0 {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p,
            dp,
            atlas,
            list,
        );
        let (p, fo_d) = ctrl.push_hit_bounced(2004, r_f_on, "mods.filter:on", true);
        draw_pill_button(
            state,
            palette,
            fo_d,
            &mods.s_filter_on,
            None,
            if mods.filter == 1 {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p,
            dp,
            atlas,
            list,
        );
        let (p, ff_d) = ctrl.push_hit_bounced(2005, r_f_off, "mods.filter:off", true);
        draw_pill_button(
            state,
            palette,
            ff_d,
            &mods.s_filter_off,
            None,
            if mods.filter == 2 {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(2006, r_f_upd, "mods.filter:updates", true);
        draw_pill_button(
            state,
            palette,
            r_f_upd,
            &mods.s_filter_updates,
            None,
            if mods.filter == 3 {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(2007, r_sort, "mods.sort.cycle", true);
        draw_pill_button(
            state,
            palette,
            r_sort,
            &mods.s_sort_label,
            None,
            PillStyle::Normal,
            true,
            p,
            dp,
            atlas,
            list,
        );

        let upd_style = if mods.has_pending_updates {
            PillStyle::Primary
        } else {
            PillStyle::Normal
        };
        let p = ctrl.push_hit(2008, r_upd, "mods.updateAction", mods.can_update);
        draw_pill_button(
            state,
            palette,
            r_upd,
            &mods.s_update_btn,
            Some(icon_id::DOWNLOAD),
            upd_style,
            mods.can_update,
            p,
            dp,
            atlas,
            list,
        );

        let p = ctrl.push_hit(
            2009,
            r_en_all,
            format!(
                "confirm:mods.enableAll\x1f{}\x1f{}\x1f{}\x1f0",
                mods.s_enable_all, mods.s_enable_all_msg, mods.s_enable_all
            ),
            mods.can_manage,
        );
        draw_pill_button(
            state,
            palette,
            r_en_all,
            &mods.s_enable_all,
            None,
            PillStyle::Normal,
            mods.can_manage,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(
            2010,
            r_dis_all,
            format!(
                "confirm:mods.disableAll\x1f{}\x1f{}\x1f{}\x1f1",
                mods.s_disable_all, mods.s_disable_all_msg, mods.s_disable_all
            ),
            mods.can_manage,
        );
        draw_pill_button(
            state,
            palette,
            r_dis_all,
            &mods.s_disable_all,
            None,
            PillStyle::Normal,
            mods.can_manage,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(2011, r_view, "mods.toggleView", true);
        draw_pill_button(
            state,
            palette,
            r_view,
            &mods.s_view_toggle,
            None,
            PillStyle::Normal,
            true,
            p,
            dp,
            atlas,
            list,
        );
    }
    y += tb_h + 8.0 * dp;

    if mods.items.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 176.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::MOD,
            &mods.s_empty_title,
            &mods.s_empty_desc,
            dp,
            atlas,
            list,
        );
        if mods.total_mods_unfiltered > 0 {
            let rw = measure_pill_w(atlas, &mods.s_reset_filter, 12.0 * dp, false, dp);
            let rr = Rect::new(
                er.x + (er.w - rw) * 0.5,
                er.bottom() - 44.0 * dp,
                rw,
                34.0 * dp,
            );
            let p = ctrl.push_hit(2012, rr, "mods.resetFilter", true);
            draw_pill_button(
                state,
                palette,
                rr,
                &mods.s_reset_filter,
                None,
                PillStyle::Selected,
                true,
                p,
                dp,
                atlas,
                list,
            );
        }
        return (er.bottom() - start_y) + 12.0 * dp;
    }

    // Responsive 1 / 2 / 3 column mod grid
    let body_dp = body_rect.w / dp;
    let cols = if body_dp < 500.0 {
        1
    } else if mods.compact_mode {
        2
    } else if body_dp >= 880.0 {
        3
    } else {
        2
    };
    let gap = 8.0 * dp;
    let col_w = (body_rect.w - gap * ((cols - 1) as f32)) / (cols as f32);
    let row_h = if mods.compact_mode {
        62.0 * dp
    } else {
        94.0 * dp
    };

    let mut max_bottom = y;
    for (i, m) in mods.items.iter().enumerate() {
        let col = i % cols;
        let row = i / cols;
        let cx = body_rect.x + (col as f32) * (col_w + gap);
        let cy = y + (row as f32) * (row_h + gap);
        let cr = Rect::new(cx, cy, col_w, row_h);
        max_bottom = max_bottom.max(cr.bottom());
        if !is_visible_y(cy, row_h, body_rect, dp) {
            continue;
        }

        ctrl.translation_rows.push(i);
        let base_id = 3000 + (i as u32) * 3;
        let p_card = ctrl.push_hit(base_id, cr, format!("mods.detail:{}|overview", m.id), true);

        let card_tint = if m.enabled {
            palette
                .primary
                .with_alpha(if state.dark { 0.13 } else { 0.08 })
        } else {
            Rgba::TRANSPARENT
        };
        list.glass(glass_spec(
            state, palette, cr, card_r, power, 0.85, card_tint, p_card,
        ));
        if m.enabled {
            list.rect_bordered(
                cr,
                card_r,
                power,
                Rgba::TRANSPARENT,
                palette.primary.with_alpha(0.55),
                1.2 * dp,
            );
        }

        // Left accent status bar
        let bar_h = if mods.compact_mode {
            34.0 * dp
        } else {
            52.0 * dp
        };
        let bar_r = Rect::new(
            cr.x + 8.0 * dp,
            cr.y + (row_h - bar_h) * 0.5,
            3.0 * dp,
            bar_h,
        );
        list.rect_rounded(
            bar_r,
            1.5 * dp,
            2.0,
            if m.enabled {
                palette.primary
            } else {
                palette.outline.with_alpha(0.45)
            },
        );

        // Mod icon thumbnail (real decoded .tmod PNG if cached, else crisp mod icon)
        let ico_sz = if mods.compact_mode {
            38.0 * dp
        } else {
            56.0 * dp
        };
        let ico_r = Rect::new(
            bar_r.right() + 8.0 * dp,
            cr.y + (row_h - ico_sz) * 0.5,
            ico_sz,
            ico_sz,
        );
        let ico_rad = if liquid { 12.0 * dp } else { 8.0 * dp };
        let dim_alpha = if m.enabled || m.builtin { 1.0 } else { 0.62 };
        list.rect_bordered(
            ico_r,
            ico_rad,
            power,
            Rgba::from_argb_hex(0x880a0e1c),
            if m.enabled {
                palette.primary.with_alpha(0.65)
            } else {
                palette.outline.with_alpha(0.55)
            },
            1.0 * dp,
        );
        if atlas.has_thumb(m.thumb_id) {
            list.thumb(
                ico_r,
                m.thumb_id,
                Rgba(1.0, 1.0, 1.0, dim_alpha),
                ico_rad,
                power,
                true,
            );
        } else {
            list.icon(
                center_square(ico_r, ico_sz * 0.52),
                icon_id::MOD,
                palette.primary.with_alpha(dim_alpha),
            );
        }

        // Right-side controls (Config button + Pill Toggle Switch)
        let mut right_edge = cr.right() - 10.0 * dp;
        if !m.builtin && m.error.is_empty() {
            let sw_w = if state.skin == Skin::Liquid {
                44.0 * dp
            } else {
                38.0 * dp
            };
            let sw_h = if state.skin == Skin::Liquid {
                24.0 * dp
            } else {
                22.0 * dp
            };
            let sw_r = Rect::new(right_edge - sw_w, cr.y + (row_h - sw_h) * 0.5, sw_w, sw_h);
            // Larger touch hitbox around the switch so tapping never misses
            let sw_hit = Rect::new(
                sw_r.x - 6.0 * dp,
                cr.y + 4.0 * dp,
                sw_w + 14.0 * dp,
                row_h - 8.0 * dp,
            );
            let p_sw = ctrl.push_hit(
                base_id + 1,
                sw_hit,
                format!("mods.toggle:{}|{}", m.id, if m.enabled { 0 } else { 1 }),
                mods.ready,
            );
            draw_toggle_switch(state, palette, sw_r, m.enabled, mods.ready, p_sw, dp, list);
            right_edge = sw_r.x - 8.0 * dp;

            let cfg_sz = 30.0 * dp;
            let cfg_r = Rect::new(
                right_edge - cfg_sz,
                cr.y + (row_h - cfg_sz) * 0.5,
                cfg_sz,
                cfg_sz,
            );
            let p_cfg = ctrl.push_hit(
                base_id + 2,
                cfg_r,
                format!("mods.detail:{}|config", m.id),
                true,
            );
            list.rect_bordered(
                cfg_r,
                cfg_sz * 0.5,
                2.0,
                palette
                    .on_surface
                    .with_alpha(if p_cfg > 0.0 { 0.16 } else { 0.07 }),
                palette.outline.with_alpha(0.45),
                1.0 * dp,
            );
            list.icon(
                center_square(cfg_r, 15.0 * dp),
                icon_id::SETTINGS,
                palette.on_surface_variant,
            );
            right_edge = cfg_r.x - 8.0 * dp;
        }

        // Text column: Title + optional Update badge + Meta line + Size / Error
        let tx = ico_r.right() + 10.0 * dp;
        let tw = (right_edge - tx).max(40.0 * dp);
        let title_col =
            palette
                .on_surface
                .with_alpha(if m.enabled || m.builtin { 1.0 } else { 0.72 });
        let title_y = if mods.compact_mode {
            cr.y + 11.0 * dp
        } else {
            cr.y + 13.0 * dp
        };

        let mut badge_w = 0.0f32;
        if !m.update_badge.is_empty() {
            let (bw, _) = measure_text_w(atlas, &m.update_badge, 10.0 * dp, true, 84.0 * dp);
            badge_w = (bw + 12.0 * dp).min(tw * 0.42);
            let br = Rect::new(right_edge - badge_w, title_y, badge_w, 18.0 * dp);
            draw_badge(
                br,
                &m.update_badge,
                palette.primary,
                palette.on_primary,
                10.0 * dp,
                true,
                atlas,
                list,
            );
        }

        let title_w = (tw
            - if badge_w > 0.0 {
                badge_w + 6.0 * dp
            } else {
                0.0
            })
        .max(32.0 * dp);
        list.text(
            atlas,
            &m.title,
            tx,
            title_y,
            if mods.compact_mode {
                12.5 * dp
            } else {
                13.5 * dp
            },
            true,
            title_w,
            1,
            0,
            title_col,
        );
        list.text(
            atlas,
            &m.meta,
            tx,
            title_y
                + if mods.compact_mode {
                    20.0 * dp
                } else {
                    22.0 * dp
                },
            11.0 * dp,
            false,
            tw,
            1,
            0,
            palette.on_surface_variant,
        );
        if !mods.compact_mode {
            if !m.error.is_empty() {
                list.text(
                    atlas,
                    &m.error,
                    tx,
                    title_y + 42.0 * dp,
                    10.5 * dp,
                    false,
                    tw,
                    1,
                    0,
                    palette.error,
                );
            } else if !m.size_str.is_empty() {
                list.text(
                    atlas,
                    &m.size_str,
                    tx,
                    title_y + 42.0 * dp,
                    10.5 * dp,
                    false,
                    tw,
                    1,
                    0,
                    palette.on_surface_variant.with_alpha(0.75),
                );
            }
        }
    }

    (max_bottom - start_y) + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 6. Mod Packs
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_packs(
    ctrl: &mut UiController,
    state: &UiState,
    packs: &PacksState,
    palette: &ThemePalette,
    body_rect: Rect,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    // Header + action toolbar panel
    let pad = 12.0 * dp;
    let mut flow = FlowRow::new(
        body_rect.x + pad,
        body_rect.right() - pad,
        y + 52.0 * dp,
        32.0 * dp,
        6.0 * dp,
        6.0 * dp,
    );
    let search_txt = if packs.query.is_empty() {
        packs.s_search_hint.as_str()
    } else {
        packs.query.as_str()
    };
    let r_search = flow.place(
        measure_pill_w(atlas, search_txt, 12.0 * dp, true, dp).clamp(112.0 * dp, 180.0 * dp),
    );
    let r_sort = flow.place(measure_pill_w(
        atlas,
        &packs.s_sort_label,
        11.5 * dp,
        false,
        dp,
    ));
    let r_save = flow.place(measure_pill_w(
        atlas,
        &packs.s_save_pack,
        11.5 * dp,
        true,
        dp,
    ));
    let r_share = flow.place(measure_pill_w(
        atlas,
        &packs.s_share_current,
        11.5 * dp,
        false,
        dp,
    ));
    let r_code = flow.place(measure_pill_w(
        atlas,
        &packs.s_import_code,
        11.5 * dp,
        false,
        dp,
    ));
    let r_json = flow.place(measure_pill_w(
        atlas,
        &packs.s_import_json,
        11.5 * dp,
        false,
        dp,
    ));

    let tb_h = (flow.bottom() - y) + pad;
    let tb_r = Rect::new(body_rect.x, y, body_rect.w, tb_h);
    if is_visible_y(y, tb_h, body_rect, dp) {
        list.glass(glass_spec(
            state,
            palette,
            tb_r,
            card_r,
            power,
            1.05,
            Rgba::TRANSPARENT,
            0.0,
        ));
        list.text(
            atlas,
            &packs.header_title,
            tb_r.x + pad,
            tb_r.y + 10.0 * dp,
            15.0 * dp,
            true,
            tb_r.w - pad * 2.0,
            1,
            0,
            palette.on_surface,
        );
        list.text(
            atlas,
            &packs.header_sub,
            tb_r.x + pad,
            tb_r.y + 30.0 * dp,
            11.5 * dp,
            false,
            tb_r.w - pad * 2.0,
            1,
            0,
            palette.on_surface_variant,
        );

        let (p, sr_d) = ctrl.push_hit_bounced(2200, r_search, "prompt:packs.search", true);
        if let Some(clr_r) = draw_search_bar(
            state,
            palette,
            sr_d,
            &packs.query,
            &packs.s_search_hint,
            "",
            state.active_search_key == "packs",
            ctrl.ui_time,
            p,
            dp,
            atlas,
            list,
        ) {
            ctrl.push_hit(2209, clr_r, "search.clear:packs", true);
        }
        let p = ctrl.push_hit(2201, r_sort, "packs.sort.cycle", true);
        draw_pill_button(
            state,
            palette,
            r_sort,
            &packs.s_sort_label,
            None,
            PillStyle::Normal,
            true,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(2202, r_save, "prompt:packs.save", packs.ready);
        draw_pill_button(
            state,
            palette,
            r_save,
            &packs.s_save_pack,
            Some(icon_id::PLUS),
            PillStyle::Primary,
            packs.ready,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(
            2203,
            r_share,
            "packs.shareCurrent",
            packs.ready && packs.can_share_current,
        );
        draw_pill_button(
            state,
            palette,
            r_share,
            &packs.s_share_current,
            None,
            PillStyle::Normal,
            packs.ready && packs.can_share_current,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(2204, r_code, "packs.importCode", packs.ready);
        draw_pill_button(
            state,
            palette,
            r_code,
            &packs.s_import_code,
            None,
            PillStyle::Normal,
            packs.ready,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(2205, r_json, "import:pack", packs.ready);
        draw_pill_button(
            state,
            palette,
            r_json,
            &packs.s_import_json,
            None,
            PillStyle::Normal,
            packs.ready,
            p,
            dp,
            atlas,
            list,
        );
    }
    y += tb_h + 8.0 * dp;

    if packs.items.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 168.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::FOLDER,
            &packs.s_empty_title,
            &packs.s_empty_desc,
            dp,
            atlas,
            list,
        );
        return (er.bottom() - start_y) + 12.0 * dp;
    }

    for (i, pack) in packs.items.iter().enumerate() {
        let mut bf = FlowRow::new(
            body_rect.x + 14.0 * dp,
            body_rect.right() - 14.0 * dp,
            y + 54.0 * dp,
            32.0 * dp,
            7.0 * dp,
            6.0 * dp,
        );
        let r_app = bf.place(measure_pill_w(atlas, &packs.s_apply, 11.5 * dp, false, dp));
        let r_sh = bf.place(measure_pill_w(atlas, &packs.s_share, 11.5 * dp, false, dp));
        let r_ex = bf.place(measure_pill_w(atlas, &packs.s_export, 11.5 * dp, false, dp));
        let r_det = if !pack.mods_preview.is_empty() {
            Some(bf.place(measure_pill_w(
                atlas,
                &packs.s_details,
                11.5 * dp,
                false,
                dp,
            )))
        } else {
            None
        };
        let r_del = bf.place(measure_pill_w(atlas, &packs.s_delete, 11.5 * dp, false, dp));

        let card_h = (bf.bottom() - y) + 12.0 * dp;
        let r = Rect::new(body_rect.x, y, body_rect.w, card_h);
        if is_visible_y(y, card_h, body_rect, dp) {
            list.glass(glass_spec(
                state,
                palette,
                r,
                card_r,
                power,
                0.9,
                Rgba::TRANSPARENT,
                0.0,
            ));
            list.text(
                atlas,
                &pack.name,
                r.x + 14.0 * dp,
                r.y + 11.0 * dp,
                14.5 * dp,
                true,
                r.w - 28.0 * dp,
                1,
                0,
                palette.on_surface,
            );
            list.text(
                atlas,
                &pack.subtitle,
                r.x + 14.0 * dp,
                r.y + 32.0 * dp,
                11.5 * dp,
                false,
                r.w - 28.0 * dp,
                1,
                0,
                palette.on_surface_variant,
            );

            let bid = 2300 + (i as u32) * 5;
            let p = ctrl.push_hit(
                bid,
                r_app,
                format!(
                    "confirm:packs.apply:{}\x1f{}\x1f{}\x1f{}\x1f0",
                    pack.name, pack.name, packs.s_apply_msg, packs.s_apply
                ),
                packs.ready,
            );
            draw_pill_button(
                state,
                palette,
                r_app,
                &packs.s_apply,
                None,
                PillStyle::Primary,
                packs.ready,
                p,
                dp,
                atlas,
                list,
            );
            let p = ctrl.push_hit(
                bid + 1,
                r_sh,
                format!("packs.share:{}", pack.name),
                packs.ready && pack.mod_count > 0,
            );
            draw_pill_button(
                state,
                palette,
                r_sh,
                &packs.s_share,
                None,
                PillStyle::Normal,
                packs.ready && pack.mod_count > 0,
                p,
                dp,
                atlas,
                list,
            );
            let p = ctrl.push_hit(
                bid + 2,
                r_ex,
                format!("packs.export:{}", pack.name),
                packs.ready,
            );
            draw_pill_button(
                state,
                palette,
                r_ex,
                &packs.s_export,
                None,
                PillStyle::Normal,
                packs.ready,
                p,
                dp,
                atlas,
                list,
            );
            if let Some(rd) = r_det {
                let p = ctrl.push_hit(
                    bid + 3,
                    rd,
                    format!("info:{}\x1f{}", pack.name, pack.mods_preview),
                    true,
                );
                draw_pill_button(
                    state,
                    palette,
                    rd,
                    &packs.s_details,
                    None,
                    PillStyle::Normal,
                    true,
                    p,
                    dp,
                    atlas,
                    list,
                );
            }
            let p = ctrl.push_hit(
                bid + 4,
                r_del,
                format!(
                    "confirm:packs.delete:{}\x1f{}\x1f{}\x1f{}\x1f1",
                    pack.name, pack.name, packs.s_delete_msg, packs.s_delete
                ),
                packs.ready,
            );
            draw_pill_button(
                state,
                palette,
                r_del,
                &packs.s_delete,
                None,
                PillStyle::Destructive,
                packs.ready,
                p,
                dp,
                atlas,
                list,
            );
        }
        y += card_h + 8.0 * dp;
    }

    y - start_y + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 8. Local Resource Packs (Textures)
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_textures(
    ctrl: &mut UiController,
    state: &UiState,
    tex: &TexturesState,
    palette: &ThemePalette,
    body_rect: Rect,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    let pad = 10.0 * dp;
    let mut flow = FlowRow::new(
        body_rect.x + pad,
        body_rect.right() - pad,
        y + pad,
        34.0 * dp,
        6.0 * dp,
        6.0 * dp,
    );
    let r_tm = flow.place(measure_pill_w(atlas, &tex.s_tab_mods, 12.0 * dp, false, dp));
    let r_tr = flow.place(measure_pill_w(
        atlas,
        &tex.s_tab_resources,
        12.0 * dp,
        false,
        dp,
    ));
    let search_txt = if tex.query.is_empty() {
        tex.s_search_hint.as_str()
    } else {
        tex.query.as_str()
    };
    let r_srch = flow.place(
        measure_pill_w(atlas, search_txt, 12.0 * dp, true, dp).clamp(112.0 * dp, 180.0 * dp),
    );
    let r_imp = flow.place(measure_pill_w(
        atlas,
        &tex.s_import_btn,
        12.0 * dp,
        true,
        dp,
    ));
    let r_ref = flow.place(measure_pill_w(atlas, &tex.s_refresh, 12.0 * dp, true, dp));

    let tb_h = (flow.bottom() - y) + pad;
    let tb_r = Rect::new(body_rect.x, y, body_rect.w, tb_h);
    if is_visible_y(y, tb_h, body_rect, dp) {
        list.glass(glass_spec(
            state,
            palette,
            tb_r,
            card_r,
            power,
            1.05,
            Rgba::TRANSPARENT,
            0.0,
        ));
        let (p, tm_d) = ctrl.push_hit_bounced(2600, r_tm, "nav:manage", true);
        draw_pill_button(
            state,
            palette,
            tm_d,
            &tex.s_tab_mods,
            None,
            PillStyle::Normal,
            true,
            p,
            dp,
            atlas,
            list,
        );
        let (p, tr_d) = ctrl.push_hit_bounced(2601, r_tr, "noop:bounce", true);
        draw_pill_button(
            state,
            palette,
            tr_d,
            &tex.s_tab_resources,
            None,
            PillStyle::Selected,
            true,
            p,
            dp,
            atlas,
            list,
        );
        let (p, sr_d) = ctrl.push_hit_bounced(2602, r_srch, "prompt:textures.search", true);
        if let Some(clr_r) = draw_search_bar(
            state,
            palette,
            sr_d,
            &tex.query,
            &tex.s_search_hint,
            "",
            state.active_search_key == "textures",
            ctrl.ui_time,
            p,
            dp,
            atlas,
            list,
        ) {
            ctrl.push_hit(2609, clr_r, "search.clear:textures", true);
        }
        let p = ctrl.push_hit(2603, r_imp, "import:texture", tex.ready);
        draw_pill_button(
            state,
            palette,
            r_imp,
            &tex.s_import_btn,
            Some(icon_id::DOWNLOAD),
            PillStyle::Primary,
            tex.ready,
            p,
            dp,
            atlas,
            list,
        );
        let p = ctrl.push_hit(2604, r_ref, "textures.refresh", !tex.loading);
        draw_pill_button(
            state,
            palette,
            r_ref,
            &tex.s_refresh,
            Some(icon_id::RESET),
            PillStyle::Normal,
            !tex.loading,
            p,
            dp,
            atlas,
            list,
        );
    }
    y += tb_h + 8.0 * dp;

    if !tex.error.is_empty() {
        list.text(
            atlas,
            &tex.error,
            body_rect.x + 6.0 * dp,
            y,
            12.0 * dp,
            false,
            body_rect.w - 12.0 * dp,
            2,
            0,
            palette.error,
        );
        y += 26.0 * dp;
    }

    if tex.items.is_empty() && !tex.loading {
        let er = Rect::new(body_rect.x, y, body_rect.w, 160.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::WALLPAPER,
            &tex.s_empty,
            "",
            dp,
            atlas,
            list,
        );
        return (er.bottom() - start_y) + 12.0 * dp;
    }

    for (i, item) in tex.items.iter().enumerate() {
        let row_h = 104.0 * dp;
        let r = Rect::new(body_rect.x, y, body_rect.w, row_h);
        if is_visible_y(y, row_h, body_rect, dp) {
            ctrl.translation_rows.push(i);
            list.glass(glass_spec(
                state,
                palette,
                r,
                card_r,
                power,
                0.9,
                Rgba::TRANSPARENT,
                0.0,
            ));
            let ico_sz = 44.0 * dp;
            let ico_r = Rect::new(r.x + 14.0 * dp, r.y + 12.0 * dp, ico_sz, ico_sz);
            list.rect_rounded(ico_r, 12.0 * dp, power, palette.selected.with_alpha(0.65));
            if atlas.has_thumb(item.thumb_id) {
                list.thumb(ico_r, item.thumb_id, Rgba::WHITE, 12.0 * dp, power, true);
            } else {
                list.icon(
                    center_square(ico_r, 22.0 * dp),
                    icon_id::WALLPAPER,
                    palette.primary,
                );
            }
            let tx = ico_r.right() + 12.0 * dp;
            let tw = (r.right() - 14.0 * dp - tx).max(60.0 * dp);
            list.text(
                atlas,
                &item.title,
                tx,
                r.y + 12.0 * dp,
                14.0 * dp,
                true,
                tw,
                1,
                0,
                palette.on_surface,
            );
            list.text(
                atlas,
                &item.summary,
                tx,
                r.y + 33.0 * dp,
                11.5 * dp,
                false,
                tw,
                1,
                0,
                palette.on_surface_variant,
            );

            let act_y = r.bottom() - 40.0 * dp;
            let bid = 2700 + (i as u32) * 3;
            let dw = measure_pill_w(atlas, &tex.s_details, 11.5 * dp, false, dp);
            let dr = Rect::new(r.x + 14.0 * dp, act_y, dw, 30.0 * dp);
            let p = ctrl.push_hit(
                bid,
                dr,
                format!("info:{}\x1f{}", item.title, item.description),
                true,
            );
            draw_pill_button(
                state,
                palette,
                dr,
                &tex.s_details,
                None,
                PillStyle::Normal,
                true,
                p,
                dp,
                atlas,
                list,
            );

            let in_game = !item.archived;
            let (lw, _) = measure_text_w(atlas, &tex.s_in_game_lbl, 11.5 * dp, false, 140.0 * dp);
            let tog_x = dr.right() + 12.0 * dp;
            list.text(
                atlas,
                &tex.s_in_game_lbl,
                tog_x,
                act_y + 7.0 * dp,
                11.5 * dp,
                false,
                lw + 4.0 * dp,
                1,
                0,
                palette.on_surface,
            );
            let sw_w = if state.skin == Skin::Liquid {
                44.0 * dp
            } else {
                38.0 * dp
            };
            let sw_h = if state.skin == Skin::Liquid {
                24.0 * dp
            } else {
                22.0 * dp
            };
            let sw_r = Rect::new(tog_x + lw + 8.0 * dp, act_y + 3.0 * dp, sw_w, sw_h);
            let sw_act = format!(
                "textures.manage:{}|{}|{}",
                item.file,
                if item.archived { 1 } else { 0 },
                if in_game { "archive" } else { "restore" }
            );
            let p_sw = ctrl.push_hit(bid + 1, sw_r.inset(-4.0 * dp, -4.0 * dp), sw_act, tex.ready);
            draw_toggle_switch(state, palette, sw_r, in_game, tex.ready, p_sw, dp, list);

            let del_w = measure_pill_w(atlas, &tex.s_delete, 11.5 * dp, false, dp);
            let del_r = Rect::new(r.right() - 14.0 * dp - del_w, act_y, del_w, 30.0 * dp);
            let del_act = format!(
                "confirm:textures.manage:{}|{}|delete\x1f{}\x1f{}\x1f{}\x1f1",
                item.file,
                if item.archived { 1 } else { 0 },
                item.title,
                tex.s_delete_msg,
                tex.s_delete
            );
            let p = ctrl.push_hit(bid + 2, del_r, del_act, tex.ready);
            draw_pill_button(
                state,
                palette,
                del_r,
                &tex.s_delete,
                None,
                PillStyle::Destructive,
                tex.ready,
                p,
                dp,
                atlas,
                list,
            );
        }
        y += row_h + 8.0 * dp;
    }

    y - start_y + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 9. Save Backups
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_backups(
    ctrl: &mut UiController,
    state: &UiState,
    bk: &BackupsState,
    palette: &ThemePalette,
    body_rect: Rect,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    let mut flow = FlowRow::new(
        body_rect.x,
        body_rect.right(),
        y,
        36.0 * dp,
        8.0 * dp,
        6.0 * dp,
    );
    let r_cr = flow.place(measure_pill_w(atlas, &bk.s_create, 12.0 * dp, true, dp));
    let r_im = flow.place(measure_pill_w(atlas, &bk.s_import, 12.0 * dp, true, dp));
    let r_rf = flow.place(measure_pill_w(atlas, &bk.s_refresh, 12.0 * dp, true, dp));
    let p = ctrl.push_hit(2800, r_cr, "backups.create", bk.ready);
    draw_pill_button(
        state,
        palette,
        r_cr,
        &bk.s_create,
        Some(icon_id::PLUS),
        PillStyle::Primary,
        bk.ready,
        p,
        dp,
        atlas,
        list,
    );
    let p = ctrl.push_hit(2801, r_im, "import:backup-import", bk.ready);
    draw_pill_button(
        state,
        palette,
        r_im,
        &bk.s_import,
        Some(icon_id::DOWNLOAD),
        PillStyle::Normal,
        bk.ready,
        p,
        dp,
        atlas,
        list,
    );
    let p = ctrl.push_hit(2802, r_rf, "backups.refresh", bk.ready);
    draw_pill_button(
        state,
        palette,
        r_rf,
        &bk.s_refresh,
        Some(icon_id::RESET),
        PillStyle::Normal,
        bk.ready,
        p,
        dp,
        atlas,
        list,
    );
    y = flow.bottom() + 10.0 * dp;

    if !bk.error.is_empty() {
        list.text(
            atlas,
            &bk.error,
            body_rect.x + 6.0 * dp,
            y,
            12.0 * dp,
            false,
            body_rect.w - 12.0 * dp,
            2,
            0,
            palette.error,
        );
        y += 26.0 * dp;
    }

    if bk.items.is_empty() && !bk.loading {
        let er = Rect::new(body_rect.x, y, body_rect.w, 160.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::FOLDER,
            &bk.s_empty,
            "",
            dp,
            atlas,
            list,
        );
        return (er.bottom() - start_y) + 12.0 * dp;
    }

    for (i, item) in bk.items.iter().enumerate() {
        let row_h = 94.0 * dp;
        let r = Rect::new(body_rect.x, y, body_rect.w, row_h);
        if is_visible_y(y, row_h, body_rect, dp) {
            list.glass(glass_spec(
                state,
                palette,
                r,
                card_r,
                power,
                0.9,
                Rgba::TRANSPARENT,
                0.0,
            ));
            list.text(
                atlas,
                &item.title,
                r.x + 14.0 * dp,
                r.y + 12.0 * dp,
                14.0 * dp,
                true,
                r.w - 28.0 * dp,
                1,
                0,
                palette.on_surface,
            );
            list.text(
                atlas,
                &item.size_str,
                r.x + 14.0 * dp,
                r.y + 33.0 * dp,
                11.5 * dp,
                false,
                r.w - 28.0 * dp,
                1,
                0,
                palette.on_surface_variant,
            );

            let by = r.bottom() - 40.0 * dp;
            let bid = 2850 + (i as u32) * 3;
            let rw = measure_pill_w(atlas, &bk.s_restore, 11.5 * dp, false, dp);
            let rr = Rect::new(r.x + 14.0 * dp, by, rw, 30.0 * dp);
            let p = ctrl.push_hit(
                bid,
                rr,
                format!(
                    "confirm:backups.restore:{}\x1f{}\x1f{}\x1f{}\x1f0",
                    item.id, item.title, bk.s_restore_msg, bk.s_restore
                ),
                bk.ready,
            );
            draw_pill_button(
                state,
                palette,
                rr,
                &bk.s_restore,
                None,
                PillStyle::Primary,
                bk.ready,
                p,
                dp,
                atlas,
                list,
            );

            let ew = measure_pill_w(atlas, &bk.s_export, 11.5 * dp, true, dp);
            let er = Rect::new(rr.right() + 8.0 * dp, by, ew, 30.0 * dp);
            let p = ctrl.push_hit(bid + 1, er, format!("backups.export:{}", item.id), bk.ready);
            draw_pill_button(
                state,
                palette,
                er,
                &bk.s_export,
                Some(icon_id::EXPORT),
                PillStyle::Normal,
                bk.ready,
                p,
                dp,
                atlas,
                list,
            );

            let dw = measure_pill_w(atlas, &bk.s_delete, 11.5 * dp, false, dp);
            let dr = Rect::new(er.right() + 8.0 * dp, by, dw, 30.0 * dp);
            let p = ctrl.push_hit(
                bid + 2,
                dr,
                format!(
                    "confirm:backups.delete:{}\x1f{}\x1f{}\x1f{}\x1f1",
                    item.id, item.title, bk.s_delete_msg, bk.s_delete
                ),
                bk.ready,
            );
            draw_pill_button(
                state,
                palette,
                dr,
                &bk.s_delete,
                None,
                PillStyle::Destructive,
                bk.ready,
                p,
                dp,
                atlas,
                list,
            );
        }
        y += row_h + 8.0 * dp;
    }

    y - start_y + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 10. File Import Hub
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
fn build_files(
    ctrl: &mut UiController,
    state: &UiState,
    files: &FilesState,
    palette: &ThemePalette,
    body_rect: Rect,
    portrait: bool,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 20.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let cols = if portrait { 1 } else { 2 };
    let gap = 10.0 * dp;
    let col_w = (body_rect.w - gap * ((cols - 1) as f32)) / (cols as f32);
    let row_h = 62.0 * dp;
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut max_bottom = start_y;

    for (i, item) in files.items.iter().enumerate() {
        let col = i % cols;
        let row = i / cols;
        let cx = body_rect.x + (col as f32) * (col_w + gap);
        let cy = start_y + (row as f32) * (row_h + gap);
        let r = Rect::new(cx, cy, col_w, row_h);
        max_bottom = max_bottom.max(r.bottom());
        if !is_visible_y(cy, row_h, body_rect, dp) {
            continue;
        }
        let p = ctrl.push_hit(
            2900 + i as u32,
            r,
            format!("import:{}", item.kind),
            item.enabled,
        );
        list.glass(glass_spec(
            state,
            palette,
            r,
            card_r,
            power,
            0.9,
            Rgba::TRANSPARENT,
            p,
        ));

        let alpha = if item.enabled { 1.0 } else { 0.45 };
        let ico_r = Rect::new(
            r.x + 14.0 * dp,
            r.y + (row_h - 36.0 * dp) * 0.5,
            36.0 * dp,
            36.0 * dp,
        );
        list.rect_rounded(
            ico_r,
            11.0 * dp,
            power,
            palette.selected.with_alpha(0.65 * alpha),
        );
        list.icon(
            center_square(ico_r, 18.0 * dp),
            icon_id::FOLDER,
            palette.primary.with_alpha(alpha),
        );
        list.text(
            atlas,
            &item.label,
            ico_r.right() + 12.0 * dp,
            r.y + (row_h - 18.0 * dp) * 0.5,
            13.5 * dp,
            true,
            (r.right() - 36.0 * dp - ico_r.right()).max(40.0 * dp),
            1,
            0,
            palette.on_surface.with_alpha(alpha),
        );
        list.icon(
            Rect::new(
                r.right() - 24.0 * dp,
                r.y + (row_h - 13.0 * dp) * 0.5,
                13.0 * dp,
                13.0 * dp,
            ),
            icon_id::CHEVRON,
            palette.primary.with_alpha(alpha),
        );
    }

    (max_bottom - start_y) + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 11. Game & Mod Patches
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
pub(crate) fn build_patches(
    ctrl: &mut UiController,
    state: &UiState,
    patches: &PatchesState,
    palette: &ThemePalette,
    body_rect: Rect,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    let mut flow = FlowRow::new(
        body_rect.x,
        body_rect.right(),
        y,
        36.0 * dp,
        8.0 * dp,
        6.0 * dp,
    );
    let r_g = flow.place(measure_pill_w(
        atlas,
        &patches.s_tab_game,
        12.0 * dp,
        false,
        dp,
    ));
    let r_m = flow.place(measure_pill_w(
        atlas,
        &patches.s_tab_mod,
        12.0 * dp,
        false,
        dp,
    ));
    let r_i = flow.place(measure_pill_w(
        atlas,
        &patches.s_import_patch,
        12.0 * dp,
        true,
        dp,
    ));

    let p = ctrl.push_hit(2950, r_g, "patches.scope:game", true);
    draw_pill_button(
        state,
        palette,
        r_g,
        &patches.s_tab_game,
        None,
        if patches.scope == 0 {
            PillStyle::Selected
        } else {
            PillStyle::Normal
        },
        true,
        p,
        dp,
        atlas,
        list,
    );
    let p = ctrl.push_hit(2951, r_m, "patches.scope:mod", true);
    draw_pill_button(
        state,
        palette,
        r_m,
        &patches.s_tab_mod,
        None,
        if patches.scope == 1 {
            PillStyle::Selected
        } else {
            PillStyle::Normal
        },
        true,
        p,
        dp,
        atlas,
        list,
    );
    let p = ctrl.push_hit(2952, r_i, "import:patch", !state.busy);
    draw_pill_button(
        state,
        palette,
        r_i,
        &patches.s_import_patch,
        Some(icon_id::PLUS),
        PillStyle::Normal,
        !state.busy,
        p,
        dp,
        atlas,
        list,
    );
    y = flow.bottom() + 10.0 * dp;

    if patches.items.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 160.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::PATCH,
            &patches.s_empty_title,
            &patches.s_empty_desc,
            dp,
            atlas,
            list,
        );
        return (er.bottom() - start_y) + 12.0 * dp;
    }

    for (i, item) in patches.items.iter().enumerate() {
        let row_h = 98.0 * dp;
        let r = Rect::new(body_rect.x, y, body_rect.w, row_h);
        if is_visible_y(y, row_h, body_rect, dp) {
            list.glass(glass_spec(
                state,
                palette,
                r,
                card_r,
                power,
                0.9,
                Rgba::TRANSPARENT,
                0.0,
            ));
            let ico_sz = 42.0 * dp;
            let ico_r = Rect::new(
                r.x + 14.0 * dp,
                r.y + (row_h - ico_sz) * 0.5,
                ico_sz,
                ico_sz,
            );
            list.rect_rounded(ico_r, 12.0 * dp, power, palette.selected.with_alpha(0.65));
            if atlas.has_thumb(item.thumb_id) {
                list.thumb(ico_r, item.thumb_id, Rgba::WHITE, 12.0 * dp, power, true);
            } else {
                list.icon(
                    center_square(ico_r, 20.0 * dp),
                    icon_id::PATCH,
                    palette.primary,
                );
            }

            let sw = measure_pill_w(atlas, &patches.s_settings_btn, 12.0 * dp, false, dp);
            let sr = Rect::new(
                r.right() - 14.0 * dp - sw,
                r.y + (row_h - 34.0 * dp) * 0.5,
                sw,
                34.0 * dp,
            );
            let p = ctrl.push_hit(
                2960 + i as u32,
                sr,
                format!("patches.settings:{}", item.id),
                true,
            );
            draw_pill_button(
                state,
                palette,
                sr,
                &patches.s_settings_btn,
                None,
                PillStyle::Normal,
                true,
                p,
                dp,
                atlas,
                list,
            );

            let tx = ico_r.right() + 12.0 * dp;
            let tw = (sr.x - tx - 10.0 * dp).max(60.0 * dp);
            let (title_w, _) = list.text(
                atlas,
                &item.title,
                tx,
                r.y + 11.0 * dp,
                13.5 * dp,
                true,
                tw * 0.72,
                1,
                0,
                palette.on_surface,
            );
            if !item.status_badge.is_empty() {
                let (bw, _) = measure_text_w(atlas, &item.status_badge, 10.0 * dp, true, 90.0 * dp);
                let br = Rect::new(
                    (tx + title_w + 6.0 * dp).min(sr.x - bw - 18.0 * dp),
                    r.y + 10.0 * dp,
                    bw + 12.0 * dp,
                    18.0 * dp,
                );
                let (bf, bc) = if item.enabled || item.required {
                    (palette.success.with_alpha(0.20), palette.success)
                } else {
                    (
                        palette.on_surface.with_alpha(0.10),
                        palette.on_surface_variant,
                    )
                };
                draw_badge(br, &item.status_badge, bf, bc, 10.0 * dp, true, atlas, list);
            }
            list.text(
                atlas,
                &item.description,
                tx,
                r.y + 34.0 * dp,
                11.5 * dp,
                false,
                tw,
                2,
                0,
                palette.on_surface_variant,
            );
            if !item.meta_line.is_empty() {
                list.text(
                    atlas,
                    &item.meta_line,
                    tx,
                    r.y + 68.0 * dp,
                    10.5 * dp,
                    false,
                    tw,
                    1,
                    0,
                    palette.on_surface_variant.with_alpha(0.8),
                );
            }
        }
        y += row_h + 8.0 * dp;
    }

    if !patches.s_footer_note.is_empty() {
        list.text(
            atlas,
            &patches.s_footer_note,
            body_rect.x + 6.0 * dp,
            y + 4.0 * dp,
            11.5 * dp,
            false,
            body_rect.w - 12.0 * dp,
            1,
            0,
            palette.on_surface_variant,
        );
        y += 26.0 * dp;
    }

    y - start_y + 12.0 * dp
}
