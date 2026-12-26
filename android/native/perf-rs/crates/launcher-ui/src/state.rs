//! Binary-decoded UI state snapshot (protocol v8) and theme palettes matching `LauncherTheme.kt`.
//! Supports Phase 1 (Home/.NET), Phase 2 (Library), Phase 3 (Settings/Controls/Logs/Activity/News),
//! and Phase 4 (Store/Workshop/Downloads/ModProjects/Notice/Crash).

#![allow(dead_code)]

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum Skin {
    Liquid = 0,
    Tml = 1,
    Default = 2,
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum ScreenMode {
    Home = 0,
    DotnetDownload = 1,
    Games = 2,
    Versions = 3,
    InstalledVersions = 4,
    Instances = 5,
    ManageMods = 6,
    Packs = 7,
    Players = 8,
    Worlds = 9,
    Textures = 10,
    Backups = 11,
    Files = 12,
    Patches = 13,
    Settings = 14,
    Controls = 15,
    Logs = 16,
    Activity = 17,
    News = 18,
    Workshop = 19,
    Downloads = 20,
    ModProjects = 21,
    Notice = 22,
    Steam = 23,
    Gog = 24,
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum ModalKind {
    None = 0,
    DotnetSetup = 1,
    PerfFixesConflict = 2,
    LowRamWarning = 3,
    LaunchError = 4,
    RuntimeCheck = 5,
    ExitConfirm = 6,
    Help = 7,
    CrashReport = 8,
    MissingDepInstall = 9,
}

/// Stable icon IDs shared between `RustUiBridge.kt` and `tml-launcher-ui-rs`.
pub mod icon_id {
    pub const HOME: u8 = 0;
    pub const GAME: u8 = 1;
    pub const MOD: u8 = 2;
    pub const WRENCH: u8 = 3;
    pub const SLIDERS: u8 = 4;
    pub const SETTINGS: u8 = 5;
    pub const PLAY: u8 = 6;
    pub const CHECK: u8 = 7;
    pub const CHEVRON: u8 = 8;
    pub const DOWNLOAD: u8 = 9;
    pub const INFO: u8 = 10;
    pub const FILE: u8 = 11;
    pub const FOLDER: u8 = 12;
    pub const PATCH: u8 = 13;
    pub const USER: u8 = 14;
    pub const CLOSE: u8 = 15;
    pub const RESET: u8 = 16;
    pub const WALLPAPER: u8 = 17;
    pub const TERRARIA_LOGO: u8 = 19;
    pub const TML_LOGO: u8 = 20;
    pub const STEAM_BRAND: u8 = 21;
    pub const GOG_BRAND: u8 = 22;
    pub const TERRARIA_MOBILE: u8 = 23;
    pub const PLUS: u8 = 24;
    pub const TRASH: u8 = 25;
    pub const SEARCH: u8 = 26;
    pub const LOCK: u8 = 27;
    pub const UNLOCK: u8 = 28;
    pub const ARROW_BACK: u8 = 29;
    pub const EXPORT: u8 = 30;
    pub const CHART: u8 = 31;
    pub const JOYSTICK: u8 = 32;
    pub const LAYOUT: u8 = 33;
    pub const COPY: u8 = 34;
    pub const POCKET_LAUNCHER: u8 = 35;
    pub const STEAM_ICON: u8 = 36;
    pub const STEAM_CLOUD: u8 = 37;
    pub const STEAM_LOCK: u8 = 38;
    pub const LANGUAGE: u8 = 39;
    pub const COUNT: usize = 40;
}

#[derive(Clone, Debug, Default)]
pub struct QuickToolItem {
    pub id: String,
    pub icon: u8,
    pub title: String,
    pub subtitle: String,
}

#[derive(Clone, Debug, Default)]
pub struct TopTabItem {
    pub action: String,
    pub label: String,
    pub selected: bool,
}

#[derive(Copy, Clone, Debug)]
pub struct Rgba(pub f32, pub f32, pub f32, pub f32);

impl Rgba {
    pub const WHITE: Rgba = Rgba(1.0, 1.0, 1.0, 1.0);
    pub const TRANSPARENT: Rgba = Rgba(0.0, 0.0, 0.0, 0.0);

    pub const fn from_rgb_hex(rgb: u32, a: f32) -> Self {
        Self(
            ((rgb >> 16) & 0xFF) as f32 / 255.0,
            ((rgb >> 8) & 0xFF) as f32 / 255.0,
            (rgb & 0xFF) as f32 / 255.0,
            a,
        )
    }

    pub const fn from_argb_hex(argb: u32) -> Self {
        Self(
            ((argb >> 16) & 0xFF) as f32 / 255.0,
            ((argb >> 8) & 0xFF) as f32 / 255.0,
            (argb & 0xFF) as f32 / 255.0,
            ((argb >> 24) & 0xFF) as f32 / 255.0,
        )
    }

    pub const fn with_alpha(self, a: f32) -> Self {
        Self(self.0, self.1, self.2, a)
    }

    pub const fn to_array(self) -> [f32; 4] {
        [self.0, self.1, self.2, self.3]
    }
}

#[derive(Copy, Clone, Debug)]
pub struct ThemePalette {
    pub bg: Rgba,
    pub surface: Rgba,
    pub selected: Rgba,
    pub on_surface: Rgba,
    pub on_surface_variant: Rgba,
    pub outline: Rgba,
    pub primary: Rgba,
    pub on_primary: Rgba,
    pub success: Rgba,
    pub warning: Rgba,
    pub error: Rgba,
}

impl ThemePalette {
    /// Exact color tokens from `LauncherTheme.kt`.
    pub fn for_skin(skin: Skin, dark: bool) -> Self {
        let hex: [u32; 7] = match (skin, dark) {
            (Skin::Tml, true) => [
                0x131b37, 0x212b4f, 0x34477e, 0xf1f5ff, 0xbec9ee, 0x465889, 0xa9c6ff,
            ],
            (Skin::Tml, false) => [
                0xe4ecf8, 0xf6f9ff, 0xdde7f7, 0x1d2a47, 0x53648a, 0xb7c5df, 0x4369a6,
            ],
            (Skin::Liquid, true) => [
                0x080b13, 0x181c28, 0x223851, 0xe8ecf5, 0x98a2b8, 0x333743, 0x3898ff,
            ],
            (Skin::Liquid, false) => [
                0xeef1f8, 0xf7f8fc, 0xdbeaff, 0x1c1f26, 0x586074, 0xd3d7e0, 0x007aff,
            ],
            (Skin::Default, true) => [
                0x151c19, 0x1d2721, 0x2c3c2a, 0xeef3e8, 0xa1b09f, 0x364337, 0xb9d497,
            ],
            (Skin::Default, false) => [
                0xf3f5f0, 0xffffff, 0xe9f0e5, 0x1c2d25, 0x68766d, 0xe1e6df, 0x2e674d,
            ],
        };
        let bg = Rgba::from_rgb_hex(hex[0], 1.0);
        Self {
            bg,
            surface: Rgba::from_rgb_hex(hex[1], 1.0),
            selected: Rgba::from_rgb_hex(hex[2], 1.0),
            on_surface: Rgba::from_rgb_hex(hex[3], 1.0),
            on_surface_variant: Rgba::from_rgb_hex(hex[4], 1.0),
            outline: Rgba::from_rgb_hex(hex[5], 1.0),
            primary: Rgba::from_rgb_hex(hex[6], 1.0),
            on_primary: if dark { bg } else { Rgba::WHITE },
            success: Rgba::from_rgb_hex(if dark { 0x9ed48e } else { 0x2f6b22 }, 1.0),
            warning: Rgba::from_rgb_hex(if dark { 0xf59e0b } else { 0xb45309 }, 1.0),
            error: Rgba::from_rgb_hex(if dark { 0xf87171 } else { 0xdc2626 }, 1.0),
        }
    }
}

// ---------------------------------------------------------------------------
// Phase 2 Library Payloads
// ---------------------------------------------------------------------------

#[derive(Clone, Debug, Default)]
pub struct EditionCard {
    pub source_id: String,
    pub label: String,
    pub version_pill: String,
    pub manage_label: String,
    pub manage_enabled: bool,
    pub primary_label: String,
    pub primary_enabled: bool,
    pub secondary_label: String,
    pub secondary_enabled: bool,
    pub is_android: bool,
    pub android_unlocked: bool,
    pub accent_rgb: u32,
    pub icon_id: u8,
}

#[derive(Clone, Debug, Default)]
pub struct ReleaseItem {
    pub id: String,
    pub tag: String,
    pub name: String,
    pub subtitle: String,
    pub badge: String,
    pub is_preview: bool,
    pub is_current: bool,
    pub confirm_msg: String,
    pub task_status: String,
    pub task_percent: i32,
}

#[derive(Clone, Debug, Default)]
pub struct CatalogState {
    pub title: String,
    pub summary: String,
    pub query: String,
    pub channel: u8, // 0=all, 1=stable, 2=preview
    pub sort: u8,    // 0=latest, 1=oldest, 2=name
    pub source: u8,  // 0=auto, 1=gitee, 2=github
    pub loading: bool,
    pub pinned: bool,
    pub has_more: bool,
    pub busy: bool,
    pub error: String,
    pub s_all: String,
    pub s_stable: String,
    pub s_preview: String,
    pub s_sort_label: String,
    pub s_source_label: String,
    pub s_versions_btn: String,
    pub s_import_zip: String,
    pub s_search_hint: String,
    pub s_load_more: String,
    pub s_retry: String,
    pub s_download_btn: String,
    pub s_empty: String,
    pub s_pinned_hint: String,
    pub s_loading: String,
    pub s_collapse_btn: String,
    pub can_collapse: bool,
    pub items: Vec<ReleaseItem>,
}

#[derive(Clone, Debug, Default)]
pub struct GamesState {
    pub game_tab: u8, // 0 = terraria editions, 1 = tml
    pub catalog_expanded: bool,
    pub editions: Vec<EditionCard>,
    pub tml_panel_title: String,
    pub tml_current_title: String,
    pub tml_current_sub: String,
    pub tml_has_installed: bool,
    pub tml_can_switch: bool,
    pub tml_switch_label: String,
    pub tml_manage_label: String,
    pub tml_releases_title: String,
    pub tml_expand_label: String,
    pub catalog: CatalogState,
}

#[derive(Clone, Debug, Default)]
pub struct InstalledVersionItem {
    pub id: String,
    pub version: String,
    pub subtitle: String,
    pub active: bool,
    pub available: bool,
    pub confirm_title: String,
    pub confirm_msg: String,
}

#[derive(Clone, Debug, Default)]
pub struct InstalledVersionsState {
    pub ready: bool,
    pub s_releases_btn: String,
    pub s_import_zip: String,
    pub s_empty: String,
    pub s_set_active: String,
    pub s_active_lbl: String,
    pub s_uninstall: String,
    pub items: Vec<InstalledVersionItem>,
}

#[derive(Clone, Debug, Default)]
pub struct InstanceItem {
    pub id: String,
    pub title: String,
    pub detail: String,
    pub active: bool,
    pub archived: bool,
    pub deleting: bool,
    pub is_default: bool,
}

#[derive(Clone, Debug, Default)]
pub struct InstancesState {
    pub ready: bool,
    pub s_create_btn: String,
    pub s_backups_btn: String,
    pub s_switch: String,
    pub s_rename: String,
    pub s_archive: String,
    pub s_unarchive: String,
    pub s_delete: String,
    pub s_continue_delete: String,
    pub s_delete_msg: String,
    pub items: Vec<InstanceItem>,
}

#[derive(Clone, Debug, Default)]
pub struct ModItem {
    pub id: String,
    pub title: String,
    pub meta: String,
    pub size_str: String,
    pub update_badge: String,
    pub error: String,
    pub builtin: bool,
    pub enabled: bool,
    pub thumb_id: u64,
}

#[derive(Clone, Debug, Default)]
pub struct ModsState {
    pub ready: bool,
    pub checking_updates: bool,
    pub can_update: bool,
    pub can_manage: bool,
    pub has_pending_updates: bool,
    pub update_count: i32,
    pub compact_mode: bool,
    pub query: String,
    pub filter: u8, // 0=all, 1=on, 2=off, 3=updates
    pub sort: u8,   // 0=name, 1=enabled, 2=size, 3=updated, 4=updates
    pub s_tab_mods: String,
    pub s_tab_resources: String,
    pub s_search_hint: String,
    pub s_filter_all: String,
    pub s_filter_on: String,
    pub s_filter_off: String,
    pub s_filter_updates: String,
    pub s_sort_label: String,
    pub s_update_btn: String,
    pub s_enable_all: String,
    pub s_disable_all: String,
    pub s_view_toggle: String,
    pub s_empty_title: String,
    pub s_empty_desc: String,
    pub s_reset_filter: String,
    pub s_config_btn: String,
    pub s_enable_all_msg: String,
    pub s_disable_all_msg: String,
    pub total_mods_unfiltered: i32,
    pub items: Vec<ModItem>,
}

#[derive(Clone, Debug, Default)]
pub struct PackItem {
    pub name: String,
    pub subtitle: String,
    pub mod_count: i32,
    pub mods_preview: String,
}

#[derive(Clone, Debug, Default)]
pub struct PacksState {
    pub ready: bool,
    pub can_share_current: bool,
    pub query: String,
    pub sort: u8, // 0=name, 1=size
    pub header_title: String,
    pub header_sub: String,
    pub s_search_hint: String,
    pub s_sort_label: String,
    pub s_save_pack: String,
    pub s_share_current: String,
    pub s_import_code: String,
    pub s_import_json: String,
    pub s_apply: String,
    pub s_share: String,
    pub s_export: String,
    pub s_details: String,
    pub s_delete: String,
    pub s_empty_title: String,
    pub s_empty_desc: String,
    pub s_apply_msg: String,
    pub s_delete_msg: String,
    pub items: Vec<PackItem>,
}

#[derive(Clone, Debug, Default)]
pub struct SaveItem {
    pub file: String,
    pub name: String,
    pub selected: bool,
    pub favorite: bool,
    pub readable: bool,
    pub can_rename: bool,
    pub partial: bool,
    pub snapshot: bool,
    pub drawn_wing: bool,
    pub female: bool,
    pub special: bool,
    pub wings: [(i32, u64); 2],
    pub difficulty: String,
    pub duration_or_size: String,
    pub hp_or_date: String,
    pub mp_or_seed: String,
    pub dimensions: String,
    pub sprite: u64,
    pub layers: [u64; 26],
    pub colors: [u32; 7],
}

#[derive(Clone, Debug, Default)]
pub struct StoredItem {
    pub slot: i32,
    pub sprite: u64,
    pub stack: i32,
    pub favorite: bool,
    pub name: String,
    pub section: String,
    pub location: String,
    pub tip: String,
    pub source: String,
    pub prefix: String,
    pub bonus: String,
    pub item_id: i32,
    pub defense: i32,
    pub wing: bool,
    pub hidden: bool,
    pub pending: bool,
    pub frames: i32,
}

#[derive(Clone, Debug, Default)]
pub struct SavesState {
    pub is_player: bool,
    pub editable: bool,
    pub status: String,
    pub error: bool,
    pub labels: Vec<String>,
    pub art: [u64; 13],
    pub expanded: String,
    pub loading: bool,
    pub inline_hint: bool,
    pub draft: String,
    pub map_path: String,
    pub map_size: (u32, u32),
    pub cached: bool,
    pub catalog: bool,
    pub spawn: (f32, f32),
    pub group: i32,
    pub horizontal: bool,
    pub partial: bool,
    pub contents: Vec<StoredItem>,
    pub items: Vec<SaveItem>,
}

#[derive(Clone, Debug, Default)]
pub struct TextureItem {
    pub file: String,
    pub title: String,
    pub summary: String,
    pub description: String,
    pub archived: bool,
    pub valid: bool,
    pub thumb_id: u64,
}

#[derive(Clone, Debug, Default)]
pub struct TexturesState {
    pub ready: bool,
    pub loading: bool,
    pub query: String,
    pub error: String,
    pub s_tab_mods: String,
    pub s_tab_resources: String,
    pub s_search_hint: String,
    pub s_import_btn: String,
    pub s_refresh: String,
    pub s_empty: String,
    pub s_in_game_lbl: String,
    pub s_details: String,
    pub s_delete: String,
    pub s_delete_msg: String,
    pub s_invalid_manifest: String,
    pub items: Vec<TextureItem>,
}

#[derive(Clone, Debug, Default)]
pub struct BackupItem {
    pub id: String,
    pub title: String,
    pub size_str: String,
}

#[derive(Clone, Debug, Default)]
pub struct BackupsState {
    pub ready: bool,
    pub loading: bool,
    pub error: String,
    pub s_create: String,
    pub s_import: String,
    pub s_refresh: String,
    pub s_empty: String,
    pub s_restore: String,
    pub s_export: String,
    pub s_delete: String,
    pub s_restore_msg: String,
    pub s_delete_msg: String,
    pub items: Vec<BackupItem>,
}

#[derive(Clone, Debug, Default)]
pub struct ImportKindItem {
    pub kind: String,
    pub label: String,
    pub enabled: bool,
}

#[derive(Clone, Debug, Default)]
pub struct FilesState {
    pub items: Vec<ImportKindItem>,
}

#[derive(Clone, Debug, Default)]
pub struct PatchItem {
    pub id: String,
    pub title: String,
    pub description: String,
    pub meta_line: String,
    pub status_badge: String,
    pub enabled: bool,
    pub required: bool,
    pub thumb_id: u64,
}

#[derive(Clone, Debug, Default)]
pub struct PatchesState {
    pub scope: u8, // 0=game, 1=mod
    pub s_tab_game: String,
    pub s_tab_mod: String,
    pub s_import_patch: String,
    pub s_settings_btn: String,
    pub s_footer_note: String,
    pub s_empty_title: String,
    pub s_empty_desc: String,
    pub items: Vec<PatchItem>,
}

// ---- Phase 3: Settings, Controls, Logs, Activity, News ----

#[derive(Clone, Debug, Default)]
pub struct SettingCategory {
    pub id: String,
    pub label: String,
    pub icon: u8,
    pub badge: String,
    pub selected: bool,
}

#[derive(Clone, Debug, Default)]
pub struct SettingBtn {
    pub label: String,
    pub action: String,
    pub style: u8, // 0=normal, 1=primary, 2=selected, 3=destructive
    pub enabled: bool,
}

#[derive(Clone, Debug, Default)]
pub struct SettingChip {
    pub label: String,
    pub action: String,
    pub selected: bool,
    pub enabled: bool,
    pub progress: i32, // -1 if idle, else 0..100
}

#[derive(Clone, Debug, Default)]
pub struct SettingOptionCard {
    pub title: String,
    pub tag: String,
    pub summary: String,
    pub selected: bool,
    pub highlighted_tag: bool,
    pub action: String,
}

#[derive(Clone, Debug, Default)]
pub struct SettingMetric {
    pub label: String,
    pub level: u8, // 0..4
    pub warn_high: bool,
}

#[derive(Clone, Debug)]
pub enum SettingBlock {
    Banner {
        text: String,
        tone: u8, // 0=muted, 1=warn, 2=error
        btn_label: String,
        btn_action: String,
    },
    ActionRow {
        title: String,
        detail: String,
        icon: u8, // 255 = none
        badge: String,
        buttons: Vec<SettingBtn>,
    },
    ToggleRow {
        title: String,
        detail: String,
        checked: bool,
        enabled: bool,
        action: String,
        warning: String,
    },
    ChipsRow {
        title: String,
        detail: String,
        warning: String,
        chips: Vec<SettingChip>,
    },
    OptionCards {
        cols_wide: u8,
        cards: Vec<SettingOptionCard>,
    },
    MeterBar {
        metrics: Vec<SettingMetric>,
        toggle_label: String,
        toggle_action: String,
    },
    KeyValueGrid {
        pairs: Vec<(String, String)>,
    },
    SliderBlock {
        id: u32,
        title: String,
        detail: String,
        value: i32,
        min: i32,
        max: i32,
        step: i32,
        value_text: String,
        unit: String,
        action_prefix: String,
        edit_action: String,
        presets: Vec<SettingChip>,
        warning: String,
    },
    RamBar {
        used_pct: f32,
        alloc_pct: f32,
        over_avail: bool,
        left_text: String,
        right_text: String,
    },
    HeroHeader {
        icon: u8,
        thumb_id: u64,
        title: String,
        subtitle: String,
        badge: String,
    },
    Divider {
        label: String,
    },
}

#[derive(Clone, Debug, Default)]
pub struct SettingPanel {
    pub title: String,
    pub subtitle: String,
    pub collapsible: bool,
    pub expanded: bool,
    pub expand_action: String,
    pub has_master_toggle: bool,
    pub master_checked: bool,
    pub master_label: String,
    pub master_action: String,
    pub blocks: Vec<SettingBlock>,
}

#[derive(Clone, Debug, Default)]
pub struct SettingsState {
    pub standalone: bool,
    pub search_query: String,
    pub s_search_hint: String,
    pub categories: Vec<SettingCategory>,
    pub embedded_patches: Option<PatchesState>,
    pub panels: Vec<SettingPanel>,
}

#[derive(Clone, Debug, Default)]
pub struct ControlPackItem {
    pub id: String,
    pub name: String,
    pub active: bool,
    pub selected: bool,
    pub locked: bool,
}

#[derive(Clone, Debug, Default)]
pub struct ControlCanvasNode {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
    pub kind: u8, // 0=stick, 1=btn, 2=radial, 4=touchpad
    pub is_rect: bool,
    pub label: String,
    pub bg_argb: u32,
    pub stroke_argb: u32,
    pub opacity: f32,
    pub knob_ratio: f32,
    pub thumb_id: u64,
}

#[derive(Clone, Debug, Default)]
pub struct ControlsState {
    pub busy: bool,
    pub loading: bool,
    pub error: String,
    pub unavailable: String,
    pub can_delete: bool,
    pub show_bg: bool,
    pub bg_thumb_id: u64,
    pub selected_id: String,
    pub active_id: String,
    pub selected_title: String,
    pub selected_meta: String,
    pub selected_notes_full: String,
    pub s_header: String,
    pub s_new: String,
    pub s_import: String,
    pub s_apply: String,
    pub s_applied: String,
    pub s_export: String,
    pub s_copy: String,
    pub s_delete: String,
    pub s_more: String,
    pub s_bg_label: String,
    pub s_notes_label: String,
    pub s_loading: String,
    pub s_empty: String,
    pub s_refresh: String,
    pub s_apply_confirm: String,
    pub s_delete_confirm: String,
    pub packs: Vec<ControlPackItem>,
    pub nodes: Vec<ControlCanvasNode>,
}

#[derive(Clone, Debug, Default)]
pub struct LogLineItem {
    pub level: u8, // 0=normal, 1=info, 2=warn, 3=error, 4=debug
    pub text: String,
}

#[derive(Clone, Debug, Default)]
pub struct LogsState {
    pub loading: bool,
    pub filter: u8, // 0=all, 1=error, 2=warn, 3=info
    pub s_refresh: String,
    pub s_copy: String,
    pub s_export_game: String,
    pub s_share_crash: String,
    pub s_export_launcher: String,
    pub s_filter_all: String,
    pub s_filter_err: String,
    pub s_filter_warn: String,
    pub s_filter_info: String,
    pub s_empty: String,
    pub lines: Vec<LogLineItem>,
}

#[derive(Clone, Debug, Default)]
pub struct ActivityItem {
    pub icon: u8,
    pub text: String,
    pub meta: String,
}

#[derive(Clone, Debug, Default)]
pub struct ActivityState {
    pub filter: u8, // 0=all, 1=config, 2=task, 3=tip
    pub s_filter_all: String,
    pub s_filter_cfg: String,
    pub s_filter_task: String,
    pub s_filter_tip: String,
    pub s_clear: String,
    pub s_clear_title: String,
    pub s_clear_msg: String,
    pub s_clear_confirm: String,
    pub s_session_badge: String,
    pub s_empty_title: String,
    pub s_empty_desc: String,
    pub items: Vec<ActivityItem>,
}

#[derive(Clone, Debug, Default)]
pub struct NewsItem {
    pub title: String,
    pub meta: String,
    pub body: String,
    pub links: Vec<(String, String)>,
}

#[derive(Clone, Debug, Default)]
pub struct NewsState {
    pub loading: bool,
    pub error_banner: String,
    pub s_refresh: String,
    pub s_empty: String,
    pub items: Vec<NewsItem>,
}

// ---- Phase 4: Workshop, Downloads, Mod Projects, First-Run Notice ----

#[derive(Clone, Debug, Default)]
pub struct WorkshopCardItem {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub votes_badge: String,
    pub comments_badge: String,
    pub right_badge: String,
    pub foot_meta: String,
    pub install_label: String,
    pub install_action: String,
    pub install_state: u8, // 0=primary, 1=selected/progress, 2=muted/done
    pub install_enabled: bool,
    pub banner_thumb_id: u64,
    pub icon_thumb_id: u64,
}

#[derive(Clone, Debug, Default)]
pub struct WorkshopState {
    pub is_mod: bool,
    pub loading: bool,
    pub has_more: bool,
    pub filters_open: bool,
    pub query: String,
    pub count_text: String,
    pub error: String,
    pub s_search_hint: String,
    pub s_filters_btn: String,
    pub s_reset: String,
    pub s_load_more: String,
    pub s_retry: String,
    pub s_loading: String,
    pub s_empty_title: String,
    pub s_empty_desc: String,
    pub s_footer_note: String,
    pub filter_chips: Vec<SettingChip>,
    pub items: Vec<WorkshopCardItem>,
}

#[derive(Clone, Debug, Default)]
pub struct DownloadTaskItem {
    pub id: u64,
    pub icon: u8,
    pub source: String,
    pub name: String,
    pub status_label: String,
    pub size_text: String,
    pub message: String,
    pub progress: i32, // -1 if none/indeterminate, else 0..100
    pub running: bool,
    pub failed: bool,
    pub completed: bool,
    pub buttons: Vec<SettingBtn>,
}

#[derive(Clone, Debug, Default)]
pub struct DownloadsState {
    pub concurrent_limit: u8,
    pub has_history: bool,
    pub s_title: String,
    pub s_limit_label: String,
    pub s_clear_all: String,
    pub s_clear_msg: String,
    pub s_empty_title: String,
    pub s_browse_btn: String,
    pub tasks: Vec<DownloadTaskItem>,
}

#[derive(Clone, Debug, Default)]
pub struct ModProjectItem {
    pub name: String,
    pub path: String,
    pub abs_path: String,
    pub thumb_id: u64,
}

#[derive(Clone, Debug, Default)]
pub struct ModProjectsState {
    pub busy: bool,
    pub has_legacy_session: bool,
    pub error: String,
    pub s_title: String,
    pub s_subtitle: String,
    pub s_new_btn: String,
    pub s_import_btn: String,
    pub s_refresh: String,
    pub s_empty: String,
    pub s_legacy_btn: String,
    pub s_loading: String,
    pub items: Vec<ModProjectItem>,
}

#[derive(Clone, Debug, Default)]
pub struct NoticeSectionItem {
    pub heading: String,
    pub body: String,
    pub links: Vec<(String, String)>,
}

#[derive(Clone, Debug, Default)]
pub struct NoticeState {
    pub saving: bool,
    pub failed: bool,
    pub title: String,
    pub error_msg: String,
    pub s_exit_btn: String,
    pub s_accept_btn: String,
    pub sections: Vec<NoticeSectionItem>,
}

#[derive(Clone, Debug, Default)]
pub struct GogState {
    pub width_dp: i32,
    pub ready: bool,
    pub pending: bool,
    pub loading: bool,
    pub error: String,
    pub domain: String,
    pub account: String,
    pub message: String,
    pub owned: bool,
    pub labels: Vec<String>,
    pub installers: Vec<SettingChip>,
}

#[derive(Clone, Debug, Default)]
pub struct SteamState {
    pub phase: String,
    pub width_dp: i32,
    pub ime_bottom: i32,
    pub pending: bool,
    pub error: String,
    pub account: String,
    pub message: String,
    pub can_reconnect: bool,
    pub username: String,
    pub password_len: u32,
    pub guard: String,
    pub diagnostics: bool,
    pub report: String,
    pub owned: bool,
    pub queued: bool,
    pub loading: bool,
    pub header: u64,
    pub game: String,
    pub description: String,
    pub facts: String,
    pub details_error: String,
    pub stale: String,
    pub labels: Vec<String>,
}

#[derive(Clone, Debug, Default)]
pub enum LibraryPayload {
    #[default]
    None,
    Games(GamesState),
    Catalog(CatalogState),
    InstalledVersions(InstalledVersionsState),
    Instances(InstancesState),
    Mods(ModsState),
    Packs(PacksState),
    Saves(SavesState),
    Textures(TexturesState),
    Backups(BackupsState),
    Files(FilesState),
    Patches(PatchesState),
    Settings(SettingsState),
    Controls(ControlsState),
    Logs(LogsState),
    Activity(ActivityState),
    News(NewsState),
    Workshop(WorkshopState),
    Downloads(DownloadsState),
    ModProjects(ModProjectsState),
    Notice(NoticeState),
    Steam(SteamState),
    Gog(GogState),
}

#[derive(Clone, Debug)]
pub struct UiState {
    pub skin: Skin,
    pub font_key: u64,
    pub dark: bool,
    pub motion: bool,
    pub liquid_clear: bool,
    pub liquid_blur: i32,
    pub liquid_transparency: i32,
    pub liquid_highlight: i32,
    pub flow_speed: i32,
    pub flow_fade: i32,
    pub flow_colors: [u32; 4],

    pub screen_mode: ScreenMode,
    pub modal_kind: ModalKind,

    // Shared app chrome
    pub page_title: String,
    pub can_go_back: bool,
    pub rail_active_idx: u8,
    pub top_tabs: Vec<TopTabItem>,
    pub top_import_label: String,
    pub return_to_game_label: String,
    pub s_toast: String,
    pub s_cancel_common: String,
    pub s_close_common: String,
    pub active_search_key: String,

    // Home / .NET fields (Phase 1)
    pub storage_granted: bool,
    pub game_ready: bool,
    pub launch_blocked: bool,
    pub busy: bool,
    pub terraria_ready: bool,
    pub tml_ready: bool,
    pub runtime_ready: bool,
    pub can_prepare_assets: bool,
    pub show_missing_runtime_banner: bool,
    pub show_perf_conflict_banner: bool,
    pub is_downloading_dotnet: bool,
    pub needs_runtime_setup: bool,
    pub net10_supported: bool,
    pub net11_supported: bool,
    pub net10_installed: bool,
    pub net11_installed: bool,
    pub preferred_dotnet_major: u8,
    pub download_major: u8,
    pub download_progress: i32,
    pub enabled_mods_count: i32,
    pub total_mods_count: i32,
    pub active_downloads_count: i32,

    pub s_home_title: String,
    pub s_tab_dashboard: String,
    pub s_tab_overview: String,
    pub s_tab_news: String,
    pub s_storage_banner: String,
    pub s_storage_btn: String,
    pub s_missing_runtime_banner: String,
    pub s_missing_runtime_btn: String,
    pub s_perf_conflict_banner: String,
    pub s_perf_conflict_btn: String,
    pub s_setup_eyebrow: String,
    pub s_ready_badge: String,
    pub s_terraria_title: String,
    pub s_terraria_caption: String,
    pub s_tml_title: String,
    pub s_tml_caption: String,
    pub s_runtime_title: String,
    pub s_runtime_caption: String,
    pub s_quick_tools_header: String,
    pub s_customize_btn: String,
    pub quick_tools: Vec<QuickToolItem>,
    pub s_overview_title: String,
    pub s_overview_version: String,
    pub s_manage_btn: String,
    pub s_stat_mods_label: String,
    pub s_stat_controls_label: String,
    pub s_stat_tasks_label: String,
    pub s_dock_terraria_title: String,
    pub s_dock_terraria_sub: String,
    pub s_dock_tml_version: String,
    pub s_dock_instance_name: String,
    pub s_dock_play_label: String,
    pub s_error_banner: String,

    pub s_dl_status: String,
    pub s_dl_subtitle: String,
    pub s_dl_cancel: String,

    pub s_net_modal_title: String,
    pub s_net_modal_intro: String,
    pub s_net10_desc: String,
    pub s_net11_desc: String,
    pub s_net_badge_installed: String,
    pub s_net_badge_recommended: String,
    pub s_net_error: String,
    pub s_net_later: String,
    pub s_net_confirm_10: String,
    pub s_net_confirm_11: String,

    pub s_modal_title: String,
    pub s_modal_body: String,
    pub s_modal_btn_cancel: String,
    pub s_modal_btn_secondary: String,
    pub s_modal_btn_primary: String,

    // Phase 2 active page payload
    pub library: LibraryPayload,
}

impl Default for UiState {
    fn default() -> Self {
        Self {
            skin: Skin::Tml,
            font_key: 0,
            dark: true,
            motion: true,
            liquid_clear: true,
            liquid_blur: 18,
            liquid_transparency: 48,
            liquid_highlight: 65,
            flow_speed: 100,
            flow_fade: 0,
            flow_colors: [0; 4],
            screen_mode: ScreenMode::Home,
            modal_kind: ModalKind::None,
            page_title: "Home".into(),
            can_go_back: false,
            rail_active_idx: 0,
            top_tabs: Vec::new(),
            top_import_label: String::new(),
            return_to_game_label: String::new(),
            s_toast: String::new(),
            s_cancel_common: "Cancel".into(),
            s_close_common: "Close".into(),
            active_search_key: String::new(),
            storage_granted: true,
            game_ready: false,
            launch_blocked: false,
            busy: false,
            terraria_ready: false,
            tml_ready: false,
            runtime_ready: false,
            can_prepare_assets: false,
            show_missing_runtime_banner: false,
            show_perf_conflict_banner: false,
            is_downloading_dotnet: false,
            needs_runtime_setup: false,
            net10_supported: true,
            net11_supported: true,
            net10_installed: false,
            net11_installed: false,
            preferred_dotnet_major: 10,
            download_major: 10,
            download_progress: -1,
            enabled_mods_count: 0,
            total_mods_count: 0,
            active_downloads_count: 0,
            s_home_title: "Home".into(),
            s_tab_dashboard: "Dashboard".into(),
            s_tab_overview: "Overview".into(),
            s_tab_news: "News".into(),
            s_storage_banner: String::new(),
            s_storage_btn: String::new(),
            s_missing_runtime_banner: String::new(),
            s_missing_runtime_btn: String::new(),
            s_perf_conflict_banner: String::new(),
            s_perf_conflict_btn: String::new(),
            s_setup_eyebrow: "Game Setup".into(),
            s_ready_badge: "0 / 3".into(),
            s_terraria_title: "Terraria".into(),
            s_terraria_caption: String::new(),
            s_tml_title: "tModLoader".into(),
            s_tml_caption: String::new(),
            s_runtime_title: "Runtime".into(),
            s_runtime_caption: String::new(),
            s_quick_tools_header: "Quick Tools".into(),
            s_customize_btn: "Customize".into(),
            quick_tools: Vec::new(),
            s_overview_title: "Overview".into(),
            s_overview_version: String::new(),
            s_manage_btn: "Manage".into(),
            s_stat_mods_label: "Enabled Mods".into(),
            s_stat_controls_label: "Controls".into(),
            s_stat_tasks_label: "Downloads".into(),
            s_dock_terraria_title: "Terraria Assets".into(),
            s_dock_terraria_sub: String::new(),
            s_dock_tml_version: String::new(),
            s_dock_instance_name: "Default".into(),
            s_dock_play_label: "Launch".into(),
            s_error_banner: String::new(),
            s_dl_status: String::new(),
            s_dl_subtitle: String::new(),
            s_dl_cancel: "Cancel".into(),
            s_net_modal_title: "Download .NET Runtime".into(),
            s_net_modal_intro: String::new(),
            s_net10_desc: String::new(),
            s_net11_desc: String::new(),
            s_net_badge_installed: "Installed".into(),
            s_net_badge_recommended: "Recommended".into(),
            s_net_error: String::new(),
            s_net_later: "Later".into(),
            s_net_confirm_10: "Download .NET 10".into(),
            s_net_confirm_11: "Download .NET 11".into(),
            s_modal_title: String::new(),
            s_modal_body: String::new(),
            s_modal_btn_cancel: String::new(),
            s_modal_btn_secondary: String::new(),
            s_modal_btn_primary: String::new(),
            library: LibraryPayload::None,
        }
    }
}

mod protocol;
#[cfg(test)]
mod protocol_tests;
