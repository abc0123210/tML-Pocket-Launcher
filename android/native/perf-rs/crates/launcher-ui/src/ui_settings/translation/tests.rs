use super::*;
use crate::renderer::DrawOp;

fn row(title: &str, detail: &str, badge: &str, actions: &[(&str, &str)]) -> SettingBlock {
    SettingBlock::ActionRow {
        title: title.into(),
        detail: detail.into(),
        badge: badge.into(),
        icon: 1,
        buttons: actions
            .iter()
            .map(|(id, label)| SettingBtn {
                label: (*label).into(),
                action: format!("translation.{id}"),
                enabled: true,
                style: if *id == "delete" { 3 } else { 0 },
            })
            .collect(),
    }
}

fn sample() -> SettingPanel {
    SettingPanel {
        title: "Offline translation".into(),
        blocks: vec![
            SettingBlock::ToggleRow {
                title: "Auto translate".into(),
                detail: String::new(),
                warning: String::new(),
                enabled: true,
                checked: true,
                action: "translation.off".into(),
            },
            row("Target", "", "", &[("target", "Follow · Russian")]),
            row("Manage", "", "Imported", &[("manage", "Spanish")]),
            row("Installed", "Russian / Spanish", "", &[]),
            row(
                "Language pack",
                "Models, rules, dictionaries and corrections",
                "",
                &[("import", "Import pack"), ("exportPack", "Export pack")],
            ),
            row(
                "Corrections",
                "8 titles · 5 full · 17 segments · 2 global",
                "32 entries",
                &[
                    ("importCorrections", "Import edits"),
                    ("export", "Export edits"),
                ],
            ),
            row(
                "",
                "",
                "",
                &[("clear", "Clear cache"), ("delete", "Remove pack…")],
            ),
        ],
        ..Default::default()
    }
}

fn draw(panel: &SettingPanel, width: f32, dp: f32, y: f32, skin: Skin) -> (UiController, u32, f32) {
    let mut ctrl = UiController::new();
    ctrl.state.screen_mode = ScreenMode::Settings;
    let state = UiState {
        skin,
        dark: true,
        ..UiState::default()
    };
    let palette = ThemePalette::for_skin(skin, true);
    let viewport = Rect::new(0.0, 0.0, width * dp, 5000.0 * dp);
    let mut list = DrawList::new();
    let mut atlas = TextureAtlas::new();
    let mut id = 4100;
    let end = draw_settings_panel(
        &mut ctrl, &state, panel, &palette, viewport, y, dp, &mut id, &mut atlas, &mut list,
    );
    if y == 0.0 {
        let Some(DrawOp::Glass(g)) = list.ops.first() else {
            panic!("Missing card")
        };
        assert_eq!(g.rect.bottom(), end);
        assert!(atlas.has_pending_requests());
        for (index, hit) in ctrl.hits.iter().enumerate() {
            let a = hit.rect;
            assert!(a.x >= 0.0 && a.right() <= viewport.right() + 0.01);
            assert!(a.y >= y && a.bottom() <= end && a.h >= TOUCH * dp);
            for other in &ctrl.hits[..index] {
                let b = other.rect;
                assert!(
                    a.right() <= b.x || b.right() <= a.x || a.bottom() <= b.y || b.bottom() <= a.y,
                    "Overlapping actions: {} and {} at {width}",
                    hit.action,
                    other.action
                );
            }
        }
    } else {
        assert!(list.ops.is_empty());
        assert!(!atlas.has_pending_requests());
    }
    (ctrl, id, end)
}

#[test]
fn wide_card_pairs_selectors_and_files_and_keeps_the_tools_inline() {
    let panel = sample();
    let (mut ctrl, id, _) = draw(&panel, 580.0, 2.75, 0.0, Skin::Tml);
    let hits = ctrl.hits.clone();
    assert_eq!(id, 4109);
    assert_eq!(hits.len(), 9);
    assert_eq!(hits[1].rect.y, hits[2].rect.y);
    assert_eq!(hits[3].rect.x, hits[5].rect.x);
    assert_eq!(hits[4].rect.x, hits[6].rect.x);
    let (clear, delete) = (&hits[7], &hits[8]);
    assert_eq!(clear.action, "translation.clear");
    assert_eq!(delete.action, "translation.delete");
    assert_eq!(clear.rect.y, delete.rect.y);
    assert_eq!(clear.rect.w, delete.rect.w);
    assert!(clear.rect.right() < delete.rect.x);
    assert!((delete.rect.right() - hits[6].rect.right()).abs() < 0.01);
    for hit in hits {
        let rect = hit.rect;
        for event in [0, 1] {
            ctrl.on_touch(event, rect.x + rect.w * 0.5, rect.y + rect.h * 0.5, 2.75);
        }
        assert_eq!(ctrl.actions.pop_front(), Some(hit.action));
    }
}

#[test]
fn localized_long_controls_wrap_without_overlapping_or_dropping_hit_ids() {
    let mut panel = sample();
    for block in &mut panel.blocks {
        if let SettingBlock::ActionRow { buttons, .. } = block {
            for button in buttons {
                button.label = "A much longer localized translation of this action".into();
            }
        }
    }
    for skin in [Skin::Tml, Skin::Liquid, Skin::Default] {
        for w in [210.0, 320.0, 412.0, 580.0, 960.0] {
            let (ctrl, visible_id, h) = draw(&panel, w, 3.0, 0.0, skin);
            let (_, hidden_id, _) = draw(&panel, w, 3.0, -50000.0, skin);
            assert_eq!(visible_id, hidden_id);
            assert_eq!(ctrl.hits.len(), 9);
            let (clear, delete) = (&ctrl.hits[7], &ctrl.hits[8]);
            assert_eq!(clear.rect.w, delete.rect.w);
            if w == 210.0 {
                assert!(clear.rect.bottom() < delete.rect.y);
            } else {
                assert_eq!(clear.rect.y, delete.rect.y);
            }
            assert!(h > ctrl.hits.last().unwrap().rect.bottom());
            if w <= 412.0 {
                assert!(ctrl.hits[1].rect.y < ctrl.hits[2].rect.y);
                assert!(ctrl.hits.last().unwrap().rect.h > TOUCH * 3.0);
            }
        }
    }
}

#[test]
fn language_picker_uses_one_stable_dropdown_above_the_translation_card() {
    let picker = SettingPanel {
        blocks: vec![SettingBlock::ChipsRow {
            title: "System language".into(),
            detail: String::new(),
            warning: String::new(),
            chips: ["system", "zh-CN", "en", "ru", "es", "pt"]
                .into_iter()
                .map(|code| SettingChip {
                    label: code.into(),
                    action: format!("pref.set:language={code}"),
                    selected: code == "system",
                    enabled: true,
                    progress: -1,
                })
                .collect(),
        }],
        ..Default::default()
    };
    for width in [240.0, 580.0] {
        let (ctrl, id, height) = draw(&picker, width, 2.0, 0.0, Skin::Tml);
        let (_, hidden_id, _) = draw(&picker, width, 2.0, -50000.0, Skin::Tml);
        assert_eq!(id, 4101);
        assert_eq!(hidden_id, id);
        assert_eq!(ctrl.hits.len(), 1);
        let trigger = &ctrl.hits[0];
        assert_eq!(trigger.action, "dropdown.toggle:4100");
        if width == 580.0 {
            assert!((trigger.rect.y * 2.0 + trigger.rect.h - height).abs() < 0.01);
        }
    }
}

#[test]
fn recognition_depends_on_actions_not_translated_labels() {
    let mut panel = sample();
    panel.title = "Other locale".into();
    assert!(Card::from_panel(&panel).is_some());
    let tools = panel.blocks.pop().unwrap();
    assert!(Card::from_panel(&panel).is_none());
    panel.blocks.push(tools);
    if let SettingBlock::ActionRow { buttons, .. } = &mut panel.blocks[4] {
        buttons.swap(0, 1);
    }
    assert!(Card::from_panel(&panel).is_none());
}
