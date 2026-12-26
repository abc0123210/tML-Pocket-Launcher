//! ABI v3/v4 ARM64 NEON + portable scalar kernels for batched world-tile scanning,
//! `SceneMetrics.ScanAndExportToMain`, `TileDrawing.DrawLiquidBehindTiles`, and
//! `LiquidRenderer.InternalPrepareDraw`.
//!
//! All kernels operate directly over tModLoader's pinned `TileData<T>` buffers
//! and carry portable scalar fallbacks for non-AArch64 targets and host tests.

pub const SCENE_SCAN_FLAG_ORE_FINDER: u32 = 1 << 0;
pub const SCENE_SCAN_FLAG_GLOBAL_NEARBY: u32 = 1 << 1;

pub const SCENE_STATUS_CAMPFIRE: u32 = 1 << 0;
pub const SCENE_STATUS_CAT_BAST: u32 = 1 << 1;
pub const SCENE_STATUS_HEART_LANTERN: u32 = 1 << 2;
pub const SCENE_STATUS_STAR_IN_BOTTLE: u32 = 1 << 3;

pub const LIQUID_CELL_IS_SOLID: u16 = 1 << 0;
pub const LIQUID_CELL_IS_HALF_BRICK: u16 = 1 << 1;
pub const LIQUID_CELL_HAS_LIQUID: u16 = 1 << 2;
pub const LIQUID_CELL_HAS_VISIBLE_LIQUID: u16 = 1 << 3;
pub const LIQUID_CELL_HAS_WALL: u16 = 1 << 4;
pub const LIQUID_CELL_HAS_LEFT_EDGE: u16 = 1 << 5;
pub const LIQUID_CELL_HAS_RIGHT_EDGE: u16 = 1 << 6;
pub const LIQUID_CELL_HAS_TOP_EDGE: u16 = 1 << 7;
pub const LIQUID_CELL_HAS_BOTTOM_EDGE: u16 = 1 << 8;
pub const LIQUID_CELL_HAS_EDGE_DATA: u16 = 1 << 9;

pub const LIQUID_FINISH_FLAG_EDGE_ACTIVE: u32 = 1 << 0;
pub const LIQUID_FINISH_FLAG_COLLECT_LAVA: u32 = 1 << 1;

/// Parameter block for `tml_perf_scan_prepare_area`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct PrepareAreaParams {
    pub tile_states: *const u64,
    pub tile_types: *const u16,
    pub wall_types: *const u16,
    pub tile_stride_y: i32,
    pub start_x: i32,
    pub end_x: i32,
    pub start_y: i32,
    pub end_y: i32,
    pub max_tile_type: i32,
    pub max_wall_type: i32,
    pub out_tile_seen_bits: *mut u64,
    pub out_wall_seen_bits: *mut u64,
}

/// Parameter block for `tml_perf_scan_liquid_behind_candidates`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct LiquidBehindScanParams {
    pub tile_states: *const u64,
    pub tile_types: *const u16,
    pub tile_solid_top: *const u8,
    pub blocks_water: *const u8,
    pub tile_solid_top_len: i32,
    pub blocks_water_len: i32,
    pub tile_stride_y: i32,
    pub x_start: i32,
    pub x_end: i32,
    pub y_start: i32,
    pub y_end: i32,
}

pub const BLACK_SCAN_FLAG_SHOW_INVISIBLE: u32 = 1 << 0;
pub const BLACK_SCAN_FLAG_EDGE_ACTIVE: u32 = 1 << 1;
pub const BLACK_SCAN_FLAG_HAS_LIQUID_RENDERER: u32 = 1 << 2;
pub const BLACK_SCAN_FLAG_DRAW_TO_SCREEN: u32 = 1 << 3;

/// Parameter block for `tml_perf_scan_black_runs`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct BlackRunScanParams {
    pub light_colors: *const f32,
    pub tile_states: *const u64,
    pub tile_types: *const u16,
    pub wall_types: *const u16,
    pub liquids: *const u8,
    pub bright_invis: *const u8,
    pub tile_block_light: *const u8,
    pub wall_transparent: *const u8,
    pub tile_solid: *const u8,
    pub tile_solid_top: *const u8,
    pub liquid_draw_cache: *const u8,
    pub tile_block_light_len: i32,
    pub wall_transparent_len: i32,
    pub tile_solid_len: i32,
    pub tile_solid_top_len: i32,
    pub liquid_draw_cache_len: i32,
    pub light_area_x: i32,
    pub light_area_y: i32,
    pub light_area_w: i32,
    pub light_area_h: i32,
    pub light_map_height: i32,
    pub global_brightness: f32,
    pub tile_stride_y: i32,
    pub x_start: i32,
    pub x_end: i32,
    pub y_start: i32,
    pub y_end: i32,
    pub world_surface: f64,
    pub underworld_layer: i32,
    pub base_threshold: f32,
    pub flags: u32,
    pub liquid_area_x: i32,
    pub liquid_area_y: i32,
    pub liquid_area_h: i32,
    pub liquid_draw_cache_stride: i32,
    pub liquid_draw_cache_off_visible: i32,
    pub liquid_draw_cache_off_surface: i32,
}

/// Parameter block for `tml_perf_scan_wall_candidates`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct WallCandidateScanParams {
    pub tile_states: *const u64,
    pub tile_types: *const u16,
    pub wall_types: *const u16,
    pub bright_invis: *const u8,
    pub tile_solid: *const u8,
    pub tile_solid_top: *const u8,
    pub tile_large_frames: *const u8,
    pub draws_walls: *const u8,
    pub tile_solid_len: i32,
    pub tile_solid_top_len: i32,
    pub tile_large_frames_len: i32,
    pub draws_walls_len: i32,
    pub world_width: i32,
    pub tile_stride_y: i32,
    pub x_start: i32,
    pub x_end: i32,
    pub y_start: i32,
    pub y_end: i32,
    pub show_invisible: i32,
}

/// Parameter block for `tml_perf_scene_metrics_scan`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct SceneMetricsScanParams {
    pub tile_states: *const u64,
    pub tile_types: *const u16,
    pub liquids: *const u8,
    pub is_desert_sand: *const u8,
    pub ore_priority: *const i16,
    pub biome_nearby_mask: *const u8,
    pub visual_interest_mask: *const u8,
    pub out_tile_counts: *mut i32,
    pub out_liquid_counts: *mut i32,
    pub ocean_level_f64: f64,
    pub tile_stride_y: i32,
    pub max_tiles_x: i32,
    pub beach_distance: i32,
    pub is_desert_sand_len: i32,
    pub ore_priority_len: i32,
    pub biome_nearby_mask_len: i32,
    pub visual_interest_mask_len: i32,
    pub out_tile_counts_len: i32,
    pub out_liquid_counts_len: i32,
    pub biome_x0: i32,
    pub biome_x1: i32,
    pub biome_y0: i32,
    pub biome_y1: i32,
    pub visual_x0: i32,
    pub visual_x1: i32,
    pub visual_y0: i32,
    pub visual_y1: i32,
    pub flags: u32,
}

/// Output summary for `tml_perf_scene_metrics_scan`.
#[repr(C)]
#[derive(Copy, Clone, Debug, Default)]
pub struct SceneMetricsScanResult {
    pub water_candle_count: i32,
    pub peace_candle_count: i32,
    pub shadow_candle_count: i32,
    pub status_flags: u32,
    pub banner_count: i32,
    pub ore_count: i32,
    pub biome_nearby_count: i32,
    pub visual_event_count: i32,
}

/// Compact working cell shared between `tml_perf_liquid_prepare_pass1`, optional C#
/// `LiquidEdgeRenderer.CollectEdgeData` shoreline updates, and `tml_perf_liquid_prepare_finish`.
#[repr(C)]
#[derive(Copy, Clone, Debug, Default)]
pub struct LiquidWorkCell {
    pub liquid_level: f32,
    pub visible_liquid_level: f32,
    pub opacity: f32,
    pub left_wall: f32,
    pub right_wall: f32,
    pub bottom_wall: f32,
    pub top_wall: f32,
    pub vis_left_wall: f32,
    pub vis_right_wall: f32,
    pub vis_bottom_wall: f32,
    pub vis_top_wall: f32,
    pub frame_off_x: i32,
    pub frame_off_y: i32,
    pub edge_src_x: i32,
    pub edge_src_y: i32,
    pub edge_src_w: i32,
    pub edge_src_h: i32,
    pub edge_off_x: f32,
    pub edge_off_y: f32,
    pub flags: u16,
    pub liq_type: u8,
    pub vis_type: u8,
}

/// Binary-compatible with `Terraria.GameContent.Liquid.LiquidRenderer.LiquidDrawCache`
/// (verified at runtime in `NativeRenderKernels.cs` via `Unsafe.SizeOf` / `Unsafe.ByteOffset`).
#[repr(C)]
#[derive(Copy, Clone, Debug, Default)]
pub struct LiquidDrawCacheNative {
    pub src_x: i32,
    pub src_y: i32,
    pub src_w: i32,
    pub src_h: i32,
    pub off_x: f32,
    pub off_y: f32,
    pub is_visible: u8,
    pub _pad0: [u8; 3],
    pub opacity: f32,
    pub liq_type: u8,
    pub is_surface_liquid: u8,
    pub has_wall: u8,
    pub _pad1: u8,
}

/// Parameter block for `tml_perf_liquid_prepare_pass1`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct LiquidPass1Params {
    pub tile_states: *const u64,
    pub tile_types: *const u16,
    pub wall_types: *const u16,
    pub liquids: *const u8,
    pub tile_solid: *const u8,
    pub tile_solid_top: *const u8,
    pub tile_platforms: *const u8,
    pub out_cells: *mut LiquidWorkCell,
    pub tile_solid_len: i32,
    pub tile_solid_top_len: i32,
    pub tile_platforms_len: i32,
    pub world_width: i32,
    pub world_height: i32,
    pub tile_stride_y: i32,
    pub rect_x: i32,
    pub rect_y: i32,
    pub rect_w: i32,
    pub rect_h: i32,
    pub edge_renderer_active: i32,
}

/// Parameter block for `tml_perf_liquid_prepare_finish`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct LiquidFinishParams {
    pub cells: *mut LiquidWorkCell,
    pub out_draw_cache: *mut LiquidDrawCacheNative,
    pub out_wave_mask: *mut u32,
    pub out_cache_base: *mut u8, // pointer to &_cache[1] (nullable)
    pub waterfall_lengths: *const i32,
    pub wave_mask_strength: *const u8,
    pub viscosity_mask: *const u8,
    pub world_surface: f64,
    pub rect_x: i32,
    pub rect_y: i32,
    pub rect_w: i32,
    pub rect_h: i32,
    pub waterfall_lengths_len: i32,
    pub wave_mask_len: i32,
    pub cache_stride_bytes: i32,
    pub cache_off_has_vis: i32,
    pub cache_off_vis_level: i32,
    pub flags: u32,
}

#[inline(always)]
unsafe fn table_flag(ptr: *const u8, len: usize, idx: usize) -> bool {
    idx < len && *ptr.add(idx) != 0
}

#[inline(always)]
fn pack_wave_color(strength: u8, viscosity: u8) -> u32 {
    let half = (strength >> 1) as u32;
    half | (half << 8) | ((viscosity as u32) << 16) | ((strength as u32) << 24)
}

#[inline(always)]
unsafe fn mark_bit(bits: *mut u64, idx: usize, max_len: usize) {
    if idx < max_len {
        let slot = bits.add(idx >> 6);
        *slot |= 1u64 << (idx & 63);
    }
}

// ---------------------------------------------------------------------------
// Kernel 12: TileDrawing.PrepareForAreaDrawing Viewport Scanner
// ---------------------------------------------------------------------------

/// Scans `[start_x, end_x) x [start_y, end_y)` over pinned `TileData<T>` buffers:
/// - Sets bit `tile_type` in `out_tile_seen_bits` for every active tile.
/// - Sets bit `wall_type` in `out_wall_seen_bits` for every non-zero wall.
/// - Emits packed `u64` entries into `out_painted` ONLY for tiles/walls with non-zero paint color:
///   `(is_wall << 63) | ((paint as u64) << 48) | ((id as u64) << 32) | ((y as u64) << 16) | (x as u64)`.
///
/// Returns the number of painted entries emitted, or `-1` on invalid arguments / buffer overflow.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_scan_prepare_area(
    params: *const PrepareAreaParams,
    out_painted: *mut u64,
    out_painted_capacity: i32,
) -> i32 {
    if params.is_null() || out_painted.is_null() || out_painted_capacity < 0 {
        return -1;
    }
    let p = &*params;
    if p.tile_states.is_null()
        || p.tile_types.is_null()
        || p.wall_types.is_null()
        || p.out_tile_seen_bits.is_null()
        || p.out_wall_seen_bits.is_null()
        || p.tile_stride_y <= 0
        || p.max_tile_type <= 0
        || p.max_wall_type <= 0
    {
        return -1;
    }

    let tile_words = ((p.max_tile_type as usize) + 63) >> 6;
    let wall_words = ((p.max_wall_type as usize) + 63) >> 6;
    core::ptr::write_bytes(p.out_tile_seen_bits, 0, tile_words);
    core::ptr::write_bytes(p.out_wall_seen_bits, 0, wall_words);

    if p.start_x >= p.end_x || p.start_y >= p.end_y {
        return 0;
    }
    if p.start_x < 0
        || p.start_y < 0
        || p.end_y > p.tile_stride_y
        || p.end_x > 65536
        || p.end_y > 65536
    {
        return -1;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::scan_prepare_area(p, out_painted, out_painted_capacity as usize)
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::scan_prepare_area(p, out_painted, out_painted_capacity as usize)
    }
}

// ---------------------------------------------------------------------------
// Kernel 12b: TileDrawing.DrawLiquidBehindTiles Candidate Scanner
// ---------------------------------------------------------------------------

/// Scans `[x_start, x_end) x [y_start, y_end)` over pinned `TileData<T>` buffers and emits
/// packed `(x as u32) | ((y as u32) << 16)` coordinates for active, non-actuated tiles that
/// are not skipped by `BlocksLiquidBehind(solidTop, blocksWater, slope, halfBlock)`.
///
/// Returns the number of candidates written, or `-1` on invalid arguments / overflow.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_scan_liquid_behind_candidates(
    params: *const LiquidBehindScanParams,
    out_coords: *mut u32,
    out_capacity: i32,
) -> i32 {
    if params.is_null() || out_coords.is_null() || out_capacity < 0 {
        return -1;
    }
    let p = &*params;
    if p.tile_states.is_null()
        || p.tile_types.is_null()
        || p.tile_solid_top.is_null()
        || p.blocks_water.is_null()
        || p.tile_solid_top_len <= 0
        || p.blocks_water_len <= 0
        || p.tile_stride_y <= 0
        || p.x_start < 0
        || p.y_start < 0
        || p.x_end < p.x_start
        || p.y_end < p.y_start
        || p.x_end > 65536
        || p.y_end > 65536
        || p.y_end > p.tile_stride_y
    {
        return -1;
    }

    let stride = p.tile_stride_y as usize;
    let solid_len = p.tile_solid_top_len as usize;
    let water_len = p.blocks_water_len as usize;
    let cap = out_capacity as usize;
    let mut count = 0usize;

    for x in p.x_start..p.x_end {
        let col = (x as usize) * stride;
        for y in p.y_start..p.y_end {
            let idx = col + (y as usize);
            let bitpack = (*p.tile_states.add(idx) >> 32) as u32;
            if (bitpack & 1) == 0 || (bitpack & 2) != 0 {
                continue;
            }

            let ttype = *p.tile_types.add(idx) as usize;
            if ttype >= solid_len || ttype >= water_len {
                return -1;
            }

            let solid_top = *p.tile_solid_top.add(ttype) != 0;
            let blocks_water = *p.blocks_water.add(ttype) != 0;
            let half_block = ((bitpack >> 24) & 1) != 0;
            let slope = (bitpack >> 25) & 7;
            if solid_top || (blocks_water && slope == 0 && !half_block) {
                continue;
            }

            if count >= cap {
                return -1;
            }
            *out_coords.add(count) = (x as u32) | ((y as u32) << 16);
            count += 1;
        }
    }

    count as i32
}

// ---------------------------------------------------------------------------
// Kernel 12c: Main.DrawBlack Vertical Dark-Run Scanner
// ---------------------------------------------------------------------------

#[inline(always)]
unsafe fn black_has_full_water(p: &BlackRunScanParams, x: i32, y: i32) -> bool {
    let lx = x - p.liquid_area_x;
    let ly = y - p.liquid_area_y;
    let index = (lx as i64) * (p.liquid_area_h as i64) + (ly as i64);
    if index < 0 || index >= p.liquid_draw_cache_len as i64 {
        return true;
    }
    let base = p
        .liquid_draw_cache
        .add(index as usize * p.liquid_draw_cache_stride as usize);
    if *base.add(p.liquid_draw_cache_off_visible as usize) == 0 {
        return false;
    }
    *base.add(p.liquid_draw_cache_off_surface as usize) == 0
}

/// Replicates the column-major dark-run scan of `Main.DrawBlack` using pinned tile and
/// active lightmap arrays, emitting packed runs `(x | (run_start << 16) | (run_len << 32))`.
/// Returns the number of runs written, or `-1` on invalid arguments / overflow.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_scan_black_runs(
    params: *const BlackRunScanParams,
    out_runs: *mut u64,
    out_capacity: i32,
) -> i32 {
    if params.is_null() || out_runs.is_null() || out_capacity < 0 {
        return -1;
    }
    let p = &*params;
    if p.light_colors.is_null()
        || p.tile_states.is_null()
        || p.tile_types.is_null()
        || p.wall_types.is_null()
        || p.liquids.is_null()
        || p.bright_invis.is_null()
        || p.tile_block_light.is_null()
        || p.wall_transparent.is_null()
        || p.tile_solid.is_null()
        || p.tile_solid_top.is_null()
        || p.tile_block_light_len <= 0
        || p.wall_transparent_len <= 0
        || p.tile_solid_len <= 0
        || p.tile_solid_top_len <= 0
        || p.tile_stride_y <= 0
        || p.light_area_w <= 0
        || p.light_area_h <= 0
        || p.light_map_height < p.light_area_h
        || p.x_start < 0
        || p.y_start < 0
        || p.x_start >= p.x_end
        || p.y_start >= p.y_end
        || p.x_end > 65536
        || p.y_end > 65536
        || p.y_end > p.tile_stride_y
    {
        return -1;
    }

    let has_liquid = (p.flags & BLACK_SCAN_FLAG_HAS_LIQUID_RENDERER) != 0;
    if has_liquid
        && (p.liquid_draw_cache.is_null()
            || p.liquid_draw_cache_len <= 0
            || p.liquid_draw_cache_stride <= 0
            || p.liquid_draw_cache_off_visible < 0
            || p.liquid_draw_cache_off_surface < 0
            || p.liquid_draw_cache_off_visible >= p.liquid_draw_cache_stride
            || p.liquid_draw_cache_off_surface >= p.liquid_draw_cache_stride)
    {
        return -1;
    }

    let edge_active = (p.flags & BLACK_SCAN_FLAG_EDGE_ACTIVE) != 0;
    let draw_to_screen = (p.flags & BLACK_SCAN_FLAG_DRAW_TO_SCREEN) != 0;
    let show_invisible = (p.flags & BLACK_SCAN_FLAG_SHOW_INVISIBLE) != 0;
    let stride = p.tile_stride_y as usize;
    let light_stride = p.light_map_height as usize;
    let block_len = p.tile_block_light_len as usize;
    let transparent_len = p.wall_transparent_len as usize;
    let solid_len = p.tile_solid_len as usize;
    let solid_top_len = p.tile_solid_top_len as usize;
    let cap = out_capacity as usize;
    let mut run_count = 0usize;
    let one_fifty_first = 1.0f32 / 51.0f32;

    for x in p.x_start..p.x_end {
        let col = (x as usize) * stride;
        let light_dx = x - p.light_area_x;
        let mut y = p.y_start;
        while y < p.y_end {
            let run_start = y;
            while y < p.y_end {
                let in_underworld = y >= p.underworld_layer;
                let threshold = if in_underworld {
                    0.2f32
                } else {
                    p.base_threshold
                };

                let light_dy = y - p.light_area_y;
                let brightness = if light_dx < 0
                    || light_dx >= p.light_area_w
                    || light_dy < 0
                    || light_dy >= p.light_area_h
                {
                    0.0f32
                } else {
                    let li = (light_dx as usize) * light_stride + (light_dy as usize);
                    let base = p.light_colors.add(li * 3);
                    let raw = p.global_brightness * (*base + *base.add(1) + *base.add(2)) / 3.0f32;
                    (raw * 255.0f32).floor() / 255.0f32
                };

                if brightness > threshold {
                    break;
                }

                let idx = col + (y as usize);
                let state = *p.tile_states.add(idx);
                let bitpack = (state >> 32) as u32;
                let has_tile = (bitpack & 1) != 0;
                let actuated = (bitpack & 2) != 0;
                let half_block = ((bitpack >> 24) & 1) != 0;
                let slope = (bitpack >> 25) & 7;
                let ttype = *p.tile_types.add(idx) as usize;
                let wall = *p.wall_types.add(idx) as usize;

                if edge_active && has_liquid && brightness >= one_fifty_first {
                    if (brightness > one_fifty_first || slope != 0 || half_block)
                        && black_has_full_water(p, x, y)
                    {
                        break;
                    }
                }

                let liquid = *p.liquids.add(idx * 2);
                let solid_tile = has_tile
                    && ttype < solid_len
                    && ttype < solid_top_len
                    && *p.tile_solid.add(ttype) != 0
                    && *p.tile_solid_top.add(ttype) == 0
                    && !half_block
                    && slope == 0
                    && !actuated;
                if has_tile && (ttype >= solid_len || ttype >= solid_top_len) {
                    return -1;
                }
                let dark_enough = (!in_underworld && liquid < 250)
                    || solid_tile
                    || (liquid >= 200 && brightness == 0.0f32);
                if !dark_enough {
                    break;
                }

                if has_tile && (ttype >= block_len || wall >= transparent_len) {
                    return -1;
                }
                if wall >= transparent_len {
                    return -1;
                }
                let bi = *p.bright_invis.add(idx);
                let solid_opaque = has_tile
                    && *p.tile_block_light.add(ttype) != 0
                    && ((bi & 1) == 0 || show_invisible);
                let wall_opaque =
                    *p.wall_transparent.add(wall) == 0 && ((bi & 2) == 0 || show_invisible);
                if !solid_opaque && !wall_opaque {
                    break;
                }

                if !draw_to_screen
                    && has_liquid
                    && wall == 0
                    && !half_block
                    && (y as f64) > p.world_surface
                    && black_has_full_water(p, x, y)
                {
                    break;
                }

                y += 1;
            }

            let run_len = y - run_start;
            if run_len > 0 {
                if run_count >= cap {
                    return -1;
                }
                *out_runs.add(run_count) = (x as u64 & 0xFFFF)
                    | ((run_start as u64 & 0xFFFF) << 16)
                    | ((run_len as u64) << 32);
                run_count += 1;
            }
            y += 1;
        }
    }

    run_count as i32
}

// ---------------------------------------------------------------------------
// Kernel 12d: WallDrawing.DrawWalls Visibility / Occlusion Candidate Scanner
// ---------------------------------------------------------------------------

/// Scans `[x_start, x_end) x [y_start, y_end)` for non-empty walls that are not fully occluded
/// by solid tiles (matching `IsFullOccludingTileFast`) and not filtered invisible walls.
/// Emits packed `(x as u32) | ((y as u32) << 16)` candidate coordinates in column-major order.
/// Returns candidate count, or `-1` on invalid arguments / overflow.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_scan_wall_candidates(
    params: *const WallCandidateScanParams,
    out_coords: *mut u32,
    out_capacity: i32,
) -> i32 {
    if params.is_null() || out_coords.is_null() || out_capacity < 0 {
        return -1;
    }
    let p = &*params;
    if p.tile_states.is_null()
        || p.tile_types.is_null()
        || p.wall_types.is_null()
        || p.bright_invis.is_null()
        || p.tile_solid.is_null()
        || p.tile_solid_top.is_null()
        || p.tile_large_frames.is_null()
        || p.draws_walls.is_null()
        || p.tile_solid_len <= 0
        || p.tile_solid_top_len <= 0
        || p.tile_large_frames_len <= 0
        || p.world_width < 3
        || p.tile_stride_y <= 0
        || p.x_start < 1
        || p.y_start < 0
        || p.x_start >= p.x_end
        || p.y_start >= p.y_end
        || p.x_end > p.world_width - 1
        || p.y_end > p.tile_stride_y
        || p.x_end > 65536
        || p.y_end > 65536
    {
        return -1;
    }

    let show_invisible = p.show_invisible != 0;
    let stride = p.tile_stride_y as usize;
    let solid_len = p.tile_solid_len as usize;
    let solid_top_len = p.tile_solid_top_len as usize;
    let large_len = p.tile_large_frames_len as usize;
    let draws_len = p.draws_walls_len.max(0) as usize;
    let cap = out_capacity as usize;
    let mut count = 0usize;

    for x in p.x_start..p.x_end {
        let col = (x as usize) * stride;
        for y in p.y_start..p.y_end {
            let idx = col + (y as usize);
            let wall = *p.wall_types.add(idx) as usize;
            if wall == 0 {
                continue;
            }
            let bi = *p.bright_invis.add(idx);
            if !show_invisible && (wall == 318 || (bi & 2) != 0) {
                continue;
            }

            let state = *p.tile_states.add(idx);
            let bitpack = (state >> 32) as u32;
            let has_tile = (bitpack & 1) != 0;
            let actuated = (bitpack & 2) != 0;
            let half_block = ((bitpack >> 24) & 1) != 0;
            let slope = (bitpack >> 25) & 7;

            let mut occludes = false;
            if has_tile && !actuated && !half_block && slope == 0 {
                let ttype = *p.tile_types.add(idx) as usize;
                if ttype >= solid_len || ttype >= solid_top_len || ttype >= large_len {
                    return -1;
                }
                if *p.tile_solid.add(ttype) != 0
                    && *p.tile_solid_top.add(ttype) == 0
                    && !(ttype < draws_len && *p.draws_walls.add(ttype) != 0)
                    && ((bi & 1) == 0 || show_invisible)
                {
                    let frame_x = (state & 0xFFFF) as u16 as i16;
                    let frame_y = ((state >> 16) & 0xFFFF) as u16 as i16;
                    let frame_occludes = if *p.tile_large_frames.add(ttype) > 0 {
                        (frame_y == 18 || frame_y == 108)
                            && ((frame_x >= 18 && frame_x <= 54)
                                || (frame_x >= 108 && frame_x <= 144))
                    } else if frame_y == 18 {
                        (frame_x >= 18 && frame_x <= 54) || (frame_x >= 108 && frame_x <= 144)
                    } else if frame_y >= 90 && frame_y <= 196 {
                        frame_x <= 70 || (frame_x >= 144 && frame_x <= 232)
                    } else {
                        false
                    };

                    if frame_occludes {
                        let left_bp = (*p.tile_states.add(idx - stride) >> 32) as u32;
                        let right_bp = (*p.tile_states.add(idx + stride) >> 32) as u32;
                        let left_solid = ((left_bp >> 24) & 1) == 0 && ((left_bp >> 25) & 7) == 0;
                        let right_solid =
                            ((right_bp >> 24) & 1) == 0 && ((right_bp >> 25) & 7) == 0;
                        occludes = left_solid && right_solid;
                    }
                }
            }

            if occludes {
                continue;
            }
            if count >= cap {
                return -1;
            }
            *out_coords.add(count) = (x as u32) | ((y as u32) << 16);
            count += 1;
        }
    }

    count as i32
}

// ---------------------------------------------------------------------------
// Kernel 13: SceneMetrics.ScanAndExportToMain Dual-Area Scanner
// ---------------------------------------------------------------------------

/// Runs both the biome/buff tile scan (`biome_*`) and visual/music/monolith scan (`visual_*`)
/// in a single native pass over pinned `TileData<T>` arrays.
///
/// Directly accumulates `_tileCounts`, `_liquidCounts`, candle counts, and campfire/bast/lantern/
/// star-in-bottle flags, and outputs compact `(x | (y << 16))` lists for banners, ore-finder
/// tiles, `TileLoader.NearbyEffects` tiles, and visual-area special tiles.
///
/// Returns `0` on success or `-1` on invalid arguments / any output buffer overflow.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_scene_metrics_scan(
    params: *const SceneMetricsScanParams,
    out_banners: *mut u32,
    out_banners_cap: i32,
    out_ores: *mut u32,
    out_ores_cap: i32,
    out_biome_nearby: *mut u32,
    out_biome_nearby_cap: i32,
    out_visual_events: *mut u32,
    out_visual_events_cap: i32,
    out_result: *mut SceneMetricsScanResult,
) -> i32 {
    if params.is_null()
        || out_result.is_null()
        || out_banners_cap < 0
        || out_ores_cap < 0
        || out_biome_nearby_cap < 0
        || out_visual_events_cap < 0
    {
        return -1;
    }
    let p = &*params;
    if p.tile_states.is_null()
        || p.tile_types.is_null()
        || p.liquids.is_null()
        || p.is_desert_sand.is_null()
        || p.out_tile_counts.is_null()
        || p.out_liquid_counts.is_null()
        || p.tile_stride_y <= 0
        || p.max_tiles_x <= 0
        || p.out_tile_counts_len <= 0
        || p.out_liquid_counts_len <= 0
    {
        return -1;
    }
    if p.biome_x0 < p.biome_x1
        && p.biome_y0 < p.biome_y1
        && (p.biome_x0 < 0
            || p.biome_y0 < 0
            || p.biome_y1 > p.tile_stride_y
            || p.biome_x1 > 65536
            || p.biome_y1 > 65536)
    {
        return -1;
    }
    if p.visual_x0 < p.visual_x1
        && p.visual_y0 < p.visual_y1
        && (p.visual_x0 < 0
            || p.visual_y0 < 0
            || p.visual_y1 > p.tile_stride_y
            || p.visual_x1 > 65536
            || p.visual_y1 > 65536)
    {
        return -1;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::scene_metrics_scan(
            p,
            out_banners,
            out_banners_cap as usize,
            out_ores,
            out_ores_cap as usize,
            out_biome_nearby,
            out_biome_nearby_cap as usize,
            out_visual_events,
            out_visual_events_cap as usize,
            &mut *out_result,
        )
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::scene_metrics_scan(
            p,
            out_banners,
            out_banners_cap as usize,
            out_ores,
            out_ores_cap as usize,
            out_biome_nearby,
            out_biome_nearby_cap as usize,
            out_visual_events,
            out_visual_events_cap as usize,
            &mut *out_result,
        )
    }
}

// ---------------------------------------------------------------------------
// Kernels 14 & 15: LiquidRenderer.InternalPrepareDraw (Pass 1 + Passes 2..7)
// ---------------------------------------------------------------------------

/// Pass 1 of `LiquidRenderer.InternalPrepareDraw`: populates `out_cells` (`rect_w * rect_h`
/// column-major cells) directly from pinned `TileData<T>` buffers and, when
/// `edge_renderer_active != 0`, emits ONLY shoreline solid tiles touching liquid into
/// `out_edge_candidates` as `(cx as u32) | ((cy as u32) << 16)` in strict column-major order.
///
/// Returns the number of shoreline candidates written, or `-1` on invalid args / overflow.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_liquid_prepare_pass1(
    params: *const LiquidPass1Params,
    out_edge_candidates: *mut u32,
    out_edge_capacity: i32,
) -> i32 {
    if params.is_null() || out_edge_capacity < 0 {
        return -1;
    }
    let p = &*params;
    if p.tile_states.is_null()
        || p.tile_types.is_null()
        || p.wall_types.is_null()
        || p.liquids.is_null()
        || p.tile_solid.is_null()
        || p.tile_solid_top.is_null()
        || p.tile_platforms.is_null()
        || p.out_cells.is_null()
        || p.world_width <= 0
        || p.world_height <= 0
        || p.tile_stride_y < p.world_height
        || p.rect_w <= 4
        || p.rect_h <= 4
        || p.rect_w > 65536
        || p.rect_h > 65536
        || p.tile_solid_len <= 0
        || p.tile_solid_top_len <= 0
        || p.tile_platforms_len <= 0
    {
        return -1;
    }
    if p.edge_renderer_active != 0 && out_edge_candidates.is_null() {
        return -1;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::liquid_prepare_pass1(p, out_edge_candidates, out_edge_capacity as usize)
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::liquid_prepare_pass1(p, out_edge_candidates, out_edge_capacity as usize)
    }
}

/// Passes 2 through 7 of `LiquidRenderer.InternalPrepareDraw`: computes visible liquid
/// interpolation, waterfall propagation, edge & wall geometry, smooth wall averaging,
/// corner/inner-corner adjustments, `LiquidDrawCache` output, `_waveMask` RGBA output,
/// `_cache` `HasVisibleLiquid`/`VisibleLiquidLevel` sync (for `GetVisibleLiquid`), and
/// optional visible lava tile coordinates (`(world_x as u32) | ((world_y as u32) << 16)`).
///
/// Returns the number of lava bubble candidate coordinates written, or `-1` on error/overflow.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_liquid_prepare_finish(
    params: *const LiquidFinishParams,
    out_lava_coords: *mut u32,
    out_lava_capacity: i32,
) -> i32 {
    if params.is_null() || out_lava_capacity < 0 {
        return -1;
    }
    let p = &*params;
    if p.cells.is_null()
        || p.out_draw_cache.is_null()
        || p.out_wave_mask.is_null()
        || p.waterfall_lengths.is_null()
        || p.wave_mask_strength.is_null()
        || p.viscosity_mask.is_null()
        || p.rect_w <= 4
        || p.rect_h <= 4
        || p.waterfall_lengths_len < 4
        || p.wave_mask_len < 5
    {
        return -1;
    }
    if (p.flags & LIQUID_FINISH_FLAG_COLLECT_LAVA) != 0 && out_lava_coords.is_null() {
        return -1;
    }
    if !p.out_cache_base.is_null()
        && (p.cache_stride_bytes <= 0
            || p.cache_off_has_vis < 0
            || p.cache_off_vis_level < 0
            || p.cache_off_has_vis + 1 > p.cache_stride_bytes
            || p.cache_off_vis_level + 4 > p.cache_stride_bytes)
    {
        return -1;
    }

    liquid_prepare_finish_impl(p, out_lava_coords, out_lava_capacity as usize)
}

// ---------------------------------------------------------------------------
// Shared scalar helpers used by both scalar and NEON implementations
// ---------------------------------------------------------------------------

#[inline(always)]
unsafe fn process_biome_active_tile(
    p: &SceneMetricsScanParams,
    state_word: u64,
    ttype: usize,
    x_bits: u32,
    y: i32,
    in_ocean_x: bool,
    scan_ore: bool,
    has_global_nearby: bool,
    out_banners: *mut u32,
    out_banners_cap: usize,
    out_ores: *mut u32,
    out_ores_cap: usize,
    out_biome_nearby: *mut u32,
    out_biome_nearby_cap: usize,
    res: &mut SceneMetricsScanResult,
) -> bool {
    let is_ocean_sand = in_ocean_x
        && (y as f64) <= p.ocean_level_f64
        && table_flag(p.is_desert_sand, p.is_desert_sand_len as usize, ttype);
    if !is_ocean_sand && ttype < (p.out_tile_counts_len as usize) {
        *p.out_tile_counts.add(ttype) += 1;
    }

    let frame_x = (state_word & 0xFFFF) as u16 as i16;
    let frame_y = ((state_word >> 16) & 0xFFFF) as u16 as i16;
    let packed_xy = x_bits | ((y as u32) << 16);

    match ttype {
        42 => {
            if (324..=358).contains(&frame_y) {
                res.status_flags |= SCENE_STATUS_HEART_LANTERN;
            }
            if (252..=286).contains(&frame_y) {
                res.status_flags |= SCENE_STATUS_STAR_IN_BOTTLE;
            }
        }
        49 => {
            if frame_x < 18 {
                res.water_candle_count += 1;
            }
        }
        91 => {
            if frame_x >= 396 || frame_y >= 54 {
                let n = res.banner_count as usize;
                if n >= out_banners_cap || out_banners.is_null() {
                    return false;
                }
                *out_banners.add(n) = packed_xy;
                res.banner_count += 1;
            }
        }
        215 => {
            if frame_y < 36 {
                res.status_flags |= SCENE_STATUS_CAMPFIRE;
            }
        }
        372 => {
            if frame_x < 18 {
                res.peace_candle_count += 1;
            }
        }
        405 => {
            if frame_x < 54 {
                res.status_flags |= SCENE_STATUS_CAMPFIRE;
            }
        }
        506 => {
            if frame_x < 72 {
                res.status_flags |= SCENE_STATUS_CAT_BAST;
            }
        }
        646 => {
            if frame_x < 18 {
                res.shadow_candle_count += 1;
            }
        }
        _ => {}
    }

    if scan_ore
        && !p.ore_priority.is_null()
        && ttype < (p.ore_priority_len as usize)
        && *p.ore_priority.add(ttype) != 0
    {
        let n = res.ore_count as usize;
        if n >= out_ores_cap || out_ores.is_null() {
            return false;
        }
        *out_ores.add(n) = packed_xy;
        res.ore_count += 1;
    }

    if has_global_nearby
        || (!p.biome_nearby_mask.is_null()
            && table_flag(p.biome_nearby_mask, p.biome_nearby_mask_len as usize, ttype))
    {
        let n = res.biome_nearby_count as usize;
        if n >= out_biome_nearby_cap || out_biome_nearby.is_null() {
            return false;
        }
        *out_biome_nearby.add(n) = packed_xy;
        res.biome_nearby_count += 1;
    }

    true
}

#[inline(always)]
unsafe fn fill_liquid_pass1_cell(
    p: &LiquidPass1Params,
    wx: i32,
    wy: i32,
    cx: usize,
    cy: usize,
    cell_idx: usize,
    prev_has_liquid: &mut bool,
    prev_liq_type: &mut u8,
    edge_active: bool,
    out_edge_candidates: *mut u32,
    out_edge_cap: usize,
    edge_count: &mut usize,
) -> bool {
    let dst = p.out_cells.add(cell_idx);
    if wx < 0 || wx >= p.world_width || wy < 0 || wy >= p.world_height {
        *dst = LiquidWorkCell::default();
        *prev_has_liquid = false;
        *prev_liq_type = 0;
        return true;
    }

    let stride_y = p.tile_stride_y as usize;
    let tidx = (wx as usize) * stride_y + (wy as usize);
    let state_word = *p.tile_states.add(tidx);
    let bitpack = (state_word >> 32) as u32;
    let active = (bitpack & 1) != 0;
    let actuated = (bitpack & (1 << 1)) != 0;
    let half_brick = (bitpack & (1 << 24)) != 0;

    let lp = p.liquids.add(tidx * 2);
    let liq_amt = *lp;
    let mut liq_type = *lp.add(1) & 0x3F;
    let has_liquid = liq_amt > 0;
    let wall = *p.wall_types.add(tidx);

    let mut is_solid = false;
    let mut is_half_brick = false;
    if active || half_brick {
        let ttype = *p.tile_types.add(tidx) as usize;
        if active
            && !actuated
            && table_flag(p.tile_solid, p.tile_solid_len as usize, ttype)
            && !table_flag(p.tile_solid_top, p.tile_solid_top_len as usize, ttype)
        {
            is_solid = true;
        }
        if half_brick
            && *prev_has_liquid
            && !table_flag(p.tile_platforms, p.tile_platforms_len as usize, ttype)
        {
            is_half_brick = true;
        }
    }

    if is_half_brick && !has_liquid {
        liq_type = *prev_liq_type;
    }

    let mut flags = 0u16;
    if is_solid {
        flags |= LIQUID_CELL_IS_SOLID;
    }
    if is_half_brick {
        flags |= LIQUID_CELL_IS_HALF_BRICK;
    }
    if has_liquid {
        flags |= LIQUID_CELL_HAS_LIQUID;
    }
    if wall > 0 {
        flags |= LIQUID_CELL_HAS_WALL;
    }

    *dst = LiquidWorkCell {
        liquid_level: (liq_amt as f32) / 255.0f32,
        visible_liquid_level: 0.0,
        opacity: 0.0,
        left_wall: 0.0,
        right_wall: 0.0,
        bottom_wall: 0.0,
        top_wall: 0.0,
        vis_left_wall: 0.0,
        vis_right_wall: 0.0,
        vis_bottom_wall: 0.0,
        vis_top_wall: 0.0,
        frame_off_x: 0,
        frame_off_y: 0,
        edge_src_x: 0,
        edge_src_y: 0,
        edge_src_w: 0,
        edge_src_h: 0,
        edge_off_x: 0.0,
        edge_off_y: 0.0,
        flags,
        liq_type,
        vis_type: 0,
    };

    *prev_has_liquid = has_liquid;
    *prev_liq_type = liq_type;

    if edge_active && is_solid {
        let mut touches_liquid = liq_amt != 0;
        if !touches_liquid && wx > 0 {
            touches_liquid = *p.liquids.add((tidx - stride_y) * 2) != 0;
        }
        if !touches_liquid && wx + 1 < p.world_width {
            touches_liquid = *p.liquids.add((tidx + stride_y) * 2) != 0;
        }
        if !touches_liquid && wy > 0 {
            touches_liquid = *p.liquids.add((tidx - 1) * 2) != 0;
        }
        if !touches_liquid && wy + 1 < p.world_height {
            touches_liquid = *p.liquids.add((tidx + 1) * 2) != 0;
        }
        if touches_liquid {
            if *edge_count >= out_edge_cap {
                return false;
            }
            *out_edge_candidates.add(*edge_count) = (cx as u32) | ((cy as u32) << 16);
            *edge_count += 1;
        }
    }

    true
}

// ---------------------------------------------------------------------------
// Passes 2..7 of LiquidRenderer.InternalPrepareDraw
// ---------------------------------------------------------------------------

unsafe fn liquid_prepare_finish_impl(
    p: &LiquidFinishParams,
    out_lava_coords: *mut u32,
    out_lava_cap: usize,
) -> i32 {
    let rw = p.rect_w as usize;
    let rh = p.rect_h as usize;
    let dw = rw - 4;
    let dh = rh - 4;
    let cells = p.cells;
    let edge_active = (p.flags & LIQUID_FINISH_FLAG_EDGE_ACTIVE) != 0;
    let collect_lava = (p.flags & LIQUID_FINISH_FLAG_COLLECT_LAVA) != 0;
    let wf_len_count = p.waterfall_lengths_len as usize;
    let wm_len = p.wave_mask_len as usize;

    // Pass 2: Visible liquid interpolation (cx in 2..rw-2, cy in 2..rh-2)
    for cx in 2..(rw - 2) {
        let col = cx * rh;
        for cy in 2..(rh - 2) {
            let idx = col + cy;
            let c = &mut *cells.add(idx);
            let flags = c.flags;
            let mut vis = 0.0f32;
            if (flags & LIQUID_CELL_IS_HALF_BRICK) != 0
                && ((*cells.add(idx - 1)).flags & LIQUID_CELL_HAS_LIQUID) != 0
            {
                vis = 1.0;
            } else if (flags & (LIQUID_CELL_HAS_LIQUID | LIQUID_CELL_HAS_EDGE_DATA)) == 0 {
                let up = *cells.add(idx - 1);
                let down = *cells.add(idx + 1);
                let left = *cells.add(idx - rh);
                let right = *cells.add(idx + rh);

                if (up.flags & LIQUID_CELL_HAS_LIQUID) != 0
                    && (down.flags & LIQUID_CELL_HAS_LIQUID) != 0
                    && up.liq_type == down.liq_type
                    && (up.flags & LIQUID_CELL_IS_SOLID) == 0
                    && (down.flags & LIQUID_CELL_IS_SOLID) == 0
                {
                    vis = up.liquid_level + down.liquid_level;
                    c.liq_type = up.liq_type;
                }
                if (left.flags & LIQUID_CELL_HAS_LIQUID) != 0
                    && (right.flags & LIQUID_CELL_HAS_LIQUID) != 0
                    && left.liq_type == right.liq_type
                    && (left.flags & LIQUID_CELL_IS_SOLID) == 0
                    && (right.flags & LIQUID_CELL_IS_SOLID) == 0
                {
                    let h = left.liquid_level + right.liquid_level;
                    if h > vis {
                        vis = h;
                    }
                    c.liq_type = left.liq_type;
                }
                vis *= 0.5;
            } else {
                vis = c.liquid_level;
            }

            c.visible_liquid_level = vis;
            if vis != 0.0 {
                c.flags |= LIQUID_CELL_HAS_VISIBLE_LIQUID;
            } else {
                c.flags &= !LIQUID_CELL_HAS_VISIBLE_LIQUID;
            }
        }
    }

    // Pass 3: Waterfall propagation & solid opacity masking (cx in 0..rw, cy in 0..rh-10)
    let pass3_h = rh.saturating_sub(10);
    for cx in 0..rw {
        let col = cx * rh;
        for cy in 0..pass3_h {
            let idx = col + cy;
            let c = &mut *cells.add(idx);
            let f = c.flags;
            if (f & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0
                && ((f & LIQUID_CELL_IS_SOLID) == 0 || (f & LIQUID_CELL_IS_HALF_BRICK) != 0)
            {
                let ltype = c.liq_type;
                let base_vis = c.visible_liquid_level;
                c.opacity = 1.0;
                c.vis_type = ltype;

                let wf_len = if (ltype as usize) < wf_len_count {
                    (*p.waterfall_lengths.add(ltype as usize)).max(0) as usize
                } else {
                    0
                };
                if wf_len > 0 {
                    let step = 1.0f32 / ((wf_len + 1) as f32);
                    let mut op = 1.0f32;
                    let max_k = wf_len.min(rh - 1 - cy);
                    for k in 1..=max_k {
                        op -= step;
                        let target = &mut *cells.add(idx + k);
                        if (target.flags & LIQUID_CELL_IS_SOLID) != 0 {
                            break;
                        }
                        let prop = base_vis * op;
                        if prop > target.visible_liquid_level {
                            target.visible_liquid_level = prop;
                        }
                        target.opacity = op;
                        target.vis_type = ltype;
                    }
                }
            } else if (f & (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_HAS_EDGE_DATA))
                == (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_HAS_EDGE_DATA)
            {
                c.opacity = 1.0;
                c.vis_type = c.liq_type;
            }

            let c = &mut *cells.add(idx);
            let f2 = c.flags;
            if (f2 & LIQUID_CELL_IS_SOLID) != 0
                && (f2 & LIQUID_CELL_IS_HALF_BRICK) == 0
                && (f2 & LIQUID_CELL_HAS_EDGE_DATA) == 0
            {
                c.visible_liquid_level = 1.0;
                c.flags &= !LIQUID_CELL_HAS_VISIBLE_LIQUID;
            } else if c.visible_liquid_level != 0.0 {
                c.flags |= LIQUID_CELL_HAS_VISIBLE_LIQUID;
            } else {
                c.flags &= !LIQUID_CELL_HAS_VISIBLE_LIQUID;
            }
        }
    }

    // Pass 4: Wall bounds, edge flags, and FrameOffset (cx in 2..rw-2, cy in 2..rh-2)
    let clear_edges = !(LIQUID_CELL_HAS_LEFT_EDGE
        | LIQUID_CELL_HAS_RIGHT_EDGE
        | LIQUID_CELL_HAS_TOP_EDGE
        | LIQUID_CELL_HAS_BOTTOM_EDGE);
    for cx in 2..(rw - 2) {
        let col = cx * rh;
        for cy in 2..(rh - 2) {
            let idx = col + cy;
            let c = &mut *cells.add(idx);
            if (c.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) == 0 {
                c.flags &= clear_edges;
                continue;
            }

            let up = *cells.add(idx - 1);
            let down = *cells.add(idx + 1);
            let left = *cells.add(idx - rh);
            let right = *cells.add(idx + rh);

            let mut lw = 0.0f32;
            let mut rw_f = 1.0f32;
            let mut tw = 0.0f32;
            let mut bw = 1.0f32;
            let vis = c.visible_liquid_level;
            let inv_vis = 1.0f32 - vis;

            let up_has_vis = (up.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0;
            let up_has_edge = (up.flags & LIQUID_CELL_HAS_EDGE_DATA) != 0;
            let up_half = (up.flags & LIQUID_CELL_IS_HALF_BRICK) != 0;
            if !up_has_vis || (up_has_edge && !up_half) {
                let d_val = if (down.flags & LIQUID_CELL_HAS_EDGE_DATA) != 0 {
                    1.0f32
                } else {
                    down.visible_liquid_level
                };
                tw += d_val * inv_vis;
            }
            if (down.flags
                & (LIQUID_CELL_HAS_VISIBLE_LIQUID
                    | LIQUID_CELL_IS_SOLID
                    | LIQUID_CELL_IS_HALF_BRICK))
                == 0
            {
                bw -= up.visible_liquid_level * inv_vis;
            }
            if (left.flags
                & (LIQUID_CELL_HAS_VISIBLE_LIQUID
                    | LIQUID_CELL_IS_SOLID
                    | LIQUID_CELL_IS_HALF_BRICK))
                == 0
            {
                lw += right.visible_liquid_level * inv_vis;
            }
            if (right.flags
                & (LIQUID_CELL_HAS_VISIBLE_LIQUID
                    | LIQUID_CELL_IS_SOLID
                    | LIQUID_CELL_IS_HALF_BRICK))
                == 0
            {
                rw_f -= left.visible_liquid_level * inv_vis;
            }

            c.left_wall = lw;
            c.right_wall = rw_f;
            c.bottom_wall = bw;
            c.top_wall = tw;

            let has_top =
                if (up.flags & (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_IS_SOLID)) == 0 {
                    true
                } else {
                    tw != 0.0
                };
            let has_bottom =
                if (down.flags & (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_IS_SOLID)) == 0 {
                    true
                } else {
                    bw != 1.0
                };
            let has_left =
                if (left.flags & (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_IS_SOLID)) == 0 {
                    true
                } else {
                    lw != 0.0
                };
            let has_right =
                if (right.flags & (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_IS_SOLID)) == 0 {
                    true
                } else {
                    rw_f != 1.0
                };

            let mut ef = c.flags & clear_edges;
            if has_top {
                ef |= LIQUID_CELL_HAS_TOP_EDGE;
            }
            if has_bottom {
                ef |= LIQUID_CELL_HAS_BOTTOM_EDGE;
            }
            if has_left {
                ef |= LIQUID_CELL_HAS_LEFT_EDGE;
            }
            if has_right {
                ef |= LIQUID_CELL_HAS_RIGHT_EDGE;
            }
            c.flags = ef;

            let mut fx = 0i32;
            let mut fy = 0i32;
            if !has_left {
                if has_right {
                    fx += 32;
                } else {
                    fx += 16;
                }
            }
            if has_left && has_right {
                fx = 16;
                fy += 32;
                if has_top {
                    fy = 16;
                }
            } else if !has_top {
                if !has_left && !has_right {
                    fy += 48;
                } else {
                    fy += 16;
                }
            }
            if fy == 16 && (has_left ^ has_right) && ((cy as i32 + p.rect_y) % 2 == 0) {
                fy += 16;
            }
            c.frame_off_x = fx;
            c.frame_off_y = fy;
        }
    }

    // Pass 5: Smooth wall averaging (cx in 2..rw-2, cy in 2..rh-2)
    for cx in 2..(rw - 2) {
        let col = cx * rh;
        for cy in 2..(rh - 2) {
            let idx = col + cy;
            let c = &mut *cells.add(idx);
            if (c.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) == 0 {
                continue;
            }

            let up = *cells.add(idx - 1);
            let down = *cells.add(idx + 1);
            let left = *cells.add(idx - rh);
            let right = *cells.add(idx + rh);

            c.vis_left_wall = c.left_wall;
            c.vis_right_wall = c.right_wall;
            c.vis_top_wall = c.top_wall;
            c.vis_bottom_wall = c.bottom_wall;

            if (up.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0
                && (down.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0
            {
                if (c.flags & LIQUID_CELL_HAS_LEFT_EDGE) != 0 {
                    c.vis_left_wall = (c.left_wall * 2.0 + up.left_wall + down.left_wall) * 0.25;
                }
                if (c.flags & LIQUID_CELL_HAS_RIGHT_EDGE) != 0 {
                    c.vis_right_wall =
                        (c.right_wall * 2.0 + up.right_wall + down.right_wall) * 0.25;
                }
            }

            let horiz_smooth = if !edge_active {
                (left.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0
                    && (right.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0
            } else {
                (left.flags & (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_IS_SOLID))
                    == LIQUID_CELL_HAS_VISIBLE_LIQUID
                    && (right.flags & (LIQUID_CELL_HAS_VISIBLE_LIQUID | LIQUID_CELL_IS_SOLID))
                        == LIQUID_CELL_HAS_VISIBLE_LIQUID
            };
            if horiz_smooth {
                if (c.flags & LIQUID_CELL_HAS_TOP_EDGE) != 0 {
                    c.vis_top_wall = (c.top_wall * 2.0 + left.top_wall + right.top_wall) * 0.25;
                }
                if (c.flags & LIQUID_CELL_HAS_BOTTOM_EDGE) != 0 {
                    c.vis_bottom_wall =
                        (c.bottom_wall * 2.0 + left.bottom_wall + right.bottom_wall) * 0.25;
                }
            }
        }
    }

    // Pass 6a: Corner wall alignment & narrow waterfall cap adjustment
    for cx in 2..(rw - 2) {
        let col = cx * rh;
        for cy in 2..(rh - 2) {
            let idx = col + cy;
            let c = &mut *cells.add(idx);
            if (c.flags & LIQUID_CELL_HAS_LIQUID) == 0 {
                continue;
            }
            let down = *cells.add(idx + 1);
            let left = *cells.add(idx - rh);
            let right = *cells.add(idx + rh);

            let has_top = (c.flags & LIQUID_CELL_HAS_TOP_EDGE) != 0;
            let has_bottom = (c.flags & LIQUID_CELL_HAS_BOTTOM_EDGE) != 0;
            let has_left = (c.flags & LIQUID_CELL_HAS_LEFT_EDGE) != 0;
            let has_right = (c.flags & LIQUID_CELL_HAS_RIGHT_EDGE) != 0;

            if has_top && !has_bottom && (has_left ^ has_right) {
                if has_right {
                    c.vis_right_wall = down.vis_right_wall;
                    c.vis_top_wall = left.vis_top_wall;
                } else {
                    c.vis_left_wall = down.vis_left_wall;
                    c.vis_top_wall = right.vis_top_wall;
                }
            } else if down.frame_off_x == 16 && down.frame_off_y == 32 {
                if c.vis_left_wall > 0.5 {
                    c.vis_left_wall = 0.0;
                    c.frame_off_x = 0;
                    c.frame_off_y = 0;
                } else if c.vis_right_wall < 0.5 {
                    c.vis_right_wall = 1.0;
                    c.frame_off_x = 32;
                    c.frame_off_y = 0;
                }
            }
        }
    }

    // Pass 6b: Inner-corner FrameOffset fix
    for cx in 2..(rw - 2) {
        let col = cx * rh;
        for cy in 2..(rh - 2) {
            let idx = col + cy;
            let c = &mut *cells.add(idx);
            if (c.flags & LIQUID_CELL_HAS_LIQUID) == 0 {
                continue;
            }
            if (c.flags
                & (LIQUID_CELL_HAS_BOTTOM_EDGE
                    | LIQUID_CELL_HAS_LEFT_EDGE
                    | LIQUID_CELL_HAS_TOP_EDGE
                    | LIQUID_CELL_HAS_RIGHT_EDGE))
                != 0
            {
                continue;
            }
            let up = *cells.add(idx - 1);
            let left = *cells.add(idx - rh);
            let right = *cells.add(idx + rh);

            if (left.flags & LIQUID_CELL_HAS_TOP_EDGE) != 0
                && (up.flags & LIQUID_CELL_HAS_LEFT_EDGE) != 0
            {
                let x_part = (16.0f32 - up.vis_left_wall * 16.0f32) as i32;
                let y_part = (16.0f32 - left.vis_top_wall * 16.0f32) as i32;
                c.frame_off_x = 4i32.max(x_part) - 4;
                c.frame_off_y = 48 + 4i32.max(y_part) - 4;
                c.vis_left_wall = 0.0;
                c.vis_top_wall = 0.0;
                c.vis_right_wall = 1.0;
                c.vis_bottom_wall = 1.0;
            } else if (right.flags & LIQUID_CELL_HAS_TOP_EDGE) != 0
                && (up.flags & LIQUID_CELL_HAS_RIGHT_EDGE) != 0
            {
                let x_part = ((up.vis_right_wall * 16.0f32) as i32) - 4;
                let y_part = (16.0f32 - right.vis_top_wall * 16.0f32) as i32;
                c.frame_off_x = 32 - 16i32.min(x_part);
                c.frame_off_y = 48 + 4i32.max(y_part) - 4;
                c.vis_left_wall = 0.0;
                c.vis_top_wall = 0.0;
                c.vis_right_wall = 1.0;
                c.vis_bottom_wall = 1.0;
            }
        }
    }

    // Sync _cache[1..=rw*rh] HasVisibleLiquid + VisibleLiquidLevel for LiquidRenderer.GetVisibleLiquid
    if !p.out_cache_base.is_null() {
        let c_stride = p.cache_stride_bytes as usize;
        let off_has_vis = p.cache_off_has_vis as usize;
        let off_vis_lvl = p.cache_off_vis_level as usize;
        let total = rw * rh;
        for idx in 0..total {
            let c = *cells.add(idx);
            let cp = p.out_cache_base.add(idx * c_stride);
            *cp.add(off_has_vis) = if (c.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0 {
                1
            } else {
                0
            };
            core::ptr::write_unaligned(cp.add(off_vis_lvl) as *mut f32, c.visible_liquid_level);
        }
    }

    // Pass 7: Build LiquidDrawCache and _waveMask RGBA
    let solid_wave_pixel = pack_wave_color(*p.wave_mask_strength.add(3), *p.viscosity_mask.add(3));
    let air_wave_pixel = pack_wave_color(*p.wave_mask_strength.add(4), *p.viscosity_mask.add(4));
    let surf_thresh = p.world_surface - 40.0;

    for dx in 0..dw {
        let cx = dx + 2;
        let src_col = cx * rh;
        let dst_col = dx * dh;

        for dy in 0..dh {
            let cy = dy + 2;
            let src_idx = src_col + cy;
            let dst_idx = dst_col + dy;
            let c = *cells.add(src_idx);
            let draw = &mut *p.out_draw_cache.add(dst_idx);
            let has_vis = (c.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0;

            if has_vis {
                let vl = 0.75f32.min(c.vis_left_wall);
                let vr = 0.25f32.max(c.vis_right_wall);
                let vt = 0.75f32.min(c.vis_top_wall);
                let mut vb = 0.25f32.max(c.vis_bottom_wall);
                let is_half = (c.flags & LIQUID_CELL_IS_HALF_BRICK) != 0;
                let is_solid = (c.flags & LIQUID_CELL_IS_SOLID) != 0;
                if is_half && is_solid && vb > 0.5 {
                    vb = 0.5;
                }

                let has_wall = (c.flags & LIQUID_CELL_HAS_WALL) != 0;
                let has_liq = (c.flags & LIQUID_CELL_HAS_LIQUID) != 0;
                let has_edge = (c.flags & LIQUID_CELL_HAS_EDGE_DATA) != 0;
                let is_visible =
                    has_wall || !is_half || !has_liq || c.liquid_level >= 1.0 || has_edge;

                draw.is_visible = if is_visible { 1 } else { 0 };
                draw.src_x = ((16.0f32 - vr * 16.0f32) as i32) + c.frame_off_x;
                draw.src_y = ((16.0f32 - vb * 16.0f32) as i32) + c.frame_off_y;
                draw.src_w = (((vr - vl) * 16.0f32) as f64).ceil() as i32;
                draw.src_h = (((vb - vt) * 16.0f32) as f64).ceil() as i32;
                draw.is_surface_liquid = if c.frame_off_x == 16
                    && c.frame_off_y == 0
                    && ((cy as i32 + p.rect_y) as f64) > surf_thresh
                {
                    1
                } else {
                    0
                };
                draw.opacity = c.opacity;
                draw.off_x = (((vl * 16.0f32) as f64).floor()) as f32;
                draw.off_y = (((vt * 16.0f32) as f64).floor()) as f32;
                draw.liq_type = c.vis_type;
                draw.has_wall = if has_wall { 1 } else { 0 };

                let vtype = (c.vis_type as usize).min(wm_len - 1);
                let wave_px = pack_wave_color(
                    *p.wave_mask_strength.add(vtype),
                    *p.viscosity_mask.add(vtype),
                );
                *p.out_wave_mask.add(dst_idx) = wave_px;

                if dy != 0 {
                    let above = (*cells.add(src_idx - 1)).flags;
                    if (above
                        & (LIQUID_CELL_HAS_VISIBLE_LIQUID
                            | LIQUID_CELL_IS_SOLID
                            | LIQUID_CELL_IS_HALF_BRICK))
                        == 0
                    {
                        *p.out_wave_mask.add(dst_idx - 1) = wave_px;
                    }
                }

                if has_edge {
                    draw.off_x = c.edge_off_x;
                    draw.off_y = c.edge_off_y;
                    draw.src_x = c.edge_src_x;
                    draw.src_y = c.edge_src_y;
                    draw.src_w = c.edge_src_w;
                    draw.src_h = c.edge_src_h;
                }
            } else {
                draw.is_visible = 0;
                *p.out_wave_mask.add(dst_idx) =
                    if (c.flags & (LIQUID_CELL_IS_SOLID | LIQUID_CELL_IS_HALF_BRICK)) != 0 {
                        solid_wave_pixel
                    } else {
                        air_wave_pixel
                    };
            }
        }
    }

    // Pass 7b: Collect visible lava cells over full rect when Dust.lavaBubbles < 200
    let mut lava_count = 0usize;
    if collect_lava {
        for cx in 0..rw {
            let wx = p.rect_x + (cx as i32);
            if !(0..65536).contains(&wx) {
                continue;
            }
            let wx_bits = wx as u32;
            let col = cx * rh;
            for cy in 0..rh {
                let c = *cells.add(col + cy);
                if c.vis_type == 1 && (c.flags & LIQUID_CELL_HAS_VISIBLE_LIQUID) != 0 {
                    let wy = p.rect_y + (cy as i32);
                    if (0..65536).contains(&wy) {
                        if lava_count >= out_lava_cap {
                            return -1;
                        }
                        *out_lava_coords.add(lava_count) = wx_bits | ((wy as u32) << 16);
                        lava_count += 1;
                    }
                }
            }
        }
    }

    lava_count as i32
}

// ---------------------------------------------------------------------------
// Portable scalar implementations (armv7, host tests, reference verification)
// ---------------------------------------------------------------------------

#[cfg(any(not(target_arch = "aarch64"), test))]
#[cfg_attr(all(target_arch = "aarch64", test), allow(dead_code))]
mod scalar {
    use super::*;

    pub unsafe fn scan_prepare_area(
        p: &PrepareAreaParams,
        out_painted: *mut u64,
        out_cap: usize,
    ) -> i32 {
        let stride_y = p.tile_stride_y as usize;
        let max_tile = p.max_tile_type as usize;
        let max_wall = p.max_wall_type as usize;
        let mut out_count = 0usize;

        for x in p.start_x..p.end_x {
            let col = (x as usize) * stride_y;
            let x_bits = x as u64;
            for y in p.start_y..p.end_y {
                let idx = col + (y as usize);
                let bitpack = (*p.tile_states.add(idx) >> 32) as u32;
                let y_bits = (y as u64) << 16;

                if (bitpack & 1) != 0 {
                    let ttype = *p.tile_types.add(idx) as usize;
                    mark_bit(p.out_tile_seen_bits, ttype, max_tile);
                    let tpaint = ((bitpack >> 3) & 0x1F) as u64;
                    if tpaint != 0 {
                        if out_count >= out_cap {
                            return -1;
                        }
                        *out_painted.add(out_count) =
                            x_bits | y_bits | ((ttype as u64) << 32) | (tpaint << 48);
                        out_count += 1;
                    }
                }

                let wtype = *p.wall_types.add(idx) as usize;
                if wtype != 0 {
                    mark_bit(p.out_wall_seen_bits, wtype, max_wall);
                    let wpaint = ((bitpack >> 8) & 0x1F) as u64;
                    if wpaint != 0 {
                        if out_count >= out_cap {
                            return -1;
                        }
                        *out_painted.add(out_count) = (1u64 << 63)
                            | x_bits
                            | y_bits
                            | ((wtype as u64) << 32)
                            | (wpaint << 48);
                        out_count += 1;
                    }
                }
            }
        }

        out_count as i32
    }

    pub unsafe fn scene_metrics_scan(
        p: &SceneMetricsScanParams,
        out_banners: *mut u32,
        out_banners_cap: usize,
        out_ores: *mut u32,
        out_ores_cap: usize,
        out_biome_nearby: *mut u32,
        out_biome_nearby_cap: usize,
        out_visual_events: *mut u32,
        out_visual_events_cap: usize,
        res: &mut SceneMetricsScanResult,
    ) -> i32 {
        *res = SceneMetricsScanResult::default();
        let stride_y = p.tile_stride_y as usize;
        let scan_ore = (p.flags & SCENE_SCAN_FLAG_ORE_FINDER) != 0;
        let has_global_nearby = (p.flags & SCENE_SCAN_FLAG_GLOBAL_NEARBY) != 0;
        let right_beach = p.max_tiles_x - p.beach_distance;
        let liq_len = p.out_liquid_counts_len as usize;

        // Loop 1: Biome / buff scan area
        if p.biome_x0 < p.biome_x1 && p.biome_y0 < p.biome_y1 {
            for x in p.biome_x0..p.biome_x1 {
                let col = (x as usize) * stride_y;
                let x_bits = x as u32;
                let in_ocean_x = x < p.beach_distance || x > right_beach;
                for y in p.biome_y0..p.biome_y1 {
                    let idx = col + (y as usize);
                    let state_word = *p.tile_states.add(idx);
                    if ((state_word >> 32) & 1) == 0 {
                        let lp = p.liquids.add(idx * 2);
                        if *lp != 0 {
                            let ltype = (*lp.add(1) & 0x3F) as usize;
                            if ltype < liq_len {
                                *p.out_liquid_counts.add(ltype) += 1;
                            }
                        }
                        continue;
                    }

                    let ttype = *p.tile_types.add(idx) as usize;
                    if !process_biome_active_tile(
                        p,
                        state_word,
                        ttype,
                        x_bits,
                        y,
                        in_ocean_x,
                        scan_ore,
                        has_global_nearby,
                        out_banners,
                        out_banners_cap,
                        out_ores,
                        out_ores_cap,
                        out_biome_nearby,
                        out_biome_nearby_cap,
                        res,
                    ) {
                        return -1;
                    }
                }
            }
        }

        // Loop 2: Visual / music / monolith scan area
        if p.visual_x0 < p.visual_x1 && p.visual_y0 < p.visual_y1 {
            let vis_mask_len = p.visual_interest_mask_len as usize;
            for x in p.visual_x0..p.visual_x1 {
                let col = (x as usize) * stride_y;
                let x_bits = x as u32;
                for y in p.visual_y0..p.visual_y1 {
                    let idx = col + (y as usize);
                    let state_word = *p.tile_states.add(idx);
                    if ((state_word >> 32) & 1) == 0 {
                        continue;
                    }
                    let ttype = *p.tile_types.add(idx) as usize;
                    if has_global_nearby
                        || (!p.visual_interest_mask.is_null()
                            && table_flag(p.visual_interest_mask, vis_mask_len, ttype))
                    {
                        let n = res.visual_event_count as usize;
                        if n >= out_visual_events_cap || out_visual_events.is_null() {
                            return -1;
                        }
                        *out_visual_events.add(n) = x_bits | ((y as u32) << 16);
                        res.visual_event_count += 1;
                    }
                }
            }
        }

        0
    }

    pub unsafe fn liquid_prepare_pass1(
        p: &LiquidPass1Params,
        out_edge_candidates: *mut u32,
        out_edge_cap: usize,
    ) -> i32 {
        let rw = p.rect_w as usize;
        let rh = p.rect_h as usize;
        let edge_active = p.edge_renderer_active != 0;
        let mut prev_has_liquid = false;
        let mut prev_liq_type = 0u8;
        let mut edge_count = 0usize;

        for cx in 0..rw {
            let wx = p.rect_x + (cx as i32);
            let col_base = cx * rh;
            for cy in 0..rh {
                let wy = p.rect_y + (cy as i32);
                if !fill_liquid_pass1_cell(
                    p,
                    wx,
                    wy,
                    cx,
                    cy,
                    col_base + cy,
                    &mut prev_has_liquid,
                    &mut prev_liq_type,
                    edge_active,
                    out_edge_candidates,
                    out_edge_cap,
                    &mut edge_count,
                ) {
                    return -1;
                }
            }
        }

        edge_count as i32
    }
}

// ---------------------------------------------------------------------------
// ARM64 NEON SIMD implementations
// ---------------------------------------------------------------------------

#[cfg(target_arch = "aarch64")]
mod neon {
    use super::*;
    use core::arch::aarch64::*;

    #[target_feature(enable = "neon")]
    pub unsafe fn scan_prepare_area(
        p: &PrepareAreaParams,
        out_painted: *mut u64,
        out_cap: usize,
    ) -> i32 {
        let stride_y = p.tile_stride_y as usize;
        let max_tile = p.max_tile_type as usize;
        let max_wall = p.max_wall_type as usize;
        let v_one = vdupq_n_u32(1);
        let v_paint_mask = vdupq_n_u32(0x1FF8); // TileColor (bits 3..7) | WallColor (bits 8..12)
        let mut out_count = 0usize;

        for x in p.start_x..p.end_x {
            let col = (x as usize) * stride_y;
            let x_bits = x as u64;
            let mut y = p.start_y;

            while y + 4 <= p.end_y {
                let t0 = col + (y as usize);
                let states = vld2q_u32(p.tile_states.add(t0) as *const u32);
                let walls4 = vld1_u16(p.wall_types.add(t0));

                let any_active = vmaxvq_u32(vandq_u32(states.1, v_one));
                let any_wall = vmaxv_u16(walls4);
                if any_active == 0 && any_wall == 0 {
                    y += 4;
                    continue;
                }

                let any_paint = vmaxvq_u32(vandq_u32(states.1, v_paint_mask));
                if any_paint == 0 {
                    // Fast unpainted path (99%+ of terrain): mark seen bits only.
                    let mut bp = [0u32; 4];
                    let mut wt = [0u16; 4];
                    vst1q_u32(bp.as_mut_ptr(), states.1);
                    vst1_u16(wt.as_mut_ptr(), walls4);
                    if any_active != 0 {
                        let tt_ptr = p.tile_types.add(t0);
                        for k in 0..4 {
                            if (bp[k] & 1) != 0 {
                                mark_bit(p.out_tile_seen_bits, *tt_ptr.add(k) as usize, max_tile);
                            }
                        }
                    }
                    if any_wall != 0 {
                        for k in 0..4 {
                            if wt[k] != 0 {
                                mark_bit(p.out_wall_seen_bits, wt[k] as usize, max_wall);
                            }
                        }
                    }
                    y += 4;
                    continue;
                }

                let mut bp = [0u32; 4];
                let mut wt = [0u16; 4];
                vst1q_u32(bp.as_mut_ptr(), states.1);
                vst1_u16(wt.as_mut_ptr(), walls4);
                let tt_ptr = p.tile_types.add(t0);
                for k in 0..4 {
                    let bitpack = bp[k];
                    let y_bits = ((y + (k as i32)) as u64) << 16;
                    if (bitpack & 1) != 0 {
                        let ttype = *tt_ptr.add(k) as usize;
                        mark_bit(p.out_tile_seen_bits, ttype, max_tile);
                        let tpaint = ((bitpack >> 3) & 0x1F) as u64;
                        if tpaint != 0 {
                            if out_count >= out_cap {
                                return -1;
                            }
                            *out_painted.add(out_count) =
                                x_bits | y_bits | ((ttype as u64) << 32) | (tpaint << 48);
                            out_count += 1;
                        }
                    }
                    let wtype = wt[k] as usize;
                    if wtype != 0 {
                        mark_bit(p.out_wall_seen_bits, wtype, max_wall);
                        let wpaint = ((bitpack >> 8) & 0x1F) as u64;
                        if wpaint != 0 {
                            if out_count >= out_cap {
                                return -1;
                            }
                            *out_painted.add(out_count) = (1u64 << 63)
                                | x_bits
                                | y_bits
                                | ((wtype as u64) << 32)
                                | (wpaint << 48);
                            out_count += 1;
                        }
                    }
                }
                y += 4;
            }

            while y < p.end_y {
                let idx = col + (y as usize);
                let bitpack = (*p.tile_states.add(idx) >> 32) as u32;
                let y_bits = (y as u64) << 16;

                if (bitpack & 1) != 0 {
                    let ttype = *p.tile_types.add(idx) as usize;
                    mark_bit(p.out_tile_seen_bits, ttype, max_tile);
                    let tpaint = ((bitpack >> 3) & 0x1F) as u64;
                    if tpaint != 0 {
                        if out_count >= out_cap {
                            return -1;
                        }
                        *out_painted.add(out_count) =
                            x_bits | y_bits | ((ttype as u64) << 32) | (tpaint << 48);
                        out_count += 1;
                    }
                }
                let wtype = *p.wall_types.add(idx) as usize;
                if wtype != 0 {
                    mark_bit(p.out_wall_seen_bits, wtype, max_wall);
                    let wpaint = ((bitpack >> 8) & 0x1F) as u64;
                    if wpaint != 0 {
                        if out_count >= out_cap {
                            return -1;
                        }
                        *out_painted.add(out_count) = (1u64 << 63)
                            | x_bits
                            | y_bits
                            | ((wtype as u64) << 32)
                            | (wpaint << 48);
                        out_count += 1;
                    }
                }
                y += 1;
            }
        }

        out_count as i32
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn scene_metrics_scan(
        p: &SceneMetricsScanParams,
        out_banners: *mut u32,
        out_banners_cap: usize,
        out_ores: *mut u32,
        out_ores_cap: usize,
        out_biome_nearby: *mut u32,
        out_biome_nearby_cap: usize,
        out_visual_events: *mut u32,
        out_visual_events_cap: usize,
        res: &mut SceneMetricsScanResult,
    ) -> i32 {
        *res = SceneMetricsScanResult::default();
        let stride_y = p.tile_stride_y as usize;
        let scan_ore = (p.flags & SCENE_SCAN_FLAG_ORE_FINDER) != 0;
        let has_global_nearby = (p.flags & SCENE_SCAN_FLAG_GLOBAL_NEARBY) != 0;
        let right_beach = p.max_tiles_x - p.beach_distance;
        let liq_len = p.out_liquid_counts_len as usize;
        let v_one = vdupq_n_u32(1);

        // Loop 1: Biome / buff scan area (NEON 4-tile empty-air skip)
        if p.biome_x0 < p.biome_x1 && p.biome_y0 < p.biome_y1 {
            for x in p.biome_x0..p.biome_x1 {
                let col = (x as usize) * stride_y;
                let x_bits = x as u32;
                let in_ocean_x = x < p.beach_distance || x > right_beach;
                let mut y = p.biome_y0;

                while y + 4 <= p.biome_y1 {
                    let t0 = col + (y as usize);
                    let states = vld2q_u32(p.tile_states.add(t0) as *const u32);
                    let any_active = vmaxvq_u32(vandq_u32(states.1, v_one));
                    let liq4 = core::ptr::read_unaligned(p.liquids.add(t0 * 2) as *const u64);
                    if any_active == 0 && (liq4 & 0x00FF_00FF_00FF_00FFu64) == 0 {
                        y += 4;
                        continue;
                    }

                    for k in 0..4 {
                        let idx = t0 + k;
                        let state_word = *p.tile_states.add(idx);
                        if ((state_word >> 32) & 1) == 0 {
                            let lp = p.liquids.add(idx * 2);
                            if *lp != 0 {
                                let ltype = (*lp.add(1) & 0x3F) as usize;
                                if ltype < liq_len {
                                    *p.out_liquid_counts.add(ltype) += 1;
                                }
                            }
                            continue;
                        }
                        let ttype = *p.tile_types.add(idx) as usize;
                        if !process_biome_active_tile(
                            p,
                            state_word,
                            ttype,
                            x_bits,
                            y + (k as i32),
                            in_ocean_x,
                            scan_ore,
                            has_global_nearby,
                            out_banners,
                            out_banners_cap,
                            out_ores,
                            out_ores_cap,
                            out_biome_nearby,
                            out_biome_nearby_cap,
                            res,
                        ) {
                            return -1;
                        }
                    }
                    y += 4;
                }

                while y < p.biome_y1 {
                    let idx = col + (y as usize);
                    let state_word = *p.tile_states.add(idx);
                    if ((state_word >> 32) & 1) == 0 {
                        let lp = p.liquids.add(idx * 2);
                        if *lp != 0 {
                            let ltype = (*lp.add(1) & 0x3F) as usize;
                            if ltype < liq_len {
                                *p.out_liquid_counts.add(ltype) += 1;
                            }
                        }
                        y += 1;
                        continue;
                    }
                    let ttype = *p.tile_types.add(idx) as usize;
                    if !process_biome_active_tile(
                        p,
                        state_word,
                        ttype,
                        x_bits,
                        y,
                        in_ocean_x,
                        scan_ore,
                        has_global_nearby,
                        out_banners,
                        out_banners_cap,
                        out_ores,
                        out_ores_cap,
                        out_biome_nearby,
                        out_biome_nearby_cap,
                        res,
                    ) {
                        return -1;
                    }
                    y += 1;
                }
            }
        }

        // Loop 2: Visual / music / monolith scan area (NEON 4-tile inactive-air skip)
        if p.visual_x0 < p.visual_x1 && p.visual_y0 < p.visual_y1 {
            let vis_mask_len = p.visual_interest_mask_len as usize;
            for x in p.visual_x0..p.visual_x1 {
                let col = (x as usize) * stride_y;
                let x_bits = x as u32;
                let mut y = p.visual_y0;

                while y + 4 <= p.visual_y1 {
                    let t0 = col + (y as usize);
                    let states = vld2q_u32(p.tile_states.add(t0) as *const u32);
                    if vmaxvq_u32(vandq_u32(states.1, v_one)) == 0 {
                        y += 4;
                        continue;
                    }
                    let mut bp = [0u32; 4];
                    vst1q_u32(bp.as_mut_ptr(), states.1);
                    let tt_ptr = p.tile_types.add(t0);
                    for k in 0..4 {
                        if (bp[k] & 1) == 0 {
                            continue;
                        }
                        let ttype = *tt_ptr.add(k) as usize;
                        if has_global_nearby
                            || (!p.visual_interest_mask.is_null()
                                && table_flag(p.visual_interest_mask, vis_mask_len, ttype))
                        {
                            let n = res.visual_event_count as usize;
                            if n >= out_visual_events_cap || out_visual_events.is_null() {
                                return -1;
                            }
                            *out_visual_events.add(n) = x_bits | (((y + (k as i32)) as u32) << 16);
                            res.visual_event_count += 1;
                        }
                    }
                    y += 4;
                }

                while y < p.visual_y1 {
                    let idx = col + (y as usize);
                    if ((*p.tile_states.add(idx) >> 32) & 1) != 0 {
                        let ttype = *p.tile_types.add(idx) as usize;
                        if has_global_nearby
                            || (!p.visual_interest_mask.is_null()
                                && table_flag(p.visual_interest_mask, vis_mask_len, ttype))
                        {
                            let n = res.visual_event_count as usize;
                            if n >= out_visual_events_cap || out_visual_events.is_null() {
                                return -1;
                            }
                            *out_visual_events.add(n) = x_bits | ((y as u32) << 16);
                            res.visual_event_count += 1;
                        }
                    }
                    y += 1;
                }
            }
        }

        0
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn liquid_prepare_pass1(
        p: &LiquidPass1Params,
        out_edge_candidates: *mut u32,
        out_edge_cap: usize,
    ) -> i32 {
        let rw = p.rect_w as usize;
        let rh = p.rect_h as usize;
        let stride_y = p.tile_stride_y as usize;
        let edge_active = p.edge_renderer_active != 0;
        let v_active_or_half = vdupq_n_u32(1 | (1 << 24));
        let mut prev_has_liquid = false;
        let mut prev_liq_type = 0u8;
        let mut edge_count = 0usize;

        for cx in 0..rw {
            let wx = p.rect_x + (cx as i32);
            let col_base = cx * rh;
            let in_x = wx >= 0 && wx < p.world_width;
            let mut cy = 0usize;

            while cy < rh {
                let wy = p.rect_y + (cy as i32);
                // 4-tile NEON fast-path for pure open air inside world bounds
                if in_x && cy + 4 <= rh && wy >= 0 && wy + 4 <= p.world_height {
                    let t0 = (wx as usize) * stride_y + (wy as usize);
                    let states = vld2q_u32(p.tile_states.add(t0) as *const u32);
                    let any_tile_or_half = vmaxvq_u32(vandq_u32(states.1, v_active_or_half));
                    let walls4 = core::ptr::read_unaligned(p.wall_types.add(t0) as *const u64);
                    let liq4 = core::ptr::read_unaligned(p.liquids.add(t0 * 2) as *const u64);
                    if any_tile_or_half == 0 && walls4 == 0 && liq4 == 0 {
                        core::ptr::write_bytes(p.out_cells.add(col_base + cy), 0, 4);
                        prev_has_liquid = false;
                        prev_liq_type = 0;
                        cy += 4;
                        continue;
                    }
                }

                if !fill_liquid_pass1_cell(
                    p,
                    wx,
                    wy,
                    cx,
                    cy,
                    col_base + cy,
                    &mut prev_has_liquid,
                    &mut prev_liq_type,
                    edge_active,
                    out_edge_candidates,
                    out_edge_cap,
                    &mut edge_count,
                ) {
                    return -1;
                }
                cy += 1;
            }
        }

        edge_count as i32
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn liquid_draw_cache_native_size_and_alignment_match_fna() {
        assert_eq!(core::mem::size_of::<LiquidDrawCacheNative>(), 36);
    }

    #[test]
    fn prepare_area_marks_seen_bits_and_emits_only_painted_cells() {
        let stride_y = 12usize;
        let mut states = vec![0u64; 6 * stride_y];
        let mut types = vec![0u16; 6 * stride_y];
        let mut walls = vec![0u16; 6 * stride_y];

        // (2, 3): unpainted active tile type 70 + unpainted wall 15
        let i0 = 2 * stride_y + 3;
        states[i0] = 1u64 << 32;
        types[i0] = 70;
        walls[i0] = 15;

        // (3, 5): painted active tile type 5 (paint=12) + painted wall 20 (paint=7)
        let i1 = 3 * stride_y + 5;
        let bp1: u32 = 1 | (12 << 3) | (7 << 8);
        states[i1] = (bp1 as u64) << 32;
        types[i1] = 5;
        walls[i1] = 20;

        let mut tile_bits = vec![0u64; 4];
        let mut wall_bits = vec![0u64; 4];
        let mut painted = vec![0u64; 16];

        let params = PrepareAreaParams {
            tile_states: states.as_ptr(),
            tile_types: types.as_ptr(),
            wall_types: walls.as_ptr(),
            tile_stride_y: stride_y as i32,
            start_x: 1,
            end_x: 5,
            start_y: 0,
            end_y: 10,
            max_tile_type: 256,
            max_wall_type: 256,
            out_tile_seen_bits: tile_bits.as_mut_ptr(),
            out_wall_seen_bits: wall_bits.as_mut_ptr(),
        };

        let count = unsafe { tml_perf_scan_prepare_area(&params, painted.as_mut_ptr(), 16) };
        assert_eq!(count, 2);
        assert_ne!(tile_bits[70 >> 6] & (1u64 << (70 & 63)), 0);
        assert_ne!(tile_bits[5 >> 6] & (1u64 << (5 & 63)), 0);
        assert_ne!(wall_bits[15 >> 6] & (1u64 << (15 & 63)), 0);
        assert_ne!(wall_bits[20 >> 6] & (1u64 << (20 & 63)), 0);

        let e0 = painted[0];
        assert_eq!(e0 >> 63, 0);
        assert_eq!(e0 & 0xFFFF, 3);
        assert_eq!((e0 >> 16) & 0xFFFF, 5);
        assert_eq!((e0 >> 32) & 0xFFFF, 5);
        assert_eq!((e0 >> 48) & 0xFF, 12);

        let e1 = painted[1];
        assert_eq!(e1 >> 63, 1);
        assert_eq!(e1 & 0xFFFF, 3);
        assert_eq!((e1 >> 16) & 0xFFFF, 5);
        assert_eq!((e1 >> 32) & 0xFFFF, 20);
        assert_eq!((e1 >> 48) & 0xFF, 7);
    }

    #[test]
    fn liquid_behind_scan_emits_only_visible_nonblocking_tiles() {
        let stride_y = 6usize;
        let mut states = vec![0u64; 5 * stride_y];
        let mut types = vec![0u16; 5 * stride_y];
        let mut solid_top = vec![0u8; 8];
        let mut blocks_water = vec![0u8; 8];
        solid_top[1] = 1;
        blocks_water[2] = 1;

        // (1, 1): active normal tile type 3 -> candidate
        states[1 * stride_y + 1] = 1u64 << 32;
        types[1 * stride_y + 1] = 3;
        // (1, 2): inactive tile -> skipped
        types[1 * stride_y + 2] = 3;
        // (1, 3): actuated tile -> skipped
        states[1 * stride_y + 3] = (1u64 << 32) | (1u64 << 33);
        types[1 * stride_y + 3] = 3;
        // (2, 1): solid-top tile -> skipped
        states[2 * stride_y + 1] = 1u64 << 32;
        types[2 * stride_y + 1] = 1;
        // (2, 2): blocks-water solid slope tile -> skipped
        states[2 * stride_y + 2] = 1u64 << 32;
        types[2 * stride_y + 2] = 2;
        // (2, 3): blocks-water half block -> candidate
        states[2 * stride_y + 3] = (1u64 << 32) | (1u64 << 56);
        types[2 * stride_y + 3] = 2;
        // (3, 2): blocks-water non-solid slope -> candidate
        states[3 * stride_y + 2] = (1u64 << 32) | (3u64 << 57);
        types[3 * stride_y + 2] = 2;

        let params = LiquidBehindScanParams {
            tile_states: states.as_ptr(),
            tile_types: types.as_ptr(),
            tile_solid_top: solid_top.as_ptr(),
            blocks_water: blocks_water.as_ptr(),
            tile_solid_top_len: solid_top.len() as i32,
            blocks_water_len: blocks_water.len() as i32,
            tile_stride_y: stride_y as i32,
            x_start: 1,
            x_end: 4,
            y_start: 1,
            y_end: 4,
        };
        let mut out = vec![0u32; 8];
        let count = unsafe {
            tml_perf_scan_liquid_behind_candidates(&params, out.as_mut_ptr(), out.len() as i32)
        };
        assert_eq!(count, 3);
        assert_eq!(out[0], 1u32 | (1u32 << 16));
        assert_eq!(out[1], 2u32 | (3u32 << 16));
        assert_eq!(out[2], 3u32 | (2u32 << 16));
        assert_eq!(
            unsafe { tml_perf_scan_liquid_behind_candidates(&params, out.as_mut_ptr(), 2) },
            -1
        );
    }

    #[test]
    fn black_run_scan_emits_vertical_dark_runs() {
        let stride_y = 5usize;
        let world_w = 2usize;
        let states = vec![0u64; world_w * stride_y];
        let types = vec![0u16; world_w * stride_y];
        let mut walls = vec![0u16; world_w * stride_y];
        let liquids = vec![0u8; world_w * stride_y * 2];
        let bright_invis = vec![0u8; world_w * stride_y];
        let tile_block_light = vec![0u8; 4];
        let mut wall_transparent = vec![0u8; 8];
        wall_transparent[0] = 1;
        let tile_solid = vec![0u8; 4];
        let tile_solid_top = vec![0u8; 4];
        let light_colors = vec![0.0f32; world_w * stride_y * 3];

        // Column x=1: y=0 wall (dark), y=1 empty wall (break), y=2..4 wall (dark).
        walls[1 * stride_y] = 5;
        walls[1 * stride_y + 2] = 5;
        walls[1 * stride_y + 3] = 5;
        walls[1 * stride_y + 4] = 5;

        let params = BlackRunScanParams {
            light_colors: light_colors.as_ptr(),
            tile_states: states.as_ptr(),
            tile_types: types.as_ptr(),
            wall_types: walls.as_ptr(),
            liquids: liquids.as_ptr(),
            bright_invis: bright_invis.as_ptr(),
            tile_block_light: tile_block_light.as_ptr(),
            wall_transparent: wall_transparent.as_ptr(),
            tile_solid: tile_solid.as_ptr(),
            tile_solid_top: tile_solid_top.as_ptr(),
            liquid_draw_cache: core::ptr::null(),
            tile_block_light_len: tile_block_light.len() as i32,
            wall_transparent_len: wall_transparent.len() as i32,
            tile_solid_len: tile_solid.len() as i32,
            tile_solid_top_len: tile_solid_top.len() as i32,
            liquid_draw_cache_len: 0,
            light_area_x: 0,
            light_area_y: 0,
            light_area_w: world_w as i32,
            light_area_h: stride_y as i32,
            light_map_height: stride_y as i32,
            global_brightness: 1.0,
            tile_stride_y: stride_y as i32,
            x_start: 1,
            x_end: 2,
            y_start: 0,
            y_end: 5,
            world_surface: 100.0,
            underworld_layer: 10,
            base_threshold: 0.1,
            flags: BLACK_SCAN_FLAG_DRAW_TO_SCREEN,
            liquid_area_x: 0,
            liquid_area_y: 0,
            liquid_area_h: 0,
            liquid_draw_cache_stride: 0,
            liquid_draw_cache_off_visible: 0,
            liquid_draw_cache_off_surface: 0,
        };
        let mut runs = vec![0u64; 8];
        let count =
            unsafe { tml_perf_scan_black_runs(&params, runs.as_mut_ptr(), runs.len() as i32) };
        assert_eq!(count, 2);
        assert_eq!(runs[0], 1u64 | (0u64 << 16) | (1u64 << 32));
        assert_eq!(runs[1], 1u64 | (2u64 << 16) | (3u64 << 32));
        assert_eq!(
            unsafe { tml_perf_scan_black_runs(&params, runs.as_mut_ptr(), 1) },
            -1
        );
    }

    #[test]
    fn wall_candidate_scan_filters_invisible_and_occluded_walls() {
        let stride_y = 5usize;
        let world_w = 5usize;
        let mut states = vec![0u64; world_w * stride_y];
        let mut types = vec![0u16; world_w * stride_y];
        let mut walls = vec![0u16; world_w * stride_y];
        let mut bright = vec![0u8; world_w * stride_y];
        let mut solid = vec![0u8; 8];
        solid[1] = 1;
        let solid_top = vec![0u8; 8];
        let large = vec![0u8; 8];
        let draws = vec![0u8; 8];

        // (1, 1): plain visible wall -> candidate
        walls[1 * stride_y + 1] = 5;
        // (2, 1): no wall -> skipped
        // (2, 2): wall fully occluded by solid tile framed 18,18 with solid neighbors
        walls[2 * stride_y + 2] = 5;
        let occ = 2 * stride_y + 2;
        states[occ] = (1u64 << 32) | (18u64 << 16) | 18u64;
        types[occ] = 1;
        // (3, 2): wall 318 hidden when !showInvisible
        walls[3 * stride_y + 2] = 318;
        // (3, 3): invisible wall hidden when !showInvisible
        walls[3 * stride_y + 3] = 5;
        bright[3 * stride_y + 3] = 2;

        let params = WallCandidateScanParams {
            tile_states: states.as_ptr(),
            tile_types: types.as_ptr(),
            wall_types: walls.as_ptr(),
            bright_invis: bright.as_ptr(),
            tile_solid: solid.as_ptr(),
            tile_solid_top: solid_top.as_ptr(),
            tile_large_frames: large.as_ptr(),
            draws_walls: draws.as_ptr(),
            tile_solid_len: solid.len() as i32,
            tile_solid_top_len: solid_top.len() as i32,
            tile_large_frames_len: large.len() as i32,
            draws_walls_len: draws.len() as i32,
            world_width: world_w as i32,
            tile_stride_y: stride_y as i32,
            x_start: 1,
            x_end: 4,
            y_start: 1,
            y_end: 4,
            show_invisible: 0,
        };
        let mut out = vec![0u32; 16];
        let count =
            unsafe { tml_perf_scan_wall_candidates(&params, out.as_mut_ptr(), out.len() as i32) };
        assert_eq!(count, 1);
        assert_eq!(out[0], 1u32 | (1u32 << 16));

        let mut params_show = params;
        params_show.show_invisible = 1;
        let count_show = unsafe {
            tml_perf_scan_wall_candidates(&params_show, out.as_mut_ptr(), out.len() as i32)
        };
        assert_eq!(count_show, 3);
    }

    #[test]
    fn scene_metrics_scan_counts_tiles_liquids_candles_and_ocean_sand() {
        let stride_y = 16usize;
        let world_w = 100usize;
        let mut states = vec![0u64; world_w * stride_y];
        let mut types = vec![0u16; world_w * stride_y];
        let mut liquids = vec![0u8; world_w * stride_y * 2];

        let mut is_desert_sand = vec![0u8; 700];
        is_desert_sand[53] = 1; // SandBlock
        let mut ore_priority = vec![0i16; 700];
        ore_priority[7] = 200; // CopperOre
        let mut biome_nearby = vec![0u8; 700];
        biome_nearby[600] = 1;
        let mut visual_mask = vec![0u8; 700];
        visual_mask[139] = 1; // MusicBox

        // (5, 2): sand inside ocean beach (x < 10 && y <= 5.0) -> excluded from _tileCounts
        let idx_ocean = 5 * stride_y + 2;
        states[idx_ocean] = 1u64 << 32;
        types[idx_ocean] = 53;

        // (12, 3): normal sand outside ocean -> counted
        let idx_sand = 12 * stride_y + 3;
        states[idx_sand] = 1u64 << 32;
        types[idx_sand] = 53;

        // (12, 4): active campfire (type 215, frameY=0 < 36)
        let idx_camp = 12 * stride_y + 4;
        states[idx_camp] = 1u64 << 32;
        types[idx_camp] = 215;

        // (12, 5): lit water candle (type 49, frameX=0 < 18)
        let idx_wc = 12 * stride_y + 5;
        states[idx_wc] = 1u64 << 32;
        types[idx_wc] = 49;

        // (12, 6): hanging Heart Lantern (type 42, frameY=324)
        let idx_hl = 12 * stride_y + 6;
        states[idx_hl] = (1u64 << 32) | ((324u64) << 16);
        types[idx_hl] = 42;

        // (12, 7): ore tile (type 7)
        let idx_ore = 12 * stride_y + 7;
        states[idx_ore] = 1u64 << 32;
        types[idx_ore] = 7;

        // (12, 8): inactive tile with honey liquid (type 2)
        let idx_liq = 12 * stride_y + 8;
        liquids[idx_liq * 2] = 200;
        liquids[idx_liq * 2 + 1] = 2;

        // (12, 9): music box (type 139) in visual area
        let idx_mb = 12 * stride_y + 9;
        states[idx_mb] = (1u64 << 32) | 36u64;
        types[idx_mb] = 139;

        let mut tile_counts = vec![0i32; 700];
        let mut liq_counts = vec![0i32; 4];
        let mut banners = vec![0u32; 16];
        let mut ores = vec![0u32; 16];
        let mut nearby = vec![0u32; 16];
        let mut visuals = vec![0u32; 16];
        let mut result = SceneMetricsScanResult::default();

        let params = SceneMetricsScanParams {
            tile_states: states.as_ptr(),
            tile_types: types.as_ptr(),
            liquids: liquids.as_ptr(),
            is_desert_sand: is_desert_sand.as_ptr(),
            ore_priority: ore_priority.as_ptr(),
            biome_nearby_mask: biome_nearby.as_ptr(),
            visual_interest_mask: visual_mask.as_ptr(),
            out_tile_counts: tile_counts.as_mut_ptr(),
            out_liquid_counts: liq_counts.as_mut_ptr(),
            ocean_level_f64: 5.0,
            tile_stride_y: stride_y as i32,
            max_tiles_x: world_w as i32,
            beach_distance: 10,
            is_desert_sand_len: is_desert_sand.len() as i32,
            ore_priority_len: ore_priority.len() as i32,
            biome_nearby_mask_len: biome_nearby.len() as i32,
            visual_interest_mask_len: visual_mask.len() as i32,
            out_tile_counts_len: tile_counts.len() as i32,
            out_liquid_counts_len: liq_counts.len() as i32,
            biome_x0: 0,
            biome_x1: 20,
            biome_y0: 0,
            biome_y1: 12,
            visual_x0: 10,
            visual_x1: 15,
            visual_y0: 0,
            visual_y1: 12,
            flags: SCENE_SCAN_FLAG_ORE_FINDER,
        };

        let rc = unsafe {
            tml_perf_scene_metrics_scan(
                &params,
                banners.as_mut_ptr(),
                16,
                ores.as_mut_ptr(),
                16,
                nearby.as_mut_ptr(),
                16,
                visuals.as_mut_ptr(),
                16,
                &mut result,
            )
        };
        assert_eq!(rc, 0);
        assert_eq!(tile_counts[53], 1); // ocean sand excluded
        assert_eq!(liq_counts[2], 1);
        assert_eq!(result.water_candle_count, 1);
        assert_ne!(result.status_flags & SCENE_STATUS_CAMPFIRE, 0);
        assert_ne!(result.status_flags & SCENE_STATUS_HEART_LANTERN, 0);
        assert_eq!(result.ore_count, 1);
        assert_eq!(ores[0], 12u32 | (7u32 << 16));
        assert_eq!(result.visual_event_count, 1);
        assert_eq!(visuals[0], 12u32 | (9u32 << 16));
    }

    #[test]
    fn liquid_prepare_builds_visible_pool_and_wave_mask() {
        let world_w = 24usize;
        let world_h = 28usize;
        let mut states = vec![0u64; world_w * world_h];
        let mut types = vec![0u16; world_w * world_h];
        let walls = vec![0u16; world_w * world_h];
        let mut liquids = vec![0u8; world_w * world_h * 2];

        let mut tile_solid = vec![0u8; 16];
        tile_solid[1] = 1;
        let tile_solid_top = vec![0u8; 16];
        let tile_platforms = vec![0u8; 16];

        // Solid basin floor at y=10, full water at y=9 across x=5..10
        for x in 5..10 {
            let floor = x * world_h + 10;
            states[floor] = 1u64 << 32;
            types[floor] = 1;
            let water = x * world_h + 9;
            liquids[water * 2] = 255;
            liquids[water * 2 + 1] = 0;
        }

        let draw_x = 4i32;
        let draw_y = 4i32;
        let draw_w = 8usize;
        let draw_h = 16usize;
        let rect_w = draw_w + 4;
        let rect_h = draw_h + 4;

        let mut cells = vec![LiquidWorkCell::default(); rect_w * rect_h];
        let mut edge_cands = vec![0u32; rect_w * rect_h];

        let p1 = LiquidPass1Params {
            tile_states: states.as_ptr(),
            tile_types: types.as_ptr(),
            wall_types: walls.as_ptr(),
            liquids: liquids.as_ptr(),
            tile_solid: tile_solid.as_ptr(),
            tile_solid_top: tile_solid_top.as_ptr(),
            tile_platforms: tile_platforms.as_ptr(),
            out_cells: cells.as_mut_ptr(),
            tile_solid_len: tile_solid.len() as i32,
            tile_solid_top_len: tile_solid_top.len() as i32,
            tile_platforms_len: tile_platforms.len() as i32,
            world_width: world_w as i32,
            world_height: world_h as i32,
            tile_stride_y: world_h as i32,
            rect_x: draw_x - 2,
            rect_y: draw_y - 2,
            rect_w: rect_w as i32,
            rect_h: rect_h as i32,
            edge_renderer_active: 1,
        };

        let edge_n = unsafe {
            tml_perf_liquid_prepare_pass1(&p1, edge_cands.as_mut_ptr(), edge_cands.len() as i32)
        };
        assert_eq!(edge_n, 5); // 5 solid basin floor tiles touching water above

        let wf_lengths = [10i32, 3, 2, 10];
        let wave_str = [0u8, 0, 0, 255, 0];
        let visc = [0u8, 200, 240, 0, 0];
        let mut draw_cache = vec![LiquidDrawCacheNative::default(); draw_w * draw_h];
        let mut wave_mask = vec![0u32; draw_w * draw_h];
        let mut lava = vec![0u32; 64];

        let fin = LiquidFinishParams {
            cells: cells.as_mut_ptr(),
            out_draw_cache: draw_cache.as_mut_ptr(),
            out_wave_mask: wave_mask.as_mut_ptr(),
            out_cache_base: core::ptr::null_mut(),
            waterfall_lengths: wf_lengths.as_ptr(),
            wave_mask_strength: wave_str.as_ptr(),
            viscosity_mask: visc.as_ptr(),
            world_surface: 100.0,
            rect_x: draw_x - 2,
            rect_y: draw_y - 2,
            rect_w: rect_w as i32,
            rect_h: rect_h as i32,
            waterfall_lengths_len: wf_lengths.len() as i32,
            wave_mask_len: wave_str.len() as i32,
            cache_stride_bytes: 0,
            cache_off_has_vis: 0,
            cache_off_vis_level: 0,
            flags: LIQUID_FINISH_FLAG_EDGE_ACTIVE | LIQUID_FINISH_FLAG_COLLECT_LAVA,
        };

        let lava_n =
            unsafe { tml_perf_liquid_prepare_finish(&fin, lava.as_mut_ptr(), lava.len() as i32) };
        assert_eq!(lava_n, 0);

        // Water cell at world (7, 9) -> draw coords (3, 5)
        let w_cell = draw_cache[3 * draw_h + 5];
        assert_eq!(w_cell.is_visible, 1);
        assert_eq!(w_cell.liq_type, 0);
        assert!(w_cell.src_w > 0 && w_cell.src_h > 0);
        // Solid floor cell at world (7, 10) -> draw coords (3, 6)
        let f_cell = draw_cache[3 * draw_h + 6];
        assert_eq!(f_cell.is_visible, 0);
        // Wave mask for solid uses index 3 -> strength=255 -> half=127 -> RGBA=(127,127,0,255)
        assert_eq!(wave_mask[3 * draw_h + 6], pack_wave_color(255, 0));
    }
}
