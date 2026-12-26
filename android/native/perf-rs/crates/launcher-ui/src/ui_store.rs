//! Phase 4 Native Rust OpenGL ES 3.0 Store, Workshop, Downloads, Mod Projects & Notice Screens.

use crate::atlas::TextureAtlas;
use crate::renderer::{DrawList, Rect};
use crate::state::*;
use crate::ui_home::UiController;
use crate::ui_widgets::*;

struct Flow {
    start_x: f32,
    max_x: f32,
    x: f32,
    y: f32,
    row_h: f32,
    gap_x: f32,
    gap_y: f32,
}

impl Flow {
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
        let cw = w.min((self.max_x - self.start_x).max(40.0));
        if self.x > self.start_x + 0.5 && self.x + cw > self.max_x {
            self.x = self.start_x;
            self.y += self.row_h + self.gap_y;
        }
        let r = Rect::new(self.x, self.y, cw, self.row_h);
        self.x += cw + self.gap_x;
        r
    }
    fn bottom(&self) -> f32 {
        self.y + self.row_h
    }
}

fn is_visible_y(y: f32, h: f32, vp: Rect, dp: f32) -> bool {
    let m = 150.0 * dp;
    y + h >= vp.y - m && y <= vp.bottom() + m
}

fn btn_style(code: u8) -> PillStyle {
    match code {
        1 => PillStyle::Primary,
        2 => PillStyle::Selected,
        3 => PillStyle::Destructive,
        _ => PillStyle::Normal,
    }
}

// ---------------------------------------------------------------------------
// 1. Steam Workshop Browser (Mods + Resource Packs / Worlds)
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
pub fn build_workshop(
    ctrl: &mut UiController,
    state: &UiState,
    ws: &WorkshopState,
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
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    // Header Panel (Search bar + Count + Filter toggle + Optional collapsible filter pills)
    let pad = 10.0 * dp;
    let mut hdr_h = pad * 2.0 + 36.0 * dp;
    let mut chip_rects: Vec<Rect> = Vec::new();
    let mut reset_rect: Option<Rect> = None;

    if ws.filters_open && !ws.filter_chips.is_empty() {
        let mut fl = Flow::new(
            body_rect.x + pad,
            body_rect.right() - pad,
            y + pad + 44.0 * dp,
            32.0 * dp,
            6.0 * dp,
            6.0 * dp,
        );
        for ch in &ws.filter_chips {
            chip_rects.push(fl.place(measure_pill_w(atlas, &ch.label, 11.5 * dp, false, dp)));
        }
        if !ws.s_reset.is_empty() {
            reset_rect = Some(fl.place(measure_pill_w(atlas, &ws.s_reset, 11.5 * dp, false, dp)));
        }
        hdr_h = (fl.bottom() - y) + pad;
    }

    let hdr_r = Rect::new(body_rect.x, y, body_rect.w, hdr_h);
    if is_visible_y(y, hdr_h, body_rect, dp) {
        list.glass(glass_spec(
            state,
            palette,
            hdr_r,
            card_r,
            power,
            0.9,
            Rgba::TRANSPARENT,
            0.0,
        ));
        let row_y = y + pad;
        let filt_w = measure_pill_w(atlas, &ws.s_filters_btn, 12.0 * dp, true, dp);
        let filt_r = Rect::new(hdr_r.right() - pad - filt_w, row_y, filt_w, 36.0 * dp);
        let srch_w = (filt_r.x - (hdr_r.x + pad) - 8.0 * dp).max(120.0 * dp);
        let srch_r = Rect::new(hdr_r.x + pad, row_y, srch_w, 36.0 * dp);

        let (p_srch, srch_d) = ctrl.push_hit_bounced(6000, srch_r, "prompt:workshop.search", true);
        if let Some(clr_r) = draw_search_bar(
            state,
            palette,
            srch_d,
            &ws.query,
            &ws.s_search_hint,
            &ws.count_text,
            state.active_search_key == "workshop",
            ctrl.ui_time,
            p_srch,
            dp,
            atlas,
            list,
        ) {
            ctrl.push_hit(6005, clr_r, "search.clear:workshop", true);
        }

        let p_fl = ctrl.push_hit(6001, filt_r, "workshop.toggleFilters", true);
        draw_pill_button(
            state,
            palette,
            filt_r,
            &ws.s_filters_btn,
            Some(icon_id::SLIDERS),
            if ws.filters_open {
                PillStyle::Selected
            } else {
                PillStyle::Normal
            },
            true,
            p_fl,
            dp,
            atlas,
            list,
        );

        if ws.filters_open {
            for (i, (ch, cr)) in ws.filter_chips.iter().zip(chip_rects.iter()).enumerate() {
                let p = ctrl.push_hit(6010 + i as u32, *cr, ch.action.as_str(), ch.enabled);
                draw_pill_button(
                    state,
                    palette,
                    *cr,
                    &ch.label,
                    None,
                    if ch.selected {
                        PillStyle::Selected
                    } else {
                        PillStyle::Normal
                    },
                    ch.enabled,
                    p,
                    dp,
                    atlas,
                    list,
                );
            }
            if let Some(rr) = reset_rect {
                let p = ctrl.push_hit(6050, rr, "workshop.resetFilters", true);
                draw_pill_button(
                    state,
                    palette,
                    rr,
                    &ws.s_reset,
                    None,
                    PillStyle::Primary,
                    true,
                    p,
                    dp,
                    atlas,
                    list,
                );
            }
        }
    }
    y += hdr_h + 10.0 * dp;

    // Responsive 1 / 2 / 3 column visual banner card grid
    let cols: usize = if portrait || body_rect.w < 500.0 * dp {
        1
    } else if body_rect.w >= 860.0 * dp {
        3
    } else {
        2
    };
    let gap = 10.0 * dp;
    let cw = (body_rect.w - gap * (cols.saturating_sub(1) as f32)) / (cols as f32);
    let banner_h = if cols == 1 {
        104.0 * dp
    } else if cols == 3 {
        108.0 * dp
    } else {
        100.0 * dp
    };
    let foot_h = 44.0 * dp;
    let card_h = banner_h + foot_h;

    if !ws.items.is_empty() {
        let mut max_b = y;
        for (i, item) in ws.items.iter().enumerate() {
            let col = i % cols;
            let row = i / cols;
            let cx = body_rect.x + (col as f32) * (cw + gap);
            let cy = y + (row as f32) * (card_h + gap);
            let cr = Rect::new(cx, cy, cw, card_h);
            max_b = max_b.max(cr.bottom());
            if !is_visible_y(cy, card_h, body_rect, dp) {
                continue;
            }

            ctrl.translation_rows.push(i);
            let base_id = 6100 + (i as u32) * 2;
            let p_card = ctrl.push_hit(base_id, cr, format!("workshop.detail:{}", item.id), true);
            list.glass(glass_spec(
                state,
                palette,
                cr,
                card_r,
                power,
                0.85,
                Rgba::TRANSPARENT,
                p_card,
            ));

            // Visual Banner Top Half
            let br = Rect::new(cr.x, cr.y, cr.w, banner_h);
            list.push_scissor(br);
            list.rect_rounded(br, card_r, power, Rgba::from_rgb_hex(0x0b1220, 1.0));
            if item.banner_thumb_id != 0 && atlas.has_thumb(item.banner_thumb_id) {
                list.thumb(br, item.banner_thumb_id, Rgba::WHITE, card_r, power, true);
            }
            // Dark readable gradient scrim over banner
            list.gradient3(
                br,
                card_r,
                Rgba::from_argb_hex(0x28080c18),
                Rgba::from_argb_hex(0x88080c18),
                Rgba::from_argb_hex(0xe0080c18),
                1.0,
            );

            // Top badges: Votes (left), Comments & Right Pill (right)
            let bpad = 8.0 * dp;
            if !item.votes_badge.is_empty() {
                let vw = measure_text_w(atlas, &item.votes_badge, 10.0 * dp, true, 90.0 * dp).0
                    + 12.0 * dp;
                draw_badge(
                    Rect::new(br.x + bpad, br.y + bpad, vw, 19.0 * dp),
                    &item.votes_badge,
                    Rgba::from_argb_hex(0xbd080c18),
                    Rgba::WHITE,
                    10.0 * dp,
                    true,
                    atlas,
                    list,
                );
            }
            let mut rx = br.right() - bpad;
            if !item.right_badge.is_empty() {
                let rw = measure_text_w(atlas, &item.right_badge, 10.0 * dp, false, 110.0 * dp).0
                    + 12.0 * dp;
                rx -= rw;
                draw_badge(
                    Rect::new(rx, br.y + bpad, rw, 19.0 * dp),
                    &item.right_badge,
                    Rgba::from_argb_hex(0xbd080c18),
                    Rgba::from_rgb_hex(0xcbd5e1, 1.0),
                    10.0 * dp,
                    false,
                    atlas,
                    list,
                );
                rx -= 5.0 * dp;
            }
            if !item.comments_badge.is_empty() {
                let cmw = measure_text_w(atlas, &item.comments_badge, 10.0 * dp, false, 80.0 * dp)
                    .0
                    + 12.0 * dp;
                rx -= cmw;
                draw_badge(
                    Rect::new(rx, br.y + bpad, cmw, 19.0 * dp),
                    &item.comments_badge,
                    Rgba::from_argb_hex(0xbd080c18),
                    Rgba::from_rgb_hex(0xe2e8f0, 1.0),
                    10.0 * dp,
                    false,
                    atlas,
                    list,
                );
            }

            // Bottom Banner Icon + Title + Author/Tags
            let isz = 34.0 * dp;
            let ir = Rect::new(br.x + bpad, br.bottom() - bpad - isz, isz, isz);
            list.rect_bordered(
                ir,
                8.0 * dp,
                2.0,
                Rgba::from_rgb_hex(0x111827, 0.9),
                Rgba::WHITE.with_alpha(0.35),
                1.0 * dp,
            );
            if item.icon_thumb_id != 0 && atlas.has_thumb(item.icon_thumb_id) {
                list.thumb(ir, item.icon_thumb_id, Rgba::WHITE, 8.0 * dp, 2.0, true);
            } else {
                list.icon(
                    center_square(ir, 18.0 * dp),
                    if ws.is_mod {
                        icon_id::MOD
                    } else {
                        icon_id::WALLPAPER
                    },
                    palette.primary,
                );
            }
            let tx = ir.right() + 8.0 * dp;
            let tw = (br.right() - bpad - tx).max(60.0 * dp);
            list.text(
                atlas,
                &item.title,
                tx,
                ir.y,
                13.0 * dp,
                true,
                tw,
                1,
                0,
                Rgba::WHITE,
            );
            list.text(
                atlas,
                &item.subtitle,
                tx,
                ir.y + 18.0 * dp,
                10.5 * dp,
                false,
                tw,
                1,
                0,
                Rgba::WHITE.with_alpha(0.80),
            );
            list.pop_scissor();

            // Footer: Subscribers · Side + Install Button
            let fy = br.bottom();
            let mut meta_max_w = cr.w - 20.0 * dp;
            if !item.install_label.is_empty() {
                let iw = measure_pill_w(atlas, &item.install_label, 11.5 * dp, false, dp)
                    .min(116.0 * dp);
                let btn_r = Rect::new(
                    cr.right() - 8.0 * dp - iw,
                    fy + (foot_h - 30.0 * dp) * 0.5,
                    iw,
                    30.0 * dp,
                );
                let p_inst = ctrl.push_hit(
                    base_id + 1,
                    btn_r,
                    item.install_action.as_str(),
                    item.install_enabled,
                );
                let st = match item.install_state {
                    0 => PillStyle::Primary,
                    1 => PillStyle::Selected,
                    _ => PillStyle::Normal,
                };
                draw_pill_button(
                    state,
                    palette,
                    btn_r,
                    &item.install_label,
                    None,
                    st,
                    item.install_enabled,
                    p_inst,
                    dp,
                    atlas,
                    list,
                );
                meta_max_w = (btn_r.x - cr.x - 16.0 * dp).max(40.0 * dp);
            }
            let (_, fh) = measure_text_w(atlas, &item.foot_meta, 11.5 * dp, false, meta_max_w);
            list.text(
                atlas,
                &item.foot_meta,
                cr.x + 10.0 * dp,
                fy + (foot_h - fh) * 0.5,
                11.5 * dp,
                false,
                meta_max_w,
                1,
                0,
                palette.on_surface_variant,
            );
        }
        y = max_b + 12.0 * dp;
    }

    // Status / Error / Load More / Empty State
    if ws.loading {
        let lr = Rect::new(body_rect.x, y, body_rect.w, 44.0 * dp);
        list.glass(glass_spec(
            state,
            palette,
            lr,
            card_r,
            power,
            0.85,
            Rgba::TRANSPARENT,
            0.0,
        ));
        list.text(
            atlas,
            &ws.s_loading,
            lr.x + 14.0 * dp,
            lr.y + 13.0 * dp,
            12.5 * dp,
            false,
            lr.w - 28.0 * dp,
            1,
            0,
            palette.primary,
        );
        y += 52.0 * dp;
    } else if !ws.error.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 60.0 * dp);
        list.glass(glass_spec(
            state,
            palette,
            er,
            card_r,
            power,
            0.85,
            Rgba::TRANSPARENT,
            0.0,
        ));
        let rw = measure_pill_w(atlas, &ws.s_retry, 12.0 * dp, true, dp);
        let rr = Rect::new(er.right() - 12.0 * dp - rw, er.y + 13.0 * dp, rw, 34.0 * dp);
        let p = ctrl.push_hit(6090, rr, "workshop.retry", true);
        draw_pill_button(
            state,
            palette,
            rr,
            &ws.s_retry,
            Some(icon_id::RESET),
            PillStyle::Primary,
            true,
            p,
            dp,
            atlas,
            list,
        );
        list.text(
            atlas,
            &ws.error,
            er.x + 14.0 * dp,
            er.y + 16.0 * dp,
            12.0 * dp,
            false,
            (rr.x - er.x - 24.0 * dp).max(80.0 * dp),
            2,
            0,
            palette.error,
        );
        y += 68.0 * dp;
    } else if ws.has_more {
        let mw = measure_pill_w(atlas, &ws.s_load_more, 12.5 * dp, false, dp).max(120.0 * dp);
        let mr = Rect::new(body_rect.x + (body_rect.w - mw) * 0.5, y, mw, 38.0 * dp);
        let p = ctrl.push_hit(6091, mr, "workshop.more", true);
        draw_pill_button(
            state,
            palette,
            mr,
            &ws.s_load_more,
            None,
            PillStyle::Primary,
            true,
            p,
            dp,
            atlas,
            list,
        );
        y += 48.0 * dp;
    } else if ws.items.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 174.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::SEARCH,
            &ws.s_empty_title,
            &ws.s_empty_desc,
            dp,
            atlas,
            list,
        );
        y += 184.0 * dp;
    }

    if !ws.s_footer_note.is_empty() {
        let (_, nh) = list.text(
            atlas,
            &ws.s_footer_note,
            body_rect.x + 6.0 * dp,
            y + 2.0 * dp,
            11.0 * dp,
            false,
            body_rect.w - 12.0 * dp,
            3,
            0,
            palette.on_surface_variant,
        );
        y += nh + 12.0 * dp;
    }

    y - start_y + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 2. Downloads Manager
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
pub fn build_downloads(
    ctrl: &mut UiController,
    state: &UiState,
    dl: &DownloadsState,
    palette: &ThemePalette,
    body_rect: Rect,
    portrait: bool,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) -> f32 {
    let liquid = state.skin == Skin::Liquid;
    let card_r = if liquid { 22.0 * dp } else { 12.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let start_y = body_rect.y - ctrl.scroll_y;
    let mut y = start_y;

    // Header Bar: Concurrent limit chips (1..5) + Clear All History
    let pad = 12.0 * dp;
    let mut flow = Flow::new(
        body_rect.x + pad,
        body_rect.right() - pad,
        y + 10.0 * dp,
        34.0 * dp,
        6.0 * dp,
        6.0 * dp,
    );
    let lim_lbl = format!("{} · {}", dl.s_limit_label, dl.concurrent_limit);
    let r_lim = flow.place(measure_pill_w(atlas, &lim_lbl, 12.0 * dp, false, dp));
    let mut num_rects = Vec::with_capacity(5);
    for n in 1..=5u8 {
        num_rects.push((n, flow.place(36.0 * dp)));
    }
    let r_clr = if dl.has_history {
        Some(flow.place(measure_pill_w(atlas, &dl.s_clear_all, 12.0 * dp, true, dp)))
    } else {
        None
    };

    let tb_h = (flow.bottom() - y) + 10.0 * dp;
    let tb_r = Rect::new(body_rect.x, y, body_rect.w, tb_h);
    list.glass(glass_spec(
        state,
        palette,
        tb_r,
        card_r,
        power,
        0.9,
        Rgba::TRANSPARENT,
        0.0,
    ));
    draw_badge(
        Rect::new(r_lim.x, r_lim.y + 4.0 * dp, r_lim.w, 26.0 * dp),
        &lim_lbl,
        palette.selected,
        palette.primary,
        11.5 * dp,
        true,
        atlas,
        list,
    );
    for (n, nr) in num_rects {
        let p = ctrl.push_hit(7000 + n as u32, nr, format!("downloads.limit:{n}"), true);
        let s = n.to_string();
        draw_pill_button(
            state,
            palette,
            nr,
            &s,
            None,
            if dl.concurrent_limit == n {
                PillStyle::Primary
            } else {
                PillStyle::Normal
            },
            true,
            p,
            dp,
            atlas,
            list,
        );
    }
    if let Some(cr) = r_clr {
        let act = format!(
            "confirm:downloads.clearAll\x1f{}\x1f{}\x1f{}\x1f1",
            dl.s_clear_all, dl.s_clear_msg, dl.s_clear_all
        );
        let p = ctrl.push_hit(7010, cr, act, true);
        draw_pill_button(
            state,
            palette,
            cr,
            &dl.s_clear_all,
            Some(icon_id::TRASH),
            PillStyle::Destructive,
            true,
            p,
            dp,
            atlas,
            list,
        );
    }
    y += tb_h + 10.0 * dp;

    if dl.tasks.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 196.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::DOWNLOAD,
            &dl.s_empty_title,
            "",
            dp,
            atlas,
            list,
        );
        let bw = measure_pill_w(atlas, &dl.s_browse_btn, 12.5 * dp, false, dp).max(140.0 * dp);
        let br = Rect::new(
            er.x + (er.w - bw) * 0.5,
            er.bottom() - 48.0 * dp,
            bw,
            36.0 * dp,
        );
        let p = ctrl.push_hit(7020, br, "nav:versions", true);
        draw_pill_button(
            state,
            palette,
            br,
            &dl.s_browse_btn,
            None,
            PillStyle::Primary,
            true,
            p,
            dp,
            atlas,
            list,
        );
        return (er.bottom() - start_y) + 14.0 * dp;
    }

    let cols: usize = if portrait || body_rect.w < 640.0 * dp {
        1
    } else {
        2
    };
    let gap = 10.0 * dp;
    let cw = (body_rect.w - gap * (cols.saturating_sub(1) as f32)) / (cols as f32);
    let mut col_y = [y; 2];
    let mut hit_id = 7100u32;

    for (index, task) in dl.tasks.iter().enumerate() {
        let col = if cols == 2 && col_y[1] < col_y[0] {
            1
        } else {
            0
        };
        let cx = body_rect.x + (col as f32) * (cw + gap);
        let cy = col_y[col];
        let inner_w = (cw - pad * 2.0).max(120.0 * dp);

        let show_bar = task.running || task.progress >= 0;
        let msg_h = if task.message.is_empty() {
            0.0
        } else {
            measure_text_multiline(atlas, &task.message, 11.5 * dp, false, inner_w, 3).1 + 6.0 * dp
        };
        let mut bflow = Flow::new(cx + pad, cx + cw - pad, 0.0, 32.0 * dp, 6.0 * dp, 6.0 * dp);
        let mut brects = Vec::with_capacity(task.buttons.len());
        for b in &task.buttons {
            brects.push(bflow.place(measure_pill_w(atlas, &b.label, 11.5 * dp, false, dp)));
        }
        let btn_h = if task.buttons.is_empty() {
            0.0
        } else {
            bflow.bottom() + 8.0 * dp
        };
        let ch = pad * 2.0
            + 52.0 * dp
            + if !task.size_text.is_empty() {
                18.0 * dp
            } else {
                0.0
            }
            + if show_bar { 14.0 * dp } else { 0.0 }
            + msg_h
            + btn_h;
        let cr = Rect::new(cx, cy, cw, ch);

        if is_visible_y(cy, ch, body_rect, dp) {
            ctrl.translation_rows.push(index);
            list.glass(glass_spec(
                state,
                palette,
                cr,
                card_r,
                power,
                0.9,
                Rgba::TRANSPARENT,
                0.0,
            ));
            let mut ty = cr.y + pad;

            // Icon + Source + Name + Status + Live Percent
            let isz = 42.0 * dp;
            let ir = Rect::new(cr.x + pad, ty + 2.0 * dp, isz, isz);
            let is_color_icon =
                task.icon == icon_id::TERRARIA_LOGO || task.icon == icon_id::TML_LOGO;
            if !is_color_icon {
                list.rect_rounded(ir, 12.0 * dp, 2.0, palette.selected);
                list.icon(center_square(ir, 22.0 * dp), task.icon, palette.primary);
            } else {
                list.icon(ir, task.icon, Rgba::WHITE);
            }

            let pct_w = if task.progress >= 0 { 54.0 * dp } else { 0.0 };
            let tx = ir.right() + 10.0 * dp;
            let tw = (cr.right() - pad - tx - pct_w).max(60.0 * dp);
            list.text(
                atlas,
                &task.source,
                tx,
                ty,
                10.0 * dp,
                true,
                tw,
                1,
                0,
                palette.on_surface_variant,
            );
            list.text(
                atlas,
                &task.name,
                tx,
                ty + 14.0 * dp,
                14.0 * dp,
                true,
                tw,
                1,
                0,
                palette.on_surface,
            );
            let st_col = if task.failed {
                palette.error
            } else if task.completed {
                palette.success
            } else if task.running {
                palette.primary
            } else {
                palette.on_surface_variant
            };
            list.text(
                atlas,
                &task.status_label,
                tx,
                ty + 34.0 * dp,
                11.0 * dp,
                true,
                tw,
                1,
                0,
                st_col,
            );

            if task.progress >= 0 {
                let ps = format!("{}%", task.progress.clamp(0, 100));
                list.text(
                    atlas,
                    &ps,
                    cr.right() - pad - pct_w,
                    ty + 12.0 * dp,
                    17.0 * dp,
                    true,
                    pct_w,
                    1,
                    2,
                    palette.primary,
                );
            }
            ty += 52.0 * dp;

            if !task.size_text.is_empty() {
                list.text(
                    atlas,
                    &task.size_text,
                    cr.x + pad,
                    ty,
                    11.0 * dp,
                    false,
                    inner_w,
                    1,
                    0,
                    palette.on_surface_variant,
                );
                ty += 18.0 * dp;
            }
            if show_bar {
                let bar_r = Rect::new(cr.x + pad, ty + 2.0 * dp, inner_w, 6.0 * dp);
                list.rect_rounded(bar_r, 3.0 * dp, 2.0, palette.on_surface.with_alpha(0.14));
                if task.progress >= 0 {
                    let frac = (task.progress.clamp(0, 100) as f32) / 100.0;
                    if frac > 0.005 {
                        list.rect_rounded(
                            Rect::new(bar_r.x, bar_r.y, (bar_r.w * frac).max(6.0 * dp), bar_r.h),
                            3.0 * dp,
                            2.0,
                            palette.primary,
                        );
                    }
                } else {
                    // Indeterminate animated shimmer bar
                    let phase = ((ctrl.flow_time_nanos as f64 / 1_400_000_000.0) % 1.0) as f32;
                    let seg_w = bar_r.w * 0.32;
                    let sx = bar_r.x + (bar_r.w - seg_w) * phase;
                    list.rect_rounded(
                        Rect::new(sx, bar_r.y, seg_w, bar_r.h),
                        3.0 * dp,
                        2.0,
                        palette.primary,
                    );
                }
                ty += 14.0 * dp;
            }
            if !task.message.is_empty() {
                let mc = if task.failed {
                    palette.error
                } else {
                    palette.on_surface_variant
                };
                let (_, mh) = list.text(
                    atlas,
                    &task.message,
                    cr.x + pad,
                    ty,
                    11.5 * dp,
                    false,
                    inner_w,
                    3,
                    0,
                    mc,
                );
                ty += mh + 6.0 * dp;
            }
            if !task.buttons.is_empty() {
                let by_off = ty + 4.0 * dp;
                for (b, br0) in task.buttons.iter().zip(brects.iter()) {
                    let br = Rect::new(br0.x, by_off + br0.y, br0.w, br0.h);
                    let hid = hit_id;
                    hit_id = hit_id.wrapping_add(1);
                    let p = ctrl.push_hit(hid, br, b.action.as_str(), b.enabled);
                    draw_pill_button(
                        state,
                        palette,
                        br,
                        &b.label,
                        None,
                        btn_style(b.style),
                        b.enabled,
                        p,
                        dp,
                        atlas,
                        list,
                    );
                }
            }
        } else {
            hit_id = hit_id.wrapping_add(task.buttons.len() as u32);
        }
        col_y[col] = cr.bottom() + gap;
    }

    let bottom = if cols == 2 {
        col_y[0].max(col_y[1])
    } else {
        col_y[0]
    };
    (bottom - start_y) + 12.0 * dp
}

// ---------------------------------------------------------------------------
// 3. Mod Source Projects (ModSources -> StudioActivity)
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
pub fn build_mod_projects(
    ctrl: &mut UiController,
    state: &UiState,
    mp: &ModProjectsState,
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

    // Header Card
    let pad = 14.0 * dp;
    let mut flow = Flow::new(
        body_rect.x + pad,
        body_rect.right() - pad,
        y + 54.0 * dp,
        34.0 * dp,
        8.0 * dp,
        6.0 * dp,
    );
    let r_new = flow.place(measure_pill_w(atlas, &mp.s_new_btn, 12.0 * dp, true, dp));
    let r_imp = flow.place(measure_pill_w(atlas, &mp.s_import_btn, 12.0 * dp, true, dp));
    let r_ref = flow.place(measure_pill_w(atlas, &mp.s_refresh, 12.0 * dp, true, dp));
    let r_leg = if mp.has_legacy_session {
        Some(flow.place(measure_pill_w(
            atlas,
            &mp.s_legacy_btn,
            12.0 * dp,
            false,
            dp,
        )))
    } else {
        None
    };

    let hdr_h = (flow.bottom() - y) + pad;
    let hdr_r = Rect::new(body_rect.x, y, body_rect.w, hdr_h);
    list.glass(glass_spec(
        state,
        palette,
        hdr_r,
        card_r,
        power,
        0.9,
        Rgba::TRANSPARENT,
        0.0,
    ));
    list.text(
        atlas,
        &mp.s_title,
        hdr_r.x + pad,
        hdr_r.y + 12.0 * dp,
        16.0 * dp,
        true,
        hdr_r.w - pad * 2.0,
        1,
        0,
        palette.on_surface,
    );
    list.text(
        atlas,
        &mp.s_subtitle,
        hdr_r.x + pad,
        hdr_r.y + 34.0 * dp,
        11.5 * dp,
        false,
        hdr_r.w - pad * 2.0,
        1,
        0,
        palette.on_surface_variant,
    );

    let p = ctrl.push_hit(7500, r_new, "prompt:modproj.new", !mp.busy);
    draw_pill_button(
        state,
        palette,
        r_new,
        &mp.s_new_btn,
        Some(icon_id::PLUS),
        PillStyle::Primary,
        !mp.busy,
        p,
        dp,
        atlas,
        list,
    );
    let p = ctrl.push_hit(7501, r_imp, "modproj.import", !mp.busy);
    draw_pill_button(
        state,
        palette,
        r_imp,
        &mp.s_import_btn,
        Some(icon_id::FOLDER),
        PillStyle::Normal,
        !mp.busy,
        p,
        dp,
        atlas,
        list,
    );
    let p = ctrl.push_hit(7502, r_ref, "modproj.refresh", !mp.busy);
    draw_pill_button(
        state,
        palette,
        r_ref,
        &mp.s_refresh,
        Some(icon_id::RESET),
        PillStyle::Normal,
        !mp.busy,
        p,
        dp,
        atlas,
        list,
    );
    if let Some(lr) = r_leg {
        let p = ctrl.push_hit(7503, lr, "modproj.openLegacy", !mp.busy);
        draw_pill_button(
            state,
            palette,
            lr,
            &mp.s_legacy_btn,
            None,
            PillStyle::Selected,
            !mp.busy,
            p,
            dp,
            atlas,
            list,
        );
    }
    y += hdr_h + 10.0 * dp;

    if mp.busy {
        list.text(
            atlas,
            &mp.s_loading,
            body_rect.x + 8.0 * dp,
            y + 6.0 * dp,
            12.5 * dp,
            false,
            body_rect.w - 16.0 * dp,
            1,
            0,
            palette.primary,
        );
        y += 32.0 * dp;
    }
    if !mp.error.is_empty() {
        list.text(
            atlas,
            &mp.error,
            body_rect.x + 8.0 * dp,
            y + 4.0 * dp,
            12.0 * dp,
            false,
            body_rect.w - 16.0 * dp,
            2,
            0,
            palette.error,
        );
        y += 32.0 * dp;
    }
    if !mp.busy && mp.error.is_empty() && mp.items.is_empty() {
        let er = Rect::new(body_rect.x, y, body_rect.w, 170.0 * dp);
        draw_empty_state(
            state,
            palette,
            er,
            icon_id::WRENCH,
            &mp.s_title,
            &mp.s_empty,
            dp,
            atlas,
            list,
        );
        return (er.bottom() - start_y) + 14.0 * dp;
    }

    for (i, item) in mp.items.iter().enumerate() {
        let ch = 66.0 * dp;
        let cr = Rect::new(body_rect.x, y, body_rect.w, ch);
        if is_visible_y(y, ch, body_rect, dp) {
            let p = ctrl.push_hit(
                7520 + i as u32,
                cr,
                format!("modproj.open:{}", item.abs_path),
                !mp.busy,
            );
            list.glass(glass_spec(
                state,
                palette,
                cr,
                card_r,
                power,
                0.85,
                Rgba::TRANSPARENT,
                p,
            ));
            let isz = 42.0 * dp;
            let ir = Rect::new(cr.x + 12.0 * dp, cr.y + (ch - isz) * 0.5, isz, isz);
            list.rect_rounded(ir, 10.0 * dp, 2.0, palette.selected);
            if item.thumb_id != 0 && atlas.has_thumb(item.thumb_id) {
                list.thumb(ir, item.thumb_id, Rgba::WHITE, 10.0 * dp, 2.0, true);
            } else {
                list.icon(
                    center_square(ir, 22.0 * dp),
                    icon_id::WRENCH,
                    palette.primary,
                );
            }
            let tx = ir.right() + 12.0 * dp;
            let tw = (cr.right() - tx - 38.0 * dp).max(80.0 * dp);
            list.text(
                atlas,
                &item.name,
                tx,
                cr.y + 12.0 * dp,
                14.0 * dp,
                true,
                tw,
                1,
                0,
                palette.on_surface,
            );
            list.text(
                atlas,
                &item.path,
                tx,
                cr.y + 36.0 * dp,
                11.5 * dp,
                false,
                tw,
                1,
                0,
                palette.on_surface_variant,
            );
            list.icon(
                Rect::new(
                    cr.right() - 28.0 * dp,
                    cr.y + (ch - 16.0 * dp) * 0.5,
                    16.0 * dp,
                    16.0 * dp,
                ),
                icon_id::CHEVRON,
                palette.on_surface_variant,
            );
        }
        y += ch + 8.0 * dp;
    }

    (y - start_y) + 14.0 * dp
}

// ---------------------------------------------------------------------------
// 4. First-Run Legal Notice Screen (Fullscreen Optical Liquid Glass Card)
// ---------------------------------------------------------------------------

#[allow(clippy::too_many_arguments)]
pub fn build_notice_screen(
    ctrl: &mut UiController,
    state: &UiState,
    notice: &NoticeState,
    palette: &ThemePalette,
    width: f32,
    height: f32,
    dp: f32,
    atlas: &mut TextureAtlas,
    list: &mut DrawList,
) {
    let liquid = state.skin == Skin::Liquid;
    let margin_x = (width * 0.04).clamp(12.0 * dp, 40.0 * dp);
    let margin_y = (height * 0.04).clamp(12.0 * dp, 32.0 * dp);
    let card_w = (width - margin_x * 2.0).min(760.0 * dp);
    let card_h = (height - margin_y * 2.0).max(240.0 * dp);
    let card = Rect::new(
        (width - card_w) * 0.5,
        (height - card_h) * 0.5,
        card_w,
        card_h,
    );
    let rad = if liquid { 28.0 * dp } else { 16.0 * dp };
    let power = if liquid { 4.0 } else { 2.0 };
    let pad = (card_w * 0.035).clamp(16.0 * dp, 28.0 * dp);

    list.glass(glass_spec(
        state,
        palette,
        card,
        rad,
        power,
        1.0,
        palette
            .surface
            .with_alpha(if state.dark { 0.62 } else { 0.78 }),
        0.0,
    ));

    // Top Header
    let hdr_h = 68.0 * dp;
    let isz = 42.0 * dp;
    list.icon(
        Rect::new(card.x + pad, card.y + (hdr_h - isz) * 0.5, isz, isz),
        icon_id::POCKET_LAUNCHER,
        Rgba::WHITE,
    );
    let tx = card.x + pad + isz + 14.0 * dp;
    let (_, th) = measure_text_w(
        atlas,
        &notice.title,
        20.0 * dp,
        true,
        card.right() - pad - tx,
    );
    list.text(
        atlas,
        &notice.title,
        tx,
        card.y + (hdr_h - th) * 0.5,
        20.0 * dp,
        true,
        card.right() - pad - tx,
        1,
        0,
        palette.on_surface,
    );
    list.rect_rounded(
        Rect::new(card.x + pad, card.y + hdr_h, card.w - pad * 2.0, 1.0 * dp),
        0.5,
        2.0,
        palette.outline.with_alpha(0.45),
    );

    // Bottom Footer Buttons
    let foot_h = if notice.failed { 86.0 * dp } else { 66.0 * dp };
    let foot_y = card.bottom() - foot_h;
    list.rect_rounded(
        Rect::new(card.x + pad, foot_y, card.w - pad * 2.0, 1.0 * dp),
        0.5,
        2.0,
        palette.outline.with_alpha(0.45),
    );

    if notice.failed && !notice.error_msg.is_empty() {
        list.text(
            atlas,
            &notice.error_msg,
            card.x + pad,
            foot_y + 8.0 * dp,
            12.0 * dp,
            false,
            card.w - pad * 2.0,
            1,
            0,
            palette.error,
        );
    }
    let btn_h = 40.0 * dp;
    let btn_y = card.bottom() - 14.0 * dp - btn_h;
    let acc_w = measure_pill_w(atlas, &notice.s_accept_btn, 13.0 * dp, false, dp).max(118.0 * dp);
    let acc_r = Rect::new(card.right() - pad - acc_w, btn_y, acc_w, btn_h);
    let p_acc = ctrl.push_hit(7800, acc_r, "notice.accept", !notice.saving);
    draw_pill_button(
        state,
        palette,
        acc_r,
        &notice.s_accept_btn,
        None,
        PillStyle::Primary,
        !notice.saving,
        p_acc,
        dp,
        atlas,
        list,
    );

    let ex_w = measure_pill_w(atlas, &notice.s_exit_btn, 13.0 * dp, false, dp);
    let ex_r = Rect::new(acc_r.x - 10.0 * dp - ex_w, btn_y, ex_w, btn_h);
    let p_ex = ctrl.push_hit(7801, ex_r, "notice.exit", !notice.saving);
    draw_pill_button(
        state,
        palette,
        ex_r,
        &notice.s_exit_btn,
        None,
        PillStyle::Normal,
        !notice.saving,
        p_ex,
        dp,
        atlas,
        list,
    );

    // Scrollable Middle Body
    let vp = Rect::new(
        card.x + pad,
        card.y + hdr_h + 6.0 * dp,
        card.w - pad * 2.0,
        (foot_y - card.y - hdr_h - 12.0 * dp).max(60.0 * dp),
    );
    ctrl.scroll_viewport = vp;
    list.push_scissor(vp);

    let start_y = vp.y - ctrl.scroll_y;
    let mut y = start_y + 8.0 * dp;
    let mut hit_id = 7810u32;

    for (idx, sec) in notice.sections.iter().enumerate() {
        if idx > 0 {
            list.rect_rounded(
                Rect::new(vp.x, y, vp.w, 1.0 * dp),
                0.5,
                2.0,
                palette.outline.with_alpha(0.32),
            );
            y += 12.0 * dp;
        }
        let (_, hh) = list.text(
            atlas,
            &sec.heading,
            vp.x,
            y,
            15.0 * dp,
            true,
            vp.w,
            2,
            0,
            palette.on_surface,
        );
        y += hh + 8.0 * dp;
        let (_, bh) = list.text(
            atlas,
            &sec.body,
            vp.x,
            y,
            13.0 * dp,
            false,
            vp.w,
            18,
            0,
            palette.on_surface_variant,
        );
        y += bh + 10.0 * dp;
        if !sec.links.is_empty() {
            let mut fl = Flow::new(vp.x, vp.right(), y, 32.0 * dp, 8.0 * dp, 6.0 * dp);
            for (lbl, url) in &sec.links {
                let lr = fl.place(measure_pill_w(atlas, lbl, 12.0 * dp, false, dp));
                let hid = hit_id;
                hit_id = hit_id.wrapping_add(1);
                let p = ctrl.push_hit(hid, lr, format!("openUrl:{url}"), true);
                draw_pill_button(
                    state,
                    palette,
                    lr,
                    lbl,
                    None,
                    PillStyle::Selected,
                    true,
                    p,
                    dp,
                    atlas,
                    list,
                );
            }
            y = fl.bottom() + 12.0 * dp;
        }
    }

    list.pop_scissor();
    let total_h = (y - start_y) + 12.0 * dp;
    ctrl.max_scroll = (total_h - vp.h).max(0.0);
    if ctrl.scroll_y > ctrl.max_scroll {
        ctrl.scroll_y = ctrl.max_scroll;
    }
}
