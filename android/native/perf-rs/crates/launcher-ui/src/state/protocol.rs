//! Wire format shared with LauncherStateWriter and the page packers on Android.
use super::*;

mod sections;
use sections::{decode_catalog, decode_patches, decode_setting_chips, decode_settings};

const PROTOCOL_VERSION: u8 = 8;

struct BinReader<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> BinReader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self { data, pos: 0 }
    }
    fn read_u8(&mut self) -> Option<u8> {
        let v = *self.data.get(self.pos)?;
        self.pos += 1;
        Some(v)
    }
    fn read_bool(&mut self) -> Option<bool> {
        Some(self.read_u8()? != 0)
    }
    fn read_i32(&mut self) -> Option<i32> {
        let b: [u8; 4] = self.data.get(self.pos..self.pos + 4)?.try_into().ok()?;
        self.pos += 4;
        Some(i32::from_le_bytes(b))
    }
    fn read_u32(&mut self) -> Option<u32> {
        let b: [u8; 4] = self.data.get(self.pos..self.pos + 4)?.try_into().ok()?;
        self.pos += 4;
        Some(u32::from_le_bytes(b))
    }
    fn read_u64(&mut self) -> Option<u64> {
        let b: [u8; 8] = self.data.get(self.pos..self.pos + 8)?.try_into().ok()?;
        self.pos += 8;
        Some(u64::from_le_bytes(b))
    }
    fn read_f32(&mut self) -> Option<f32> {
        let b: [u8; 4] = self.data.get(self.pos..self.pos + 4)?.try_into().ok()?;
        self.pos += 4;
        Some(f32::from_le_bytes(b))
    }
    fn read_str(&mut self) -> Option<String> {
        let len = self.read_u32()? as usize;
        if len > 262_144 {
            return None;
        }
        let bytes = self.data.get(self.pos..self.pos + len)?;
        self.pos += len;
        Some(String::from_utf8_lossy(bytes).into_owned())
    }
}

impl GogState {
    fn decode(r: &mut BinReader<'_>) -> Option<Self> {
        let mut s = Self {
            width_dp: r.read_i32()?,
            ready: r.read_bool()?,
            pending: r.read_bool()?,
            loading: r.read_bool()?,
            error: r.read_str()?,
            ..Self::default()
        };
        if !s.ready {
            s.domain = r.read_str()?;
            for _ in 0..6 {
                s.labels.push(r.read_str()?);
            }
            s.labels[1].push_str(" GOG");
        } else {
            s.account = r.read_str()?;
            s.message = r.read_str()?;
            s.owned = r.read_bool()?;
            for _ in 0..5 {
                s.labels.push(r.read_str()?);
            }
            let count = r.read_u32()?;
            if count > 4096 {
                return None;
            }
            for _ in 0..count {
                let id = r.read_str()?;
                s.installers.push(SettingChip {
                    label: r.read_str()?,
                    action: format!("gog.selectInstaller:{id}"),
                    selected: r.read_bool()?,
                    enabled: !id.is_empty() && !s.pending,
                    progress: -1,
                });
            }
        }
        Some(s)
    }
}

impl SteamState {
    fn decode(r: &mut BinReader<'_>) -> Option<Self> {
        let mut s = Self {
            phase: r.read_str()?,
            width_dp: r.read_i32()?,
            ime_bottom: r.read_i32()?,
            pending: r.read_bool()?,
            error: r.read_str()?,
            account: r.read_str()?,
            ..Self::default()
        };
        let count = if s.phase == "ready" {
            s.owned = r.read_bool()?;
            s.queued = r.read_bool()?;
            s.loading = r.read_bool()?;
            s.header = r.read_u64()?;
            s.game = r.read_str()?;
            s.description = r.read_str()?;
            s.facts = r.read_str()?;
            s.details_error = r.read_str()?;
            s.stale = r.read_str()?;
            14
        } else {
            s.message = r.read_str()?;
            s.can_reconnect = r.read_bool()?;
            s.username = r.read_str()?;
            s.password_len = r.read_u32()?;
            s.guard = r.read_str()?;
            if s.password_len > 256
                || s.username.chars().count() > 128
                || s.guard.chars().count() > 10
            {
                return None;
            }
            s.diagnostics = r.read_bool()?;
            s.report = r.read_str()?;
            19
        };
        for _ in 0..count {
            s.labels.push(r.read_str()?);
        }
        Some(s)
    }
}

impl UiState {
    pub fn decode(bytes: &[u8]) -> Option<Self> {
        let mut r = BinReader::new(bytes);
        let version = r.read_u8()?;
        if version != PROTOCOL_VERSION {
            return None;
        }

        let mut st = UiState::default();
        st.font_key = r.read_u64()?;
        st.skin = match r.read_u8()? {
            1 => Skin::Tml,
            2 => Skin::Default,
            _ => Skin::Liquid,
        };
        st.dark = r.read_bool()?;
        st.motion = r.read_bool()?;
        st.liquid_clear = r.read_bool()?;
        st.liquid_blur = r.read_i32()?.clamp(0, 32);
        st.liquid_transparency = r.read_i32()?.clamp(0, 100);
        st.liquid_highlight = r.read_i32()?.clamp(0, 100);
        st.flow_speed = r.read_i32()?.clamp(0, 200);
        st.flow_fade = r.read_i32()?.clamp(0, 100);
        st.flow_colors = [r.read_u32()?, r.read_u32()?, r.read_u32()?, r.read_u32()?];

        st.screen_mode = match r.read_u8()? {
            1 => ScreenMode::DotnetDownload,
            2 => ScreenMode::Games,
            3 => ScreenMode::Versions,
            4 => ScreenMode::InstalledVersions,
            5 => ScreenMode::Instances,
            6 => ScreenMode::ManageMods,
            7 => ScreenMode::Packs,
            8 => ScreenMode::Players,
            9 => ScreenMode::Worlds,
            10 => ScreenMode::Textures,
            11 => ScreenMode::Backups,
            12 => ScreenMode::Files,
            13 => ScreenMode::Patches,
            14 => ScreenMode::Settings,
            15 => ScreenMode::Controls,
            16 => ScreenMode::Logs,
            17 => ScreenMode::Activity,
            18 => ScreenMode::News,
            19 => ScreenMode::Workshop,
            20 => ScreenMode::Downloads,
            21 => ScreenMode::ModProjects,
            22 => ScreenMode::Notice,
            23 => ScreenMode::Steam,
            24 => ScreenMode::Gog,
            _ => ScreenMode::Home,
        };
        st.modal_kind = match r.read_u8()? {
            1 => ModalKind::DotnetSetup,
            2 => ModalKind::PerfFixesConflict,
            3 => ModalKind::LowRamWarning,
            4 => ModalKind::LaunchError,
            5 => ModalKind::RuntimeCheck,
            6 => ModalKind::ExitConfirm,
            7 => ModalKind::Help,
            8 => ModalKind::CrashReport,
            9 => ModalKind::MissingDepInstall,
            _ => ModalKind::None,
        };

        // Shared App Chrome
        st.page_title = r.read_str()?;
        st.can_go_back = r.read_bool()?;
        st.rail_active_idx = r.read_u8()?.min(5);
        let tab_count = (r.read_u8()? as usize).min(6);
        st.top_tabs = Vec::with_capacity(tab_count);
        for _ in 0..tab_count {
            st.top_tabs.push(TopTabItem {
                action: r.read_str()?,
                label: r.read_str()?,
                selected: r.read_bool()?,
            });
        }
        st.top_import_label = r.read_str()?;
        st.return_to_game_label = r.read_str()?;
        st.s_toast = r.read_str()?;
        st.s_cancel_common = r.read_str()?;
        st.s_close_common = r.read_str()?;
        st.active_search_key = r.read_str()?;

        // Modal payload (shared across screens)
        st.busy = r.read_bool()?;
        st.net10_supported = r.read_bool()?;
        st.net11_supported = r.read_bool()?;
        st.net10_installed = r.read_bool()?;
        st.net11_installed = r.read_bool()?;
        st.preferred_dotnet_major = r.read_u8()?;
        st.download_major = r.read_u8()?;
        st.download_progress = r.read_i32()?;

        if st.modal_kind == ModalKind::DotnetSetup {
            st.s_net_modal_title = r.read_str()?;
            st.s_net_modal_intro = r.read_str()?;
            st.s_net10_desc = r.read_str()?;
            st.s_net11_desc = r.read_str()?;
            st.s_net_badge_installed = r.read_str()?;
            st.s_net_badge_recommended = r.read_str()?;
            st.s_net_error = r.read_str()?;
            st.s_net_later = r.read_str()?;
            st.s_net_confirm_10 = r.read_str()?;
            st.s_net_confirm_11 = r.read_str()?;
        } else if st.modal_kind != ModalKind::None {
            st.s_modal_title = r.read_str()?;
            st.s_modal_body = r.read_str()?;
            st.s_modal_btn_cancel = r.read_str()?;
            st.s_modal_btn_secondary = r.read_str()?;
            st.s_modal_btn_primary = r.read_str()?;
        }

        // Screen-specific payload
        match st.screen_mode {
            ScreenMode::DotnetDownload => {
                st.s_dl_status = r.read_str()?;
                st.s_dl_subtitle = r.read_str()?;
                st.s_dl_cancel = r.read_str()?;
            }
            ScreenMode::Home => {
                st.storage_granted = r.read_bool()?;
                st.game_ready = r.read_bool()?;
                st.launch_blocked = r.read_bool()?;
                st.terraria_ready = r.read_bool()?;
                st.tml_ready = r.read_bool()?;
                st.runtime_ready = r.read_bool()?;
                st.can_prepare_assets = r.read_bool()?;
                st.show_missing_runtime_banner = r.read_bool()?;
                st.show_perf_conflict_banner = r.read_bool()?;
                st.is_downloading_dotnet = r.read_bool()?;
                st.needs_runtime_setup = r.read_bool()?;
                st.enabled_mods_count = r.read_i32()?;
                st.total_mods_count = r.read_i32()?;
                st.active_downloads_count = r.read_i32()?;

                st.s_home_title = st.page_title.clone();
                st.s_tab_dashboard = r.read_str()?;
                st.s_tab_overview = r.read_str()?;
                st.s_tab_news = r.read_str()?;
                st.s_storage_banner = r.read_str()?;
                st.s_storage_btn = r.read_str()?;
                st.s_missing_runtime_banner = r.read_str()?;
                st.s_missing_runtime_btn = r.read_str()?;
                st.s_perf_conflict_banner = r.read_str()?;
                st.s_perf_conflict_btn = r.read_str()?;
                st.s_setup_eyebrow = r.read_str()?;
                st.s_ready_badge = r.read_str()?;
                st.s_terraria_title = r.read_str()?;
                st.s_terraria_caption = r.read_str()?;
                st.s_tml_title = r.read_str()?;
                st.s_tml_caption = r.read_str()?;
                st.s_runtime_title = r.read_str()?;
                st.s_runtime_caption = r.read_str()?;
                st.s_quick_tools_header = r.read_str()?;
                st.s_customize_btn = r.read_str()?;

                let tc = (r.read_u8()? as usize).min(8);
                st.quick_tools = Vec::with_capacity(tc);
                for _ in 0..tc {
                    st.quick_tools.push(QuickToolItem {
                        id: r.read_str()?,
                        icon: r.read_u8()?,
                        title: r.read_str()?,
                        subtitle: r.read_str()?,
                    });
                }

                st.s_overview_title = r.read_str()?;
                st.s_overview_version = r.read_str()?;
                st.s_manage_btn = r.read_str()?;
                st.s_stat_mods_label = r.read_str()?;
                st.s_stat_controls_label = r.read_str()?;
                st.s_stat_tasks_label = r.read_str()?;
                st.s_dock_terraria_title = r.read_str()?;
                st.s_dock_terraria_sub = r.read_str()?;
                st.s_dock_tml_version = r.read_str()?;
                st.s_dock_instance_name = r.read_str()?;
                st.s_dock_play_label = r.read_str()?;
                st.s_error_banner = r.read_str()?;
            }
            ScreenMode::Games => {
                let game_tab = r.read_u8()?;
                let catalog_expanded = r.read_bool()?;
                let ec = (r.read_u8()? as usize).min(6);
                let mut editions = Vec::with_capacity(ec);
                for _ in 0..ec {
                    editions.push(EditionCard {
                        source_id: r.read_str()?,
                        label: r.read_str()?,
                        version_pill: r.read_str()?,
                        manage_label: r.read_str()?,
                        manage_enabled: r.read_bool()?,
                        primary_label: r.read_str()?,
                        primary_enabled: r.read_bool()?,
                        secondary_label: r.read_str()?,
                        secondary_enabled: r.read_bool()?,
                        is_android: r.read_bool()?,
                        android_unlocked: r.read_bool()?,
                        accent_rgb: r.read_u32()?,
                        icon_id: r.read_u8()?,
                    });
                }
                let tml_panel_title = r.read_str()?;
                let tml_current_title = r.read_str()?;
                let tml_current_sub = r.read_str()?;
                let tml_has_installed = r.read_bool()?;
                let tml_can_switch = r.read_bool()?;
                let tml_switch_label = r.read_str()?;
                let tml_manage_label = r.read_str()?;
                let tml_releases_title = r.read_str()?;
                let tml_expand_label = r.read_str()?;
                let catalog = if catalog_expanded {
                    decode_catalog(&mut r)?
                } else {
                    CatalogState::default()
                };
                st.library = LibraryPayload::Games(GamesState {
                    game_tab,
                    catalog_expanded,
                    editions,
                    tml_panel_title,
                    tml_current_title,
                    tml_current_sub,
                    tml_has_installed,
                    tml_can_switch,
                    tml_switch_label,
                    tml_manage_label,
                    tml_releases_title,
                    tml_expand_label,
                    catalog,
                });
            }
            ScreenMode::Versions => {
                st.library = LibraryPayload::Catalog(decode_catalog(&mut r)?);
            }
            ScreenMode::InstalledVersions => {
                let ready = r.read_bool()?;
                let s_releases_btn = r.read_str()?;
                let s_import_zip = r.read_str()?;
                let s_empty = r.read_str()?;
                let s_set_active = r.read_str()?;
                let s_active_lbl = r.read_str()?;
                let s_uninstall = r.read_str()?;
                let count = (r.read_u32()? as usize).min(256);
                let mut items = Vec::with_capacity(count);
                for _ in 0..count {
                    items.push(InstalledVersionItem {
                        id: r.read_str()?,
                        version: r.read_str()?,
                        subtitle: r.read_str()?,
                        active: r.read_bool()?,
                        available: r.read_bool()?,
                        confirm_title: r.read_str()?,
                        confirm_msg: r.read_str()?,
                    });
                }
                st.library = LibraryPayload::InstalledVersions(InstalledVersionsState {
                    ready,
                    s_releases_btn,
                    s_import_zip,
                    s_empty,
                    s_set_active,
                    s_active_lbl,
                    s_uninstall,
                    items,
                });
            }
            ScreenMode::Instances => {
                let ready = r.read_bool()?;
                let s_create_btn = r.read_str()?;
                let s_backups_btn = r.read_str()?;
                let s_switch = r.read_str()?;
                let s_rename = r.read_str()?;
                let s_archive = r.read_str()?;
                let s_unarchive = r.read_str()?;
                let s_delete = r.read_str()?;
                let s_continue_delete = r.read_str()?;
                let s_delete_msg = r.read_str()?;
                let count = (r.read_u32()? as usize).min(256);
                let mut items = Vec::with_capacity(count);
                for _ in 0..count {
                    items.push(InstanceItem {
                        id: r.read_str()?,
                        title: r.read_str()?,
                        detail: r.read_str()?,
                        active: r.read_bool()?,
                        archived: r.read_bool()?,
                        deleting: r.read_bool()?,
                        is_default: r.read_bool()?,
                    });
                }
                st.library = LibraryPayload::Instances(InstancesState {
                    ready,
                    s_create_btn,
                    s_backups_btn,
                    s_switch,
                    s_rename,
                    s_archive,
                    s_unarchive,
                    s_delete,
                    s_continue_delete,
                    s_delete_msg,
                    items,
                });
            }
            ScreenMode::ManageMods => {
                let ready = r.read_bool()?;
                let checking_updates = r.read_bool()?;
                let can_update = r.read_bool()?;
                let can_manage = r.read_bool()?;
                let has_pending_updates = r.read_bool()?;
                let update_count = r.read_i32()?;
                let compact_mode = r.read_bool()?;
                let query = r.read_str()?;
                let filter = r.read_u8()?;
                let sort = r.read_u8()?;
                let s_tab_mods = r.read_str()?;
                let s_tab_resources = r.read_str()?;
                let s_search_hint = r.read_str()?;
                let s_filter_all = r.read_str()?;
                let s_filter_on = r.read_str()?;
                let s_filter_off = r.read_str()?;
                let s_filter_updates = r.read_str()?;
                let s_sort_label = r.read_str()?;
                let s_update_btn = r.read_str()?;
                let s_enable_all = r.read_str()?;
                let s_disable_all = r.read_str()?;
                let s_view_toggle = r.read_str()?;
                let s_empty_title = r.read_str()?;
                let s_empty_desc = r.read_str()?;
                let s_reset_filter = r.read_str()?;
                let s_config_btn = r.read_str()?;
                let s_enable_all_msg = r.read_str()?;
                let s_disable_all_msg = r.read_str()?;
                let total_mods_unfiltered = r.read_i32()?;
                let count = (r.read_u32()? as usize).min(1024);
                let mut items = Vec::with_capacity(count);
                for _ in 0..count {
                    items.push(ModItem {
                        id: r.read_str()?,
                        title: r.read_str()?,
                        meta: r.read_str()?,
                        size_str: r.read_str()?,
                        update_badge: r.read_str()?,
                        error: r.read_str()?,
                        builtin: r.read_bool()?,
                        enabled: r.read_bool()?,
                        thumb_id: r.read_u64()?,
                    });
                }
                st.library = LibraryPayload::Mods(ModsState {
                    ready,
                    checking_updates,
                    can_update,
                    can_manage,
                    has_pending_updates,
                    update_count,
                    compact_mode,
                    query,
                    filter,
                    sort,
                    s_tab_mods,
                    s_tab_resources,
                    s_search_hint,
                    s_filter_all,
                    s_filter_on,
                    s_filter_off,
                    s_filter_updates,
                    s_sort_label,
                    s_update_btn,
                    s_enable_all,
                    s_disable_all,
                    s_view_toggle,
                    s_empty_title,
                    s_empty_desc,
                    s_reset_filter,
                    s_config_btn,
                    s_enable_all_msg,
                    s_disable_all_msg,
                    total_mods_unfiltered,
                    items,
                });
            }
            ScreenMode::Packs => {
                let ready = r.read_bool()?;
                let can_share_current = r.read_bool()?;
                let query = r.read_str()?;
                let sort = r.read_u8()?;
                let header_title = r.read_str()?;
                let header_sub = r.read_str()?;
                let s_search_hint = r.read_str()?;
                let s_sort_label = r.read_str()?;
                let s_save_pack = r.read_str()?;
                let s_share_current = r.read_str()?;
                let s_import_code = r.read_str()?;
                let s_import_json = r.read_str()?;
                let s_apply = r.read_str()?;
                let s_share = r.read_str()?;
                let s_export = r.read_str()?;
                let s_details = r.read_str()?;
                let s_delete = r.read_str()?;
                let s_empty_title = r.read_str()?;
                let s_empty_desc = r.read_str()?;
                let s_apply_msg = r.read_str()?;
                let s_delete_msg = r.read_str()?;
                let count = (r.read_u32()? as usize).min(256);
                let mut items = Vec::with_capacity(count);
                for _ in 0..count {
                    items.push(PackItem {
                        name: r.read_str()?,
                        subtitle: r.read_str()?,
                        mod_count: r.read_i32()?,
                        mods_preview: r.read_str()?,
                    });
                }
                st.library = LibraryPayload::Packs(PacksState {
                    ready,
                    can_share_current,
                    query,
                    sort,
                    header_title,
                    header_sub,
                    s_search_hint,
                    s_sort_label,
                    s_save_pack,
                    s_share_current,
                    s_import_code,
                    s_import_json,
                    s_apply,
                    s_share,
                    s_export,
                    s_details,
                    s_delete,
                    s_empty_title,
                    s_empty_desc,
                    s_apply_msg,
                    s_delete_msg,
                    items,
                });
            }
            ScreenMode::Players | ScreenMode::Worlds => {
                let mut saves = SavesState {
                    is_player: r.read_bool()?,
                    editable: r.read_bool()?,
                    status: r.read_str()?,
                    error: r.read_bool()?,
                    loading: r.read_bool()?,
                    inline_hint: r.read_bool()?,
                    draft: r.read_str()?,
                    ..Default::default()
                };
                let labels = r.read_u32()?;
                if !(79..=96).contains(&labels) {
                    return None;
                }
                for _ in 0..labels {
                    saves.labels.push(r.read_str()?);
                }
                for id in &mut saves.art {
                    *id = r.read_u64()?;
                }
                saves.expanded = r.read_str()?;
                saves.map_path = r.read_str()?;
                saves.map_size = (r.read_u32()?, r.read_u32()?);
                saves.cached = r.read_bool()?;
                saves.catalog = r.read_bool()?;
                saves.spawn = (r.read_f32()?, r.read_f32()?);
                saves.group = r.read_i32()?;
                saves.horizontal = r.read_bool()?;
                saves.partial = r.read_bool()?;
                let count = r.read_u32()?;
                if count > 1024 {
                    return None;
                }
                for _ in 0..count {
                    saves.contents.push(StoredItem {
                        slot: r.read_i32()?,
                        sprite: r.read_u64()?,
                        stack: r.read_i32()?,
                        favorite: r.read_bool()?,
                        name: r.read_str()?,
                        section: r.read_str()?,
                        location: r.read_str()?,
                        tip: r.read_str()?,
                        source: r.read_str()?,
                        prefix: r.read_str()?,
                        bonus: r.read_str()?,
                        item_id: r.read_i32()?,
                        defense: r.read_i32()?,
                        wing: r.read_bool()?,
                        hidden: r.read_bool()?,
                        pending: r.read_bool()?,
                        frames: r.read_i32()?,
                    });
                }
                let count = r.read_u32()?;
                if count > 10000 {
                    return None;
                }
                for _ in 0..count {
                    let mut item = SaveItem {
                        file: r.read_str()?,
                        name: r.read_str()?,
                        selected: r.read_bool()?,
                        favorite: r.read_bool()?,
                        readable: r.read_bool()?,
                        can_rename: r.read_bool()?,
                        partial: r.read_bool()?,
                        snapshot: r.read_bool()?,
                        drawn_wing: r.read_bool()?,
                        female: r.read_bool()?,
                        special: r.read_bool()?,
                        wings: [
                            (r.read_i32()?, r.read_u64()?),
                            (r.read_i32()?, r.read_u64()?),
                        ],
                        difficulty: r.read_str()?,
                        duration_or_size: r.read_str()?,
                        hp_or_date: r.read_str()?,
                        mp_or_seed: r.read_str()?,
                        dimensions: r.read_str()?,
                        sprite: r.read_u64()?,
                        ..Default::default()
                    };
                    for id in &mut item.layers {
                        *id = r.read_u64()?;
                    }
                    for color in &mut item.colors {
                        *color = r.read_u32()?;
                    }
                    saves.items.push(item);
                }
                st.library = LibraryPayload::Saves(saves);
            }
            ScreenMode::Textures => {
                let ready = r.read_bool()?;
                let loading = r.read_bool()?;
                let query = r.read_str()?;
                let error = r.read_str()?;
                let s_tab_mods = r.read_str()?;
                let s_tab_resources = r.read_str()?;
                let s_search_hint = r.read_str()?;
                let s_import_btn = r.read_str()?;
                let s_refresh = r.read_str()?;
                let s_empty = r.read_str()?;
                let s_in_game_lbl = r.read_str()?;
                let s_details = r.read_str()?;
                let s_delete = r.read_str()?;
                let s_delete_msg = r.read_str()?;
                let s_invalid_manifest = r.read_str()?;
                let count = (r.read_u32()? as usize).min(512);
                let mut items = Vec::with_capacity(count);
                for _ in 0..count {
                    items.push(TextureItem {
                        file: r.read_str()?,
                        title: r.read_str()?,
                        summary: r.read_str()?,
                        description: r.read_str()?,
                        archived: r.read_bool()?,
                        valid: r.read_bool()?,
                        thumb_id: r.read_u64()?,
                    });
                }
                st.library = LibraryPayload::Textures(TexturesState {
                    ready,
                    loading,
                    query,
                    error,
                    s_tab_mods,
                    s_tab_resources,
                    s_search_hint,
                    s_import_btn,
                    s_refresh,
                    s_empty,
                    s_in_game_lbl,
                    s_details,
                    s_delete,
                    s_delete_msg,
                    s_invalid_manifest,
                    items,
                });
            }
            ScreenMode::Backups => {
                let ready = r.read_bool()?;
                let loading = r.read_bool()?;
                let error = r.read_str()?;
                let s_create = r.read_str()?;
                let s_import = r.read_str()?;
                let s_refresh = r.read_str()?;
                let s_empty = r.read_str()?;
                let s_restore = r.read_str()?;
                let s_export = r.read_str()?;
                let s_delete = r.read_str()?;
                let s_restore_msg = r.read_str()?;
                let s_delete_msg = r.read_str()?;
                let count = (r.read_u32()? as usize).min(256);
                let mut items = Vec::with_capacity(count);
                for _ in 0..count {
                    items.push(BackupItem {
                        id: r.read_str()?,
                        title: r.read_str()?,
                        size_str: r.read_str()?,
                    });
                }
                st.library = LibraryPayload::Backups(BackupsState {
                    ready,
                    loading,
                    error,
                    s_create,
                    s_import,
                    s_refresh,
                    s_empty,
                    s_restore,
                    s_export,
                    s_delete,
                    s_restore_msg,
                    s_delete_msg,
                    items,
                });
            }
            ScreenMode::Files => {
                let count = (r.read_u32()? as usize).min(64);
                let mut items = Vec::with_capacity(count);
                for _ in 0..count {
                    items.push(ImportKindItem {
                        kind: r.read_str()?,
                        label: r.read_str()?,
                        enabled: r.read_bool()?,
                    });
                }
                st.library = LibraryPayload::Files(FilesState { items });
            }
            ScreenMode::Patches => {
                st.library = LibraryPayload::Patches(decode_patches(&mut r)?);
            }
            ScreenMode::Settings => {
                st.library = LibraryPayload::Settings(decode_settings(&mut r)?);
            }
            ScreenMode::Controls => {
                let busy = r.read_bool()?;
                let loading = r.read_bool()?;
                let error = r.read_str()?;
                let unavailable = r.read_str()?;
                let can_delete = r.read_bool()?;
                let show_bg = r.read_bool()?;
                let bg_thumb_id = r.read_u64()?;
                let selected_id = r.read_str()?;
                let active_id = r.read_str()?;
                let selected_title = r.read_str()?;
                let selected_meta = r.read_str()?;
                let selected_notes_full = r.read_str()?;
                let s_header = r.read_str()?;
                let s_new = r.read_str()?;
                let s_import = r.read_str()?;
                let s_apply = r.read_str()?;
                let s_applied = r.read_str()?;
                let s_export = r.read_str()?;
                let s_copy = r.read_str()?;
                let s_delete = r.read_str()?;
                let s_more = r.read_str()?;
                let s_bg_label = r.read_str()?;
                let s_notes_label = r.read_str()?;
                let s_loading = r.read_str()?;
                let s_empty = r.read_str()?;
                let s_refresh = r.read_str()?;
                let s_apply_confirm = r.read_str()?;
                let s_delete_confirm = r.read_str()?;
                let pn = (r.read_u32()? as usize).min(256);
                let mut packs = Vec::with_capacity(pn);
                for _ in 0..pn {
                    packs.push(ControlPackItem {
                        id: r.read_str()?,
                        name: r.read_str()?,
                        active: r.read_bool()?,
                        selected: r.read_bool()?,
                        locked: r.read_bool()?,
                    });
                }
                let nn = (r.read_u32()? as usize).min(128);
                let mut nodes = Vec::with_capacity(nn);
                for _ in 0..nn {
                    nodes.push(ControlCanvasNode {
                        x: r.read_f32()?,
                        y: r.read_f32()?,
                        w: r.read_f32()?,
                        h: r.read_f32()?,
                        kind: r.read_u8()?,
                        is_rect: r.read_bool()?,
                        label: r.read_str()?,
                        bg_argb: r.read_u32()?,
                        stroke_argb: r.read_u32()?,
                        opacity: r.read_f32()?,
                        knob_ratio: r.read_f32()?,
                        thumb_id: r.read_u64()?,
                    });
                }
                st.library = LibraryPayload::Controls(ControlsState {
                    busy,
                    loading,
                    error,
                    unavailable,
                    can_delete,
                    show_bg,
                    bg_thumb_id,
                    selected_id,
                    active_id,
                    selected_title,
                    selected_meta,
                    selected_notes_full,
                    s_header,
                    s_new,
                    s_import,
                    s_apply,
                    s_applied,
                    s_export,
                    s_copy,
                    s_delete,
                    s_more,
                    s_bg_label,
                    s_notes_label,
                    s_loading,
                    s_empty,
                    s_refresh,
                    s_apply_confirm,
                    s_delete_confirm,
                    packs,
                    nodes,
                });
            }
            ScreenMode::Logs => {
                let loading = r.read_bool()?;
                let filter = r.read_u8()?;
                let s_refresh = r.read_str()?;
                let s_copy = r.read_str()?;
                let s_export_game = r.read_str()?;
                let s_share_crash = r.read_str()?;
                let s_export_launcher = r.read_str()?;
                let s_filter_all = r.read_str()?;
                let s_filter_err = r.read_str()?;
                let s_filter_warn = r.read_str()?;
                let s_filter_info = r.read_str()?;
                let s_empty = r.read_str()?;
                let ln = (r.read_u32()? as usize).min(1000);
                let mut lines = Vec::with_capacity(ln);
                for _ in 0..ln {
                    lines.push(LogLineItem {
                        level: r.read_u8()?,
                        text: r.read_str()?,
                    });
                }
                st.library = LibraryPayload::Logs(LogsState {
                    loading,
                    filter,
                    s_refresh,
                    s_copy,
                    s_export_game,
                    s_share_crash,
                    s_export_launcher,
                    s_filter_all,
                    s_filter_err,
                    s_filter_warn,
                    s_filter_info,
                    s_empty,
                    lines,
                });
            }
            ScreenMode::Activity => {
                let filter = r.read_u8()?;
                let s_filter_all = r.read_str()?;
                let s_filter_cfg = r.read_str()?;
                let s_filter_task = r.read_str()?;
                let s_filter_tip = r.read_str()?;
                let s_clear = r.read_str()?;
                let s_clear_title = r.read_str()?;
                let s_clear_msg = r.read_str()?;
                let s_clear_confirm = r.read_str()?;
                let s_session_badge = r.read_str()?;
                let s_empty_title = r.read_str()?;
                let s_empty_desc = r.read_str()?;
                let an = (r.read_u32()? as usize).min(128);
                let mut items = Vec::with_capacity(an);
                for _ in 0..an {
                    items.push(ActivityItem {
                        icon: r.read_u8()?,
                        text: r.read_str()?,
                        meta: r.read_str()?,
                    });
                }
                st.library = LibraryPayload::Activity(ActivityState {
                    filter,
                    s_filter_all,
                    s_filter_cfg,
                    s_filter_task,
                    s_filter_tip,
                    s_clear,
                    s_clear_title,
                    s_clear_msg,
                    s_clear_confirm,
                    s_session_badge,
                    s_empty_title,
                    s_empty_desc,
                    items,
                });
            }
            ScreenMode::News => {
                let loading = r.read_bool()?;
                let error_banner = r.read_str()?;
                let s_refresh = r.read_str()?;
                let s_empty = r.read_str()?;
                let nn = (r.read_u32()? as usize).min(128);
                let mut items = Vec::with_capacity(nn);
                for _ in 0..nn {
                    let title = r.read_str()?;
                    let meta = r.read_str()?;
                    let body = r.read_str()?;
                    let kn = (r.read_u32()? as usize).min(16);
                    let mut links = Vec::with_capacity(kn);
                    for _ in 0..kn {
                        links.push((r.read_str()?, r.read_str()?));
                    }
                    items.push(NewsItem {
                        title,
                        meta,
                        body,
                        links,
                    });
                }
                st.library = LibraryPayload::News(NewsState {
                    loading,
                    error_banner,
                    s_refresh,
                    s_empty,
                    items,
                });
            }
            ScreenMode::Workshop => {
                let is_mod = r.read_bool()?;
                let loading = r.read_bool()?;
                let has_more = r.read_bool()?;
                let filters_open = r.read_bool()?;
                let query = r.read_str()?;
                let count_text = r.read_str()?;
                let error = r.read_str()?;
                let s_search_hint = r.read_str()?;
                let s_filters_btn = r.read_str()?;
                let s_reset = r.read_str()?;
                let s_load_more = r.read_str()?;
                let s_retry = r.read_str()?;
                let s_loading = r.read_str()?;
                let s_empty_title = r.read_str()?;
                let s_empty_desc = r.read_str()?;
                let s_footer_note = r.read_str()?;
                let filter_chips = decode_setting_chips(&mut r)?;
                let n = (r.read_u32()? as usize).min(256);
                let mut items = Vec::with_capacity(n);
                for _ in 0..n {
                    items.push(WorkshopCardItem {
                        id: r.read_str()?,
                        title: r.read_str()?,
                        subtitle: r.read_str()?,
                        votes_badge: r.read_str()?,
                        comments_badge: r.read_str()?,
                        right_badge: r.read_str()?,
                        foot_meta: r.read_str()?,
                        install_label: r.read_str()?,
                        install_action: r.read_str()?,
                        install_state: r.read_u8()?,
                        install_enabled: r.read_bool()?,
                        banner_thumb_id: r.read_u64()?,
                        icon_thumb_id: r.read_u64()?,
                    });
                }
                st.library = LibraryPayload::Workshop(WorkshopState {
                    is_mod,
                    loading,
                    has_more,
                    filters_open,
                    query,
                    count_text,
                    error,
                    s_search_hint,
                    s_filters_btn,
                    s_reset,
                    s_load_more,
                    s_retry,
                    s_loading,
                    s_empty_title,
                    s_empty_desc,
                    s_footer_note,
                    filter_chips,
                    items,
                });
            }
            ScreenMode::Downloads => {
                let concurrent_limit = r.read_u8()?.clamp(1, 5);
                let has_history = r.read_bool()?;
                let s_title = r.read_str()?;
                let s_limit_label = r.read_str()?;
                let s_clear_all = r.read_str()?;
                let s_clear_msg = r.read_str()?;
                let s_empty_title = r.read_str()?;
                let s_browse_btn = r.read_str()?;
                let n = (r.read_u32()? as usize).min(256);
                let mut tasks = Vec::with_capacity(n);
                for _ in 0..n {
                    let id = r.read_u64()?;
                    let icon = r.read_u8()?;
                    let source = r.read_str()?;
                    let name = r.read_str()?;
                    let status_label = r.read_str()?;
                    let size_text = r.read_str()?;
                    let message = r.read_str()?;
                    let progress = r.read_i32()?;
                    let running = r.read_bool()?;
                    let failed = r.read_bool()?;
                    let completed = r.read_bool()?;
                    let bn = (r.read_u32()? as usize).min(12);
                    let mut buttons = Vec::with_capacity(bn);
                    for _ in 0..bn {
                        buttons.push(SettingBtn {
                            label: r.read_str()?,
                            action: r.read_str()?,
                            style: r.read_u8()?,
                            enabled: r.read_bool()?,
                        });
                    }
                    tasks.push(DownloadTaskItem {
                        id,
                        icon,
                        source,
                        name,
                        status_label,
                        size_text,
                        message,
                        progress,
                        running,
                        failed,
                        completed,
                        buttons,
                    });
                }
                st.library = LibraryPayload::Downloads(DownloadsState {
                    concurrent_limit,
                    has_history,
                    s_title,
                    s_limit_label,
                    s_clear_all,
                    s_clear_msg,
                    s_empty_title,
                    s_browse_btn,
                    tasks,
                });
            }
            ScreenMode::ModProjects => {
                let busy = r.read_bool()?;
                let has_legacy_session = r.read_bool()?;
                let error = r.read_str()?;
                let s_title = r.read_str()?;
                let s_subtitle = r.read_str()?;
                let s_new_btn = r.read_str()?;
                let s_import_btn = r.read_str()?;
                let s_refresh = r.read_str()?;
                let s_empty = r.read_str()?;
                let s_legacy_btn = r.read_str()?;
                let s_loading = r.read_str()?;
                let n = (r.read_u32()? as usize).min(256);
                let mut items = Vec::with_capacity(n);
                for _ in 0..n {
                    items.push(ModProjectItem {
                        name: r.read_str()?,
                        path: r.read_str()?,
                        abs_path: r.read_str()?,
                        thumb_id: r.read_u64()?,
                    });
                }
                st.library = LibraryPayload::ModProjects(ModProjectsState {
                    busy,
                    has_legacy_session,
                    error,
                    s_title,
                    s_subtitle,
                    s_new_btn,
                    s_import_btn,
                    s_refresh,
                    s_empty,
                    s_legacy_btn,
                    s_loading,
                    items,
                });
            }
            ScreenMode::Gog => st.library = LibraryPayload::Gog(GogState::decode(&mut r)?),
            ScreenMode::Steam => st.library = LibraryPayload::Steam(SteamState::decode(&mut r)?),
            ScreenMode::Notice => {
                let saving = r.read_bool()?;
                let failed = r.read_bool()?;
                let title = r.read_str()?;
                let error_msg = r.read_str()?;
                let s_exit_btn = r.read_str()?;
                let s_accept_btn = r.read_str()?;
                let n = (r.read_u32()? as usize).min(16);
                let mut sections = Vec::with_capacity(n);
                for _ in 0..n {
                    let heading = r.read_str()?;
                    let body = r.read_str()?;
                    let kn = (r.read_u32()? as usize).min(12);
                    let mut links = Vec::with_capacity(kn);
                    for _ in 0..kn {
                        links.push((r.read_str()?, r.read_str()?));
                    }
                    sections.push(NoticeSectionItem {
                        heading,
                        body,
                        links,
                    });
                }
                st.library = LibraryPayload::Notice(NoticeState {
                    saving,
                    failed,
                    title,
                    error_msg,
                    s_exit_btn,
                    s_accept_btn,
                    sections,
                });
            }
        }

        Some(st)
    }
}
