//! Variable-length catalog, patch and settings payloads.
use super::*;

pub(super) fn decode_catalog(r: &mut BinReader<'_>) -> Option<CatalogState> {
    let title = r.read_str()?;
    let summary = r.read_str()?;
    let query = r.read_str()?;
    let channel = r.read_u8()?;
    let sort = r.read_u8()?;
    let source = r.read_u8()?;
    let loading = r.read_bool()?;
    let pinned = r.read_bool()?;
    let has_more = r.read_bool()?;
    let busy = r.read_bool()?;
    let error = r.read_str()?;
    let s_all = r.read_str()?;
    let s_stable = r.read_str()?;
    let s_preview = r.read_str()?;
    let s_sort_label = r.read_str()?;
    let s_source_label = r.read_str()?;
    let s_versions_btn = r.read_str()?;
    let s_import_zip = r.read_str()?;
    let s_search_hint = r.read_str()?;
    let s_load_more = r.read_str()?;
    let s_retry = r.read_str()?;
    let s_download_btn = r.read_str()?;
    let s_empty = r.read_str()?;
    let s_pinned_hint = r.read_str()?;
    let s_loading = r.read_str()?;
    let s_collapse_btn = r.read_str()?;
    let can_collapse = r.read_bool()?;
    let count = (r.read_u32()? as usize).min(512);
    let mut items = Vec::with_capacity(count);
    for _ in 0..count {
        items.push(ReleaseItem {
            id: r.read_str()?,
            tag: r.read_str()?,
            name: r.read_str()?,
            subtitle: r.read_str()?,
            badge: r.read_str()?,
            is_preview: r.read_bool()?,
            is_current: r.read_bool()?,
            confirm_msg: r.read_str()?,
            task_status: r.read_str()?,
            task_percent: r.read_i32()?,
        });
    }
    Some(CatalogState {
        title,
        summary,
        query,
        channel,
        sort,
        source,
        loading,
        pinned,
        has_more,
        busy,
        error,
        s_all,
        s_stable,
        s_preview,
        s_sort_label,
        s_source_label,
        s_versions_btn,
        s_import_zip,
        s_search_hint,
        s_load_more,
        s_retry,
        s_download_btn,
        s_empty,
        s_pinned_hint,
        s_loading,
        s_collapse_btn,
        can_collapse,
        items,
    })
}

pub(super) fn decode_patches(r: &mut BinReader<'_>) -> Option<PatchesState> {
    let scope = r.read_u8()?;
    let s_tab_game = r.read_str()?;
    let s_tab_mod = r.read_str()?;
    let s_import_patch = r.read_str()?;
    let s_settings_btn = r.read_str()?;
    let s_footer_note = r.read_str()?;
    let s_empty_title = r.read_str()?;
    let s_empty_desc = r.read_str()?;
    let count = (r.read_u32()? as usize).min(256);
    let mut items = Vec::with_capacity(count);
    for _ in 0..count {
        items.push(PatchItem {
            id: r.read_str()?,
            title: r.read_str()?,
            description: r.read_str()?,
            meta_line: r.read_str()?,
            status_badge: r.read_str()?,
            enabled: r.read_bool()?,
            required: r.read_bool()?,
            thumb_id: r.read_u64()?,
        });
    }
    Some(PatchesState {
        scope,
        s_tab_game,
        s_tab_mod,
        s_import_patch,
        s_settings_btn,
        s_footer_note,
        s_empty_title,
        s_empty_desc,
        items,
    })
}

pub(super) fn decode_setting_chips(r: &mut BinReader<'_>) -> Option<Vec<SettingChip>> {
    let n = (r.read_u32()? as usize).min(64);
    let mut out = Vec::with_capacity(n);
    for _ in 0..n {
        out.push(SettingChip {
            label: r.read_str()?,
            action: r.read_str()?,
            selected: r.read_bool()?,
            enabled: r.read_bool()?,
            progress: r.read_i32()?,
        });
    }
    Some(out)
}

pub(super) fn decode_settings(r: &mut BinReader<'_>) -> Option<SettingsState> {
    let standalone = r.read_bool()?;
    let search_query = r.read_str()?;
    let s_search_hint = r.read_str()?;
    let cat_n = (r.read_u32()? as usize).min(32);
    let mut categories = Vec::with_capacity(cat_n);
    for _ in 0..cat_n {
        categories.push(SettingCategory {
            id: r.read_str()?,
            label: r.read_str()?,
            icon: r.read_u8()?,
            badge: r.read_str()?,
            selected: r.read_bool()?,
        });
    }
    let has_patches = r.read_bool()?;
    let embedded_patches = if has_patches {
        Some(decode_patches(r)?)
    } else {
        None
    };
    let panel_n = (r.read_u32()? as usize).min(64);
    let mut panels = Vec::with_capacity(panel_n);
    for _ in 0..panel_n {
        let title = r.read_str()?;
        let subtitle = r.read_str()?;
        let collapsible = r.read_bool()?;
        let expanded = r.read_bool()?;
        let expand_action = r.read_str()?;
        let has_master_toggle = r.read_bool()?;
        let master_checked = r.read_bool()?;
        let master_label = r.read_str()?;
        let master_action = r.read_str()?;
        let block_n = (r.read_u32()? as usize).min(256);
        let mut blocks = Vec::with_capacity(block_n);
        for _ in 0..block_n {
            let tag = r.read_u8()?;
            let block = match tag {
                0 => SettingBlock::Banner {
                    text: r.read_str()?,
                    tone: r.read_u8()?,
                    btn_label: r.read_str()?,
                    btn_action: r.read_str()?,
                },
                1 => {
                    let title = r.read_str()?;
                    let detail = r.read_str()?;
                    let icon = r.read_u8()?;
                    let badge = r.read_str()?;
                    let bn = (r.read_u32()? as usize).min(16);
                    let mut buttons = Vec::with_capacity(bn);
                    for _ in 0..bn {
                        buttons.push(SettingBtn {
                            label: r.read_str()?,
                            action: r.read_str()?,
                            style: r.read_u8()?,
                            enabled: r.read_bool()?,
                        });
                    }
                    SettingBlock::ActionRow {
                        title,
                        detail,
                        icon,
                        badge,
                        buttons,
                    }
                }
                2 => SettingBlock::ToggleRow {
                    title: r.read_str()?,
                    detail: r.read_str()?,
                    checked: r.read_bool()?,
                    enabled: r.read_bool()?,
                    action: r.read_str()?,
                    warning: r.read_str()?,
                },
                3 => SettingBlock::ChipsRow {
                    title: r.read_str()?,
                    detail: r.read_str()?,
                    warning: r.read_str()?,
                    chips: decode_setting_chips(r)?,
                },
                4 => {
                    let cols_wide = r.read_u8()?;
                    let cn = (r.read_u32()? as usize).min(16);
                    let mut cards = Vec::with_capacity(cn);
                    for _ in 0..cn {
                        cards.push(SettingOptionCard {
                            title: r.read_str()?,
                            tag: r.read_str()?,
                            summary: r.read_str()?,
                            selected: r.read_bool()?,
                            highlighted_tag: r.read_bool()?,
                            action: r.read_str()?,
                        });
                    }
                    SettingBlock::OptionCards { cols_wide, cards }
                }
                5 => {
                    let mn = (r.read_u32()? as usize).min(12);
                    let mut metrics = Vec::with_capacity(mn);
                    for _ in 0..mn {
                        metrics.push(SettingMetric {
                            label: r.read_str()?,
                            level: r.read_u8()?,
                            warn_high: r.read_bool()?,
                        });
                    }
                    SettingBlock::MeterBar {
                        metrics,
                        toggle_label: r.read_str()?,
                        toggle_action: r.read_str()?,
                    }
                }
                6 => {
                    let pn = (r.read_u32()? as usize).min(32);
                    let mut pairs = Vec::with_capacity(pn);
                    for _ in 0..pn {
                        pairs.push((r.read_str()?, r.read_str()?));
                    }
                    SettingBlock::KeyValueGrid { pairs }
                }
                7 => SettingBlock::SliderBlock {
                    id: r.read_u32()?,
                    title: r.read_str()?,
                    detail: r.read_str()?,
                    value: r.read_i32()?,
                    min: r.read_i32()?,
                    max: r.read_i32()?,
                    step: r.read_i32()?.max(1),
                    value_text: r.read_str()?,
                    unit: r.read_str()?,
                    action_prefix: r.read_str()?,
                    edit_action: r.read_str()?,
                    presets: decode_setting_chips(r)?,
                    warning: r.read_str()?,
                },
                8 => SettingBlock::RamBar {
                    used_pct: r.read_f32()?.clamp(0.0, 1.0),
                    alloc_pct: r.read_f32()?.clamp(0.0, 1.0),
                    over_avail: r.read_bool()?,
                    left_text: r.read_str()?,
                    right_text: r.read_str()?,
                },
                9 => SettingBlock::HeroHeader {
                    icon: r.read_u8()?,
                    thumb_id: r.read_u64()?,
                    title: r.read_str()?,
                    subtitle: r.read_str()?,
                    badge: r.read_str()?,
                },
                _ => SettingBlock::Divider {
                    label: r.read_str()?,
                },
            };
            blocks.push(block);
        }
        panels.push(SettingPanel {
            title,
            subtitle,
            collapsible,
            expanded,
            expand_action,
            has_master_toggle,
            master_checked,
            master_label,
            master_action,
            blocks,
        });
    }
    Some(SettingsState {
        standalone,
        search_query,
        s_search_hint,
        categories,
        embedded_patches,
        panels,
    })
}
