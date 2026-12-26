use std::collections::HashMap;
use std::io::Write;
use std::path::Path;

use crate::lzx::encode_xnb_lzx;
use crate::reader::{ensure_parent_dir, output_file, put_le, Image, Reader};
use crate::unity::{UnityResources, ASSET_TEXT};
use crate::{require, ConvResult};

#[derive(Clone, Copy)]
pub struct Frame {
    pub dx: i32,
    pub dy: i32,
    pub x: i32,
    pub y: i32,
    pub right: i32,
    pub bottom: i32,
}

#[derive(Clone)]
pub struct Region {
    pub sheet: String,
    pub x: i32,
    pub y: i32,
    pub width: i32,
    pub height: i32,
    pub divisor: i32,
    pub frame_width: i32,
    pub frame_height: i32,
    pub frames: Vec<Frame>,
}

pub type Regions = HashMap<u32, Vec<Region>>;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum TextureFormat {
    Xnb,
    RawImage,
}

#[inline]
fn ceil_divide(value: i32, divisor: i32) -> i32 {
    (value + divisor - 1) / divisor
}

fn seven_bit(out: &mut Vec<u8>, mut size: usize) {
    while size >= 128 {
        out.push((size | 128) as u8);
        size >>= 7;
    }
    out.push(size as u8);
}

fn character(out: &mut Vec<u8>, code: u16) -> ConvResult<()> {
    require(
        code < 0xd800 || code >= 0xe000,
        "Unsupported font character",
    )?;
    if code < 128 {
        out.push(code as u8);
    } else if code < 2048 {
        out.push((0xc0 | (code >> 6)) as u8);
        out.push((0x80 | (code & 63)) as u8);
    } else {
        out.push((0xe0 | (code >> 12)) as u8);
        out.push((0x80 | ((code >> 6) & 63)) as u8);
        out.push((0x80 | (code & 63)) as u8);
    }
    Ok(())
}

pub fn write_xnb(path: &Path, readers: &[&str], payload: &[u8], compress: bool) -> ConvResult<()> {
    let mut header = Vec::with_capacity(if compress { payload.len() + 256 } else { 256 });
    seven_bit(&mut header, readers.len());
    for &reader in readers {
        seven_bit(&mut header, reader.len());
        header.extend_from_slice(reader.as_bytes());
        put_le(&mut header, 0, 4);
    }
    header.push(0);
    header.push(1);
    let content_length = header.len() + payload.len();

    let compressed = if compress {
        header.extend_from_slice(payload);
        Some(encode_xnb_lzx(&header)?)
    } else {
        None
    };

    let mut prefix = Vec::with_capacity(14);
    prefix.extend_from_slice(&[b'X', b'N', b'B', b'w', 5, if compress { 0x81 } else { 1 }]);
    if let Some(ref comp) = compressed {
        put_le(&mut prefix, (14 + comp.len()) as u64, 4);
        put_le(&mut prefix, content_length as u64, 4);
    } else {
        put_le(&mut prefix, (10 + content_length) as u64, 4);
    }

    if let Some(parent) = path.parent() {
        ensure_parent_dir(parent)?;
    }
    let mut file = output_file(path)?;
    file.write_all(&prefix)
        .map_err(|e| format!("Failed to write XNB prefix: {e}"))?;
    if let Some(ref comp) = compressed {
        file.write_all(comp)
            .map_err(|e| format!("Failed to write XNB payload: {e}"))?;
    } else {
        file.write_all(&header)
            .and_then(|_| file.write_all(payload))
            .map_err(|e| format!("Failed to write XNB payload: {e}"))?;
    }
    file.flush()
        .map_err(|e| format!("Failed to flush XNB file: {e}"))?;
    Ok(())
}

pub fn texture_payload(mut image: Image, format: TextureFormat) -> Vec<u8> {
    let mut payload = Vec::with_capacity(20 + image.rgba.len());
    put_le(
        &mut payload,
        if format == TextureFormat::RawImage {
            1
        } else {
            0
        },
        4,
    );
    put_le(&mut payload, image.width as u64, 4);
    put_le(&mut payload, image.height as u64, 4);
    if format == TextureFormat::Xnb {
        put_le(&mut payload, 1, 4);
        put_le(&mut payload, image.rgba.len() as u64, 4);
    }
    for px in image.rgba.chunks_exact_mut(4) {
        let a = px[3];
        if a == 0 {
            px[0] = 0;
            px[1] = 0;
            px[2] = 0;
        } else if a != 255 {
            let au = a as u32;
            px[0] = ((px[0] as u32 * au) / 255) as u8;
            px[1] = ((px[1] as u32 * au) / 255) as u8;
            px[2] = ((px[2] as u32 * au) / 255) as u8;
        }
    }
    payload.extend_from_slice(&image.rgba);
    payload
}

pub fn read_atlas_regions(unity: &UnityResources) -> ConvResult<Regions> {
    let mut regions: Regions = HashMap::new();
    for (path, asset) in &unity.assets {
        if !path.starts_with("content/packedimages/") || asset.asset_type != ASSET_TEXT {
            continue;
        }
        let mut blob = Reader::new(unity.text(asset)?);
        let version = blob.read_u16()?;
        let layout = blob.read_u16()?;
        let sheets = blob.read_u16()?;
        if version != 0 || (layout != 2 && layout != 3) {
            continue;
        }
        blob.take((sheets as usize) * if layout == 2 { 4 } else { 6 })?;
        let count = blob.read_u32()?;
        for _ in 0..count {
            if blob.bytes.len() - blob.pos < 22 {
                break;
            }
            let sprite = blob.read_u32()?;
            let sheet = blob.read_u16()?;
            blob.take(2)?;
            let width = blob.read_u16()? as i32;
            let height = blob.read_u16()? as i32;
            let x = blob.read_u16()? as i32;
            let y = blob.read_u16()? as i32;
            let divisor = blob.read_u16()? as i32;
            let frame_width = blob.read_u16()? as i32;
            let frame_height = blob.read_u16()? as i32;
            if sheet >= sheets
                || (divisor != 1 && divisor != 2 && divisor != 4)
                || width == 0
                || height == 0
            {
                break;
            }
            let mut region = Region {
                sheet: format!("{path}{}", sheet + 1),
                x,
                y,
                width,
                height,
                divisor,
                frame_width,
                frame_height,
                frames: Vec::new(),
            };
            if frame_width != 65535 || frame_height != 65535 {
                if frame_width == 0 || frame_height == 0 || blob.pos == blob.bytes.len() {
                    break;
                }
                let mode = blob.read_u8()?;
                if mode > 1 {
                    break;
                }
                let frames = (ceil_divide(width * divisor, frame_width) as usize)
                    * (ceil_divide(height * divisor, frame_height) as usize);
                if frames > (blob.bytes.len() - blob.pos) / if mode == 1 { 12 } else { 8 } {
                    break;
                }
                region.frames.reserve(frames);
                for _ in 0..frames {
                    let dx = blob.read_i16()? as i32;
                    let dy = blob.read_i16()? as i32;
                    let sx = blob.read_u16()? as i32;
                    let sy = blob.read_u16()? as i32;
                    let right = if mode != 0 {
                        blob.read_u16()? as i32
                    } else {
                        sx + ceil_divide(frame_width, divisor)
                    };
                    let bottom = if mode != 0 {
                        blob.read_u16()? as i32
                    } else {
                        sy + ceil_divide(frame_height, divisor)
                    };
                    region.frames.push(Frame {
                        dx,
                        dy,
                        x: sx,
                        y: sy,
                        right,
                        bottom,
                    });
                }
            }
            regions.entry(sprite).or_default().push(region);
        }
    }
    Ok(regions)
}

pub fn load_atlas(unity: &UnityResources, path: &str) -> ConvResult<Image> {
    let mut image = unity.texture(unity.get(path)?)?;
    let palette_key = format!("{path}_p");
    if let Some(pal_asset) = unity.assets.get(&palette_key) {
        let palette = unity.texture(pal_asset)?;
        let columns = ceil_divide(image.width, 256);
        let rows = ceil_divide(image.height, 256);
        require(
            palette.width == 256 && (palette.height == 1 || palette.height == rows * columns),
            "Unsupported atlas palette",
        )?;
        let img_w = image.width;
        let img_h = image.height;
        for y in 0..img_h {
            for x in 0..img_w {
                let row = if palette.height == 1 {
                    0
                } else {
                    (y / 256) * columns + columns - 1 - (x / 256)
                };
                let off = image.offset(x, y);
                let pal_idx = image.rgba[off + 3] as i32;
                let pal_off = palette.offset(pal_idx, row);
                image.rgba[off..off + 4].copy_from_slice(&palette.rgba[pal_off..pal_off + 4]);
            }
        }
    }
    let alpha_key = format!("{path}_a");
    if let Some(alpha_asset) = unity.assets.get(&alpha_key) {
        unity.apply_alpha(alpha_asset, &mut image)?;
    }
    Ok(image)
}

pub fn unpack_sprite(atlas: &Image, region: &Region) -> ConvResult<Image> {
    let divisor = region.divisor;
    let mut result = Image::new(region.width * divisor, region.height * divisor)?;
    if region.frames.is_empty() {
        require(
            region.x + region.width <= atlas.width && region.y + region.height <= atlas.height,
            "Out-of-range atlas crop",
        )?;
        for y in 0..result.height {
            for x in 0..result.width {
                let s = atlas.offset(region.x + x / divisor, region.y + y / divisor);
                let d = result.offset(x, y);
                result.rgba[d..d + 4].copy_from_slice(&atlas.rgba[s..s + 4]);
            }
        }
        return Ok(result);
    }

    let columns = ceil_divide(result.width, region.frame_width) as usize;
    for (i, frame) in region.frames.iter().enumerate() {
        if frame.dx == -100 && frame.dy == -100 {
            continue;
        }
        require(
            frame.x < frame.right
                && region.x + frame.right <= atlas.width
                && frame.y < frame.bottom
                && region.y + frame.bottom <= atlas.height,
            "Out-of-range atlas frame",
        )?;
        let cell_x = ((i % columns) as i32) * region.frame_width;
        let cell_y = ((i / columns) as i32) * region.frame_height;
        let left = cell_x - frame.dx;
        let top = cell_y - frame.dy;
        let start_x = left.max(cell_x);
        let start_y = top.max(cell_y);
        let end_x = (left + (frame.right - frame.x) * divisor)
            .min(cell_x + region.frame_width)
            .min(result.width);
        let end_y = (top + (frame.bottom - frame.y) * divisor)
            .min(cell_y + region.frame_height)
            .min(result.height);
        for y in start_y..end_y {
            for x in start_x..end_x {
                let s = atlas.offset(
                    region.x + frame.x + (x - left) / divisor,
                    region.y + frame.y + (y - top) / divisor,
                );
                let d = result.offset(x, y);
                result.rgba[d..d + 4].copy_from_slice(&atlas.rgba[s..s + 4]);
            }
        }
    }
    Ok(result)
}

pub fn font_payload(unity: &UnityResources, path: &str) -> ConvResult<Vec<u8>> {
    const GLYPH_SIZE: usize = 47;
    let mut blob = Reader::new(unity.text(unity.get(path)?)?);
    let pages = blob.read_u8()? as usize;
    let count = blob.read_u32()?;
    require(
        pages > 0 && blob.bytes.len() as u64 == 5 + (count as u64) * (GLYPH_SIZE as u64) + 11,
        "Unsupported font metadata",
    )?;
    let mut glyphs: Vec<Vec<&[u8]>> = vec![Vec::new(); pages];
    for _ in 0..count {
        let glyph = blob.take(GLYPH_SIZE)?;
        let page = glyph[GLYPH_SIZE - 1] as usize;
        require(page < pages, "Font glyph references a missing page")?;
        glyphs[page].push(glyph);
    }

    let mut output = Vec::new();
    let line_spacing = blob.read_u32()?;
    let spacing = blob.read_u32()?;
    put_le(&mut output, spacing as u64, 4);
    put_le(&mut output, line_spacing as u64, 4);
    let has_default = blob.read_u8()? != 0;
    let fallback = blob.read_u16()?;
    character(&mut output, if has_default { fallback } else { 0 })?;
    put_le(&mut output, pages as u64, 4);

    for (page, page_glyphs) in glyphs.iter().enumerate() {
        let alpha_path = format!("{path}_{}_a", page + 1);
        let mut alpha = unity.texture(unity.get(&alpha_path)?)?;
        for &glyph in page_glyphs {
            let mut source = Reader::new(glyph);
            let x = source.read_i32()?;
            let y = source.read_i32()?;
            let width = source.read_i32()?;
            let height = source.read_i32()?;
            require(
                x >= 0
                    && y >= 0
                    && width >= 0
                    && height >= 0
                    && x <= alpha.width
                    && y <= alpha.height
                    && width <= alpha.width - x
                    && height <= alpha.height - y,
                "Font glyph exceeds its atlas page",
            )?;
        }
        for px in alpha.rgba.chunks_exact_mut(4) {
            px[0] = 255;
            px[1] = 255;
            px[2] = 255;
        }
        output.push(2);
        let tex = texture_payload(alpha, TextureFormat::Xnb);
        output.extend_from_slice(&tex);
        const READERS: [u8; 4] = [3, 3, 4, 5];
        for (list, &reader_id) in READERS.iter().enumerate() {
            output.push(reader_id);
            put_le(&mut output, page_glyphs.len() as u64, 4);
            for &glyph in page_glyphs {
                if list < 2 {
                    output.extend_from_slice(&glyph[list * 16..list * 16 + 16]);
                } else if list == 2 {
                    let mut entry = Reader::with_pos(glyph, 32);
                    character(&mut output, entry.read_u16()?)?;
                } else {
                    output.extend_from_slice(&glyph[34..46]);
                }
            }
        }
    }
    Ok(output)
}
