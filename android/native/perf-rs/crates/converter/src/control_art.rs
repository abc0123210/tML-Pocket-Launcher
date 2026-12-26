use std::collections::HashMap;
use std::fs;
use std::io::Write;
use std::path::Path;

use crate::reader::{output_file, put_le, Image, MappedFile, Reader};
use crate::unity::UnityResources;
use crate::xnb::{load_atlas, unpack_sprite, Region, Regions};
use crate::{require, ConvResult};

const UI_ATLAS: &str = "content/packedimages/ui";

fn read_coords<const N: usize>(reader: &mut Reader<'_>) -> ConvResult<[i32; N]> {
    let mut result = [0i32; N];
    for v in &mut result {
        *v = reader.read_i32()?;
    }
    Ok(result)
}

fn crop(source: Image, b: [i32; 4]) -> ConvResult<Image> {
    let [x, y, width, height] = b;
    if width == 0 && height == 0 {
        return Ok(source);
    }
    require(
        x >= 0 && y >= 0 && width <= source.width - x && height <= source.height - y,
        "Invalid control sprite crop",
    )?;
    let mut result = Image::new(width, height)?;
    let row_bytes = (width as usize) * 4;
    for row in 0..height {
        let s = source.offset(x, y + row);
        let d = result.offset(0, row);
        result.rgba[d..d + row_bytes].copy_from_slice(&source.rgba[s..s + row_bytes]);
    }
    Ok(result)
}

#[inline]
fn frame_sample(point: i32, target: i32, source: i32) -> i32 {
    let edge = source.min(target) / 2 - 1;
    if point < edge {
        return point;
    }
    if point >= target - edge {
        return point + source - target;
    }
    edge + (point - edge) * (source - 2 * edge) / (target - 2 * edge)
}

fn frame_image(source: Image, width: i32, height: i32) -> ConvResult<Image> {
    if width == 0 && height == 0 {
        return Ok(source);
    }
    require(width >= 2 && height >= 2, "Invalid control frame size")?;
    let mut result = Image::new(width, height)?;
    for y in 0..height {
        let sy = frame_sample(y, height, source.height);
        for x in 0..width {
            let sx = frame_sample(x, width, source.width);
            let s = source.offset(sx, sy);
            let d = result.offset(x, y);
            result.rgba[d..d + 4].copy_from_slice(&source.rgba[s..s + 4]);
        }
    }
    Ok(result)
}

fn composite(canvas: &mut Image, layer: &Image, left: i32, top: i32) {
    let start_y = 0.max(-top);
    let end_y = layer.height.min(canvas.height - top);
    let start_x = 0.max(-left);
    let end_x = layer.width.min(canvas.width - left);
    for y in start_y..end_y {
        for x in start_x..end_x {
            let s = layer.offset(x, y);
            let sa = layer.rgba[s + 3] as i32;
            if sa == 0 {
                continue;
            }
            let d = canvas.offset(left + x, top + y);
            let da = canvas.rgba[d + 3] as i32;
            let back = da * (255 - sa);
            let alpha = 255 * sa + back;
            for c in 0..3 {
                let sc = layer.rgba[s + c] as i32;
                let dc = canvas.rgba[d + c] as i32;
                canvas.rgba[d + c] = ((sc * sa * 255 + dc * back + alpha / 2) / alpha) as u8;
            }
            canvas.rgba[d + 3] = ((alpha + 127) / 255) as u8;
        }
    }
}

fn outline(source: &Image) -> ConvResult<Image> {
    let mut result = Image::new(source.width + 4, source.height + 4)?;
    for y in 0..source.height {
        for x in 0..source.width {
            let alpha = source.rgba[source.offset(x, y) + 3];
            for dy in 1..=3 {
                for dx in 1..=3 {
                    let d = result.offset(x + dx, y + dy);
                    if alpha <= result.rgba[d + 3] {
                        continue;
                    }
                    result.rgba[d] = 255;
                    result.rgba[d + 1] = 220;
                    result.rgba[d + 2] = 50;
                    result.rgba[d + 3] = alpha;
                }
            }
        }
    }
    composite(&mut result, source, 2, 2);
    Ok(result)
}

fn recolor(image: &mut Image, reader: &mut Reader<'_>) -> ConvResult<()> {
    let border: [u8; 4] = reader.take(4)?.try_into().unwrap();
    let fill: [u8; 4] = reader.take(4)?.try_into().unwrap();
    let center_off = image.offset(image.width / 2, image.height / 2);
    let base = [
        image.rgba[center_off],
        image.rgba[center_off + 1],
        image.rgba[center_off + 2],
    ];
    for px in image.rgba.chunks_exact_mut(4) {
        if px[3] == 0 {
            continue;
        }
        let color = if px[0] == base[0] && px[1] == base[1] && px[2] == base[2] {
            fill
        } else {
            border
        };
        px.copy_from_slice(&color);
    }
    Ok(())
}

fn iris(image: &mut Image) {
    // Keep the iris mask white so the character creator can tint it.
    let cx = image.width / 2;
    let cy = image.height / 2;
    let sample_off = image.offset(cx, cy - 5);
    let color = [
        image.rgba[sample_off],
        image.rgba[sample_off + 1],
        image.rgba[sample_off + 2],
    ];
    for y in 0..image.height {
        for x in 0..image.width {
            let off = image.offset(x, y);
            let px = &mut image.rgba[off..off + 4];
            if x >= cx - 5
                && x < cx + 5
                && y >= cy - 5
                && y < cy + 5
                && px[0] == color[0]
                && px[1] == color[1]
                && px[2] == color[2]
            {
                px[0] = 255;
                px[1] = 255;
                px[2] = 255;
            } else {
                px[3] = 0;
            }
        }
    }
}

fn write_raw_image(path: &Path, mut image: Image) -> ConvResult<()> {
    let mut header = Vec::with_capacity(12);
    put_le(&mut header, 1, 4);
    put_le(&mut header, image.width as u64, 4);
    put_le(&mut header, image.height as u64, 4);
    for px in image.rgba.chunks_exact_mut(4) {
        let a = px[3] as u32;
        px[0] = (px[0] as u32 * a / 255) as u8;
        px[1] = (px[1] as u32 * a / 255) as u8;
        px[2] = (px[2] as u32 * a / 255) as u8;
    }
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Could not create directory: {e}"))?;
    }
    let mut file = output_file(path)?;
    file.write_all(&header)
        .and_then(|_| file.write_all(&image.rgba))
        .and_then(|_| file.flush())
        .map_err(|e| format!("Failed to write control art: {e}"))?;
    Ok(())
}

pub fn extract_control_art(
    unity: &UnityResources,
    regions: &Regions,
    recipes: &Path,
    output: &Path,
) -> ConvResult<i32> {
    let file = MappedFile::open(recipes)?;
    let mut reader = Reader::new(file.bytes());
    require(
        reader.read_u32()? == 1,
        "Unsupported control sprite recipe format",
    )?;
    let count = reader.read_u32()? as i32;
    require(count > 0 && count <= 1024, "Invalid control sprite count")?;

    struct SpriteCache<'a> {
        unity: &'a UnityResources,
        regions: &'a Regions,
        sprites: HashMap<u32, Image>,
        current_atlas: Option<(String, Image)>,
    }

    impl<'a> SpriteCache<'a> {
        fn get(&mut self, hash: u32) -> ConvResult<Option<&Image>> {
            if self.sprites.contains_key(&hash) {
                return Ok(self.sprites.get(&hash));
            }
            let Some(found) = self.regions.get(&hash) else {
                return Ok(None);
            };
            let mut chosen: Option<&Region> = None;
            for region in found {
                if !region.sheet.starts_with(UI_ATLAS)
                    || region.sheet.len() == UI_ATLAS.len()
                    || !region.sheet.as_bytes()[UI_ATLAS.len()].is_ascii_digit()
                {
                    continue;
                }
                require(chosen.is_none(), "Ambiguous mobile UI sprite")?;
                chosen = Some(region);
            }
            let Some(chosen) = chosen else {
                return Ok(None);
            };
            let need_load = match self.current_atlas {
                Some((ref name, _)) => name != &chosen.sheet,
                None => true,
            };
            if need_load {
                self.current_atlas = None;
                let loaded = load_atlas(self.unity, &chosen.sheet)?;
                self.current_atlas = Some((chosen.sheet.clone(), loaded));
            }
            let atlas_img = &self.current_atlas.as_ref().unwrap().1;
            let unpacked = unpack_sprite(atlas_img, chosen)?;
            self.sprites.insert(hash, unpacked);
            Ok(self.sprites.get(&hash))
        }
    }

    let mut cache = SpriteCache {
        unity,
        regions,
        sprites: HashMap::new(),
        current_atlas: None,
    };

    let mut extracted = 0i32;
    for _ in 0..count {
        let name = reader.c_string()?;
        let slash = name.find('/');
        let valid_chars = name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'/' | b'_' | b'-'));
        require(
            matches!(slash, Some(s) if s > 0 && s + 1 < name.len() && name[s + 1..].find('/').is_none())
                && valid_chars,
            "Invalid control sprite path",
        )?;

        let item_result = (|| -> ConvResult<()> {
            let [width, height] = read_coords::<2>(&mut reader)?;
            let flags = reader.read_u8()?;
            let layers = reader.read_u8()?;
            require(layers > 0 && layers <= 16, "Invalid control sprite layers")?;

            let mut image: Option<Image> = None;
            let mut missing_layer = false;
            for _ in 0..layers {
                let hash = reader.read_u32()?;
                let box_rect = read_coords::<4>(&mut reader)?;
                let [frame_width, frame_height] = read_coords::<2>(&mut reader)?;
                let [x, y] = read_coords::<2>(&mut reader)?;
                if missing_layer {
                    continue;
                }
                let Some(source) = cache.get(hash)? else {
                    missing_layer = true;
                    continue;
                };
                let layer =
                    frame_image(crop(source.clone(), box_rect)?, frame_width, frame_height)?;
                if layers == 1 && width == 0 && height == 0 {
                    image = Some(layer);
                } else {
                    if image.is_none() {
                        let cw = if width != 0 { width } else { layer.width };
                        let ch = if height != 0 { height } else { layer.height };
                        image = Some(Image::new(cw, ch)?);
                    }
                    let img = image.as_mut().unwrap();
                    let cx = if x == -1 {
                        (img.width - layer.width) / 2
                    } else {
                        x
                    };
                    let cy = if y == -1 {
                        (img.height - layer.height) / 2
                    } else {
                        y
                    };
                    composite(img, &layer, cx, cy);
                }
            }

            if missing_layer {
                if (flags & 2) != 0 {
                    reader.take(8)?;
                }
                return Ok(());
            }

            let mut img = image.unwrap();
            if (flags & 1) != 0 {
                let row_bytes = (img.width as usize) * 4;
                for y in 0..(img.height / 2) {
                    let top_off = img.offset(0, y);
                    let bot_off = img.offset(0, img.height - 1 - y);
                    let (head, tail) = img.rgba.split_at_mut(bot_off);
                    head[top_off..top_off + row_bytes].swap_with_slice(&mut tail[..row_bytes]);
                }
            }
            if (flags & 2) != 0 {
                recolor(&mut img, &mut reader)?;
            }
            if (flags & 4) != 0 {
                img = outline(&img)?;
            }
            if (flags & 8) != 0 {
                iris(&mut img);
            }
            write_raw_image(&output.join(format!("{name}.rawimg")), img)?;
            extracted += 1;
            Ok(())
        })();

        if let Err(err) = item_result {
            return Err(format!("{name}: {err}"));
        }
    }

    require(
        reader.pos == reader.bytes.len(),
        "Trailing control sprite recipe data",
    )?;
    Ok(extracted)
}
