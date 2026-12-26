//! ARM64 NEON-accelerated hot rendering, lighting, minimap, and vertex replay kernels
//! exported from `libmain.so` for managed P/Invoke callers in `MobileLauncher.Patches`.
//!
//! All exported kernels carry a portable scalar fallback for non-AArch64 targets
//! (`armv7-linux-androideabi` and host tests) and preserve bit-exact Terraria / FNA
//! numerical behavior.

const LIGHT_BLUR_THRESHOLD: f32 = 0.0185;
const VERTEX_STRIDE_BYTES: usize = 24; // Microsoft.Xna.Framework.Graphics.VertexPositionColorTexture

const MASK_NONE: u8 = 0;
const MASK_SOLID: u8 = 1;
const MASK_WATER: u8 = 2;
const MASK_HONEY: u8 = 3;

/// ABI version reported to managed callers to confirm all render kernels are present.
/// v1: blur_columns, blur_rows, minimap_scan_slice, copy_translate_vertices_xy,
///     copy_vertices_max_dist_sq, translate_vertex_ranges_xy
/// v2: + scan_viewport_tiles, scan_viewport_liquids, apply_per_frame_lights,
///     tile_light_scan_slice, copy_translate_vertex_ranges_xy
/// v3: + scan_prepare_area, scene_metrics_scan, liquid_prepare_pass1, liquid_prepare_finish
/// v4: + scan_liquid_behind_candidates, scan_black_runs, scan_wall_candidates,
///     trail_sample_linear, trail_sample_catmull
pub const RENDER_KERNELS_ABI_VERSION: u32 = 4;

pub const VIEWPORT_FLAG_HAS_TILES: u32 = 1 << 0;
pub const VIEWPORT_FLAG_HAS_WALLS: u32 = 1 << 1;
pub const VIEWPORT_FLAG_HAS_NORMAL_LIQUID: u32 = 1 << 2;
pub const VIEWPORT_FLAG_HAS_SHIMMER_LIQUID: u32 = 1 << 3;
pub const VIEWPORT_SCAN_ERROR: u32 = u32::MAX;

pub const TILE_LIGHT_FLAG_DRAW_INVIS_WALLS: u32 = 1 << 0;
pub const TILE_LIGHT_FLAG_HAS_GLOBAL_WALL_LIGHT: u32 = 1 << 1;
pub const TILE_LIGHT_FLAG_WALL_LIGHT_ZERO: u32 = 1 << 2;

#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct VertexTranslateRange {
    pub start: i32,
    pub end: i32,
    pub dx: f32,
    pub dy: f32,
}

/// Binary-compatible with `Terraria.Graphics.Light.LightingEngine.PerFrameLight`
/// (`Point Position; Vector3 Color;` = 20 bytes).
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct PerFrameLight {
    pub x: i32,
    pub y: i32,
    pub r: f32,
    pub g: f32,
    pub b: f32,
}

/// Parameter block for `tml_perf_tile_light_scan_slice`.
#[repr(C)]
#[derive(Copy, Clone, Debug)]
pub struct TileLightScanParams {
    pub tile_states: *const u64,
    pub tile_types: *const u16,
    pub wall_types: *const u16,
    pub liquids: *const u8,
    pub bright_invis: *const u8,
    pub tile_block_light: *const u8,
    pub tile_lighted: *const u8,
    pub tile_no_sunlight: *const u8,
    pub allow_light_in_water: *const u8,
    pub wall_emissive: *const u8,
    pub out_colors: *mut f32,
    pub out_mask: *mut u8,
    pub tile_block_light_len: i32,
    pub tile_lighted_len: i32,
    pub tile_no_sunlight_len: i32,
    pub allow_light_in_water_len: i32,
    pub wall_emissive_len: i32,
    pub world_width: i32,
    pub world_height: i32,
    pub tile_stride_y: i32,
    pub area_x: i32,
    pub area_y: i32,
    pub start_x: i32,
    pub end_x: i32,
    pub area_top: i32,
    pub area_bottom: i32,
    pub map_height: i32,
    pub world_surface: i32,
    pub underworld_layer: i32,
    pub sun_r: f32,
    pub sun_g: f32,
    pub sun_b: f32,
    pub flags: u32,
}

#[no_mangle]
pub extern "C" fn tml_perf_render_kernels_version() -> u32 {
    RENDER_KERNELS_ABI_VERSION
}

/// Bit-exact equivalent of `Terraria.Utilities.FastRandom.WithModifier((ulong)index).Next(98, 100) / 100f`.
#[inline(always)]
fn water_shimmer(seed: u64, index: usize) -> f32 {
    const RANDOM_MULTIPLIER: u64 = 25_214_903_917;
    const RANDOM_ADD: u64 = 11;
    const RANDOM_MASK: u64 = (1u64 << 48) - 1;

    let mod_seed = ((index as u64)
        .wrapping_mul(RANDOM_MULTIPLIER)
        .wrapping_add(RANDOM_ADD)
        ^ seed)
        & RANDOM_MASK;
    let next_seed = mod_seed
        .wrapping_mul(RANDOM_MULTIPLIER)
        .wrapping_add(RANDOM_ADD)
        & RANDOM_MASK;
    if ((next_seed >> 47) & 1) == 0 {
        98.0f32 / 100.0f32
    } else {
        99.0f32 / 100.0f32
    }
}

#[inline(always)]
fn resolve_mask_decay(
    mode: u8,
    index: usize,
    air: f32,
    solid: f32,
    water: [f32; 3],
    honey: [f32; 3],
    seed: u64,
) -> (f32, f32, f32) {
    match mode {
        MASK_NONE => (air, air, air),
        MASK_SOLID => (solid, solid, solid),
        MASK_WATER => {
            let s = water_shimmer(seed, index);
            (water[0] * s, water[1] * s, water[2] * s)
        }
        MASK_HONEY => (honey[0], honey[1], honey[2]),
        _ => (1.0, 1.0, 1.0),
    }
}

// ---------------------------------------------------------------------------
// Kernel 1 & 2: LightMap.BlurPass (column pass & row pass)
// ---------------------------------------------------------------------------

#[no_mangle]
pub unsafe extern "C" fn tml_perf_lightmap_blur_columns(
    colors: *mut f32,
    mask: *const u8,
    width: i32,
    height: i32,
    non_visible_padding: i32,
    start_x: i32,
    end_x: i32,
    air_decay: f32,
    solid_decay: f32,
    water_r: f32,
    water_g: f32,
    water_b: f32,
    honey_r: f32,
    honey_g: f32,
    honey_b: f32,
    random_seed: u64,
) {
    if colors.is_null()
        || mask.is_null()
        || width <= 0
        || height <= 0
        || non_visible_padding < 0
        || non_visible_padding >= width
        || non_visible_padding >= height
    {
        return;
    }

    let sx = start_x.clamp(0, width) as usize;
    let ex = end_x.clamp(sx as i32, width) as usize;
    if sx >= ex {
        return;
    }

    let h = height as usize;
    let pad = non_visible_padding as usize;
    let water = [water_r, water_g, water_b];
    let honey = [honey_r, honey_g, honey_b];

    #[cfg(target_arch = "aarch64")]
    {
        neon::blur_columns(
            colors,
            mask,
            h,
            pad,
            sx,
            ex,
            air_decay,
            solid_decay,
            water,
            honey,
            random_seed,
        );
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::blur_columns(
            colors,
            mask,
            h,
            pad,
            sx,
            ex,
            air_decay,
            solid_decay,
            water,
            honey,
            random_seed,
        );
    }
}

#[no_mangle]
pub unsafe extern "C" fn tml_perf_lightmap_blur_rows(
    colors: *mut f32,
    mask: *const u8,
    width: i32,
    height: i32,
    non_visible_padding: i32,
    start_y: i32,
    end_y: i32,
    air_decay: f32,
    solid_decay: f32,
    water_r: f32,
    water_g: f32,
    water_b: f32,
    honey_r: f32,
    honey_g: f32,
    honey_b: f32,
    random_seed: u64,
) {
    if colors.is_null()
        || mask.is_null()
        || width <= 0
        || height <= 0
        || non_visible_padding < 0
        || non_visible_padding >= width
        || non_visible_padding >= height
    {
        return;
    }

    let sy = start_y.clamp(0, height) as usize;
    let ey = end_y.clamp(sy as i32, height) as usize;
    if sy >= ey {
        return;
    }

    let w = width as usize;
    let h = height as usize;
    let pad = non_visible_padding as usize;
    let water = [water_r, water_g, water_b];
    let honey = [honey_r, honey_g, honey_b];

    #[cfg(target_arch = "aarch64")]
    {
        neon::blur_rows(
            colors,
            mask,
            w,
            h,
            pad,
            sy,
            ey,
            air_decay,
            solid_decay,
            water,
            honey,
            random_seed,
        );
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::blur_rows(
            colors,
            mask,
            w,
            h,
            pad,
            sy,
            ey,
            air_decay,
            solid_decay,
            water,
            honey,
            random_seed,
        );
    }
}

// ---------------------------------------------------------------------------
// Kernel 3: LightingEngine.ExportToMiniMap vectorized light + MapTile scan
// ---------------------------------------------------------------------------

/// Scans `[start_x, end_x) x [area_top, area_bottom)` across `LightMap._colors` and
/// `WorldMap._tiles`, skips all tiles where both computed light and existing `MapTile.Light`
/// are zero, and packs non-skipped candidates into `out_items` as:
///
/// `bits  0..16`: tile X (`i`)
/// `bits 16..32`: tile Y (`j`)
/// `bits 32..40`: `merged_light = max(existing_light, light)` (always 1..=255)
/// `bits 40..48`: `existing_light`
///
/// Returns the number of packed candidates written, or `-1` on invalid arguments / insufficient
/// `out_capacity`.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_minimap_scan_slice(
    colors: *const f32,
    map_tiles: *const u32,
    active_area_x: i32,
    active_area_y: i32,
    light_map_height: i32,
    world_height: i32,
    start_x: i32,
    end_x: i32,
    area_top: i32,
    area_bottom: i32,
    out_items: *mut u64,
    out_capacity: i32,
) -> i32 {
    if colors.is_null()
        || map_tiles.is_null()
        || out_items.is_null()
        || light_map_height <= 0
        || world_height <= 0
        || out_capacity < 0
    {
        return -1;
    }
    if start_x >= end_x || area_top >= area_bottom {
        return 0;
    }
    if start_x < active_area_x
        || area_top < active_area_y
        || start_x < 0
        || area_top < 0
        || end_x > 65536
        || area_bottom > 65536
    {
        return -1;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::minimap_scan_slice(
            colors,
            map_tiles,
            active_area_x as usize,
            active_area_y as usize,
            light_map_height as usize,
            world_height as usize,
            start_x as usize,
            end_x as usize,
            area_top as usize,
            area_bottom as usize,
            out_items,
            out_capacity as usize,
        )
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::minimap_scan_slice(
            colors,
            map_tiles,
            active_area_x as usize,
            active_area_y as usize,
            light_map_height as usize,
            world_height as usize,
            start_x as usize,
            end_x as usize,
            area_top as usize,
            area_bottom as usize,
            out_items,
            out_capacity as usize,
        )
    }
}

// ---------------------------------------------------------------------------
// Kernels 4, 5, 6: EntityReplay / DustReplay 24-byte vertex kernels
// ---------------------------------------------------------------------------

/// Fused copy + XY translation for `VertexPositionColorTexture` arrays (24 bytes/vertex).
/// Preserves Z, packed Color (`u32`), and TextureCoordinate bit-for-bit.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_copy_translate_vertices_xy(
    src: *const u8,
    dst: *mut u8,
    vertex_count: i32,
    dx: f32,
    dy: f32,
) {
    if src.is_null() || dst.is_null() || vertex_count <= 0 {
        return;
    }
    let count = vertex_count as usize;

    #[cfg(target_arch = "aarch64")]
    {
        neon::copy_translate_vertices_xy(src, dst, count, dx, dy);
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::copy_translate_vertices_xy(src, dst, count, dx, dy);
    }
}

/// Fused copy + max squared 2D distance from `(center_x, center_y)` for
/// `VertexPositionColorTexture` arrays (24 bytes/vertex).
#[no_mangle]
pub unsafe extern "C" fn tml_perf_copy_vertices_max_dist_sq(
    src: *const u8,
    dst: *mut u8,
    vertex_count: i32,
    center_x: f32,
    center_y: f32,
) -> f32 {
    if src.is_null() || dst.is_null() || vertex_count <= 0 {
        return 0.0;
    }
    let count = vertex_count as usize;

    #[cfg(target_arch = "aarch64")]
    {
        neon::copy_vertices_max_dist_sq(src, dst, count, center_x, center_y)
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::copy_vertices_max_dist_sq(src, dst, count, center_x, center_y)
    }
}

/// Applies batched in-place XY translations across vertex ranges (used by `DustReplay`).
#[no_mangle]
pub unsafe extern "C" fn tml_perf_translate_vertex_ranges_xy(
    vertices: *mut u8,
    vertex_count: i32,
    ranges: *const VertexTranslateRange,
    range_count: i32,
) {
    if vertices.is_null() || ranges.is_null() || vertex_count <= 0 || range_count <= 0 {
        return;
    }
    let vcount = vertex_count as usize;
    let rcount = range_count as usize;

    #[cfg(target_arch = "aarch64")]
    {
        neon::translate_vertex_ranges_xy(vertices, vcount, ranges, rcount);
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::translate_vertex_ranges_xy(vertices, vcount, ranges, rcount);
    }
}

// ---------------------------------------------------------------------------
// Kernel 7: Viewport Tile / Wall / Liquid Scanner (RenderTargetCachePatch)
// ---------------------------------------------------------------------------

/// Scans `[first_x, last_x] x [first_y, last_y]` (inclusive) across tModLoader's pinned SoA
/// `TileData<T>` buffers and returns a bitmask of `VIEWPORT_FLAG_*`, or `VIEWPORT_SCAN_ERROR`
/// (`0xFFFF_FFFF`) on invalid arguments.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_scan_viewport_tiles(
    tile_states: *const u64,
    wall_types: *const u16,
    liquids: *const u8,
    world_height: i32,
    first_x: i32,
    last_x: i32,
    first_y: i32,
    last_y: i32,
    stop_when_any_liquid: i32,
) -> u32 {
    if tile_states.is_null()
        || wall_types.is_null()
        || liquids.is_null()
        || world_height <= 0
        || first_x < 0
        || first_y < 0
        || last_y >= world_height
    {
        return VIEWPORT_SCAN_ERROR;
    }
    if first_x > last_x || first_y > last_y {
        return 0;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::scan_viewport_tiles(
            tile_states,
            wall_types,
            liquids,
            world_height as usize,
            first_x as usize,
            last_x as usize,
            first_y as usize,
            last_y as usize,
            stop_when_any_liquid != 0,
        )
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::scan_viewport_tiles(
            tile_states,
            wall_types,
            liquids,
            world_height as usize,
            first_x as usize,
            last_x as usize,
            first_y as usize,
            last_y as usize,
            stop_when_any_liquid != 0,
        )
    }
}

// ---------------------------------------------------------------------------
// Kernel 8: Viewport Liquid / Shimmer Scanner (EngineFastPathPatch.V4)
// ---------------------------------------------------------------------------

/// Scans `[x0, x1) x [y0, y1)` across pinned `TileData<LiquidData>` (2 bytes/tile) and
/// returns `VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID`, or
/// `VIEWPORT_SCAN_ERROR` on invalid arguments.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_scan_viewport_liquids(
    liquids: *const u8,
    world_height: i32,
    x0: i32,
    x1: i32,
    y0: i32,
    y1: i32,
) -> u32 {
    if liquids.is_null() || world_height <= 0 || x0 < 0 || y0 < 0 || y1 > world_height {
        return VIEWPORT_SCAN_ERROR;
    }
    if x0 >= x1 || y0 >= y1 {
        return 0;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::scan_viewport_liquids(
            liquids,
            world_height as usize,
            x0 as usize,
            x1 as usize,
            y0 as usize,
            y1 as usize,
        )
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::scan_viewport_liquids(
            liquids,
            world_height as usize,
            x0 as usize,
            x1 as usize,
            y0 as usize,
            y1 as usize,
        )
    }
}

// ---------------------------------------------------------------------------
// Kernel 9: LightingEngine.ApplyPerFrameLights Batch Blender
// ---------------------------------------------------------------------------

/// Blends `light_count` dynamic `PerFrameLight` entries directly into `LightMap._colors`
/// using per-channel `max(existing, light)` without bounds checks or indexer overhead.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_apply_per_frame_lights(
    lights: *const PerFrameLight,
    light_count: i32,
    colors: *mut f32,
    area_x: i32,
    area_y: i32,
    area_w: i32,
    area_h: i32,
    map_height: i32,
) {
    if lights.is_null()
        || colors.is_null()
        || light_count <= 0
        || area_w <= 0
        || area_h <= 0
        || map_height < area_h
    {
        return;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::apply_per_frame_lights(
            lights,
            light_count as usize,
            colors,
            area_x,
            area_y,
            area_w as u32,
            area_h as u32,
            map_height as usize,
        );
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::apply_per_frame_lights(
            lights,
            light_count as usize,
            colors,
            area_x,
            area_y,
            area_w as u32,
            area_h as u32,
            map_height as usize,
        );
    }
}

// ---------------------------------------------------------------------------
// Kernel 10: TileLightScanner.ExportTo Parallel Mask + Fast Sky/Dark Resolver
// ---------------------------------------------------------------------------

/// Computes `LightMap._mask` for every tile in `[start_x, end_x) x [area_top, area_bottom)`,
/// fast-resolves provably-constant tiles (out-of-world, open sky air, dark underground tiles,
/// opaque non-emissive surface blocks) directly into `LightMap._colors`, and packs only the
/// remaining tiles that require managed `TileLightScanner.GetTileLight` into `out_fallback`
/// as `(x as u32) | ((y as u32) << 16)`.
///
/// Returns the number of fallback coordinates written, or `-1` on invalid arguments or
/// insufficient `out_capacity`.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_tile_light_scan_slice(
    params: *const TileLightScanParams,
    out_fallback: *mut u32,
    out_capacity: i32,
) -> i32 {
    if params.is_null() || out_fallback.is_null() || out_capacity < 0 {
        return -1;
    }
    let p = &*params;
    if p.tile_states.is_null()
        || p.tile_types.is_null()
        || p.wall_types.is_null()
        || p.liquids.is_null()
        || p.bright_invis.is_null()
        || p.tile_block_light.is_null()
        || p.tile_lighted.is_null()
        || p.tile_no_sunlight.is_null()
        || p.allow_light_in_water.is_null()
        || p.wall_emissive.is_null()
        || p.out_colors.is_null()
        || p.out_mask.is_null()
        || p.world_width <= 0
        || p.world_height <= 0
        || p.tile_stride_y < p.world_height
        || p.map_height <= 0
        || p.tile_block_light_len <= 0
        || p.tile_lighted_len <= 0
        || p.tile_no_sunlight_len <= 0
        || p.allow_light_in_water_len <= 0
        || p.wall_emissive_len <= 0
    {
        return -1;
    }
    if p.start_x >= p.end_x || p.area_top >= p.area_bottom {
        return 0;
    }
    if p.start_x < p.area_x
        || p.area_top < p.area_y
        || p.area_x < 0
        || p.area_y < 0
        || (p.area_bottom - p.area_y) > p.map_height
        || p.area_bottom > p.tile_stride_y
        || p.end_x > 65536
        || p.area_bottom > 65536
    {
        return -1;
    }

    #[cfg(target_arch = "aarch64")]
    {
        neon::tile_light_scan_slice(p, out_fallback, out_capacity as usize)
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::tile_light_scan_slice(p, out_fallback, out_capacity as usize)
    }
}

// ---------------------------------------------------------------------------
// Kernel 11: Fused Copy + Batched XY Vertex Range Translation (DustReplay)
// ---------------------------------------------------------------------------

/// Single-pass copy from `src` to `dst` (`vertex_count` 24-byte vertices) while translating
/// the specified ranges in-flight, avoiding a separate full-buffer memcpy before translation.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_copy_translate_vertex_ranges_xy(
    src: *const u8,
    dst: *mut u8,
    vertex_count: i32,
    ranges: *const VertexTranslateRange,
    range_count: i32,
) {
    if src.is_null() || dst.is_null() || vertex_count <= 0 {
        return;
    }
    let vcount = vertex_count as usize;
    if ranges.is_null() || range_count <= 0 {
        core::ptr::copy_nonoverlapping(src, dst, vcount * VERTEX_STRIDE_BYTES);
        return;
    }
    let rcount = range_count as usize;

    #[cfg(target_arch = "aarch64")]
    {
        neon::copy_translate_vertex_ranges_xy(src, dst, vcount, ranges, rcount);
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        scalar::copy_translate_vertex_ranges_xy(src, dst, vcount, ranges, rcount);
    }
}

#[inline(always)]
unsafe fn table_flag(ptr: *const u8, len: usize, idx: usize) -> bool {
    idx < len && *ptr.add(idx) != 0
}

#[inline(always)]
unsafe fn compute_tile_mask_and_classify(
    p: &TileLightScanParams,
    tile_idx: usize,
    y: i32,
    draw_invis_walls: bool,
    has_global_wall_light: bool,
    wall_light_zero: bool,
    dst_idx: usize,
) -> bool {
    let state_word = *p.tile_states.add(tile_idx);
    let bitpack = (state_word >> 32) as u32;
    let active = (bitpack & 1) != 0;
    let wall = *p.wall_types.add(tile_idx) as usize;
    let liq_ptr = p.liquids.add(tile_idx * 2);
    let liq_amt = *liq_ptr;
    let liq_type = *liq_ptr.add(1) & 0x3F;
    let invis_tile = (*p.bright_invis.add(tile_idx) & 1) != 0;

    let mut tile_type = 0usize;
    let mut light_blocked = false;
    if active {
        tile_type = *p.tile_types.add(tile_idx) as usize;
        if table_flag(
            p.tile_block_light,
            p.tile_block_light_len as usize,
            tile_type,
        ) && (!invis_tile || draw_invis_walls)
        {
            light_blocked = true;
        }
    }

    let actuated = (bitpack & (1 << 1)) != 0;
    let slope = (bitpack >> 25) & 7;
    let mask = if light_blocked && tile_type != 131 && !actuated && slope == 0 {
        MASK_SOLID
    } else if liq_type != 1 && liq_amt > 128 {
        if liq_type == 2 {
            MASK_HONEY
        } else {
            MASK_WATER
        }
    } else {
        MASK_NONE
    };
    *p.out_mask.add(dst_idx) = mask;

    // Glowing liquids (lava=1, shimmer=3) always require GetTileLight.
    if liq_amt != 0 && (liq_type == 1 || liq_type == 3) {
        return false;
    }

    let c_ptr = p.out_colors.add(dst_idx * 3);
    if y <= p.world_surface {
        // Pure open sky air: !active && wall == 0 && liquid == 0
        if !active && wall == 0 && liq_amt == 0 && wall_light_zero && !has_global_wall_light {
            *c_ptr = p.sun_r;
            *c_ptr.add(1) = p.sun_g;
            *c_ptr.add(2) = p.sun_b;
            return true;
        }
        // Surface opaque non-emissive solid block
        let half_brick = (bitpack & (1 << 24)) != 0;
        if active
            && slope == 0
            && !half_brick
            && (!invis_tile || draw_invis_walls)
            && !has_global_wall_light
            && !table_flag(p.wall_emissive, p.wall_emissive_len as usize, wall)
            && table_flag(
                p.tile_no_sunlight,
                p.tile_no_sunlight_len as usize,
                tile_type,
            )
            && !table_flag(p.tile_lighted, p.tile_lighted_len as usize, tile_type)
            && !table_flag(
                p.allow_light_in_water,
                p.allow_light_in_water_len as usize,
                tile_type,
            )
        {
            *c_ptr = 0.0;
            *c_ptr.add(1) = 0.0;
            *c_ptr.add(2) = 0.0;
            return true;
        }
        return false;
    }

    if y <= p.underworld_layer {
        if !has_global_wall_light
            && !table_flag(p.wall_emissive, p.wall_emissive_len as usize, wall)
            && (!active || !table_flag(p.tile_lighted, p.tile_lighted_len as usize, tile_type))
        {
            *c_ptr = 0.0;
            *c_ptr.add(1) = 0.0;
            *c_ptr.add(2) = 0.0;
            return true;
        }
    }

    false
}

// ---------------------------------------------------------------------------
// Portable scalar implementations (armv7, host tests, reference verification)
// ---------------------------------------------------------------------------

#[cfg(any(not(target_arch = "aarch64"), test))]
#[cfg_attr(all(target_arch = "aarch64", test), allow(dead_code))]
mod scalar {
    use super::*;

    #[inline(always)]
    unsafe fn blur_line_scalar(
        colors: *mut f32,
        mask: *const u8,
        start_idx: usize,
        stride: isize,
        steps: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let mut lr = 0.0f32;
        let mut lg = 0.0f32;
        let mut lb = 0.0f32;
        let mut idx = start_idx as isize;

        for _ in 0..steps {
            let u = idx as usize;
            let p = colors.add(u * 3);
            let tr = *p;
            let tg = *p.add(1);
            let tb = *p.add(2);

            lr = if tr > lr { tr } else { lr };
            if lr >= LIGHT_BLUR_THRESHOLD {
                *p = lr;
            } else {
                *p = tr;
                lr = 0.0;
            }

            lg = if tg > lg { tg } else { lg };
            if lg >= LIGHT_BLUR_THRESHOLD {
                *p.add(1) = lg;
            } else {
                *p.add(1) = tg;
                lg = 0.0;
            }

            lb = if tb > lb { tb } else { lb };
            if lb >= LIGHT_BLUR_THRESHOLD {
                *p.add(2) = lb;
            } else {
                *p.add(2) = tb;
                lb = 0.0;
            }

            let (dr, dg, db) = resolve_mask_decay(*mask.add(u), u, air, solid, water, honey, seed);
            lr *= dr;
            lg *= dg;
            lb *= db;

            idx += stride;
        }
    }

    pub unsafe fn blur_columns(
        colors: *mut f32,
        mask: *const u8,
        h: usize,
        pad: usize,
        sx: usize,
        ex: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let steps = h - pad;
        for x in sx..ex {
            let col_base = x * h;
            blur_line_scalar(
                colors, mask, col_base, 1, steps, air, solid, water, honey, seed,
            );
            blur_line_scalar(
                colors,
                mask,
                col_base + h - 1,
                -1,
                steps,
                air,
                solid,
                water,
                honey,
                seed,
            );
        }
    }

    pub unsafe fn blur_rows(
        colors: *mut f32,
        mask: *const u8,
        w: usize,
        h: usize,
        pad: usize,
        sy: usize,
        ey: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let steps = w - pad;
        let rev_start_col = (w - 1) * h;
        let stride = h as isize;
        for y in sy..ey {
            blur_line_scalar(
                colors, mask, y, stride, steps, air, solid, water, honey, seed,
            );
            blur_line_scalar(
                colors,
                mask,
                rev_start_col + y,
                -stride,
                steps,
                air,
                solid,
                water,
                honey,
                seed,
            );
        }
    }

    pub unsafe fn minimap_scan_slice(
        colors: *const f32,
        map_tiles: *const u32,
        active_area_x: usize,
        active_area_y: usize,
        light_map_height: usize,
        world_height: usize,
        start_x: usize,
        end_x: usize,
        area_top: usize,
        area_bottom: usize,
        out_items: *mut u64,
        out_capacity: usize,
    ) -> i32 {
        let mut out_count = 0usize;
        for i in start_x..end_x {
            let color_col = (i - active_area_x) * light_map_height;
            let map_col = i * world_height;
            for j in area_top..area_bottom {
                let c_idx = color_col + (j - active_area_y);
                let p = colors.add(c_idx * 3);
                let r = *p;
                let g = *p.add(1);
                let b = *p.add(2);
                let mut max_c = if r >= g { r } else { g };
                if b > max_c {
                    max_c = b;
                }
                let scaled = (max_c * 255.0).clamp(0.0, 255.0);
                let light = if scaled.is_nan() { 0u8 } else { scaled as u8 };

                let tile_bits = *map_tiles.add(map_col + j);
                let existing_light = ((tile_bits >> 16) & 0xFF) as u8;
                if light == 0 && existing_light == 0 {
                    continue;
                }

                if out_count >= out_capacity {
                    return -1;
                }
                let merged = if existing_light >= light {
                    existing_light
                } else {
                    light
                };
                let packed = (i as u64)
                    | ((j as u64) << 16)
                    | ((merged as u64) << 32)
                    | ((existing_light as u64) << 40);
                *out_items.add(out_count) = packed;
                out_count += 1;
            }
        }
        out_count as i32
    }

    pub unsafe fn copy_translate_vertices_xy(
        src: *const u8,
        dst: *mut u8,
        count: usize,
        dx: f32,
        dy: f32,
    ) {
        for i in 0..count {
            let s = src.add(i * VERTEX_STRIDE_BYTES);
            let d = dst.add(i * VERTEX_STRIDE_BYTES);
            let x = core::ptr::read_unaligned(s as *const f32) + dx;
            let y = core::ptr::read_unaligned(s.add(4) as *const f32) + dy;
            core::ptr::write_unaligned(d as *mut f32, x);
            core::ptr::write_unaligned(d.add(4) as *mut f32, y);
            core::ptr::copy_nonoverlapping(s.add(8), d.add(8), 16);
        }
    }

    pub unsafe fn copy_vertices_max_dist_sq(
        src: *const u8,
        dst: *mut u8,
        count: usize,
        center_x: f32,
        center_y: f32,
    ) -> f32 {
        let mut max_sq = 0.0f32;
        for i in 0..count {
            let s = src.add(i * VERTEX_STRIDE_BYTES);
            let d = dst.add(i * VERTEX_STRIDE_BYTES);
            core::ptr::copy_nonoverlapping(s, d, VERTEX_STRIDE_BYTES);
            let vx = core::ptr::read_unaligned(s as *const f32);
            let vy = core::ptr::read_unaligned(s.add(4) as *const f32);
            let rx = vx - center_x;
            let ry = vy - center_y;
            let dist_sq = rx * rx + ry * ry;
            if dist_sq > max_sq {
                max_sq = dist_sq;
            }
        }
        max_sq
    }

    pub unsafe fn translate_vertex_ranges_xy(
        vertices: *mut u8,
        vcount: usize,
        ranges: *const VertexTranslateRange,
        rcount: usize,
    ) {
        for r_idx in 0..rcount {
            let r = *ranges.add(r_idx);
            let start = r.start.clamp(0, vcount as i32) as usize;
            let end = r.end.clamp(start as i32, vcount as i32) as usize;
            for v in start..end {
                let p = vertices.add(v * VERTEX_STRIDE_BYTES);
                let x = core::ptr::read_unaligned(p as *const f32) + r.dx;
                let y = core::ptr::read_unaligned(p.add(4) as *const f32) + r.dy;
                core::ptr::write_unaligned(p as *mut f32, x);
                core::ptr::write_unaligned(p.add(4) as *mut f32, y);
            }
        }
    }

    pub unsafe fn scan_viewport_tiles(
        tile_states: *const u64,
        wall_types: *const u16,
        liquids: *const u8,
        world_height: usize,
        first_x: usize,
        last_x: usize,
        first_y: usize,
        last_y: usize,
        stop_when_any_liquid: bool,
    ) -> u32 {
        let mut flags = 0u32;
        for x in first_x..=last_x {
            let col = x * world_height;
            for y in first_y..=last_y {
                let idx = col + y;
                if (flags & VIEWPORT_FLAG_HAS_TILES) == 0 {
                    let bitpack = (*tile_states.add(idx) >> 32) as u32;
                    if (bitpack & 1) != 0 {
                        flags |= VIEWPORT_FLAG_HAS_TILES;
                    }
                }
                if (flags & VIEWPORT_FLAG_HAS_WALLS) == 0 && *wall_types.add(idx) != 0 {
                    flags |= VIEWPORT_FLAG_HAS_WALLS;
                }
                let need_liq = if stop_when_any_liquid {
                    (flags & (VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID))
                        == 0
                } else {
                    (flags & (VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID))
                        != (VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID)
                };
                if need_liq {
                    let lp = liquids.add(idx * 2);
                    if *lp != 0 {
                        let ltype = *lp.add(1) & 0x3F;
                        if ltype == 3 {
                            flags |= VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
                        } else {
                            flags |= VIEWPORT_FLAG_HAS_NORMAL_LIQUID;
                        }
                    }
                }
                let done = if stop_when_any_liquid {
                    (flags & VIEWPORT_FLAG_HAS_TILES) != 0
                        && (flags & VIEWPORT_FLAG_HAS_WALLS) != 0
                        && (flags
                            & (VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID))
                            != 0
                } else {
                    flags
                        == (VIEWPORT_FLAG_HAS_TILES
                            | VIEWPORT_FLAG_HAS_WALLS
                            | VIEWPORT_FLAG_HAS_NORMAL_LIQUID
                            | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID)
                };
                if done {
                    return flags;
                }
            }
        }
        flags
    }

    pub unsafe fn scan_viewport_liquids(
        liquids: *const u8,
        world_height: usize,
        x0: usize,
        x1: usize,
        y0: usize,
        y1: usize,
    ) -> u32 {
        let both = VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
        let mut flags = 0u32;
        for x in x0..x1 {
            let col = x * world_height;
            for y in y0..y1 {
                let lp = liquids.add((col + y) * 2);
                if *lp != 0 {
                    let ltype = *lp.add(1) & 0x3F;
                    if ltype == 3 {
                        flags |= VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
                    } else {
                        flags |= VIEWPORT_FLAG_HAS_NORMAL_LIQUID;
                    }
                    if flags == both {
                        return flags;
                    }
                }
            }
        }
        flags
    }

    pub unsafe fn apply_per_frame_lights(
        lights: *const PerFrameLight,
        light_count: usize,
        colors: *mut f32,
        area_x: i32,
        area_y: i32,
        area_w: u32,
        area_h: u32,
        map_height: usize,
    ) {
        for i in 0..light_count {
            let l = *lights.add(i);
            let dx = l.x.wrapping_sub(area_x) as u32;
            let dy = l.y.wrapping_sub(area_y) as u32;
            if dx < area_w && dy < area_h {
                let p = colors.add((dx as usize * map_height + dy as usize) * 3);
                if *p < l.r {
                    *p = l.r;
                }
                if *p.add(1) < l.g {
                    *p.add(1) = l.g;
                }
                if *p.add(2) < l.b {
                    *p.add(2) = l.b;
                }
            }
        }
    }

    pub unsafe fn tile_light_scan_slice(
        p: &TileLightScanParams,
        out_fallback: *mut u32,
        out_capacity: usize,
    ) -> i32 {
        let draw_invis_walls = (p.flags & TILE_LIGHT_FLAG_DRAW_INVIS_WALLS) != 0;
        let has_global_wall_light = (p.flags & TILE_LIGHT_FLAG_HAS_GLOBAL_WALL_LIGHT) != 0;
        let wall_light_zero = (p.flags & TILE_LIGHT_FLAG_WALL_LIGHT_ZERO) != 0;
        let world_h = p.tile_stride_y as usize;
        let map_h = p.map_height as usize;
        let max_x_in_world = p.world_width - 1;
        let max_y_in_world = p.world_height - 1;
        let mut out_count = 0usize;

        for x in p.start_x..p.end_x {
            let dst_col = (x - p.area_x) as usize * map_h;
            if x < 1 || x >= max_x_in_world {
                for y in p.area_top..p.area_bottom {
                    let dst = dst_col + (y - p.area_y) as usize;
                    *p.out_mask.add(dst) = MASK_NONE;
                    let c = p.out_colors.add(dst * 3);
                    *c = 0.0;
                    *c.add(1) = 0.0;
                    *c.add(2) = 0.0;
                }
                continue;
            }

            let tile_col = (x as usize) * world_h;
            let x_bits = x as u32;
            for y in p.area_top..p.area_bottom {
                let dst = dst_col + (y - p.area_y) as usize;
                if y < 1 || y >= max_y_in_world {
                    *p.out_mask.add(dst) = MASK_NONE;
                    let c = p.out_colors.add(dst * 3);
                    *c = 0.0;
                    *c.add(1) = 0.0;
                    *c.add(2) = 0.0;
                    continue;
                }

                let resolved = compute_tile_mask_and_classify(
                    p,
                    tile_col + (y as usize),
                    y,
                    draw_invis_walls,
                    has_global_wall_light,
                    wall_light_zero,
                    dst,
                );
                if !resolved {
                    if out_count >= out_capacity {
                        return -1;
                    }
                    *out_fallback.add(out_count) = x_bits | ((y as u32) << 16);
                    out_count += 1;
                }
            }
        }
        out_count as i32
    }

    pub unsafe fn copy_translate_vertex_ranges_xy(
        src: *const u8,
        dst: *mut u8,
        vcount: usize,
        ranges: *const VertexTranslateRange,
        rcount: usize,
    ) {
        let mut cursor = 0usize;
        for r_idx in 0..rcount {
            let r = *ranges.add(r_idx);
            let start = r.start.clamp(0, vcount as i32) as usize;
            let end = r.end.clamp(start as i32, vcount as i32) as usize;
            if start >= end {
                continue;
            }
            if start >= cursor {
                if start > cursor {
                    core::ptr::copy_nonoverlapping(
                        src.add(cursor * VERTEX_STRIDE_BYTES),
                        dst.add(cursor * VERTEX_STRIDE_BYTES),
                        (start - cursor) * VERTEX_STRIDE_BYTES,
                    );
                }
                copy_translate_vertices_xy(
                    src.add(start * VERTEX_STRIDE_BYTES),
                    dst.add(start * VERTEX_STRIDE_BYTES),
                    end - start,
                    r.dx,
                    r.dy,
                );
                cursor = end;
            } else {
                // Defensive path if caller ever provides unsorted/overlapping ranges.
                if end > cursor {
                    core::ptr::copy_nonoverlapping(
                        src.add(cursor * VERTEX_STRIDE_BYTES),
                        dst.add(cursor * VERTEX_STRIDE_BYTES),
                        (end - cursor) * VERTEX_STRIDE_BYTES,
                    );
                    cursor = end;
                }
                for v in start..end {
                    let p = dst.add(v * VERTEX_STRIDE_BYTES);
                    let x = core::ptr::read_unaligned(p as *const f32) + r.dx;
                    let y = core::ptr::read_unaligned(p.add(4) as *const f32) + r.dy;
                    core::ptr::write_unaligned(p as *mut f32, x);
                    core::ptr::write_unaligned(p.add(4) as *mut f32, y);
                }
            }
        }
        if cursor < vcount {
            core::ptr::copy_nonoverlapping(
                src.add(cursor * VERTEX_STRIDE_BYTES),
                dst.add(cursor * VERTEX_STRIDE_BYTES),
                (vcount - cursor) * VERTEX_STRIDE_BYTES,
            );
        }
    }
}

// ---------------------------------------------------------------------------
// ARM64 NEON SIMD implementations
// ---------------------------------------------------------------------------

#[cfg(target_arch = "aarch64")]
mod neon {
    use super::*;
    use core::arch::aarch64::*;

    #[inline(always)]
    unsafe fn load_vec3_padded(p: *const f32) -> float32x4_t {
        let lo = vld1_f32(p);
        let zero = vdup_n_f32(0.0);
        let v = vcombine_f32(lo, zero);
        vld1q_lane_f32::<2>(p.add(2), v)
    }

    #[inline(always)]
    unsafe fn store_vec3_padded(p: *mut f32, v: float32x4_t) {
        vst1_f32(p, vget_low_f32(v));
        vst1q_lane_f32::<2>(p.add(2), v);
    }

    #[target_feature(enable = "neon")]
    unsafe fn blur_line_neon(
        colors: *mut f32,
        mask: *const u8,
        start_idx: usize,
        stride: isize,
        steps: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let min_light = vdupq_n_f32(LIGHT_BLUR_THRESHOLD);
        let air_vec = vdupq_n_f32(air);
        let solid_vec = vdupq_n_f32(solid);
        let water_arr = [water[0], water[1], water[2], 0.0];
        let honey_arr = [honey[0], honey[1], honey[2], 0.0];
        let water_vec = vld1q_f32(water_arr.as_ptr());
        let honey_vec = vld1q_f32(honey_arr.as_ptr());

        let mut light = vdupq_n_f32(0.0);
        let mut idx = start_idx as isize;

        for _ in 0..steps {
            let u = idx as usize;
            let p = colors.add(u * 3);
            let tile = load_vec3_padded(p);

            light = vmaxnmq_f32(light, tile);
            let keep = vcgeq_f32(light, min_light);
            let out = vbslq_f32(keep, light, tile);
            store_vec3_padded(p, out);
            light = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(light), keep));

            match *mask.add(u) {
                MASK_NONE => light = vmulq_f32(light, air_vec),
                MASK_SOLID => light = vmulq_f32(light, solid_vec),
                MASK_WATER => {
                    let shimmer = vdupq_n_f32(water_shimmer(seed, u));
                    light = vmulq_f32(light, vmulq_f32(water_vec, shimmer));
                }
                MASK_HONEY => light = vmulq_f32(light, honey_vec),
                _ => {}
            }

            idx += stride;
        }
    }

    #[target_feature(enable = "neon")]
    unsafe fn blur_four_columns_neon(
        colors: *mut f32,
        mask: *const u8,
        col0: usize,
        h: usize,
        start_y: usize,
        step_y: isize,
        steps: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let min_light = vdupq_n_f32(LIGHT_BLUR_THRESHOLD);
        let air_vec = vdupq_n_f32(air);
        let solid_vec = vdupq_n_f32(solid);

        let mut light_r = vdupq_n_f32(0.0);
        let mut light_g = vdupq_n_f32(0.0);
        let mut light_b = vdupq_n_f32(0.0);

        let c0_base = col0;
        let c1_base = c0_base + h;
        let c2_base = c1_base + h;
        let c3_base = c2_base + h;
        let mut y = start_y as isize;

        for _ in 0..steps {
            let uy = y as usize;
            let i0 = c0_base + uy;
            let i1 = c1_base + uy;
            let i2 = c2_base + uy;
            let i3 = c3_base + uy;

            let p0 = colors.add(i0 * 3);
            let p1 = colors.add(i1 * 3);
            let p2 = colors.add(i2 * 3);
            let p3 = colors.add(i3 * 3);

            // Load 4 Vector3s into NEON and transpose 4x3 purely in vector registers.
            let v0 = load_vec3_padded(p0);
            let v1 = load_vec3_padded(p1);
            let v2 = load_vec3_padded(p2);
            let v3 = load_vec3_padded(p3);

            let t0 = vtrn1q_f32(v0, v1); // [r0, r1, b0, b1]
            let t1 = vtrn2q_f32(v0, v1); // [g0, g1,  0,  0]
            let t2 = vtrn1q_f32(v2, v3); // [r2, r3, b2, b3]
            let t3 = vtrn2q_f32(v2, v3); // [g2, g3,  0,  0]

            let tile_r = vreinterpretq_f32_u64(vtrn1q_u64(
                vreinterpretq_u64_f32(t0),
                vreinterpretq_u64_f32(t2),
            ));
            let tile_g = vreinterpretq_f32_u64(vtrn1q_u64(
                vreinterpretq_u64_f32(t1),
                vreinterpretq_u64_f32(t3),
            ));
            let tile_b = vreinterpretq_f32_u64(vtrn2q_u64(
                vreinterpretq_u64_f32(t0),
                vreinterpretq_u64_f32(t2),
            ));

            light_r = vmaxnmq_f32(light_r, tile_r);
            let keep_r = vcgeq_f32(light_r, min_light);
            let out_r = vbslq_f32(keep_r, light_r, tile_r);
            light_r = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(light_r), keep_r));

            light_g = vmaxnmq_f32(light_g, tile_g);
            let keep_g = vcgeq_f32(light_g, min_light);
            let out_g = vbslq_f32(keep_g, light_g, tile_g);
            light_g = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(light_g), keep_g));

            light_b = vmaxnmq_f32(light_b, tile_b);
            let keep_b = vcgeq_f32(light_b, min_light);
            let out_b = vbslq_f32(keep_b, light_b, tile_b);
            light_b = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(light_b), keep_b));

            // Transpose back and store 4 Vector3s without GPR bounces.
            let u0 = vtrn1q_f32(out_r, out_g); // [r0, g0, r2, g2]
            let u1 = vtrn2q_f32(out_r, out_g); // [r1, g1, r3, g3]
            vst1_f32(p0, vget_low_f32(u0));
            vst1q_lane_f32::<0>(p0.add(2), out_b);
            vst1_f32(p1, vget_low_f32(u1));
            vst1q_lane_f32::<1>(p1.add(2), out_b);
            vst1_f32(p2, vget_high_f32(u0));
            vst1q_lane_f32::<2>(p2.add(2), out_b);
            vst1_f32(p3, vget_high_f32(u1));
            vst1q_lane_f32::<3>(p3.add(2), out_b);

            let m0 = *mask.add(i0);
            let m1 = *mask.add(i1);
            let m2 = *mask.add(i2);
            let m3 = *mask.add(i3);
            if (m0 | m1 | m2 | m3) == MASK_NONE {
                light_r = vmulq_f32(light_r, air_vec);
                light_g = vmulq_f32(light_g, air_vec);
                light_b = vmulq_f32(light_b, air_vec);
            } else if m0 == MASK_SOLID && m1 == MASK_SOLID && m2 == MASK_SOLID && m3 == MASK_SOLID {
                light_r = vmulq_f32(light_r, solid_vec);
                light_g = vmulq_f32(light_g, solid_vec);
                light_b = vmulq_f32(light_b, solid_vec);
            } else {
                let (dr0, dg0, db0) = resolve_mask_decay(m0, i0, air, solid, water, honey, seed);
                let (dr1, dg1, db1) = resolve_mask_decay(m1, i1, air, solid, water, honey, seed);
                let (dr2, dg2, db2) = resolve_mask_decay(m2, i2, air, solid, water, honey, seed);
                let (dr3, dg3, db3) = resolve_mask_decay(m3, i3, air, solid, water, honey, seed);
                let dr = [dr0, dr1, dr2, dr3];
                let dg = [dg0, dg1, dg2, dg3];
                let db = [db0, db1, db2, db3];
                light_r = vmulq_f32(light_r, vld1q_f32(dr.as_ptr()));
                light_g = vmulq_f32(light_g, vld1q_f32(dg.as_ptr()));
                light_b = vmulq_f32(light_b, vld1q_f32(db.as_ptr()));
            }

            y += step_y;
        }
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn blur_columns(
        colors: *mut f32,
        mask: *const u8,
        h: usize,
        pad: usize,
        sx: usize,
        ex: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let steps = h - pad;
        let rev_start_y = h - 1;
        let mut x = sx;
        while x + 4 <= ex {
            let col0 = x * h;
            blur_four_columns_neon(
                colors, mask, col0, h, 0, 1, steps, air, solid, water, honey, seed,
            );
            blur_four_columns_neon(
                colors,
                mask,
                col0,
                h,
                rev_start_y,
                -1,
                steps,
                air,
                solid,
                water,
                honey,
                seed,
            );
            x += 4;
        }
        while x < ex {
            let col_base = x * h;
            blur_line_neon(
                colors, mask, col_base, 1, steps, air, solid, water, honey, seed,
            );
            blur_line_neon(
                colors,
                mask,
                col_base + rev_start_y,
                -1,
                steps,
                air,
                solid,
                water,
                honey,
                seed,
            );
            x += 1;
        }
    }

    #[target_feature(enable = "neon")]
    unsafe fn blur_four_rows_neon(
        colors: *mut f32,
        mask: *const u8,
        start_idx: usize,
        stride: isize,
        steps: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let min_light = vdupq_n_f32(LIGHT_BLUR_THRESHOLD);
        let air_vec = vdupq_n_f32(air);
        let solid_vec = vdupq_n_f32(solid);

        let mut light_r = vdupq_n_f32(0.0);
        let mut light_g = vdupq_n_f32(0.0);
        let mut light_b = vdupq_n_f32(0.0);
        let mut idx = start_idx as isize;

        // Column-major layout: 4 adjacent rows at column x occupy 48 contiguous bytes,
        // mapping directly onto hardware NEON ld3 / st3 deinterleaving instructions.
        for _ in 0..steps {
            let u = idx as usize;
            let p = colors.add(u * 3);
            let tile = vld3q_f32(p);

            light_r = vmaxnmq_f32(light_r, tile.0);
            let keep_r = vcgeq_f32(light_r, min_light);
            let out_r = vbslq_f32(keep_r, light_r, tile.0);
            light_r = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(light_r), keep_r));

            light_g = vmaxnmq_f32(light_g, tile.1);
            let keep_g = vcgeq_f32(light_g, min_light);
            let out_g = vbslq_f32(keep_g, light_g, tile.1);
            light_g = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(light_g), keep_g));

            light_b = vmaxnmq_f32(light_b, tile.2);
            let keep_b = vcgeq_f32(light_b, min_light);
            let out_b = vbslq_f32(keep_b, light_b, tile.2);
            light_b = vreinterpretq_f32_u32(vandq_u32(vreinterpretq_u32_f32(light_b), keep_b));

            vst3q_f32(p, float32x4x3_t(out_r, out_g, out_b));

            let mp = mask.add(u);
            let mask4 = core::ptr::read_unaligned(mp as *const u32);
            if mask4 == 0u32 {
                light_r = vmulq_f32(light_r, air_vec);
                light_g = vmulq_f32(light_g, air_vec);
                light_b = vmulq_f32(light_b, air_vec);
            } else if mask4 == 0x0101_0101u32 {
                light_r = vmulq_f32(light_r, solid_vec);
                light_g = vmulq_f32(light_g, solid_vec);
                light_b = vmulq_f32(light_b, solid_vec);
            } else {
                let (dr0, dg0, db0) = resolve_mask_decay(*mp, u, air, solid, water, honey, seed);
                let (dr1, dg1, db1) =
                    resolve_mask_decay(*mp.add(1), u + 1, air, solid, water, honey, seed);
                let (dr2, dg2, db2) =
                    resolve_mask_decay(*mp.add(2), u + 2, air, solid, water, honey, seed);
                let (dr3, dg3, db3) =
                    resolve_mask_decay(*mp.add(3), u + 3, air, solid, water, honey, seed);
                let dr = [dr0, dr1, dr2, dr3];
                let dg = [dg0, dg1, dg2, dg3];
                let db = [db0, db1, db2, db3];
                light_r = vmulq_f32(light_r, vld1q_f32(dr.as_ptr()));
                light_g = vmulq_f32(light_g, vld1q_f32(dg.as_ptr()));
                light_b = vmulq_f32(light_b, vld1q_f32(db.as_ptr()));
            }

            idx += stride;
        }
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn blur_rows(
        colors: *mut f32,
        mask: *const u8,
        w: usize,
        h: usize,
        pad: usize,
        sy: usize,
        ey: usize,
        air: f32,
        solid: f32,
        water: [f32; 3],
        honey: [f32; 3],
        seed: u64,
    ) {
        let steps = w - pad;
        let rev_start_col = (w - 1) * h;
        let stride = h as isize;
        let mut y = sy;
        while y + 4 <= ey {
            blur_four_rows_neon(
                colors, mask, y, stride, steps, air, solid, water, honey, seed,
            );
            blur_four_rows_neon(
                colors,
                mask,
                rev_start_col + y,
                -stride,
                steps,
                air,
                solid,
                water,
                honey,
                seed,
            );
            y += 4;
        }
        while y < ey {
            blur_line_neon(
                colors, mask, y, stride, steps, air, solid, water, honey, seed,
            );
            blur_line_neon(
                colors,
                mask,
                rev_start_col + y,
                -stride,
                steps,
                air,
                solid,
                water,
                honey,
                seed,
            );
            y += 1;
        }
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn minimap_scan_slice(
        colors: *const f32,
        map_tiles: *const u32,
        active_area_x: usize,
        active_area_y: usize,
        light_map_height: usize,
        world_height: usize,
        start_x: usize,
        end_x: usize,
        area_top: usize,
        area_bottom: usize,
        out_items: *mut u64,
        out_capacity: usize,
    ) -> i32 {
        let v0 = vdupq_n_f32(0.0);
        let v255 = vdupq_n_f32(255.0);
        let vff = vdupq_n_u32(0xFF);
        let mut out_count = 0usize;

        for i in start_x..end_x {
            let color_col = (i - active_area_x) * light_map_height;
            let map_col = i * world_height;
            let i_bits = i as u64;
            let mut j = area_top;

            while j + 4 <= area_bottom {
                let c_idx = color_col + (j - active_area_y);
                let rgb = vld3q_f32(colors.add(c_idx * 3));
                let max_rgb = vmaxnmq_f32(vmaxnmq_f32(rgb.0, rgb.1), rgb.2);
                let scaled = vmulq_f32(max_rgb, v255);
                let clamped = vminnmq_f32(vmaxnmq_f32(scaled, v0), v255);
                let light_u32 = vcvtq_u32_f32(clamped);

                let tiles4 = vld1q_u32(map_tiles.add(map_col + j));
                let existing_u32 = vandq_u32(vshrq_n_u32::<16>(tiles4), vff);
                let merged_u32 = vmaxq_u32(light_u32, existing_u32);

                if vmaxvq_u32(merged_u32) != 0 {
                    let mut merged_arr = [0u32; 4];
                    let mut existing_arr = [0u32; 4];
                    vst1q_u32(merged_arr.as_mut_ptr(), merged_u32);
                    vst1q_u32(existing_arr.as_mut_ptr(), existing_u32);
                    for k in 0..4 {
                        let m = merged_arr[k];
                        if m != 0 {
                            if out_count >= out_capacity {
                                return -1;
                            }
                            let packed = i_bits
                                | (((j + k) as u64) << 16)
                                | ((m as u64) << 32)
                                | ((existing_arr[k] as u64) << 40);
                            *out_items.add(out_count) = packed;
                            out_count += 1;
                        }
                    }
                }
                j += 4;
            }

            while j < area_bottom {
                let c_idx = color_col + (j - active_area_y);
                let p = colors.add(c_idx * 3);
                let r = *p;
                let g = *p.add(1);
                let b = *p.add(2);
                let mut max_c = if r >= g { r } else { g };
                if b > max_c {
                    max_c = b;
                }
                let scaled = (max_c * 255.0).clamp(0.0, 255.0);
                let light = if scaled.is_nan() { 0u8 } else { scaled as u8 };

                let existing_light = ((*map_tiles.add(map_col + j) >> 16) & 0xFF) as u8;
                if light != 0 || existing_light != 0 {
                    if out_count >= out_capacity {
                        return -1;
                    }
                    let merged = if existing_light >= light {
                        existing_light
                    } else {
                        light
                    };
                    let packed = i_bits
                        | ((j as u64) << 16)
                        | ((merged as u64) << 32)
                        | ((existing_light as u64) << 40);
                    *out_items.add(out_count) = packed;
                    out_count += 1;
                }
                j += 1;
            }
        }

        out_count as i32
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn copy_translate_vertices_xy(
        src: *const u8,
        dst: *mut u8,
        count: usize,
        dx: f32,
        dy: f32,
    ) {
        let dxy_arr = [dx, dy];
        let delta = vld1_f32(dxy_arr.as_ptr());

        let mut i = 0usize;
        while i + 4 <= count {
            let s0 = src.add(i * VERTEX_STRIDE_BYTES);
            let d0 = dst.add(i * VERTEX_STRIDE_BYTES);
            let s1 = s0.add(VERTEX_STRIDE_BYTES);
            let d1 = d0.add(VERTEX_STRIDE_BYTES);
            let s2 = s1.add(VERTEX_STRIDE_BYTES);
            let d2 = d1.add(VERTEX_STRIDE_BYTES);
            let s3 = s2.add(VERTEX_STRIDE_BYTES);
            let d3 = d2.add(VERTEX_STRIDE_BYTES);

            let xy0 = vadd_f32(vld1_f32(s0 as *const f32), delta);
            let t0 = vld1q_u8(s0.add(8));
            let xy1 = vadd_f32(vld1_f32(s1 as *const f32), delta);
            let t1 = vld1q_u8(s1.add(8));
            let xy2 = vadd_f32(vld1_f32(s2 as *const f32), delta);
            let t2 = vld1q_u8(s2.add(8));
            let xy3 = vadd_f32(vld1_f32(s3 as *const f32), delta);
            let t3 = vld1q_u8(s3.add(8));

            vst1_f32(d0 as *mut f32, xy0);
            vst1q_u8(d0.add(8), t0);
            vst1_f32(d1 as *mut f32, xy1);
            vst1q_u8(d1.add(8), t1);
            vst1_f32(d2 as *mut f32, xy2);
            vst1q_u8(d2.add(8), t2);
            vst1_f32(d3 as *mut f32, xy3);
            vst1q_u8(d3.add(8), t3);

            i += 4;
        }
        while i < count {
            let s = src.add(i * VERTEX_STRIDE_BYTES);
            let d = dst.add(i * VERTEX_STRIDE_BYTES);
            let xy = vadd_f32(vld1_f32(s as *const f32), delta);
            let tail = vld1q_u8(s.add(8));
            vst1_f32(d as *mut f32, xy);
            vst1q_u8(d.add(8), tail);
            i += 1;
        }
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn copy_vertices_max_dist_sq(
        src: *const u8,
        dst: *mut u8,
        count: usize,
        center_x: f32,
        center_y: f32,
    ) -> f32 {
        let center_arr = [center_x, center_y, center_x, center_y];
        let center_vec = vld1q_f32(center_arr.as_ptr());
        let mut max_vec = vdupq_n_f32(0.0);

        let mut i = 0usize;
        while i + 4 <= count {
            let s0 = src.add(i * VERTEX_STRIDE_BYTES);
            let d0 = dst.add(i * VERTEX_STRIDE_BYTES);
            let s1 = s0.add(VERTEX_STRIDE_BYTES);
            let d1 = d0.add(VERTEX_STRIDE_BYTES);
            let s2 = s1.add(VERTEX_STRIDE_BYTES);
            let d2 = d1.add(VERTEX_STRIDE_BYTES);
            let s3 = s2.add(VERTEX_STRIDE_BYTES);
            let d3 = d2.add(VERTEX_STRIDE_BYTES);

            let xy0 = vld1_f32(s0 as *const f32);
            let t0 = vld1q_u8(s0.add(8));
            let xy1 = vld1_f32(s1 as *const f32);
            let t1 = vld1q_u8(s1.add(8));
            let xy2 = vld1_f32(s2 as *const f32);
            let t2 = vld1q_u8(s2.add(8));
            let xy3 = vld1_f32(s3 as *const f32);
            let t3 = vld1q_u8(s3.add(8));

            vst1_f32(d0 as *mut f32, xy0);
            vst1q_u8(d0.add(8), t0);
            vst1_f32(d1 as *mut f32, xy1);
            vst1q_u8(d1.add(8), t1);
            vst1_f32(d2 as *mut f32, xy2);
            vst1q_u8(d2.add(8), t2);
            vst1_f32(d3 as *mut f32, xy3);
            vst1q_u8(d3.add(8), t3);

            let diff01 = vsubq_f32(vcombine_f32(xy0, xy1), center_vec);
            let diff23 = vsubq_f32(vcombine_f32(xy2, xy3), center_vec);
            let sq01 = vmulq_f32(diff01, diff01);
            let sq23 = vmulq_f32(diff23, diff23);
            let dist_sq = vpaddq_f32(sq01, sq23);
            max_vec = vmaxnmq_f32(max_vec, dist_sq);

            i += 4;
        }

        let mut max_sq = vmaxnmvq_f32(max_vec);
        while i < count {
            let s = src.add(i * VERTEX_STRIDE_BYTES);
            let d = dst.add(i * VERTEX_STRIDE_BYTES);
            let xy = vld1_f32(s as *const f32);
            let tail = vld1q_u8(s.add(8));
            vst1_f32(d as *mut f32, xy);
            vst1q_u8(d.add(8), tail);
            let vx = core::ptr::read_unaligned(s as *const f32);
            let vy = core::ptr::read_unaligned(s.add(4) as *const f32);
            let rx = vx - center_x;
            let ry = vy - center_y;
            let dist_sq = rx * rx + ry * ry;
            if dist_sq > max_sq {
                max_sq = dist_sq;
            }
            i += 1;
        }
        max_sq
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn translate_vertex_ranges_xy(
        vertices: *mut u8,
        vcount: usize,
        ranges: *const VertexTranslateRange,
        rcount: usize,
    ) {
        for r_idx in 0..rcount {
            let r = *ranges.add(r_idx);
            let start = r.start.clamp(0, vcount as i32) as usize;
            let end = r.end.clamp(start as i32, vcount as i32) as usize;
            if start >= end {
                continue;
            }
            let dxy_arr = [r.dx, r.dy];
            let delta = vld1_f32(dxy_arr.as_ptr());

            let mut v = start;
            while v + 4 <= end {
                let p0 = vertices.add(v * VERTEX_STRIDE_BYTES) as *mut f32;
                let p1 = (p0 as *mut u8).add(VERTEX_STRIDE_BYTES) as *mut f32;
                let p2 = (p1 as *mut u8).add(VERTEX_STRIDE_BYTES) as *mut f32;
                let p3 = (p2 as *mut u8).add(VERTEX_STRIDE_BYTES) as *mut f32;

                vst1_f32(p0, vadd_f32(vld1_f32(p0), delta));
                vst1_f32(p1, vadd_f32(vld1_f32(p1), delta));
                vst1_f32(p2, vadd_f32(vld1_f32(p2), delta));
                vst1_f32(p3, vadd_f32(vld1_f32(p3), delta));
                v += 4;
            }
            while v < end {
                let p = vertices.add(v * VERTEX_STRIDE_BYTES) as *mut f32;
                vst1_f32(p, vadd_f32(vld1_f32(p), delta));
                v += 1;
            }
        }
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn scan_viewport_tiles(
        tile_states: *const u64,
        wall_types: *const u16,
        liquids: *const u8,
        world_height: usize,
        first_x: usize,
        last_x: usize,
        first_y: usize,
        last_y: usize,
        stop_when_any_liquid: bool,
    ) -> u32 {
        let v_one_u32 = vdupq_n_u32(1);
        let v_zero_u8 = vdupq_n_u8(0);
        let v_mask3f = vdupq_n_u8(0x3F);
        let v_shimmer = vdupq_n_u8(3);
        let both_liq = VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
        let all_flags = VIEWPORT_FLAG_HAS_TILES | VIEWPORT_FLAG_HAS_WALLS | both_liq;
        let mut flags = 0u32;

        for x in first_x..=last_x {
            let col = x * world_height;
            let len = last_y - first_y + 1;

            // 1. Tiles check (4 tiles = 32 bytes/iter via ld2q_u32 -> high lane is bitpack)
            if (flags & VIEWPORT_FLAG_HAS_TILES) == 0 {
                let mut acc = vdupq_n_u32(0);
                let mut k = 0usize;
                let base_u32 = tile_states.add(col + first_y) as *const u32;
                while k + 4 <= len {
                    let pair = vld2q_u32(base_u32.add(k * 2));
                    acc = vorrq_u32(acc, pair.1);
                    k += 4;
                }
                let mut has_tile = vmaxvq_u32(vandq_u32(acc, v_one_u32)) != 0;
                if !has_tile {
                    while k < len {
                        let bitpack = (*tile_states.add(col + first_y + k) >> 32) as u32;
                        if (bitpack & 1) != 0 {
                            has_tile = true;
                            break;
                        }
                        k += 1;
                    }
                }
                if has_tile {
                    flags |= VIEWPORT_FLAG_HAS_TILES;
                }
            }

            // 2. Walls check (8 walls = 16 bytes/iter via ld1q_u16)
            if (flags & VIEWPORT_FLAG_HAS_WALLS) == 0 {
                let mut acc = vdupq_n_u16(0);
                let mut k = 0usize;
                let base_w = wall_types.add(col + first_y);
                while k + 8 <= len {
                    acc = vorrq_u16(acc, vld1q_u16(base_w.add(k)));
                    k += 8;
                }
                let mut has_wall = vmaxvq_u16(acc) != 0;
                if !has_wall {
                    while k < len {
                        if *base_w.add(k) != 0 {
                            has_wall = true;
                            break;
                        }
                        k += 1;
                    }
                }
                if has_wall {
                    flags |= VIEWPORT_FLAG_HAS_WALLS;
                }
            }

            // 3. Liquids check (16 tiles = 32 bytes/iter via ld2q_u8)
            let need_liq = if stop_when_any_liquid {
                (flags & both_liq) == 0
            } else {
                (flags & both_liq) != both_liq
            };
            if need_liq {
                let mut acc_normal = v_zero_u8;
                let mut acc_shimmer = v_zero_u8;
                let mut k = 0usize;
                let base_l = liquids.add((col + first_y) * 2);
                while k + 16 <= len {
                    let pair = vld2q_u8(base_l.add(k * 2));
                    let non_empty = vcgtq_u8(pair.0, v_zero_u8);
                    let ltype = vandq_u8(pair.1, v_mask3f);
                    let is_shim = vandq_u8(non_empty, vceqq_u8(ltype, v_shimmer));
                    let is_norm = vbicq_u8(non_empty, is_shim);
                    acc_shimmer = vorrq_u8(acc_shimmer, is_shim);
                    acc_normal = vorrq_u8(acc_normal, is_norm);
                    k += 16;
                }
                if vmaxvq_u8(acc_normal) != 0 {
                    flags |= VIEWPORT_FLAG_HAS_NORMAL_LIQUID;
                }
                if vmaxvq_u8(acc_shimmer) != 0 {
                    flags |= VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
                }
                while k < len {
                    let lp = base_l.add(k * 2);
                    if *lp != 0 {
                        if (*lp.add(1) & 0x3F) == 3 {
                            flags |= VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
                        } else {
                            flags |= VIEWPORT_FLAG_HAS_NORMAL_LIQUID;
                        }
                    }
                    k += 1;
                }
            }

            let done = if stop_when_any_liquid {
                (flags & VIEWPORT_FLAG_HAS_TILES) != 0
                    && (flags & VIEWPORT_FLAG_HAS_WALLS) != 0
                    && (flags & both_liq) != 0
            } else {
                flags == all_flags
            };
            if done {
                return flags;
            }
        }
        flags
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn scan_viewport_liquids(
        liquids: *const u8,
        world_height: usize,
        x0: usize,
        x1: usize,
        y0: usize,
        y1: usize,
    ) -> u32 {
        let v_zero = vdupq_n_u8(0);
        let v_mask3f = vdupq_n_u8(0x3F);
        let v_shimmer = vdupq_n_u8(3);
        let both = VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
        let len = y1 - y0;
        let mut flags = 0u32;

        for x in x0..x1 {
            let base_l = liquids.add((x * world_height + y0) * 2);
            let mut acc_normal = v_zero;
            let mut acc_shimmer = v_zero;
            let mut k = 0usize;

            while k + 16 <= len {
                let pair = vld2q_u8(base_l.add(k * 2));
                let non_empty = vcgtq_u8(pair.0, v_zero);
                let ltype = vandq_u8(pair.1, v_mask3f);
                let is_shim = vandq_u8(non_empty, vceqq_u8(ltype, v_shimmer));
                let is_norm = vbicq_u8(non_empty, is_shim);
                acc_shimmer = vorrq_u8(acc_shimmer, is_shim);
                acc_normal = vorrq_u8(acc_normal, is_norm);
                k += 16;
            }

            if vmaxvq_u8(acc_normal) != 0 {
                flags |= VIEWPORT_FLAG_HAS_NORMAL_LIQUID;
            }
            if vmaxvq_u8(acc_shimmer) != 0 {
                flags |= VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
            }
            while k < len && flags != both {
                let lp = base_l.add(k * 2);
                if *lp != 0 {
                    if (*lp.add(1) & 0x3F) == 3 {
                        flags |= VIEWPORT_FLAG_HAS_SHIMMER_LIQUID;
                    } else {
                        flags |= VIEWPORT_FLAG_HAS_NORMAL_LIQUID;
                    }
                }
                k += 1;
            }
            if flags == both {
                return flags;
            }
        }
        flags
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn apply_per_frame_lights(
        lights: *const PerFrameLight,
        light_count: usize,
        colors: *mut f32,
        area_x: i32,
        area_y: i32,
        area_w: u32,
        area_h: u32,
        map_height: usize,
    ) {
        for i in 0..light_count {
            let lp = lights.add(i);
            let lx = (*lp).x;
            let ly = (*lp).y;
            let dx = lx.wrapping_sub(area_x) as u32;
            let dy = ly.wrapping_sub(area_y) as u32;
            if dx < area_w && dy < area_h {
                let dst = colors.add((dx as usize * map_height + dy as usize) * 3);
                let cur = load_vec3_padded(dst);
                let add = load_vec3_padded(&(*lp).r as *const f32);
                let blended = vmaxnmq_f32(cur, add);
                store_vec3_padded(dst, blended);
            }
        }
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn tile_light_scan_slice(
        p: &TileLightScanParams,
        out_fallback: *mut u32,
        out_capacity: usize,
    ) -> i32 {
        let draw_invis_walls = (p.flags & TILE_LIGHT_FLAG_DRAW_INVIS_WALLS) != 0;
        let has_global_wall_light = (p.flags & TILE_LIGHT_FLAG_HAS_GLOBAL_WALL_LIGHT) != 0;
        let wall_light_zero = (p.flags & TILE_LIGHT_FLAG_WALL_LIGHT_ZERO) != 0;
        let world_h = p.tile_stride_y as usize;
        let map_h = p.map_height as usize;
        let max_x_in_world = p.world_width - 1;
        let max_y_in_world = p.world_height - 1;
        let mut out_count = 0usize;

        let v_one_u32 = vdupq_n_u32(1);
        let sun_vec = float32x4x3_t(
            vdupq_n_f32(p.sun_r),
            vdupq_n_f32(p.sun_g),
            vdupq_n_f32(p.sun_b),
        );
        let zero_vec = float32x4x3_t(vdupq_n_f32(0.0), vdupq_n_f32(0.0), vdupq_n_f32(0.0));
        let sky_end = (p.world_surface + 1).min(p.area_bottom).min(max_y_in_world);
        let ug_end = (p.underworld_layer + 1)
            .min(p.area_bottom)
            .min(max_y_in_world);

        for x in p.start_x..p.end_x {
            let dst_col = (x - p.area_x) as usize * map_h;
            if x < 1 || x >= max_x_in_world {
                let mut y = p.area_top;
                while y + 4 <= p.area_bottom {
                    let dst = dst_col + (y - p.area_y) as usize;
                    core::ptr::write_unaligned(p.out_mask.add(dst) as *mut u32, 0u32);
                    vst3q_f32(p.out_colors.add(dst * 3), zero_vec);
                    y += 4;
                }
                while y < p.area_bottom {
                    let dst = dst_col + (y - p.area_y) as usize;
                    *p.out_mask.add(dst) = MASK_NONE;
                    let c = p.out_colors.add(dst * 3);
                    *c = 0.0;
                    *c.add(1) = 0.0;
                    *c.add(2) = 0.0;
                    y += 1;
                }
                continue;
            }

            let tile_col = (x as usize) * world_h;
            let x_bits = x as u32;
            let mut y = p.area_top;

            // Out-of-world top margin (y < 1)
            while y < p.area_bottom && y < 1 {
                let dst = dst_col + (y - p.area_y) as usize;
                *p.out_mask.add(dst) = MASK_NONE;
                let c = p.out_colors.add(dst * 3);
                *c = 0.0;
                *c.add(1) = 0.0;
                *c.add(2) = 0.0;
                y += 1;
            }

            // Surface zone (y <= world_surface): 4-tile NEON fast-path for pure open sky air
            while y < sky_end {
                if !has_global_wall_light && wall_light_zero && y + 4 <= sky_end {
                    let t0 = tile_col + (y as usize);
                    let states = vld2q_u32(p.tile_states.add(t0) as *const u32);
                    let any_active = vmaxvq_u32(vandq_u32(states.1, v_one_u32));
                    let walls4 = core::ptr::read_unaligned(p.wall_types.add(t0) as *const u64);
                    let liq4 = core::ptr::read_unaligned(p.liquids.add(t0 * 2) as *const u64);
                    if any_active == 0 && walls4 == 0 && (liq4 & 0x00FF_00FF_00FF_00FFu64) == 0 {
                        let dst = dst_col + (y - p.area_y) as usize;
                        core::ptr::write_unaligned(p.out_mask.add(dst) as *mut u32, 0u32);
                        vst3q_f32(p.out_colors.add(dst * 3), sun_vec);
                        y += 4;
                        continue;
                    }
                }
                let dst = dst_col + (y - p.area_y) as usize;
                if !compute_tile_mask_and_classify(
                    p,
                    tile_col + (y as usize),
                    y,
                    draw_invis_walls,
                    has_global_wall_light,
                    wall_light_zero,
                    dst,
                ) {
                    if out_count >= out_capacity {
                        return -1;
                    }
                    *out_fallback.add(out_count) = x_bits | ((y as u32) << 16);
                    out_count += 1;
                }
                y += 1;
            }

            // Underground / cavern zone (world_surface < y <= underworld_layer): 4-tile NEON fast-path for dark empty air
            while y < ug_end {
                if !has_global_wall_light && y + 4 <= ug_end {
                    let t0 = tile_col + (y as usize);
                    let states = vld2q_u32(p.tile_states.add(t0) as *const u32);
                    let any_active = vmaxvq_u32(vandq_u32(states.1, v_one_u32));
                    let walls4 = core::ptr::read_unaligned(p.wall_types.add(t0) as *const u64);
                    let liq4 = core::ptr::read_unaligned(p.liquids.add(t0 * 2) as *const u64);
                    if any_active == 0 && walls4 == 0 && (liq4 & 0x00FF_00FF_00FF_00FFu64) == 0 {
                        let dst = dst_col + (y - p.area_y) as usize;
                        core::ptr::write_unaligned(p.out_mask.add(dst) as *mut u32, 0u32);
                        vst3q_f32(p.out_colors.add(dst * 3), zero_vec);
                        y += 4;
                        continue;
                    }
                }
                let dst = dst_col + (y - p.area_y) as usize;
                if !compute_tile_mask_and_classify(
                    p,
                    tile_col + (y as usize),
                    y,
                    draw_invis_walls,
                    has_global_wall_light,
                    wall_light_zero,
                    dst,
                ) {
                    if out_count >= out_capacity {
                        return -1;
                    }
                    *out_fallback.add(out_count) = x_bits | ((y as u32) << 16);
                    out_count += 1;
                }
                y += 1;
            }

            // Underworld & bottom out-of-world tail
            while y < p.area_bottom {
                let dst = dst_col + (y - p.area_y) as usize;
                if y >= max_y_in_world {
                    *p.out_mask.add(dst) = MASK_NONE;
                    let c = p.out_colors.add(dst * 3);
                    *c = 0.0;
                    *c.add(1) = 0.0;
                    *c.add(2) = 0.0;
                } else if !compute_tile_mask_and_classify(
                    p,
                    tile_col + (y as usize),
                    y,
                    draw_invis_walls,
                    has_global_wall_light,
                    wall_light_zero,
                    dst,
                ) {
                    if out_count >= out_capacity {
                        return -1;
                    }
                    *out_fallback.add(out_count) = x_bits | ((y as u32) << 16);
                    out_count += 1;
                }
                y += 1;
            }
        }
        out_count as i32
    }

    #[target_feature(enable = "neon")]
    pub unsafe fn copy_translate_vertex_ranges_xy(
        src: *const u8,
        dst: *mut u8,
        vcount: usize,
        ranges: *const VertexTranslateRange,
        rcount: usize,
    ) {
        let mut cursor = 0usize;
        for r_idx in 0..rcount {
            let r = *ranges.add(r_idx);
            let start = r.start.clamp(0, vcount as i32) as usize;
            let end = r.end.clamp(start as i32, vcount as i32) as usize;
            if start >= end {
                continue;
            }
            if start >= cursor {
                if start > cursor {
                    core::ptr::copy_nonoverlapping(
                        src.add(cursor * VERTEX_STRIDE_BYTES),
                        dst.add(cursor * VERTEX_STRIDE_BYTES),
                        (start - cursor) * VERTEX_STRIDE_BYTES,
                    );
                }
                copy_translate_vertices_xy(
                    src.add(start * VERTEX_STRIDE_BYTES),
                    dst.add(start * VERTEX_STRIDE_BYTES),
                    end - start,
                    r.dx,
                    r.dy,
                );
                cursor = end;
            } else {
                if end > cursor {
                    core::ptr::copy_nonoverlapping(
                        src.add(cursor * VERTEX_STRIDE_BYTES),
                        dst.add(cursor * VERTEX_STRIDE_BYTES),
                        (end - cursor) * VERTEX_STRIDE_BYTES,
                    );
                    cursor = end;
                }
                let dxy_arr = [r.dx, r.dy];
                let delta = vld1_f32(dxy_arr.as_ptr());
                for v in start..end {
                    let p = dst.add(v * VERTEX_STRIDE_BYTES) as *mut f32;
                    vst1_f32(p, vadd_f32(vld1_f32(p), delta));
                }
            }
        }
        if cursor < vcount {
            core::ptr::copy_nonoverlapping(
                src.add(cursor * VERTEX_STRIDE_BYTES),
                dst.add(cursor * VERTEX_STRIDE_BYTES),
                (vcount - cursor) * VERTEX_STRIDE_BYTES,
            );
        }
    }
}

// ---------------------------------------------------------------------------
// Kernel 16: Luminance PrimitiveRenderer trail resampling
// ---------------------------------------------------------------------------

/// Non-smooth trail resampling matching `AssignPointsRectangleTrail` (`Vector2.Lerp` minus
/// screen position). `src`/`dst` are 8-byte `Vector2` arrays.
/// Returns the number of output points, or `-1` on invalid arguments.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_trail_sample_linear(
    src: *const f32,
    src_count: i32,
    dst: *mut f32,
    points_to_create: i32,
    screen_x: f32,
    screen_y: f32,
) -> i32 {
    if src.is_null() || dst.is_null() || src_count <= 2 || points_to_create <= 1 {
        return -1;
    }
    let count = src_count as usize;
    let points = points_to_create as usize;
    let denom = (points_to_create - 1) as f32;
    let count_minus_1 = (src_count - 1) as f32;
    for i in 0..points {
        let t = (i as f32) / denom;
        let scaled = t * count_minus_1;
        let idx = scaled as i32 as usize;
        if idx >= count {
            return -1;
        }
        let a = src.add(idx * 2);
        let b = src.add(((idx + 1) % count) * 2);
        let amount = scaled % 0.99999f32;
        let x = *a + (*b - *a) * amount - screen_x;
        let y = *a.add(1) + (*b.add(1) - *a.add(1)) * amount - screen_y;
        *dst.add(i * 2) = x;
        *dst.add(i * 2 + 1) = y;
    }
    points_to_create
}

/// Smooth trail resampling matching `AssignPointsRectangleTrail` (`Vector2.CatmullRom`).
/// Writes `dst[0] = src[0]`, `points_to_create` samples at `dst[1..]`, and the last source
/// point at `dst[points_to_create + 1]`. Returns the output count (`points_to_create + 2`),
/// or `-1` on invalid arguments.
#[no_mangle]
pub unsafe extern "C" fn tml_perf_trail_sample_catmull(
    src: *const f32,
    src_count: i32,
    dst: *mut f32,
    points_to_create: i32,
) -> i32 {
    if src.is_null() || dst.is_null() || src_count <= 4 || points_to_create <= 1 {
        return -1;
    }
    let count = src_count as usize;
    let points = points_to_create as usize;

    #[inline(always)]
    unsafe fn catmull_scalar(v0: f32, v1: f32, v2: f32, v3: f32, amount: f32) -> f32 {
        let amount_sq = (amount * amount) as f64;
        let amount_cube = amount_sq * (amount as f64);
        let diff_term = ((v2 - v0) * amount) as f64;
        let total = 2.0 * (v1 as f64)
            + diff_term
            + (2.0 * (v0 as f64) - 5.0 * (v1 as f64) + 4.0 * (v2 as f64) - (v3 as f64)) * amount_sq
            + (3.0 * (v1 as f64) - (v0 as f64) - 3.0 * (v2 as f64) + (v3 as f64)) * amount_cube;
        (0.5 * total) as f32
    }

    let last_index_f = (src_count - 1) as f32;
    for i in 0..points {
        let t = (i as f32) / (points_to_create as f32);
        let scaled = t * last_index_f;
        let amount = scaled % 1.0f32;
        let idx = scaled as i32 as usize;
        if idx + 1 >= count {
            return -1;
        }
        let v1p = src.add(idx * 2);
        let v2p = src.add((idx + 1) * 2);
        let v0p = if idx > 0 {
            src.add((idx - 1) * 2)
        } else {
            core::ptr::null()
        };
        let v3p = if idx < count - 2 {
            src.add((idx + 2) * 2)
        } else {
            core::ptr::null()
        };

        let (x1, y1) = (*v1p, *v1p.add(1));
        let (x2, y2) = (*v2p, *v2p.add(1));
        let (x0, y0) = if v0p.is_null() {
            (x1 * 2.0f32 - x2, y1 * 2.0f32 - y2)
        } else {
            (*v0p, *v0p.add(1))
        };
        let (x3, y3) = if v3p.is_null() {
            (x2 * 2.0f32 - x1, y2 * 2.0f32 - y1)
        } else {
            (*v3p, *v3p.add(1))
        };

        let out = dst.add((i + 1) * 2);
        *out = catmull_scalar(x0, x1, x2, x3, amount);
        *out.add(1) = catmull_scalar(y0, y1, y2, y3, amount);
    }

    *dst = *src;
    *dst.add(1) = *src.add(1);
    let last_src = src.add((count - 1) * 2);
    let tail = dst.add((points + 1) * 2);
    *tail = *last_src;
    *tail.add(1) = *last_src.add(1);
    (points_to_create + 2) as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trail_samplers_preserve_endpoints() {
        let src = [0.0f32, 0.0, 10.0, 0.0, 20.0, 0.0, 30.0, 0.0, 40.0, 0.0];
        let mut linear = vec![0.0f32; 10];
        let n = unsafe {
            tml_perf_trail_sample_linear(
                src.as_ptr(),
                (src.len() / 2) as i32,
                linear.as_mut_ptr(),
                5,
                1.0,
                2.0,
            )
        };
        assert_eq!(n, 5);
        assert!((linear[0] - -1.0).abs() < 1e-5);
        assert!((linear[1] - -2.0).abs() < 1e-5);
        assert!((linear[8] - 38.9984).abs() < 0.01);

        let points_to_create = 5;
        let mut smooth = vec![0.0f32; ((points_to_create + 2) * 2) as usize];
        let m = unsafe {
            tml_perf_trail_sample_catmull(
                src.as_ptr(),
                (src.len() / 2) as i32,
                smooth.as_mut_ptr(),
                points_to_create,
            )
        };
        assert_eq!(m, points_to_create + 2);
        assert_eq!(&smooth[0..2], &src[0..2]);
        assert_eq!(&smooth[12..14], &src[8..10]);
    }

    #[test]
    fn water_shimmer_matches_tmodloader_fast_random_vectors() {
        // Verified directly against Terraria.Utilities.FastRandom in tModLoader.dll.
        let seed: u64 = 0x1234_5678_9ABC;
        let expected_percent: [u32; 16] = [
            98, 98, 98, 98, 99, 98, 98, 99, 99, 98, 99, 98, 99, 99, 99, 98,
        ];
        for (idx, &pct) in expected_percent.iter().enumerate() {
            let expected = (pct as f32) / 100.0f32;
            let got = water_shimmer(seed, idx);
            assert_eq!(got.to_bits(), expected.to_bits(), "mismatch at index {idx}");
        }
    }

    #[test]
    fn lightmap_blur_columns_and_rows_propagate_and_cutoff() {
        let w = 9usize;
        let h = 9usize;
        let pad = 1usize;
        let mut colors = vec![0.0f32; w * h * 3];
        let mut mask = vec![MASK_NONE; w * h];

        // Put a bright light source at (4, 4) and solid/water/honey cells nearby.
        let center = (4 * h + 4) * 3;
        colors[center] = 1.0;
        colors[center + 1] = 0.8;
        colors[center + 2] = 0.6;
        mask[4 * h + 5] = MASK_SOLID;
        mask[5 * h + 4] = MASK_WATER;
        mask[3 * h + 4] = MASK_HONEY;

        unsafe {
            tml_perf_lightmap_blur_columns(
                colors.as_mut_ptr(),
                mask.as_ptr(),
                w as i32,
                h as i32,
                pad as i32,
                0,
                w as i32,
                0.91,
                0.56,
                0.88,
                0.96,
                1.015,
                0.75,
                0.7,
                0.6,
                0x1234_5678_9ABC,
            );
            tml_perf_lightmap_blur_rows(
                colors.as_mut_ptr(),
                mask.as_ptr(),
                w as i32,
                h as i32,
                pad as i32,
                0,
                h as i32,
                0.91,
                0.56,
                0.88,
                0.96,
                1.015,
                0.75,
                0.7,
                0.6,
                0x1234_5678_9ABC,
            );
        }

        // Center must retain its peak intensity.
        assert_eq!(colors[center], 1.0);
        // Immediate air neighbor (4, 3) gets 1.0 * 0.91 = 0.91.
        assert!((colors[(4 * h + 3) * 3] - 0.91).abs() < 1e-5);
        // Solid tile (4, 5) receives 0.91 (entering), then decays by 0.56 to (4, 6) = 0.91 * 0.56.
        assert!((colors[(4 * h + 5) * 3] - 0.91).abs() < 1e-5);
        assert!((colors[(4 * h + 6) * 3] - (0.91 * 0.56)).abs() < 1e-5);
        // Honey tile (3, 4) receives 0.91 horizontally, decays by 0.75 to (2, 4).
        assert!((colors[(3 * h + 4) * 3] - 0.91).abs() < 1e-5);
        assert!((colors[(2 * h + 4) * 3] - (0.91 * 0.75)).abs() < 1e-5);
        // Far padding tile (0, 0) stays untouched when below cutoff or unreached.
        assert!(colors[0] >= 0.0);
    }

    #[test]
    fn minimap_scan_skips_dark_tiles_and_packs_candidates() {
        let active_x = 10;
        let active_y = 20;
        let lm_h = 8;
        let world_h = 40;
        let colors = {
            let mut c = vec![0.0f32; 6 * lm_h * 3];
            // Tile (11, 22): RGB = (0.5, 0.2, 0.1) -> light = (int)(0.5 * 255) = 127
            let idx1 = ((11 - active_x) * lm_h + (22 - active_y)) * 3;
            c[idx1] = 0.5;
            c[idx1 + 1] = 0.2;
            c[idx1 + 2] = 0.1;
            // Tile (12, 25): RGB = (1.5, 0.0, 0.0) -> light = 255
            let idx2 = ((12 - active_x) * lm_h + (25 - active_y)) * 3;
            c[idx2] = 1.5;
            c
        };
        let mut map_tiles = vec![0u32; 20 * world_h];
        // Tile (11, 22) has existing_light = 200 -> merged = 200
        map_tiles[11 * world_h + 22] = (200u32 << 16) | 42;
        // Tile (13, 21) has light = 0 but existing_light = 50 -> NOT skipped, merged = 50
        map_tiles[13 * world_h + 21] = (50u32 << 16) | 7;

        let mut out = vec![0u64; 32];
        let count = unsafe {
            tml_perf_minimap_scan_slice(
                colors.as_ptr(),
                map_tiles.as_ptr(),
                active_x as i32,
                active_y as i32,
                lm_h as i32,
                world_h as i32,
                11,
                15,
                21,
                27,
                out.as_mut_ptr(),
                out.len() as i32,
            )
        };
        assert_eq!(count, 3);
        let decode = |v: u64| {
            (
                (v & 0xFFFF) as i32,
                ((v >> 16) & 0xFFFF) as i32,
                ((v >> 32) & 0xFF) as u8,
                ((v >> 40) & 0xFF) as u8,
            )
        };
        assert_eq!(decode(out[0]), (11, 22, 200, 200));
        assert_eq!(decode(out[1]), (12, 25, 255, 0));
        assert_eq!(decode(out[2]), (13, 21, 50, 50));
    }

    #[test]
    fn vertex_kernels_preserve_color_nan_bits_and_compute_radius() {
        let mut src = vec![0u8; 5 * VERTEX_STRIDE_BYTES];
        let mut dst = vec![0u8; 5 * VERTEX_STRIDE_BYTES];
        for i in 0..5 {
            let p = &mut src[i * VERTEX_STRIDE_BYTES..(i + 1) * VERTEX_STRIDE_BYTES];
            p[0..4].copy_from_slice(&((i as f32) * 3.0).to_le_bytes()); // X
            p[4..8].copy_from_slice(&((i as f32) * 4.0).to_le_bytes()); // Y
            p[8..12].copy_from_slice(&(-0.0f32).to_le_bytes()); // Z (-0.0 must survive)
            p[12..16].copy_from_slice(&0xFFFF_FFFFu32.to_le_bytes()); // Color (all-1s NaN pattern!)
            p[16..20].copy_from_slice(&0.25f32.to_le_bytes()); // U
            p[20..24].copy_from_slice(&0.75f32.to_le_bytes()); // V
        }

        let max_sq = unsafe {
            tml_perf_copy_vertices_max_dist_sq(src.as_ptr(), dst.as_mut_ptr(), 5, 0.0, 0.0)
        };
        // Vertex 4 is at (12, 16) -> 144 + 256 = 400
        assert!((max_sq - 400.0).abs() < 1e-5);
        assert_eq!(src, dst);

        unsafe {
            tml_perf_copy_translate_vertices_xy(src.as_ptr(), dst.as_mut_ptr(), 5, 1.5, -2.5);
        }
        for i in 0..5 {
            let p = &dst[i * VERTEX_STRIDE_BYTES..(i + 1) * VERTEX_STRIDE_BYTES];
            let x = f32::from_le_bytes(p[0..4].try_into().unwrap());
            let y = f32::from_le_bytes(p[4..8].try_into().unwrap());
            let z_bits = u32::from_le_bytes(p[8..12].try_into().unwrap());
            let color_bits = u32::from_le_bytes(p[12..16].try_into().unwrap());
            assert_eq!(x, (i as f32) * 3.0 + 1.5);
            assert_eq!(y, (i as f32) * 4.0 - 2.5);
            assert_eq!(z_bits, (-0.0f32).to_bits());
            assert_eq!(color_bits, 0xFFFF_FFFFu32);
        }

        let ranges = [
            VertexTranslateRange {
                start: 1,
                end: 4,
                dx: 10.0,
                dy: -10.0,
            },
            VertexTranslateRange {
                start: 4,
                end: 5,
                dx: -1.5,
                dy: 2.5,
            },
        ];
        unsafe {
            tml_perf_translate_vertex_ranges_xy(dst.as_mut_ptr(), 5, ranges.as_ptr(), 2);
        }
        let v4_x = f32::from_le_bytes(dst[4 * 24..4 * 24 + 4].try_into().unwrap());
        let v4_y = f32::from_le_bytes(dst[4 * 24 + 4..4 * 24 + 8].try_into().unwrap());
        assert_eq!(v4_x, 12.0);
        assert_eq!(v4_y, 16.0);
        let v2_x = f32::from_le_bytes(dst[2 * 24..2 * 24 + 4].try_into().unwrap());
        assert_eq!(v2_x, 6.0 + 1.5 + 10.0);
    }

    #[test]
    fn viewport_tile_and_liquid_scanners_detect_flags_and_shimmer() {
        let w = 24usize;
        let h = 24usize;
        let mut states = vec![0u64; w * h];
        let mut walls = vec![0u16; w * h];
        let mut liquids = vec![0u8; w * h * 2];

        // Empty viewport -> 0
        let empty_t = unsafe {
            tml_perf_scan_viewport_tiles(
                states.as_ptr(),
                walls.as_ptr(),
                liquids.as_ptr(),
                h as i32,
                2,
                20,
                2,
                21,
                0,
            )
        };
        assert_eq!(empty_t, 0);
        let empty_l =
            unsafe { tml_perf_scan_viewport_liquids(liquids.as_ptr(), h as i32, 2, 21, 2, 22) };
        assert_eq!(empty_l, 0);

        // Place a tile at (5, 19), wall at (10, 4), water at (14, 18), shimmer at (19, 3)
        states[5 * h + 19] = 1u64 << 32; // bit 0 of upper u32 = HasTile
        walls[10 * h + 4] = 42;
        liquids[(14 * h + 18) * 2] = 200; // water amount
        liquids[(14 * h + 18) * 2 + 1] = 0; // Water type
        liquids[(19 * h + 3) * 2] = 64; // shimmer amount
        liquids[(19 * h + 3) * 2 + 1] = 0x80 | 3; // Shimmer type (bits 0..5 = 3) with extra flag bit

        let full = unsafe {
            tml_perf_scan_viewport_tiles(
                states.as_ptr(),
                walls.as_ptr(),
                liquids.as_ptr(),
                h as i32,
                2,
                20,
                2,
                21,
                0,
            )
        };
        assert_eq!(
            full,
            VIEWPORT_FLAG_HAS_TILES
                | VIEWPORT_FLAG_HAS_WALLS
                | VIEWPORT_FLAG_HAS_NORMAL_LIQUID
                | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID
        );

        let liq_only_shimmer =
            unsafe { tml_perf_scan_viewport_liquids(liquids.as_ptr(), h as i32, 16, 21, 2, 22) };
        assert_eq!(liq_only_shimmer, VIEWPORT_FLAG_HAS_SHIMMER_LIQUID);

        let liq_both =
            unsafe { tml_perf_scan_viewport_liquids(liquids.as_ptr(), h as i32, 14, 21, 2, 22) };
        assert_eq!(
            liq_both,
            VIEWPORT_FLAG_HAS_NORMAL_LIQUID | VIEWPORT_FLAG_HAS_SHIMMER_LIQUID
        );
    }

    #[test]
    fn apply_per_frame_lights_blends_in_bounds_and_ignores_outside() {
        let area_x = 10;
        let area_y = 20;
        let area_w = 6;
        let area_h = 8;
        let map_h = 10;
        let mut colors = vec![0.1f32; area_w * map_h * 3];
        let lights = [
            PerFrameLight {
                x: 12,
                y: 23,
                r: 0.8,
                g: 0.05,
                b: 0.6,
            },
            PerFrameLight {
                x: 12,
                y: 23,
                r: 0.4,
                g: 0.9,
                b: 0.2,
            },
            PerFrameLight {
                x: 9,
                y: 23,
                r: 1.0,
                g: 1.0,
                b: 1.0,
            }, // out of bounds X
            PerFrameLight {
                x: 12,
                y: 28,
                r: 1.0,
                g: 1.0,
                b: 1.0,
            }, // out of bounds Y
        ];

        unsafe {
            tml_perf_apply_per_frame_lights(
                lights.as_ptr(),
                lights.len() as i32,
                colors.as_mut_ptr(),
                area_x,
                area_y,
                area_w as i32,
                area_h as i32,
                map_h as i32,
            );
        }

        let idx = (((12 - area_x) as usize) * map_h + ((23 - area_y) as usize)) * 3;
        assert!((colors[idx] - 0.8).abs() < 1e-6);
        assert!((colors[idx + 1] - 0.9).abs() < 1e-6);
        assert!((colors[idx + 2] - 0.6).abs() < 1e-6);
        // Untouched tile stays 0.1
        assert!((colors[0] - 0.1).abs() < 1e-6);
    }

    #[test]
    fn tile_light_scan_fast_resolves_sky_dark_and_emits_emissive_fallbacks() {
        let world_w = 12usize;
        let world_h = 20usize;
        let stride_y = 21usize; // mimics Main.tile.Height = maxTilesY + 1
        let mut states = vec![0u64; (world_w + 1) * stride_y];
        let mut types = vec![0u16; (world_w + 1) * stride_y];
        let mut walls = vec![0u16; (world_w + 1) * stride_y];
        let mut liquids = vec![0u8; (world_w + 1) * stride_y * 2];
        let bright_invis = vec![0u8; (world_w + 1) * stride_y];

        let mut tile_block = vec![0u8; 256];
        let mut tile_lighted = vec![0u8; 256];
        let mut tile_no_sun = vec![0u8; 256];
        let allow_water = vec![0u8; 256];
        let mut wall_emissive = vec![0u8; 64];

        // Type 1 = stone (blocks light & sun, non-emissive)
        tile_block[1] = 1;
        tile_no_sun[1] = 1;
        // Type 4 = torch (emissive)
        tile_lighted[4] = 1;
        // Wall 33 = emissive wall
        wall_emissive[33] = 1;

        // Place surface stone at (3, 7) (world_surface = 8)
        states[3 * stride_y + 7] = 1u64 << 32;
        types[3 * stride_y + 7] = 1;
        // Place underground torch at (3, 10)
        states[3 * stride_y + 10] = 1u64 << 32;
        types[3 * stride_y + 10] = 4;
        // Place underground deep water at (3, 12) (non-glowing, mask=Water)
        liquids[(3 * stride_y + 12) * 2] = 200;
        liquids[(3 * stride_y + 12) * 2 + 1] = 0;
        // Place underground lava at (3, 13) (glowing -> fallback, mask=None)
        liquids[(3 * stride_y + 13) * 2] = 200;
        liquids[(3 * stride_y + 13) * 2 + 1] = 1;
        // Place underground emissive wall at (3, 14) (fallback)
        walls[3 * stride_y + 14] = 33;

        let area_x = 0i32;
        let area_y = 0i32;
        let map_h = 18usize;
        let mut out_colors = vec![-1.0f32; 6 * map_h * 3];
        let mut out_mask = vec![99u8; 6 * map_h];
        let mut fallback = vec![0u32; 128];

        let params = TileLightScanParams {
            tile_states: states.as_ptr(),
            tile_types: types.as_ptr(),
            wall_types: walls.as_ptr(),
            liquids: liquids.as_ptr(),
            bright_invis: bright_invis.as_ptr(),
            tile_block_light: tile_block.as_ptr(),
            tile_lighted: tile_lighted.as_ptr(),
            tile_no_sunlight: tile_no_sun.as_ptr(),
            allow_light_in_water: allow_water.as_ptr(),
            wall_emissive: wall_emissive.as_ptr(),
            out_colors: out_colors.as_mut_ptr(),
            out_mask: out_mask.as_mut_ptr(),
            tile_block_light_len: tile_block.len() as i32,
            tile_lighted_len: tile_lighted.len() as i32,
            tile_no_sunlight_len: tile_no_sun.len() as i32,
            allow_light_in_water_len: allow_water.len() as i32,
            wall_emissive_len: wall_emissive.len() as i32,
            world_width: world_w as i32,
            world_height: world_h as i32,
            tile_stride_y: stride_y as i32,
            area_x,
            area_y,
            start_x: 3,
            end_x: 4,
            area_top: 0,
            area_bottom: 16,
            map_height: map_h as i32,
            world_surface: 8,
            underworld_layer: 16,
            sun_r: 0.9,
            sun_g: 0.8,
            sun_b: 0.7,
            flags: TILE_LIGHT_FLAG_WALL_LIGHT_ZERO,
        };

        let fb_count = unsafe {
            tml_perf_tile_light_scan_slice(&params, fallback.as_mut_ptr(), fallback.len() as i32)
        };
        // Only 3 tiles in column x=3 need fallback: (3,10) torch, (3,13) lava, (3,14) emissive wall.
        assert_eq!(fb_count, 3);
        let fb_coords: Vec<(i32, i32)> = fallback[..fb_count as usize]
            .iter()
            .map(|&v| ((v & 0xFFFF) as i32, (v >> 16) as i32))
            .collect();
        assert_eq!(fb_coords, vec![(3, 10), (3, 13), (3, 14)]);

        let dst = |y: usize| 3 * map_h + y;
        // (3, 0): out-of-world -> zero color, mask None
        assert_eq!(out_mask[dst(0)], MASK_NONE);
        assert_eq!(out_colors[dst(0) * 3], 0.0);
        // (3, 2): pure open sky air -> sun color, mask None
        assert_eq!(out_mask[dst(2)], MASK_NONE);
        assert!((out_colors[dst(2) * 3] - 0.9).abs() < 1e-6);
        assert!((out_colors[dst(2) * 3 + 1] - 0.8).abs() < 1e-6);
        assert!((out_colors[dst(2) * 3 + 2] - 0.7).abs() < 1e-6);
        // (3, 7): surface solid stone -> zero color, mask Solid
        assert_eq!(out_mask[dst(7)], MASK_SOLID);
        assert_eq!(out_colors[dst(7) * 3], 0.0);
        // (3, 12): underground deep water -> zero color, mask Water
        assert_eq!(out_mask[dst(12)], MASK_WATER);
        assert_eq!(out_colors[dst(12) * 3], 0.0);
        // (3, 13): underground lava -> mask None (lava does not attenuate like water)
        assert_eq!(out_mask[dst(13)], MASK_NONE);
    }

    #[test]
    fn copy_translate_vertex_ranges_matches_two_pass_result() {
        let n = 10usize;
        let mut src = vec![0u8; n * VERTEX_STRIDE_BYTES];
        for i in 0..n {
            let p = &mut src[i * VERTEX_STRIDE_BYTES..(i + 1) * VERTEX_STRIDE_BYTES];
            p[0..4].copy_from_slice(&((i as f32) * 2.0).to_le_bytes());
            p[4..8].copy_from_slice(&((i as f32) * -3.0).to_le_bytes());
            p[8..12].copy_from_slice(&0.5f32.to_le_bytes());
            p[12..16].copy_from_slice(&0xDEAD_BEEFu32.to_le_bytes());
            p[16..20].copy_from_slice(&0.125f32.to_le_bytes());
            p[20..24].copy_from_slice(&0.875f32.to_le_bytes());
        }
        let ranges = [
            VertexTranslateRange {
                start: 2,
                end: 5,
                dx: 4.5,
                dy: -1.5,
            },
            VertexTranslateRange {
                start: 7,
                end: 9,
                dx: -2.0,
                dy: 8.0,
            },
        ];

        let mut two_pass = src.clone();
        unsafe {
            tml_perf_translate_vertex_ranges_xy(
                two_pass.as_mut_ptr(),
                n as i32,
                ranges.as_ptr(),
                ranges.len() as i32,
            );
        }

        let mut one_pass = vec![0u8; n * VERTEX_STRIDE_BYTES];
        unsafe {
            tml_perf_copy_translate_vertex_ranges_xy(
                src.as_ptr(),
                one_pass.as_mut_ptr(),
                n as i32,
                ranges.as_ptr(),
                ranges.len() as i32,
            );
        }
        assert_eq!(one_pass, two_pass);
    }
}
