//! GPU texture caches:
//! 1. Static icon / image RGBA8 texture store (uploaded once from Android resources)
//! 2. Dynamic RGBA8 thumbnail cache (`HashMap<u64, IconTex>`) for mod icons, save previews & resource packs
//! 3. Shelf-packed 4096x4096 (clamped to GL_MAX_TEXTURE_SIZE) R8 GPU text atlas fed on-demand by Android `StaticLayout`

#![cfg_attr(not(target_os = "android"), allow(dead_code))]

use std::collections::{HashMap, HashSet, VecDeque};

use crate::ffi_gl::*;
use crate::state::icon_id;

pub const DEFAULT_TEXT_ATLAS_SIZE: i32 = 4096;
const MAX_DYNAMIC_THUMBS: usize = 160;
pub const MAP_TEXTURE: u64 = 0x574d_5031_0000_0000;
pub const MAP_BLOCK: u32 = 512;

#[derive(Copy, Clone, Debug, Default)]
pub struct IconTex {
    pub tex: GLuint,
    pub width: i32,
    pub height: i32,
}

#[derive(Copy, Clone, Debug, PartialEq, Eq, Hash)]
pub struct TextKey {
    pub hash: u64,
    pub font_px_q: u16,
    pub bold: bool,
    pub max_width_q: u16,
    pub max_lines: u8,
    pub align: u8, // 0 = left, 1 = center, 2 = right (normalized to 0 when max_lines <= 1)
}

#[derive(Copy, Clone, Debug)]
pub struct TextEntry {
    pub u0: f32,
    pub v0: f32,
    pub u1: f32,
    pub v1: f32,
    pub width: f32,
    pub height: f32,
}

#[derive(Clone, Debug)]
pub struct PendingTextRequest {
    pub key: TextKey,
    pub text: String,
    pub font_px: f32,
}

pub fn fnv1a_64(s: &str) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for &b in s.as_bytes() {
        h ^= b as u64;
        h = h.wrapping_mul(0x0000_0100_0000_01b3);
    }
    h
}

pub fn make_text_key(
    text: &str,
    font_px: f32,
    bold: bool,
    max_width: i32,
    max_lines: i32,
    align: u8,
) -> TextKey {
    let ml = max_lines.clamp(1, 32) as u8;
    // Single-line text is always rasterized tightly left-aligned and positioned by DrawList::text,
    // so normalizing align -> 0 avoids duplicate atlas glyphs for badges/tabs/buttons.
    let key_align = if ml <= 1 { 0 } else { align };
    TextKey {
        hash: fnv1a_64(text),
        font_px_q: (font_px.clamp(6.0, 200.0) * 2.0).round() as u16,
        bold,
        max_width_q: max_width.clamp(1, 4092) as u16,
        max_lines: ml,
        align: key_align,
    }
}

pub struct TextureAtlas {
    pub icons: [IconTex; icon_id::COUNT],
    pub thumbs: HashMap<u64, IconTex>,
    thumb_order: VecDeque<u64>,
    map_path: String,
    map_size: (u32, u32),
    map_version: Option<(u64, std::time::SystemTime)>,
    pub recheck_map: bool,
    map_tiles: u64,
    pub text_tex: GLuint,
    pub atlas_size: i32,
    entries: HashMap<TextKey, TextEntry>,
    pending_keys: HashSet<TextKey>,
    pending_queue: VecDeque<PendingTextRequest>,
    shelf_x: i32,
    shelf_y: i32,
    shelf_h: i32,
    upload_scratch: Vec<u8>,
}

impl TextureAtlas {
    pub fn new() -> Self {
        Self {
            icons: [IconTex::default(); icon_id::COUNT],
            thumbs: HashMap::new(),
            thumb_order: VecDeque::new(),
            map_path: String::new(),
            map_size: (0, 0),
            map_version: None,
            recheck_map: false,
            map_tiles: 0,
            text_tex: 0,
            atlas_size: DEFAULT_TEXT_ATLAS_SIZE,
            entries: HashMap::new(),
            pending_keys: HashSet::new(),
            pending_queue: VecDeque::new(),
            shelf_x: 0,
            shelf_y: 0,
            shelf_h: 0,
            upload_scratch: Vec::new(),
        }
    }

    #[cfg(target_os = "android")]
    pub unsafe fn init_gl(&mut self) {
        if self.text_tex != 0 {
            return;
        }
        let mut max_tex: GLint = 0;
        glGetIntegerv(GL_MAX_TEXTURE_SIZE, &mut max_tex);
        self.atlas_size = if max_tex >= 4096 { 4096 } else { 2048 };

        let mut tex = 0u32;
        glGenTextures(1, &mut tex);
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(
            GL_TEXTURE_2D,
            0,
            GL_R8,
            self.atlas_size,
            self.atlas_size,
            0,
            GL_RED,
            GL_UNSIGNED_BYTE,
            core::ptr::null(),
        );
        self.text_tex = tex;
        self.entries.clear();
        self.pending_keys.clear();
        self.pending_queue.clear();
        self.shelf_x = 0;
        self.shelf_y = 0;
        self.shelf_h = 0;
    }

    #[cfg(target_os = "android")]
    pub unsafe fn destroy_gl(&mut self) {
        if self.text_tex != 0 {
            glDeleteTextures(1, &self.text_tex);
            self.text_tex = 0;
        }
        for icon in &mut self.icons {
            if icon.tex != 0 {
                glDeleteTextures(1, &icon.tex);
                icon.tex = 0;
                icon.width = 0;
                icon.height = 0;
            }
        }
        for (_, thumb) in self.thumbs.drain() {
            if thumb.tex != 0 {
                glDeleteTextures(1, &thumb.tex);
            }
        }
        self.thumb_order.clear();
        self.map_tiles = 0;
        self.map_path.clear();
        self.entries.clear();
        self.pending_keys.clear();
        self.pending_queue.clear();
        self.shelf_x = 0;
        self.shelf_y = 0;
        self.shelf_h = 0;
    }

    /// Resets the text atlas BEFORE `build_frame` when occupancy exceeds `threshold_pct` (0..100),
    /// ensuring the current frame's visible glyphs are rasterized cleanly without mid-frame eviction.
    pub unsafe fn maybe_reset_before_frame(&mut self, threshold_pct: i32) {
        let limit = (self.atlas_size * threshold_pct) / 100;
        if self.shelf_y + self.shelf_h >= limit {
            self.reset_text_cache();
        }
    }

    pub unsafe fn reset_text_cache(&mut self) {
        self.entries.clear();
        self.pending_keys.clear();
        self.pending_queue.clear();
        self.shelf_x = 0;
        self.shelf_y = 0;
        self.shelf_h = 0;
    }

    #[cfg(target_os = "android")]
    pub unsafe fn upload_icon(&mut self, id: u8, width: i32, height: i32, rgba: &[u8]) {
        let idx = id as usize;
        if idx >= icon_id::COUNT || width <= 0 || height <= 0 {
            return;
        }
        if rgba.len() < (width as usize) * (height as usize) * 4 {
            return;
        }
        let slot = &mut self.icons[idx];
        if slot.tex == 0 {
            glGenTextures(1, &mut slot.tex);
        }
        upload_rgba_texture(slot.tex, width, height, rgba);
        slot.width = width;
        slot.height = height;
    }

    #[cfg(target_os = "android")]
    pub unsafe fn upload_thumb(&mut self, thumb_id: u64, width: i32, height: i32, rgba: &[u8]) {
        if thumb_id == 0 || width <= 0 || height <= 0 {
            return;
        }
        if rgba.len() < (width as usize) * (height as usize) * 4 {
            return;
        }
        if let Some(existing) = self.thumbs.get_mut(&thumb_id) {
            upload_rgba_texture(existing.tex, width, height, rgba);
            if thumb_id >> 48 == 0x5350 {
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            }
            existing.width = width;
            existing.height = height;
            self.thumb_order.retain(|id| *id != thumb_id);
            self.thumb_order.push_back(thumb_id);
            return;
        }
        while self.thumb_order.len() >= MAX_DYNAMIC_THUMBS {
            if let Some(oldest) = self.thumb_order.pop_front() {
                if let Some(removed) = self.thumbs.remove(&oldest) {
                    if removed.tex != 0 {
                        glDeleteTextures(1, &removed.tex);
                    }
                }
            } else {
                break;
            }
        }
        let mut tex = 0u32;
        glGenTextures(1, &mut tex);
        upload_rgba_texture(tex, width, height, rgba);
        if thumb_id >> 48 == 0x5350 {
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        }
        self.thumbs.insert(thumb_id, IconTex { tex, width, height });
        self.thumb_order.push_back(thumb_id);
    }

    #[cfg(not(target_os = "android"))]
    pub unsafe fn upload_thumb(&mut self, thumb_id: u64, width: i32, height: i32, _rgba: &[u8]) {
        if thumb_id != 0 {
            self.thumbs.insert(
                thumb_id,
                IconTex {
                    tex: 1,
                    width,
                    height,
                },
            );
        }
    }

    // Map tiles live only for the open full-screen map. Keep them out of the thumbnail
    // eviction queue so a large world cannot evict character and library artwork.
    pub fn set_map(&mut self, path: &str, size: (u32, u32)) -> bool {
        if path.is_empty() {
            self.clear_map();
            return false;
        }
        let cached = self.map_path == path && self.map_size == size;
        if cached && !self.recheck_map {
            return true;
        }

        // Check file versions on state updates, never on each pan or zoom frame.
        let version = std::fs::metadata(path)
            .ok()
            .and_then(|m| Some((m.len(), m.modified().ok()?)));
        self.recheck_map = false;
        if cached && version.is_some() && version == self.map_version {
            return true;
        }
        self.clear_map();
        if self.read_map(path, size).is_err() {
            self.clear_map();
            return false;
        }
        self.map_path = path.to_owned();
        self.map_size = size;
        self.map_version = version;
        true
    }

    fn clear_map(&mut self) {
        self.map_path.clear();
        self.map_version = None;
        for i in 0..self.map_tiles {
            if let Some(_tile) = self.thumbs.remove(&(MAP_TEXTURE + i)) {
                #[cfg(target_os = "android")]
                unsafe {
                    glDeleteTextures(1, &_tile.tex);
                }
            }
        }
        self.map_tiles = 0;
    }

    fn read_map(&mut self, path: &str, (w, h): (u32, u32)) -> std::io::Result<()> {
        use std::io::{ErrorKind, Read};
        let mut input = std::fs::File::open(path)?;
        let pixels = u64::from(w) * u64::from(h);
        if !(1..=40_000_000).contains(&pixels)
            || w > 32768
            || h > 8192
            || input.metadata()?.len() != pixels * 4
        {
            return Err(ErrorKind::InvalidData.into());
        }
        let mut buf = vec![0u8; (MAP_BLOCK * MAP_BLOCK * 4) as usize];
        for x in (0..w).step_by(MAP_BLOCK as usize) {
            for y in (0..h).step_by(MAP_BLOCK as usize) {
                let width = (w - x).min(MAP_BLOCK) as i32;
                let height = (h - y).min(MAP_BLOCK) as i32;
                let data = &mut buf[..(width * height * 4) as usize];
                input.read_exact(data)?;
                #[allow(unused_mut)]
                let mut tile = IconTex {
                    width,
                    height,
                    tex: 0,
                };
                #[cfg(target_os = "android")]
                unsafe {
                    glGenTextures(1, &mut tile.tex);
                    upload_rgba_texture(tile.tex, width, height, data);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                    glTexParameteri(
                        GL_TEXTURE_2D,
                        GL_TEXTURE_MIN_FILTER,
                        GL_LINEAR_MIPMAP_LINEAR,
                    );
                    glGenerateMipmap(GL_TEXTURE_2D);
                }
                self.thumbs.insert(MAP_TEXTURE + self.map_tiles, tile);
                self.map_tiles += 1;
            }
        }
        Ok(())
    }

    pub fn has_thumb(&self, thumb_id: u64) -> bool {
        thumb_id != 0 && self.thumbs.contains_key(&thumb_id)
    }

    /// Read-only cache lookup (never queues rasterization). Used for off-screen height estimation.
    pub fn lookup_cached(
        &self,
        text: &str,
        font_px: f32,
        bold: bool,
        max_width: i32,
        max_lines: i32,
        align: u8,
    ) -> Option<TextEntry> {
        if text.is_empty() {
            return None;
        }
        let clamped_w = max_width.clamp(1, self.atlas_size - 4);
        let key = make_text_key(text, font_px, bold, clamped_w, max_lines, align);
        self.entries.get(&key).copied()
    }

    pub fn lookup_or_request(
        &mut self,
        text: &str,
        font_px: f32,
        bold: bool,
        max_width: i32,
        max_lines: i32,
        align: u8,
    ) -> Option<TextEntry> {
        if text.is_empty() {
            return None;
        }
        let clamped_w = max_width.clamp(1, self.atlas_size - 4);
        let key = make_text_key(text, font_px, bold, clamped_w, max_lines, align);
        if let Some(&entry) = self.entries.get(&key) {
            return Some(entry);
        }
        if self.pending_keys.insert(key) {
            self.pending_queue.push_back(PendingTextRequest {
                key,
                text: text.to_owned(),
                font_px,
            });
        }
        None
    }

    pub fn pop_pending_request(&mut self) -> Option<PendingTextRequest> {
        self.pending_queue.pop_front()
    }

    pub fn has_pending_requests(&self) -> bool {
        !self.pending_queue.is_empty()
    }

    #[cfg(target_os = "android")]
    pub unsafe fn upload_text_glyph(
        &mut self,
        key: TextKey,
        width: i32,
        height: i32,
        alpha: &[u8],
    ) {
        self.pending_keys.remove(&key);
        if self.text_tex == 0 || width <= 0 || height <= 0 {
            self.entries.insert(
                key,
                TextEntry {
                    u0: 0.0,
                    v0: 0.0,
                    u1: 0.0,
                    v1: 0.0,
                    width: 0.0,
                    height: 0.0,
                },
            );
            return;
        }
        let w = width.min(self.atlas_size - 4);
        let h = height.min(self.atlas_size - 4);
        let src_stride = width as usize;
        if alpha.len() < src_stride * (h as usize) {
            return;
        }

        // Pad every glyph with an explicit 1px zero-alpha border on all 4 sides so
        // GL_LINEAR never bleeds uninitialized VRAM or adjacent glyphs into text edges.
        let pw = w + 2;
        let ph = h + 2;

        if self.shelf_x + pw > self.atlas_size {
            self.shelf_x = 0;
            self.shelf_y += self.shelf_h;
            self.shelf_h = 0;
        }
        if self.shelf_y + ph > self.atlas_size {
            self.entries.clear();
            self.shelf_x = 0;
            self.shelf_y = 0;
            self.shelf_h = 0;
        }

        let slot_x = self.shelf_x;
        let slot_y = self.shelf_y;
        self.shelf_x += pw;
        if ph > self.shelf_h {
            self.shelf_h = ph;
        }

        let pw_u = pw as usize;
        let ph_u = ph as usize;
        let copy_w = w as usize;
        self.upload_scratch.clear();
        self.upload_scratch.resize(pw_u * ph_u, 0u8);
        for row in 0..(h as usize) {
            let src_off = row * src_stride;
            let dst_off = (row + 1) * pw_u + 1;
            self.upload_scratch[dst_off..dst_off + copy_w]
                .copy_from_slice(&alpha[src_off..src_off + copy_w]);
        }

        glBindTexture(GL_TEXTURE_2D, self.text_tex);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexSubImage2D(
            GL_TEXTURE_2D,
            0,
            slot_x,
            slot_y,
            pw,
            ph,
            GL_RED,
            GL_UNSIGNED_BYTE,
            self.upload_scratch.as_ptr() as *const _,
        );

        let gx = slot_x + 1;
        let gy = slot_y + 1;
        let inv = 1.0 / (self.atlas_size as f32);
        self.entries.insert(
            key,
            TextEntry {
                u0: (gx as f32) * inv,
                v0: (gy as f32) * inv,
                u1: ((gx + w) as f32) * inv,
                v1: ((gy + h) as f32) * inv,
                width: w as f32,
                height: h as f32,
            },
        );
    }

    #[cfg(not(target_os = "android"))]
    pub unsafe fn upload_text_glyph(
        &mut self,
        key: TextKey,
        width: i32,
        height: i32,
        _alpha: &[u8],
    ) {
        self.pending_keys.remove(&key);
        self.entries.insert(
            key,
            TextEntry {
                u0: 0.0,
                v0: 0.0,
                u1: 0.0,
                v1: 0.0,
                width: width.max(0) as f32,
                height: height.max(0) as f32,
            },
        );
    }
}

#[cfg(target_os = "android")]
unsafe fn upload_rgba_texture(tex: GLuint, width: i32, height: i32, rgba: &[u8]) {
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glTexImage2D(
        GL_TEXTURE_2D,
        0,
        GL_RGBA8,
        width,
        height,
        0,
        GL_RGBA,
        GL_UNSIGNED_BYTE,
        rgba.as_ptr() as *const _,
    );
}

#[cfg(test)]
mod map_tests {
    use super::*;

    #[test]
    fn x07_retries_missing_and_incomplete_maps() {
        let file = std::env::temp_dir().join(format!("tml-retry-{}.rgba", std::process::id()));
        let path = file.to_str().unwrap();
        let mut atlas = TextureAtlas::new();
        assert!(!atlas.set_map(path, (2, 1)));
        std::fs::write(&file, [0; 4]).unwrap();
        assert!(!atlas.set_map(path, (2, 1)));
        std::fs::write(&file, [0; 8]).unwrap();
        assert!(atlas.set_map(path, (2, 1)));
        std::fs::write(&file, [0; 4]).unwrap();
        atlas.recheck_map = true;
        assert!(!atlas.set_map(path, (2, 1)));
        assert!(!atlas.has_thumb(MAP_TEXTURE));
        std::fs::write(&file, [0; 8]).unwrap();
        let loaded = atlas.set_map(path, (2, 1));
        std::fs::remove_file(file).unwrap();
        assert!(loaded);
        assert!(!atlas.set_map("", (0, 0)));
        assert!(!atlas.has_thumb(MAP_TEXTURE));
    }

    #[test]
    fn x07_reloads_same_path_with_new_dimensions() {
        let file = std::env::temp_dir().join(format!("tml-resize-{}.rgba", std::process::id()));
        let path = file.to_str().unwrap();
        std::fs::write(&file, [0; 8]).unwrap();
        let mut atlas = TextureAtlas::new();
        assert!(atlas.set_map(path, (2, 1)));
        std::thread::sleep(std::time::Duration::from_millis(5));
        std::fs::write(&file, [255; 8]).unwrap();
        atlas.recheck_map = true;
        assert!(atlas.set_map(path, (2, 1)));
        assert!(atlas.set_map(path, (1, 2)));
        std::fs::remove_file(file).unwrap();
        let tile = atlas.thumbs[&MAP_TEXTURE];
        assert_eq!((tile.width, tile.height), (1, 2));
    }
}
