//! Responsive layout for the translation panel. The wire format remains the ordinary
//! settings rows; partial search results and older launchers use the generic renderer.
use super::*;

const LINES: i32 = 16;
const GAP: f32 = 8.0;
const TOUCH: f32 = 36.0;
const BUTTON_FONT: f32 = 12.0;

struct Row<'a> {
    title: &'a str,
    detail: &'a str,
    badge: &'a str,
    buttons: &'a [SettingBtn],
    installed: bool,
}

impl<'a> Row<'a> {
    fn read(block: &'a SettingBlock, ids: &[&str]) -> Option<Self> {
        let SettingBlock::ActionRow {
            title,
            detail,
            icon,
            badge,
            buttons,
        } = block
        else {
            return None;
        };
        buttons
            .iter()
            .map(|b| b.action.as_str())
            .eq(ids.iter().copied())
            .then_some(Self {
                title,
                detail,
                badge,
                buttons,
                installed: *icon == 1,
            })
    }
}

pub(super) struct Card<'a> {
    title: &'a str,
    toggle: &'a SettingBlock,
    target: Row<'a>,
    managed: Row<'a>,
    installed: Row<'a>,
    files: [Row<'a>; 2],
    tools: Row<'a>,
    notes: &'a [SettingBlock],
}

impl<'a> Card<'a> {
    pub(super) fn from_panel(panel: &'a SettingPanel) -> Option<Self> {
        if panel.collapsible || panel.has_master_toggle || !panel.subtitle.is_empty() {
            return None;
        }
        let [toggle, target, managed, installed, pack, fixes, tools, notes @ ..] =
            panel.blocks.as_slice()
        else {
            return None;
        };
        if !matches!(toggle, SettingBlock::ToggleRow { action, .. } if matches!(action.as_str(), "translation.on" | "translation.off"))
            || !notes
                .iter()
                .all(|b| matches!(b, SettingBlock::Banner { .. }))
        {
            return None;
        }
        Some(Self {
            title: &panel.title,
            toggle,
            target: Row::read(target, &["translation.target"])?,
            managed: Row::read(managed, &["translation.manage"])?,
            installed: Row::read(installed, &[])?,
            files: [
                Row::read(pack, &["translation.import", "translation.exportPack"])?,
                Row::read(
                    fixes,
                    &["translation.importCorrections", "translation.export"],
                )?,
            ],
            tools: Row::read(tools, &["translation.clear", "translation.delete"])?,
            notes,
        })
    }

    #[allow(clippy::too_many_arguments)]
    pub(super) fn draw(
        &self,
        ctrl: &mut UiController,
        state: &UiState,
        palette: &ThemePalette,
        viewport: Rect,
        y: f32,
        dp: f32,
        hit_id: &mut u32,
        atlas: &mut TextureAtlas,
        list: &mut DrawList,
    ) -> f32 {
        let liquid = state.skin == Skin::Liquid;
        let pad = if liquid { 18.0 } else { 16.0 } * dp;
        // Keep full-width touch targets and let text wrap, even in short landscape panes.
        let compact = viewport.w >= 460.0 * dp && viewport.h <= 400.0 * dp;
        let pad_y = if compact { 8.0 * dp } else { pad };
        let inner = Rect::new(viewport.x + pad, y + pad_y, viewport.w - pad * 2.0, 0.0);
        let mut canvas = Canvas {
            ctrl,
            state,
            palette,
            dp,
            atlas,
            list,
            viewport,
            hit_id,
            paint: false,
        };
        let estimate = self.layout(&mut canvas, inner, compact) + pad_y;
        if !is_visible_y(y, estimate - y, viewport, dp) {
            let note_actions = self.notes.iter().filter(
                |b| matches!(b, SettingBlock::Banner { btn_label, .. } if !btn_label.is_empty()),
            );
            // Toggle, two language selectors, two file pairs, then the footer and notes.
            *canvas.hit_id += 7 + self.tools.buttons.len() as u32 + note_actions.count() as u32;
            return estimate;
        }
        // Reserve the backdrop before painting and size it from the actual text pass.
        // This also handles font changes between estimated and cached measurements.
        let slot = canvas.list.ops.len();
        let mut glass = glass_spec(
            state,
            palette,
            Rect::new(viewport.x, y, viewport.w, estimate - y),
            if liquid { 24.0 } else { 12.0 } * dp,
            if liquid { 4.0 } else { 2.0 },
            1.05,
            Rgba::TRANSPARENT,
            0.0,
        );
        canvas.list.glass(glass);
        canvas.paint = true;
        let bottom = self.layout(&mut canvas, inner, compact) + pad_y;
        glass.rect.h = bottom - y;
        canvas.list.ops[slot] = crate::renderer::DrawOp::Glass(glass);
        bottom
    }

    fn layout(&self, c: &mut Canvas, r: Rect, compact: bool) -> f32 {
        let dp = c.dp;
        let gap = if compact { 6.0 } else { 10.0 } * dp;
        let mut y = self.header(c, r) + gap;
        y = self.languages(c, Rect { y, ..r }, gap);
        y = c.divider(r, y, gap * 1.5);
        let pair = self
            .files
            .iter()
            .flat_map(|row| row.buttons)
            .map(|b| c.button_width(b))
            .fold(0.0, f32::max);
        let width = (r.w * 0.253).max(pair).min((r.w - GAP * dp) * 0.5);
        let inline = r.w >= 420.0 * dp && width * 2.0 + 24.0 * dp <= r.w * 0.65;
        let stack_pairs = r.w < 244.0 * dp;
        for (index, row) in self.files.iter().enumerate() {
            if index > 0 {
                y += gap * 1.6;
            }
            let text_w = if inline {
                r.w - width * 2.0 - 24.0 * dp
            } else {
                r.w
            };
            let title_w = c.width(row.title, 13.5, true);
            let badge_w = c.width(row.badge, 11.5, true);
            let together = title_w + badge_w + GAP * dp <= text_w;
            let title_h = c.size(row.title, 13.5, true, text_w).1;
            let badge_h = c.size(row.badge, 11.5, true, text_w).1;
            let head_h = if together {
                title_h.max(badge_h)
            } else {
                title_h + badge_h
            };
            c.label(
                row.title,
                Rect::new(r.x, y, text_w, title_h),
                13.5,
                true,
                c.palette.on_surface,
            );
            let badge_x = if together {
                r.x + title_w + GAP * dp
            } else {
                r.x
            };
            let badge_y = if together {
                y + (head_h - badge_h) * 0.5
            } else {
                y + title_h
            };
            c.label(
                row.badge,
                Rect::new(badge_x, badge_y, text_w.min(badge_w + dp), badge_h),
                11.5,
                true,
                c.palette.primary,
            );
            let text_end = c.line(
                row.detail,
                r.x,
                y + head_h + 4.0 * dp,
                text_w,
                c.palette.on_surface_variant,
            );
            let buttons_y = if inline { y } else { text_end + GAP * dp };
            let group = if inline {
                Rect::new(
                    r.right() - 2.0 * width - GAP * dp,
                    buttons_y,
                    2.0 * width + GAP * dp,
                    0.0,
                )
            } else {
                Rect { y: buttons_y, ..r }
            };
            y = text_end.max(c.button_pair(row.buttons, group, stack_pairs));
        }
        y = c.divider(r, y, gap * 1.5);
        y = c.button_pair(self.tools.buttons, Rect { y, ..r }, stack_pairs);
        for note in self.notes {
            y += GAP * dp;
            let h = measure_setting_block_lazy(note, r.w, dp, c.atlas, c.paint);
            if c.paint {
                draw_setting_block(
                    c.ctrl,
                    c.state,
                    note,
                    c.palette,
                    Rect::new(r.x, y, r.w, h),
                    dp,
                    c.hit_id,
                    c.atlas,
                    c.list,
                );
            }
            y += h;
        }
        y
    }

    fn header(&self, c: &mut Canvas, r: Rect) -> f32 {
        let SettingBlock::ToggleRow {
            title,
            detail,
            warning,
            action,
            checked,
            enabled,
        } = self.toggle
        else {
            unreachable!()
        };
        let dp = c.dp;
        let label_w = c.width(title, 12.5, true);
        let sw_w = 42.0 * dp;
        let action_w = (label_w + sw_w + 10.0 * dp).min(r.w);
        let stacked = c.width(self.title, 15.5, true) + 12.0 * dp + action_w > r.w;
        let title_w = if stacked {
            r.w
        } else {
            r.w - 12.0 * dp - action_w
        };
        let th = c.size(self.title, 15.5, true, title_w).1;
        let tw = action_w - sw_w - 10.0 * dp;
        let h = c.size(title, 12.5, true, tw).1.max(TOUCH * dp);
        let header_h = if stacked { th } else { th.max(h) };
        c.label(
            self.title,
            Rect::new(r.x, r.y, title_w, header_h),
            15.5,
            true,
            c.palette.on_surface,
        );
        let y = if stacked { r.y + th + 4.0 * dp } else { r.y };
        let hit = Rect::new(
            r.right() - action_w,
            y,
            action_w,
            if stacked { h } else { header_h },
        );
        c.label(
            title,
            Rect { w: tw, ..hit },
            12.5,
            true,
            if *enabled {
                c.palette.on_surface
            } else {
                c.palette.on_surface_variant.with_alpha(0.55)
            },
        );
        if c.paint {
            let id = next_id(c.hit_id);
            let p = c.ctrl.push_hit(id, hit, action.as_str(), *enabled);
            let switch = Rect::new(
                hit.right() - sw_w,
                hit.y + (hit.h - 25.0 * dp) * 0.5,
                sw_w,
                25.0 * dp,
            );
            draw_toggle_switch(
                c.state,
                c.palette,
                c.ctrl.bounce_rect(id, switch),
                *checked,
                *enabled,
                p,
                dp,
                c.list,
            );
        }
        let below = c.line(detail, r.x, hit.bottom(), r.w, c.palette.on_surface_variant);
        c.line(warning, r.x, below, r.w, c.palette.warning)
    }

    fn languages(&self, c: &mut Canvas, r: Rect, gap: f32) -> f32 {
        let dp = c.dp;
        let mut y = r.y;
        let mut x = r.x;
        let mut bottom = y;
        let rows = [&self.target, &self.managed];
        let sizes = rows.map(|row| {
            let prefix = c.width(row.title, 13.0, true) + 12.0 * dp;
            let badge = if row.badge.is_empty() {
                0.0
            } else {
                c.width(row.badge, 11.5, false) + 30.0 * dp
            };
            let button = c.button_width(&row.buttons[0]).max(106.0 * dp);
            (prefix, button, badge)
        });
        let both = sizes.iter().map(|(a, b, d)| a + b + d).sum::<f32>() + 16.0 * dp <= r.w;
        for (i, row) in rows.iter().enumerate() {
            let (prefix, preferred, status) = sizes[i];
            if i == 1 {
                if both {
                    x = (r.x + r.w * 0.51)
                        .clamp(x, (r.right() - prefix - preferred - status).max(x));
                } else {
                    x = r.x;
                    y = bottom + GAP * dp;
                }
            }
            let stacked = prefix + preferred + status > r.w;
            let text_w = if stacked { r.w } else { prefix };
            let title_h = c.size(row.title, 13.0, true, text_w).1;
            let below = stacked && status + 112.0 * dp > r.w;
            let w = if stacked {
                r.w - if below { 0.0 } else { status }
            } else {
                preferred
            };
            let button = &row.buttons[0];
            let h = c.button_height(button, w).max(title_h);
            c.label(
                row.title,
                Rect::new(x, y, text_w, if stacked { title_h } else { h }),
                13.0,
                true,
                c.palette.on_surface,
            );
            if stacked {
                y += title_h + 4.0 * dp;
            } else {
                x += prefix;
            }
            c.button(button, Rect::new(x, y, w, h));
            bottom = bottom.max(y + h);
            x += w + 16.0 * dp;
            if !row.badge.is_empty() {
                let sx = if below { r.x } else { x - 6.0 * dp };
                let sy = if below { bottom + 4.0 * dp } else { y };
                let tw = r.right() - sx - 18.0 * dp;
                let sh = if below {
                    c.size(row.badge, 11.5, false, tw).1
                } else {
                    h
                };
                let fg = if row.installed {
                    c.palette.success
                } else {
                    c.palette.on_surface_variant
                };
                if c.paint {
                    let icon = if row.installed {
                        icon_id::CHECK
                    } else {
                        icon_id::INFO
                    };
                    c.list.icon(
                        Rect::new(sx, sy + (sh - 14.0 * dp) * 0.5, 14.0 * dp, 14.0 * dp),
                        icon,
                        fg,
                    );
                }
                c.label(
                    row.badge,
                    Rect::new(sx + 18.0 * dp, sy, tw, sh),
                    11.5,
                    false,
                    fg,
                );
                bottom = bottom.max(sy + sh);
            }
        }
        y = bottom + gap;
        let prefix = sizes[0]
            .0
            .max(c.width(self.installed.title, 11.5, false) + GAP * dp);
        let stacked = prefix + 100.0 * dp > r.w;
        let first = c.line(
            self.installed.title,
            r.x,
            y,
            if stacked { r.w } else { prefix },
            c.palette.on_surface_variant,
        );
        let second = if stacked {
            c.line(
                self.installed.detail,
                r.x,
                first + 4.0 * dp,
                r.w,
                c.palette.primary,
            )
        } else {
            c.line(
                self.installed.detail,
                r.x + prefix,
                y,
                r.w - prefix,
                c.palette.primary,
            )
        };
        first.max(second)
    }
}

struct Canvas<'a> {
    ctrl: &'a mut UiController,
    state: &'a UiState,
    palette: &'a ThemePalette,
    dp: f32,
    atlas: &'a mut TextureAtlas,
    list: &'a mut DrawList,
    viewport: Rect,
    hit_id: &'a mut u32,
    paint: bool,
}

impl Canvas<'_> {
    fn width(&mut self, text: &str, font: f32, bold: bool) -> f32 {
        m_text(
            self.atlas,
            text,
            font * self.dp,
            bold,
            700.0 * self.dp,
            1,
            self.paint,
        )
        .0
    }

    fn size(&mut self, text: &str, font: f32, bold: bool, w: f32) -> (f32, f32) {
        m_text(self.atlas, text, font * self.dp, bold, w, LINES, self.paint)
    }

    fn label(&mut self, text: &str, rect: Rect, font: f32, bold: bool, fg: Rgba) {
        if !self.paint || text.is_empty() || !is_visible_y(rect.y, rect.h, self.viewport, self.dp) {
            return;
        }
        let th = self.size(text, font, bold, rect.w).1;
        self.list.text(
            self.atlas,
            text,
            rect.x,
            rect.y + (rect.h - th) * 0.5,
            font * self.dp,
            bold,
            rect.w,
            LINES,
            0,
            fg,
        );
    }

    fn line(&mut self, text: &str, x: f32, y: f32, w: f32, fg: Rgba) -> f32 {
        let h = self.size(text, 11.5, false, w).1;
        self.label(text, Rect::new(x, y, w, h), 11.5, false, fg);
        y + h
    }

    fn divider(&mut self, inner: Rect, y: f32, spacing: f32) -> f32 {
        if self.paint {
            self.list.rect_rounded(
                Rect::new(inner.x, y + spacing, inner.w, 0.75 * self.dp),
                0.0,
                2.0,
                self.palette.on_surface_variant.with_alpha(0.28),
            );
        }
        y + 2.0 * spacing
    }

    fn button_width(&mut self, b: &SettingBtn) -> f32 {
        self.width(&b.label, BUTTON_FONT, true) + 40.0 * self.dp
    }

    fn button_height(&mut self, b: &SettingBtn, width: f32) -> f32 {
        let text_w = width - 40.0 * self.dp;
        let text_h = self.size(&b.label, BUTTON_FONT, true, text_w).1;
        (text_h + 12.0 * self.dp).max(TOUCH * self.dp)
    }

    fn button_pair(&mut self, buttons: &[SettingBtn], r: Rect, stacked: bool) -> f32 {
        debug_assert_eq!(buttons.len(), 2);
        let gap = GAP * self.dp;
        let width = if stacked { r.w } else { (r.w - gap) * 0.5 };
        let first = self.button_height(&buttons[0], width);
        let second = self.button_height(&buttons[1], width);
        if stacked {
            self.button(&buttons[0], Rect::new(r.x, r.y, width, first));
            let y = r.y + first + gap;
            self.button(&buttons[1], Rect::new(r.x, y, width, second));
            y + second
        } else {
            let h = first.max(second);
            self.button(&buttons[0], Rect::new(r.x, r.y, width, h));
            self.button(&buttons[1], Rect::new(r.x + width + gap, r.y, width, h));
            r.y + h
        }
    }

    fn button(&mut self, b: &SettingBtn, rect: Rect) {
        if !self.paint {
            return;
        }
        let id = next_id(self.hit_id);
        let dp = self.dp;
        if !is_visible_y(rect.y, rect.h, self.viewport, dp) {
            return;
        }
        let (press, frame) = self
            .ctrl
            .push_hit_bounced(id, rect, b.action.as_str(), b.enabled);
        let action = b.action.as_str();
        let selector = matches!(action, "translation.target" | "translation.manage");
        let import = matches!(
            action,
            "translation.import" | "translation.importCorrections"
        );
        let destructive = b.style == 3 || action == "translation.delete";
        let p = self.palette;
        let (accent, opacity, tint) = if destructive {
            (p.error, 0.10, p.error)
        } else if import {
            (p.primary, 0.22, p.primary)
        } else {
            (
                p.on_surface_variant,
                if selector { 0.08 } else { 0.11 },
                p.on_surface,
            )
        };
        let intensity = if b.enabled { 1.0 } else { 0.43 };
        let bg = accent.with_alpha((opacity + 0.12 * press) * intensity);
        let border =
            accent.with_alpha((if import || destructive { 0.44 } else { 0.24 }) * intensity);
        let fg = tint.with_alpha(intensity);
        if self.state.skin == Skin::Liquid {
            self.list.glass(glass_spec(
                self.state,
                p,
                frame,
                14.0 * dp,
                2.0,
                0.8,
                bg,
                press,
            ));
        } else {
            self.list
                .rect_bordered(frame, 9.0 * dp, 2.0, bg, border, 0.8 * dp);
        }
        // The bounced rectangle only animates the surface. Keep the text layout stable
        // during touches; a narrower animated width must not create another line.
        let text_w = rect.w - 40.0 * dp;
        let tw = self.size(&b.label, BUTTON_FONT, true, text_w).0;
        let icon_y = rect.y + (rect.h - 15.0 * dp) * 0.5;
        let x = if selector {
            self.label(
                "⌄",
                Rect::new(
                    rect.right() - 22.0 * dp,
                    rect.y - 2.0 * dp,
                    18.0 * dp,
                    rect.h,
                ),
                15.0,
                true,
                fg,
            );
            rect.x + 10.0 * dp
        } else {
            let x = rect.x + (rect.w - tw - 21.0 * dp) * 0.5;
            let icon = Rect::new(x, icon_y, 15.0 * dp, 15.0 * dp);
            match action {
                "translation.clear" => self.label("⌫", icon, 12.5, false, fg),
                "translation.delete" => self.list.icon(icon, icon_id::TRASH, fg),
                _ if import => self.list.icon(icon, icon_id::DOWNLOAD, fg),
                _ => self.list.icon(icon, icon_id::EXPORT, fg),
            }
            x + 21.0 * dp
        };
        self.label(
            &b.label,
            Rect::new(x, rect.y, text_w, rect.h),
            BUTTON_FONT,
            true,
            fg,
        );
    }
}

#[cfg(test)]
mod tests;
