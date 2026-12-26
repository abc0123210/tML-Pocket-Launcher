use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::io::Write;
use std::os::raw::{c_char, c_int};
use std::path::{Path, PathBuf};

use crate::reader::{output_file, put_le, save_file, slice_bytes, Image, MappedFile, Reader};
use crate::{require, ConvResult, LZ4_decompress_safe, ProgressReporter};

pub const ASSET_TEXTURE: i32 = 28;
pub const ASSET_TEXT: i32 = 49;
pub const ASSET_AUDIO: i32 = 83;
pub const ASSET_MANAGER: i32 = 147;

#[derive(Clone, Copy)]
pub struct UnityAsset {
    pub asset_type: i32,
    pub offset: usize,
    pub len: usize,
}

#[derive(Clone, Copy)]
struct Block {
    size: u32,
    packed: u32,
    flags: u16,
}

fn decompress<'a>(
    packed: &'a [u8],
    size: u32,
    flags: u32,
    buffer: &'a mut Vec<u8>,
) -> ConvResult<&'a [u8]> {
    let compression = flags & 63;
    if compression == 0 {
        require(
            packed.len() == size as usize,
            "Invalid uncompressed Unity block",
        )?;
        return Ok(packed);
    }
    require(
        (compression == 2 || compression == 3)
            && size <= 64 * 1024 * 1024
            && packed.len() <= i32::MAX as usize,
        "Unsupported Unity block compression",
    )?;
    buffer.resize(size as usize, 0);
    let decoded = unsafe {
        LZ4_decompress_safe(
            packed.as_ptr() as *const c_char,
            buffer.as_mut_ptr() as *mut c_char,
            packed.len() as c_int,
            size as c_int,
        )
    };
    require(
        decoded >= 0 && (decoded as u32) == size,
        "Invalid LZ4 Unity block",
    )?;
    Ok(buffer.as_slice())
}

fn unpack(workspace: &Path, progress: &mut ProgressReporter<'_>) -> ConvResult<PathBuf> {
    let packed = MappedFile::open(&workspace.join("data.unity3d"))?;
    packed.advise_sequential();
    let all = packed.bytes();
    let mut header = Reader::big_endian(all, 0);
    require(header.c_string()? == "UnityFS", "Unsupported Unity archive")?;
    let version = header.read_u32()?;
    require(version == 7 || version == 8, "Unsupported UnityFS version")?;
    let _ = header.c_string()?;
    let _ = header.c_string()?;
    require(
        header.read_u64()? == all.len() as u64,
        "Invalid UnityFS archive size",
    )?;
    let packed_size = header.read_u32()?;
    let size = header.read_u32()?;
    let flags = header.read_u32()?;
    require(
        (flags & !0x2ff) == 0 && (flags & 0x40) != 0,
        "Unsupported UnityFS flags",
    )?;
    header.align(16)?;

    let info = if (flags & 0x80) != 0 {
        require(all.len() >= packed_size as usize, "Truncated resource data")?;
        slice_bytes(
            all,
            (all.len() - packed_size as usize) as u64,
            packed_size as u64,
        )?
    } else {
        header.take(packed_size as usize)?
    };

    let mut table_bytes = Vec::new();
    let table_slice = decompress(info, size, flags, &mut table_bytes)?;
    let mut table = Reader::big_endian(table_slice, 0);
    table.take(16)?;
    let count = table.read_u32()?;
    require(count <= 100_000, "Too many Unity blocks")?;
    let mut blocks = Vec::with_capacity(count as usize);
    let mut total = 0u64;
    for _ in 0..count {
        let b = Block {
            size: table.read_u32()?,
            packed: table.read_u32()?,
            flags: table.read_u16()?,
        };
        total += b.size as u64;
        blocks.push(b);
    }
    require(
        total > 0 && total <= (1u64 << 30),
        "Unsupported expanded UnityFS size",
    )?;

    let path = workspace.join("unity-unpacked");
    let mut output = output_file(&path)?;
    if (flags & 0x200) != 0 {
        header.align(16)?;
    }
    let mut block_bytes = Vec::new();
    for (i, block) in blocks.iter().enumerate() {
        if i % 64 == 0 {
            progress.report("extract", i, blocks.len())?;
        }
        let raw = header.take(block.packed as usize)?;
        let decoded = decompress(raw, block.size, block.flags as u32, &mut block_bytes)?;
        output
            .write_all(decoded)
            .map_err(|e| format!("Failed to write unpacked Unity data: {e}"))?;
    }
    output
        .flush()
        .map_err(|e| format!("Failed to flush unpacked Unity data: {e}"))?;
    drop(output);

    let entries = table.read_u32()?;
    require(entries <= 10_000, "Too many Unity archive files")?;
    let mut index = Vec::new();
    put_le(&mut index, entries as u64, 4);
    for _ in 0..entries {
        put_le(&mut index, table.read_u64()?, 8);
        put_le(&mut index, table.read_u64()?, 8);
        table.take(4)?;
        let name = table.c_string()?;
        index.extend_from_slice(name.as_bytes());
        index.push(0);
    }
    save_file(&workspace.join("unity-index"), &index)?;
    Ok(path)
}

struct SerializedFile {
    objects: HashMap<u64, UnityAsset>,
    externals: Vec<String>,
}

impl SerializedFile {
    fn parse(all: &[u8], file_offset: usize, file_len: usize) -> ConvResult<Self> {
        let data = slice_bytes(all, file_offset as u64, file_len as u64)?;
        let mut header = Reader::big_endian(data, 0);
        header.take(8)?;
        require(
            header.read_u32()? == 22,
            "Unsupported Unity serialized file version",
        )?;
        header.take(4)?;
        require(
            header.read_u8()? == 0,
            "Unsupported big-endian Unity assets",
        )?;
        header.take(3)?;
        let metadata_length = header.read_u32()? as usize;
        require(
            header.read_u64()? == data.len() as u64,
            "Invalid serialized Unity file size",
        )?;
        let data_offset = header.read_u64()?;
        header.take(8)?;

        let meta_end = header
            .pos
            .checked_add(metadata_length)
            .ok_or_else(|| "Truncated resource data".to_string())?;
        let meta_slice = slice_bytes(data, 0, meta_end as u64)?;
        let mut reader = Reader::with_pos(meta_slice, header.pos);
        require(
            reader.c_string()?.starts_with("2021.3."),
            "Unsupported Unity object layout",
        )?;
        reader.take(4)?;
        require(
            reader.read_u8()? == 0,
            "Unsupported serialized Unity type tree",
        )?;

        let type_count = reader.read_u32()?;
        require(type_count <= 20_000, "Too many serialized Unity types")?;
        let mut types = Vec::with_capacity(type_count as usize);
        for _ in 0..type_count {
            let t = reader.read_i32()?;
            types.push(t);
            reader.take(if t == 114 { 35 } else { 19 })?;
        }

        let objects_count = reader.read_u32()?;
        require(
            objects_count <= 100_000,
            "Too many serialized Unity objects",
        )?;
        let mut objects = HashMap::with_capacity(objects_count as usize);
        for _ in 0..objects_count {
            reader.align(4)?;
            let id = reader.read_u64()?;
            let offset = reader.read_u64()?;
            let length = reader.read_u32()? as u64;
            let ty = reader.read_u32()? as usize;
            require(
                ty < types.len()
                    && data_offset <= data.len() as u64
                    && offset <= (data.len() as u64) - data_offset,
                "Invalid serialized Unity object",
            )?;
            let rel_off = data_offset + offset;
            // Validate full slice range.
            let _ = slice_bytes(data, rel_off, length)?;
            objects.insert(
                id,
                UnityAsset {
                    asset_type: types[ty],
                    offset: file_offset + rel_off as usize,
                    len: length as usize,
                },
            );
        }

        let scripts = reader.read_u32()?;
        require(
            scripts <= 100_000,
            "Too many serialized Unity script references",
        )?;
        for _ in 0..scripts {
            reader.take(4)?;
            reader.align(4)?;
            reader.take(8)?;
        }

        let references = reader.read_u32()?;
        require(
            references <= 10_000,
            "Too many serialized Unity external references",
        )?;
        let mut externals = Vec::with_capacity(references as usize);
        for _ in 0..references {
            let _ = reader.c_string()?;
            reader.take(20)?;
            externals.push(reader.c_string()?);
        }

        Ok(Self { objects, externals })
    }
}

pub fn basename(path: &str) -> &str {
    match path.rfind(['/', '\\']) {
        Some(idx) => &path[idx + 1..],
        None => path,
    }
}

struct TextureHeader<'a> {
    width: i32,
    height: i32,
    format: u32,
    stride: usize,
    pixels: &'a [u8],
}

pub struct UnityResources {
    pub assets: BTreeMap<String, UnityAsset>,
    unpacked: Option<MappedFile>,
    streamed_audio: Option<MappedFile>,
    files: BTreeMap<String, (usize, usize)>,
    audio_slices: HashMap<String, (u64, u64)>,
}

impl UnityResources {
    pub fn open(
        workspace: &Path,
        progress: &mut ProgressReporter<'_>,
        include_audio: bool,
    ) -> ConvResult<Self> {
        let unpacked_path = unpack(workspace, progress)?;
        let unpacked = MappedFile::open(&unpacked_path)?;
        let streamed_audio = if include_audio {
            Some(MappedFile::open(&workspace.join("resources.resource"))?)
        } else {
            None
        };

        let index = MappedFile::open(&workspace.join("unity-index"))?;
        let mut entries = Reader::new(index.bytes());
        let count = entries.read_u32()?;
        let mut files = BTreeMap::new();
        let all = unpacked.bytes();
        for _ in 0..count {
            let offset = entries.read_u64()?;
            let size = entries.read_u64()?;
            let name = entries.c_string()?;
            let _ = slice_bytes(all, offset, size)?;
            files.insert(
                basename(&name).to_string(),
                (offset as usize, size as usize),
            );
        }

        let &(gm_off, gm_len) = files
            .get("globalgamemanagers")
            .ok_or_else(|| "Missing Unity file: globalgamemanagers".to_string())?;
        let &(res_off, res_len) = files
            .get("resources.assets")
            .ok_or_else(|| "Missing Unity file: resources.assets".to_string())?;

        let manager_file = SerializedFile::parse(all, gm_off, gm_len)?;
        let resources = SerializedFile::parse(all, res_off, res_len)?;

        let manager = manager_file
            .objects
            .values()
            .find(|a| a.asset_type == ASSET_MANAGER)
            .ok_or_else(|| "Unity resource manager is missing".to_string())?;

        let mgr_bytes = &all[manager.offset..manager.offset + manager.len];
        let mut container = Reader::new(mgr_bytes);
        let size = container.read_u32()?;
        require(size <= 100_000, "Too many Unity resource paths")?;

        let mut assets = BTreeMap::new();
        for _ in 0..size {
            let name = container.aligned_string()?;
            let file = container.read_u32()? as usize;
            let object = container.read_u64()?;
            if !name.starts_with("content/") || object == 0 {
                continue;
            }
            require(
                file > 0
                    && file <= manager_file.externals.len()
                    && basename(&manager_file.externals[file - 1]) == "resources.assets",
                "Unsupported external Unity resource container",
            )?;
            let target = *resources
                .objects
                .get(&object)
                .ok_or_else(|| format!("Missing Unity resource object: {object}"))?;
            assets.insert(name, target);
        }

        Ok(Self {
            assets,
            unpacked: Some(unpacked),
            streamed_audio,
            files,
            audio_slices: HashMap::new(),
        })
    }

    pub fn get(&self, name: &str) -> ConvResult<&UnityAsset> {
        self.assets
            .get(name)
            .ok_or_else(|| format!("Missing Unity asset: {name}"))
    }

    fn unpacked_bytes(&self) -> ConvResult<&[u8]> {
        self.unpacked
            .as_ref()
            .map(|m| m.bytes())
            .ok_or_else(|| "Unity unpacked data released".to_string())
    }

    fn asset_data(&self, asset: &UnityAsset) -> ConvResult<&[u8]> {
        let all = self.unpacked_bytes()?;
        Ok(&all[asset.offset..asset.offset + asset.len])
    }

    fn parse_texture(&self, asset: &UnityAsset) -> ConvResult<TextureHeader<'_>> {
        require(
            asset.asset_type == ASSET_TEXTURE,
            "Expected a Unity Texture2D",
        )?;
        let mut reader = Reader::new(self.asset_data(asset)?);
        let _ = reader.aligned_string()?;
        // Forced fallback format and fallback flags precede the texture dimensions.
        reader.take(6)?;
        reader.align(4)?;
        let width = reader.read_i32()?;
        let height = reader.read_i32()?;
        reader.take(8)?;
        let format = reader.read_u32()?;
        // Skip mipmap settings, texture sampler state, lightmap format and color space.
        reader.take(52)?;
        let skip = reader.read_u32()? as usize;
        reader.take(skip)?;
        reader.align(4)?;
        let inline_len = reader.read_u32()? as usize;
        let mut pixels = reader.take(inline_len)?;
        if pixels.is_empty() {
            let offset = reader.read_u64()?;
            let size = reader.read_u32()? as u64;
            let ext_name = reader.aligned_string()?;
            let &(f_off, f_len) = self
                .files
                .get(basename(&ext_name))
                .ok_or_else(|| format!("Missing Unity texture stream: {ext_name}"))?;
            let file_bytes = &self.unpacked_bytes()?[f_off..f_off + f_len];
            pixels = slice_bytes(file_bytes, offset, size)?;
        }
        let stride = match format {
            1 => 1,
            3 => 3,
            4 => 4,
            13 => 2,
            _ => 0,
        };
        require(stride != 0, "Unsupported Unity texture format")?;
        require(
            width > 0 && height > 0 && (width as u64) * (height as u64) <= 8192u64 * 8192,
            "Unsupported texture dimensions",
        )?;
        require(
            pixels.len() >= (width as usize) * (height as usize) * stride,
            "Truncated Unity texture pixels",
        )?;
        Ok(TextureHeader {
            width,
            height,
            format,
            stride,
            pixels,
        })
    }

    pub fn texture(&self, asset: &UnityAsset) -> ConvResult<Image> {
        let meta = self.parse_texture(asset)?;
        let mut result = Image::new(meta.width, meta.height)?;
        let w = meta.width as usize;
        let h = meta.height as usize;
        for y in 0..h {
            let src_row = &meta.pixels[(h - 1 - y) * w * meta.stride..];
            let dst_row = &mut result.rgba[y * w * 4..];
            match meta.format {
                1 => {
                    for x in 0..w {
                        dst_row[x * 4 + 3] = src_row[x];
                    }
                }
                13 => {
                    for x in 0..w {
                        let b0 = src_row[x * 2];
                        let b1 = src_row[x * 2 + 1];
                        let d = &mut dst_row[x * 4..x * 4 + 4];
                        d[0] = (b0 & 15) * 17;
                        d[1] = (b0 >> 4) * 17;
                        d[2] = (b1 & 15) * 17;
                        d[3] = (b1 >> 4) * 17;
                    }
                }
                3 => {
                    for x in 0..w {
                        let s = &src_row[x * 3..x * 3 + 3];
                        let d = &mut dst_row[x * 4..x * 4 + 4];
                        d[0] = s[0];
                        d[1] = s[1];
                        d[2] = s[2];
                        d[3] = 255;
                    }
                }
                _ => {
                    dst_row[..w * 4].copy_from_slice(&src_row[..w * 4]);
                }
            }
        }
        Ok(result)
    }

    pub fn apply_alpha(&self, asset: &UnityAsset, target: &mut Image) -> ConvResult<()> {
        let meta = self.parse_texture(asset)?;
        require(
            meta.width == target.width && meta.height == target.height,
            "Atlas alpha map size mismatch",
        )?;
        let w = meta.width as usize;
        let h = meta.height as usize;
        for y in 0..h {
            let src_row = &meta.pixels[(h - 1 - y) * w * meta.stride..];
            let dst_row = &mut target.rgba[y * w * 4..];
            for x in 0..w {
                let s = &src_row[x * meta.stride..];
                dst_row[x * 4 + 3] = match meta.format {
                    1 => s[0],
                    13 => (s[1] >> 4) * 17,
                    4 => s[3],
                    _ => 255,
                };
            }
        }
        Ok(())
    }

    pub fn text(&self, asset: &UnityAsset) -> ConvResult<&[u8]> {
        require(asset.asset_type == ASSET_TEXT, "Expected a Unity TextAsset")?;
        let mut reader = Reader::new(self.asset_data(asset)?);
        let _ = reader.aligned_string()?;
        let len = reader.read_u32()? as usize;
        reader.take(len)
    }

    pub fn audio(&self, asset: &UnityAsset) -> ConvResult<&[u8]> {
        require(
            asset.asset_type == ASSET_AUDIO,
            "Expected a Unity AudioClip",
        )?;
        let mut reader = Reader::new(self.asset_data(asset)?);
        let _ = reader.aligned_string()?;
        // Fixed AudioClip settings precede the external stream reference.
        reader.take(32)?;
        require(
            basename(&reader.aligned_string()?) == "resources.resource",
            "Unsupported audio resource stream",
        )?;
        let offset = reader.read_u64()?;
        let size = reader.read_u64()?;
        let stream = self
            .streamed_audio
            .as_ref()
            .ok_or_else(|| "Unity audio stream is unavailable".to_string())?;
        let bytes = slice_bytes(stream.bytes(), offset, size)?;
        require(
            bytes.len() >= 4 && &bytes[..4] == b"FSB5",
            "Unsupported Unity audio format",
        )?;
        Ok(bytes)
    }

    pub fn audio_by_name(&self, name: &str) -> ConvResult<&[u8]> {
        if !self.audio_slices.is_empty() {
            let &(offset, size) = self
                .audio_slices
                .get(name)
                .ok_or_else(|| "Missing Unity music asset".to_string())?;
            let stream = self
                .streamed_audio
                .as_ref()
                .ok_or_else(|| "Unity audio stream is unavailable".to_string())?;
            let bytes = slice_bytes(stream.bytes(), offset, size)?;
            require(
                bytes.len() >= 4 && &bytes[..4] == b"FSB5",
                "Unsupported Unity audio format",
            )?;
            return Ok(bytes);
        }
        self.audio(self.get(name)?)
    }

    pub fn release_unpacked(&mut self, workspace: &Path) -> ConvResult<()> {
        if self.unpacked.is_none() {
            return Ok(());
        }
        self.audio_slices.clear();
        if self.streamed_audio.is_some() {
            let mut slices = HashMap::new();
            for (name, asset) in &self.assets {
                if !name.starts_with("content/music/") || asset.asset_type != ASSET_AUDIO {
                    continue;
                }
                let mut reader = Reader::new(self.asset_data(asset)?);
                let _ = reader.aligned_string()?;
                reader.take(32)?;
                require(
                    basename(&reader.aligned_string()?) == "resources.resource",
                    "Unsupported audio resource stream",
                )?;
                let offset = reader.read_u64()?;
                let size = reader.read_u64()?;
                slices.insert(name.clone(), (offset, size));
            }
            self.audio_slices = slices;
        }
        self.assets.clear();
        self.files.clear();
        self.unpacked = None;
        let _ = fs::remove_file(workspace.join("unity-unpacked"));
        let _ = fs::remove_file(workspace.join("unity-index"));
        Ok(())
    }
}
