use std::collections::{BTreeSet, HashSet};
use std::ffi::{c_void, CString};
use std::fs::{self, File};
use std::io::{BufWriter, Seek, SeekFrom, Write};
use std::os::raw::{c_char, c_int};
use std::path::Path;

use crate::adpcm::{MsAdpcmStreamEncoder, ADPCM_BYTES_PER_CHANNEL};
use crate::control_art::extract_control_art;
use crate::reader::{output_file, put_le, save_file, slice_bytes, Image, MappedFile, Reader};
use crate::unity::{UnityAsset, UnityResources, ASSET_TEXTURE};
use crate::xnb::{
    font_payload, load_atlas, read_atlas_regions, texture_payload, unpack_sprite, write_xnb,
    Region, Regions, TextureFormat,
};
use crate::{
    crc32_bytes, purge_native_heap, require, tml_decode_fsb5_stream, ConvResult, ConversionMode,
    LZ4_compress_default, ProgressReporter, LZ4_MAX_INPUT_SIZE,
};

const TEXTURE_READERS: [&str; 1] = ["Microsoft.Xna.Framework.Content.Texture2DReader"];
const SOUND_READERS: [&str; 1] = ["Microsoft.Xna.Framework.Content.SoundEffectReader"];
const FONT_READERS: [&str; 8] = [
    "ReLogic.Graphics.DynamicSpriteFontReader, ReLogic",
    "Microsoft.Xna.Framework.Content.Texture2DReader",
    "Microsoft.Xna.Framework.Content.ListReader`1[[Microsoft.Xna.Framework.Rectangle, FNA]]",
    "Microsoft.Xna.Framework.Content.ListReader`1[[System.Char, mscorlib]]",
    "Microsoft.Xna.Framework.Content.ListReader`1[[Microsoft.Xna.Framework.Vector3, FNA]]",
    "Microsoft.Xna.Framework.Content.RectangleReader",
    "Microsoft.Xna.Framework.Content.CharReader",
    "Microsoft.Xna.Framework.Content.Vector3Reader",
];

fn setup_id(fsb: &[u8]) -> ConvResult<Option<u32>> {
    require(
        fsb.len() >= 68 && &fsb[..4] == b"FSB5",
        "Invalid FSB5 audio header",
    )?;
    let mut file_header = Reader::with_pos(fsb, 0x18);
    if file_header.read_u32()? != 0x0f {
        return Ok(None);
    }
    let mut reader = Reader::with_pos(fsb, 60);
    let _ = reader.read_u64()?;
    require(
        (reader.bytes[60] & 1) != 0,
        "FSB5 Vorbis setup metadata is missing",
    )?;
    loop {
        let header = reader.read_u32()?;
        let kind = header >> 25;
        let size = ((header >> 1) & 0x00ff_ffff) as usize;
        require(
            size <= reader.bytes.len() - reader.pos,
            "Invalid FSB5 audio metadata",
        )?;
        if kind == 0x0b {
            require(size >= 4, "Empty FSB5 Vorbis setup ID")?;
            return Ok(Some(reader.read_u32()?));
        }
        reader.take(size)?;
        if (header & 1) == 0 {
            break;
        }
    }
    Err("FSB5 Vorbis setup ID is missing".to_string())
}

fn key(name: &str) -> u32 {
    let lowered = name.to_ascii_lowercase();
    crc32_bytes(lowered.as_bytes())
}

struct Required {
    path: String,
    width: i32,
    height: i32,
}

fn read_inventory(path: &Path) -> ConvResult<Vec<Required>> {
    let raw = fs::read_to_string(path).map_err(|_| "Resource inventory is missing".to_string())?;
    let mut result = Vec::new();
    let mut rest = raw.as_str();
    while !rest.is_empty() {
        let nl = rest
            .find('\n')
            .ok_or_else(|| "Invalid resource inventory".to_string())?;
        let line = &rest[..nl];
        rest = &rest[nl + 1..];
        let tab = line
            .find('\t')
            .ok_or_else(|| "Invalid resource inventory".to_string())?;
        let name = &line[..tab];
        let nums = &line[tab + 1..];
        let mut parts = nums.split_ascii_whitespace();
        let width: i32 = parts
            .next()
            .and_then(|s| s.parse().ok())
            .ok_or_else(|| "Invalid resource inventory".to_string())?;
        let height: i32 = parts
            .next()
            .and_then(|s| s.parse().ok())
            .ok_or_else(|| "Invalid resource inventory".to_string())?;
        require(parts.next().is_none(), "Invalid resource inventory")?;
        result.push(Required {
            path: name.to_string(),
            width,
            height,
        });
    }
    require(!result.is_empty(), "Empty resource inventory")?;
    Ok(result)
}

struct Audio {
    channels: i32,
    rate: i32,
    samples: Vec<u8>,
}

impl Audio {
    fn frames(&self) -> u32 {
        (self.samples.len() / ((self.channels as usize) * 2)) as u32
    }
}

struct PcmVecSinkCtx {
    samples: Vec<u8>,
    error: Option<String>,
}

unsafe extern "C" fn pcm_vec_sink(
    pcm: *const u8,
    size: usize,
    _channels: c_int,
    _rate: c_int,
    userdata: *mut c_void,
) -> c_int {
    let ctx = &mut *(userdata as *mut PcmVecSinkCtx);
    if size == 0 {
        return 0;
    }
    if ctx.samples.try_reserve(size).is_err() {
        ctx.error = Some("Out of memory decoding audio".to_string());
        return -1;
    }
    let slice = std::slice::from_raw_parts(pcm, size);
    ctx.samples.extend_from_slice(slice);
    0
}

struct AdpcmMusicSinkCtx<'a, 'b, W: Write> {
    encoder: &'b mut MsAdpcmStreamEncoder<'a, W>,
    error: Option<String>,
}

unsafe extern "C" fn adpcm_music_sink(
    pcm: *const u8,
    size: usize,
    channels: c_int,
    _rate: c_int,
    userdata: *mut c_void,
) -> c_int {
    let ctx = &mut *(userdata as *mut AdpcmMusicSinkCtx<'_, '_, BufWriter<File>>);
    let slice = if size == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(pcm, size)
    };
    match ctx.encoder.feed(slice, channels) {
        Ok(()) => 0,
        Err(e) => {
            ctx.error = Some(e);
            -1
        }
    }
}

fn decode_fsb(workspace: &Path, fsb: &[u8]) -> ConvResult<Audio> {
    let input = workspace.join("clip.fsb");
    save_file(&input, fsb)?;
    let c_input = CString::new(input.to_string_lossy().as_bytes())
        .map_err(|_| "Could not decode FSB5 audio".to_string())?;
    let mut ctx = PcmVecSinkCtx {
        samples: Vec::new(),
        error: None,
    };
    let mut channels: c_int = 0;
    let mut rate: c_int = 0;
    let rc = unsafe {
        tml_decode_fsb5_stream(
            c_input.as_ptr(),
            pcm_vec_sink,
            (&mut ctx as *mut PcmVecSinkCtx).cast(),
            &mut channels,
            &mut rate,
        )
    };
    let _ = fs::remove_file(&input);
    if let Some(err) = ctx.error {
        return Err(err);
    }
    require(rc == 0, "Could not decode FSB5 audio")?;
    require(
        channels > 0
            && !ctx.samples.is_empty()
            && ctx.samples.len() % ((channels as usize) * 2) == 0,
        "Truncated PCM frames",
    )?;
    Ok(Audio {
        channels,
        rate,
        samples: ctx.samples,
    })
}

fn sound_payload(audio: &Audio) -> Vec<u8> {
    let mut output = Vec::with_capacity(40 + audio.samples.len());
    let alignment = (audio.channels as u32) * 2;
    put_le(&mut output, 18, 4);
    put_le(&mut output, 1, 2);
    put_le(&mut output, audio.channels as u64, 2);
    put_le(&mut output, audio.rate as u64, 4);
    put_le(&mut output, (audio.rate as u64) * (alignment as u64), 4);
    put_le(&mut output, alignment as u64, 2);
    put_le(&mut output, 16, 2);
    put_le(&mut output, 0, 2); // PCM WAVEFORMATEX has no extension.
    put_le(&mut output, audio.samples.len() as u64, 4);
    output.extend_from_slice(&audio.samples);
    put_le(&mut output, 0, 4);
    put_le(&mut output, 0, 4);
    put_le(
        &mut output,
        (audio.frames() as u64) * 1000 / (audio.rate as u64),
        4,
    );
    output
}

fn music_order(sound_bank: &[u8]) -> ConvResult<Vec<i32>> {
    let mut bank = Reader::new(sound_bank);
    require(
        bank.read_u32()? == 0x4b42_4453 && bank.read_u16()? == 46 && bank.read_u16()? == 43,
        "Unsupported XACT sound bank",
    )?;
    bank.pos = 19;
    let simple = bank.read_u16()? as usize;
    let complex = bank.read_u16()?;
    bank.pos = 27;
    require(
        simple > 0 && complex == 0 && bank.read_u8()? == 1 && bank.read_u16()? as usize == simple,
        "Expected a single XACT wave bank",
    )?;
    bank.pos = 34;
    let cues = bank.read_u32()? as usize;
    bank.pos += 20;
    let wave_bank = bank.read_u32()? as usize;
    bank.pos += 4;
    let names = bank.read_u32()? as usize;
    let sounds = bank.read_u32()? as usize;
    require(
        wave_bank >= 138
            && wave_bank <= sounds
            && sounds <= cues
            && cues <= names
            && (cues as u64) + 5 * (simple as u64) <= (names as u64)
            && (names as u64) + 6 * (simple as u64) <= (sound_bank.len() as u64),
        "Invalid XACT sound bank offsets",
    )?;
    let mut wave_name = Reader::new(slice_bytes(sound_bank, wave_bank as u64, 64)?);
    require(
        wave_name.c_string()? == "Wave Bank",
        "Unexpected XACT wave bank name",
    )?;

    let mut order = vec![0i32; simple];
    let mut numbers = HashSet::new();
    for i in 0..simple {
        bank.pos = cues + 5 * i;
        require(bank.read_u8()? == 4, "Unsupported XACT cue")?;
        let sound = bank.read_u32()? as usize;
        bank.pos = names + 6 * i;
        let name_offset = bank.read_u32()? as usize;
        require(
            name_offset < sound_bank.len() && sound >= sounds && (sound as u64) + 12 <= cues as u64,
            "Invalid XACT cue offsets",
        )?;
        bank.pos = name_offset;
        let name = bank.c_string()?;
        require(name.starts_with("Music_"), "Unexpected XACT cue name")?;
        let number: i32 = name[6..]
            .parse()
            .map_err(|_| "Invalid XACT music number".to_string())?;
        require(
            number > 0 && numbers.insert(number),
            "Invalid XACT music number",
        )?;
        bank.pos = sound;
        require((bank.read_u8()? & 1) == 0, "Unsupported XACT sound type")?;
        bank.pos = sound + 9;
        let slot = bank.read_u16()? as usize;
        require(
            bank.read_u8()? == 0 && slot < order.len() && order[slot] == 0,
            "Invalid XACT wave slot",
        )?;
        order[slot] = number;
    }
    Ok(order)
}

fn convert_music(
    unity: &UnityResources,
    workspace: &Path,
    content: &Path,
    progress: &mut ProgressReporter<'_>,
    audio_setup_ids: &mut BTreeSet<u32>,
) -> ConvResult<usize> {
    const ALIGNMENT: u64 = 2048;
    const HEADER_SIZE: u64 = 52;
    const BANK_INFO_SIZE: u64 = 96;
    const ENTRY_SIZE: u64 = 24;
    let zeros = [0u8; ALIGNMENT as usize];
    let aligned = |size: u64| ((size + ALIGNMENT - 1) / ALIGNMENT) * ALIGNMENT;

    let settings = MappedFile::open(&workspace.join("TerrariaMusic.xgs"))?;
    let mut settings_reader = Reader::new(settings.bytes());
    require(
        settings.bytes().len() >= 77
            && settings_reader.read_u32()? == 0x4653_4758
            && settings_reader.read_u16()? == 46
            && settings_reader.read_u16()? == 42,
        "Unsupported XACT settings",
    )?;
    let sound_bank = MappedFile::open(&workspace.join("Sound Bank.xsb"))?;
    let tracks = music_order(sound_bank.bytes())?;

    let metadata_end = HEADER_SIZE + BANK_INFO_SIZE + (tracks.len() as u64) * ENTRY_SIZE;
    let data_start = aligned(metadata_end);
    let mut bank = output_file(&content.join("Wave Bank.xwb"))?;
    bank.seek(SeekFrom::Start(data_start))
        .map_err(|e| format!("Failed to seek wave bank: {e}"))?;

    let mut entries = Vec::with_capacity(tracks.len() * ENTRY_SIZE as usize);
    let mut offset = 0u64;
    let input_path = workspace.join("clip.fsb");
    let c_input = CString::new(input_path.to_string_lossy().as_bytes())
        .map_err(|_| "Could not decode FSB5 audio".to_string())?;

    for (i, &track_num) in tracks.iter().enumerate() {
        progress.report("music", i, tracks.len())?;
        let track_res = (|| -> ConvResult<()> {
            let source = unity.audio_by_name(&format!("content/music/music_{track_num}"))?;
            if let Some(id) = setup_id(source)? {
                audio_setup_ids.insert(id);
            }
            save_file(&input_path, source)?;
            let mut channels: c_int = 0;
            let mut rate: c_int = 0;
            let streamed = {
                let mut encoder = MsAdpcmStreamEncoder::new(&mut bank);
                let (rc, sink_err) = {
                    let mut sink = AdpcmMusicSinkCtx {
                        encoder: &mut encoder,
                        error: None,
                    };
                    let rc = unsafe {
                        tml_decode_fsb5_stream(
                            c_input.as_ptr(),
                            adpcm_music_sink,
                            (&mut sink as *mut AdpcmMusicSinkCtx<'_, '_, BufWriter<File>>).cast(),
                            &mut channels,
                            &mut rate,
                        )
                    };
                    (rc, sink.error)
                };
                let _ = fs::remove_file(&input_path);
                if let Some(err) = sink_err {
                    return Err(err);
                }
                require(rc == 0, "Could not decode FSB5 audio")?;
                require(rate > 0 && rate < (1 << 18), "Unsupported XACT sample rate")?;
                encoder.finish()?
            };
            let length = aligned(streamed.encoded_bytes);
            require(
                data_start + offset + length < (1u64 << 32),
                "XACT wave bank size limit exceeded",
            )?;
            const ADPCM_TAG: u32 = 2;
            let format = ADPCM_TAG
                | ((channels as u32) << 2)
                | ((rate as u32) << 5)
                | (((ADPCM_BYTES_PER_CHANNEL as u32) - 22) << 23);
            for field in [
                streamed.frames << 4,
                format,
                offset as u32,
                streamed.encoded_bytes as u32,
                0u32,
                streamed.frames,
            ] {
                put_le(&mut entries, field as u64, 4);
            }
            let pad = (length - streamed.encoded_bytes) as usize;
            bank.write_all(&zeros[..pad])
                .map_err(|e| format!("Failed to write wave bank padding: {e}"))?;
            offset += length;
            Ok(())
        })();
        if let Err(err) = track_res {
            return Err(format!("Music_{track_num}: {err}"));
        }
    }

    let mut metadata = Vec::with_capacity(metadata_end as usize);
    metadata.extend_from_slice(b"WBND");
    for field in [
        46u32,
        44u32,
        HEADER_SIZE as u32,
        BANK_INFO_SIZE as u32,
        (HEADER_SIZE + BANK_INFO_SIZE) as u32,
        entries.len() as u32,
        metadata_end as u32,
        0u32,
        0u32,
        0u32,
        data_start as u32,
        offset as u32,
    ] {
        put_le(&mut metadata, field as u64, 4);
    }
    put_le(&mut metadata, 1, 4);
    put_le(&mut metadata, tracks.len() as u64, 4);
    metadata.extend_from_slice(b"Wave Bank");
    metadata.resize((HEADER_SIZE + 8 + 64) as usize, 0);
    for field in [ENTRY_SIZE as u32, 64u32, ALIGNMENT as u32, 0u32, 0u32, 0u32] {
        put_le(&mut metadata, field as u64, 4);
    }
    metadata.extend_from_slice(&entries);

    bank.seek(SeekFrom::Start(0))
        .and_then(|_| bank.write_all(&metadata))
        .and_then(|_| bank.flush())
        .map_err(|e| format!("Failed to write wave bank header: {e}"))?;
    drop(bank);

    save_file(&content.join("TerrariaMusic.xgs"), settings.bytes())?;
    save_file(&content.join("Sound Bank.xsb"), sound_bank.bytes())?;
    Ok(tracks.len())
}

// The mobile atlas indexes these NPC textures under their town profile names.
const ATLAS_ALIASES: &[(&str, &str)] = &[
    ("Images/NPC_107.xnb", "TownNPCs/GoblinTinkerer_Default.png"),
    ("Images/NPC_108.xnb", "TownNPCs/Wizard_Default.png"),
    (
        "Images/NPC_108_Alt_1.xnb",
        "TownNPCs/Wizard_Default_Party.png",
    ),
    ("Images/NPC_124.xnb", "TownNPCs/Mechanic_Default.png"),
    (
        "Images/NPC_124_Alt_1.xnb",
        "TownNPCs/Mechanic_Default_Party.png",
    ),
    ("Images/NPC_142.xnb", "TownNPCs/Santa_Default.png"),
    (
        "Images/NPC_142_Alt_1.xnb",
        "TownNPCs/Santa_Default_Party.png",
    ),
    ("Images/NPC_160.xnb", "TownNPCs/Truffle_Default.png"),
    ("Images/NPC_17.xnb", "TownNPCs/Merchant_Default.png"),
    ("Images/NPC_178.xnb", "TownNPCs/Steampunker_Default.png"),
    (
        "Images/NPC_178_Alt_1.xnb",
        "TownNPCs/Steampunker_Default_Party.png",
    ),
    (
        "Images/NPC_17_Alt_1.xnb",
        "TownNPCs/Merchant_Default_Party.png",
    ),
    ("Images/NPC_18.xnb", "TownNPCs/Nurse_Default.png"),
    (
        "Images/NPC_18_Alt_1.xnb",
        "TownNPCs/Nurse_Default_Party.png",
    ),
    ("Images/NPC_19.xnb", "TownNPCs/ArmsDealer_Default.png"),
    ("Images/NPC_20.xnb", "TownNPCs/Dryad_Default.png"),
    ("Images/NPC_207.xnb", "TownNPCs/DyeTrader_Default.png"),
    (
        "Images/NPC_207_Alt_1.xnb",
        "TownNPCs/DyeTrader_Default_Party.png",
    ),
    ("Images/NPC_208.xnb", "TownNPCs/PartyGirl_Default.png"),
    ("Images/NPC_209.xnb", "TownNPCs/Cyborg_Default.png"),
    (
        "Images/NPC_209_Alt_1.xnb",
        "TownNPCs/Cyborg_Default_Party.png",
    ),
    ("Images/NPC_22.xnb", "TownNPCs/Guide_Default.png"),
    ("Images/NPC_227.xnb", "TownNPCs/Painter_Default.png"),
    (
        "Images/NPC_227_Alt_1.xnb",
        "TownNPCs/Painter_Default_Party.png",
    ),
    ("Images/NPC_228.xnb", "TownNPCs/WitchDoctor_Default.png"),
    ("Images/NPC_229.xnb", "TownNPCs/Pirate_Default.png"),
    (
        "Images/NPC_229_Alt_1.xnb",
        "TownNPCs/Pirate_Default_Party.png",
    ),
    ("Images/NPC_353.xnb", "TownNPCs/Stylist_Default.png"),
    (
        "Images/NPC_353_Alt_1.xnb",
        "TownNPCs/Stylist_Default_Party.png",
    ),
    (
        "Images/NPC_368.xnb",
        "TownNPCs/TravelingMerchant_Default.png",
    ),
    (
        "Images/NPC_368_Alt_1.xnb",
        "TownNPCs/TravelingMerchant_Default_Party.png",
    ),
    ("Images/NPC_369.xnb", "TownNPCs/Angler_Default.png"),
    (
        "Images/NPC_369_Alt_1.xnb",
        "TownNPCs/Angler_Default_Party.png",
    ),
    ("Images/NPC_37.xnb", "TownNPCs/OldMan_Default.png"),
    (
        "Images/NPC_38_Alt_1.xnb",
        "TownNPCs/Demolitionist_Default_Party.png",
    ),
    ("Images/NPC_441.xnb", "TownNPCs/TaxCollector_Default.png"),
    (
        "Images/NPC_441_Alt_1.xnb",
        "TownNPCs/TaxCollector_Default_Party.png",
    ),
    (
        "Images/NPC_453.xnb",
        "TownNPCs/SkeletonMerchant_Default.png",
    ),
    (
        "Images/NPC_453_Alt_1.xnb",
        "TownNPCs/SkeletonMerchant_Default_Party.png",
    ),
    ("Images/NPC_54.xnb", "TownNPCs/Clothier_Default.png"),
    (
        "Images/NPC_54_Alt_1.xnb",
        "TownNPCs/Clothier_Default_Party.png",
    ),
    ("Images/NPC_588.xnb", "TownNPCs/Golfer_Default.png"),
    (
        "Images/NPC_588_Alt_1.xnb",
        "TownNPCs/Golfer_Default_Party.png",
    ),
    ("Images/NPC_633.xnb", "TownNPCs/BestiaryGirl_Default.png"),
    (
        "Images/NPC_633_Alt_1.xnb",
        "TownNPCs/BestiaryGirl_Default_Transformed.png",
    ),
    (
        "Images/NPC_633_Alt_2.xnb",
        "TownNPCs/BestiaryGirl_Default_Transformed.png",
    ),
    ("Images/NPC_637.xnb", "TownNPCs/Cat_Siamese.png"),
    ("Images/NPC_638.xnb", "TownNPCs/Dog_Labrador.png"),
    ("Images/NPC_656.xnb", "TownNPCs/Bunny_White.png"),
    ("Images/NPC_663.xnb", "TownNPCs/Princess_Default.png"),
    ("Images/NPC_670.xnb", "TownNPCs/SlimeBlue_Default.png"),
    ("Images/NPC_678.xnb", "TownNPCs/SlimeGreen_Default.png"),
    ("Images/NPC_679.xnb", "TownNPCs/SlimeOld_Default.png"),
    ("Images/NPC_680.xnb", "TownNPCs/SlimePurple_Default.png"),
    ("Images/NPC_681.xnb", "TownNPCs/SlimeRainbow_Default.png"),
    ("Images/NPC_682.xnb", "TownNPCs/SlimeRed_Default.png"),
    ("Images/NPC_683.xnb", "TownNPCs/SlimeYellow_Default.png"),
    ("Images/NPC_684.xnb", "TownNPCs/SlimeCopper_Default.png"),
];

const ATLAS_HASH_ALIASES: &[(&str, u32)] = &[
    ("Images/Background_276.xnb", 0xe326_a66f),
    ("Images/NPC_363.xnb", 0xda79_6757),
    ("Images/NPC_365.xnb", 0x5539_92f7),
    ("Images/NPC_373.xnb", 0x1125_b4f2),
    ("Images/NPC_565.xnb", 0x36e9_a7cd),
    ("Images/NPC_567.xnb", 0x4c29_f4ad),
    ("Images/NPC_573.xnb", 0x72f5_81c8),
    ("Images/NPC_577.xnb", 0x8775_2708),
    ("Images/NPC_603.xnb", 0x5e18_abed),
    ("Images/NPC_609.xnb", 0x14a8_b34c),
    ("Images/UI/DisplaySlots_4.xnb", 0xfa94_b98c),
    ("Images/UI/DisplaySlots_5.xnb", 0xbd34_c35c),
];

const UI_ICON_ALIASES: &[(&str, u32)] = &[
    ("Images/UI/ButtonDelete.xnb", 0x0bde_99f1),
    ("Images/UI/ButtonPlay.xnb", 0x9c60_fdad),
    ("Images/UI/ButtonRename.xnb", 0x11a3_5941),
    ("Images/UI/ButtonSeed.xnb", 0xd361_f275),
    ("Images/UI/SearchCancel.xnb", 0x8bbb_7e6a),
];

const BACKGROUND_PALETTE_SOURCES: &[(&str, &str)] = &[
    ("Images/Background_10.xnb", "background_30.png"),
    ("Images/Background_102.xnb", "background_104.png"),
    ("Images/Background_103.xnb", "background_104.png"),
    ("Images/Background_11.xnb", "background_31.png"),
    ("Images/Background_16.xnb", "background_15.png"),
    ("Images/Background_177.xnb", "background_275.png"),
    ("Images/Background_208.xnb", "background_207.png"),
    ("Images/Background_211.xnb", "background_213.png"),
    ("Images/Background_212.xnb", "background_213.png"),
    ("Images/Background_23.xnb", "background_22.png"),
    ("Images/Background_24.xnb", "background_22.png"),
    ("Images/Background_25.xnb", "background_22.png"),
    ("Images/Background_48.xnb", "background_46.png"),
    ("Images/Background_50.xnb", "background_52.png"),
    ("Images/Background_51.xnb", "background_52.png"),
    ("Images/Background_57.xnb", "background_56.png"),
    ("Images/Background_58.xnb", "background_56.png"),
    ("Images/Background_61.xnb", "background_60.png"),
    ("Images/Background_9.xnb", "background_29.png"),
    ("Images/Background_97.xnb", "background_95.png"),
];

fn shared_palette_texture(
    unity: &UnityResources,
    regions: &Regions,
    target: &Region,
    item: &Required,
) -> ConvResult<Image> {
    let background = BACKGROUND_PALETTE_SOURCES
        .iter()
        .find(|&&(dp, _)| dp == item.path);
    let water =
        item.path.starts_with("Images/Misc/water_") && item.width == 48 && item.height == 1360;
    require(background.is_some() || water, "Missing PE atlas image")?;
    let source_name = if water {
        "misc/water_0.png"
    } else {
        background.unwrap().1
    };
    let source = regions.get(&key(source_name));
    require(
        matches!(source, Some(v) if v.len() == 1),
        "Missing or ambiguous shared PE atlas image",
    )?;
    let region = &source.unwrap()[0];
    let indices = unpack_sprite(&unity.texture(unity.get(&region.sheet)?)?, region)?;
    let palette = unity.texture(unity.get(&format!("{}_p", target.sheet))?)?;
    require(
        palette.width == 256
            && palette.height == 1
            && indices.width == item.width
            && target.width * target.divisor == item.width
            && target.height * target.divisor == item.height,
        "Unexpected shared PE atlas dimensions",
    )?;
    let extend_bottom =
        item.path == "Images/Background_208.xnb" && indices.height == 400 && item.height == 464;
    require(
        indices.height == item.height || extend_bottom,
        "Unexpected shared PE atlas height",
    )?;

    let mut result = Image::new(item.width, item.height)?;
    for (idx_px, dst_px) in indices
        .rgba
        .chunks_exact(4)
        .zip(result.rgba.chunks_exact_mut(4))
    {
        let pal_off = palette.offset(idx_px[3] as i32, 0);
        dst_px.copy_from_slice(&palette.rgba[pal_off..pal_off + 4]);
    }
    if extend_bottom {
        let row_bytes = (result.width as usize) * 4;
        let last_off = result.offset(0, indices.height - 1);
        let first_px: [u8; 4] = result.rgba[last_off..last_off + 4].try_into().unwrap();
        for x in 1..result.width {
            let p = last_off + (x as usize) * 4;
            require(
                result.rgba[p..p + 4] == first_px,
                "PE background does not end in a solid row",
            )?;
        }
        let row_copy = result.rgba[last_off..last_off + row_bytes].to_vec();
        for y in indices.height..result.height {
            let dst = result.offset(0, y);
            result.rgba[dst..dst + row_bytes].copy_from_slice(&row_copy);
        }
    }
    Ok(result)
}

fn repack_sunflower(image: &Image) -> ConvResult<Image> {
    const FRAMES: i32 = 19;
    const MOBILE_FRAME_HEIGHT: i32 = 54;
    const TARGET_FRAME_HEIGHT: i32 = 53;
    require(
        image.width == 52 && image.height == 1028,
        "Unexpected PE sunflower frame layout",
    )?;
    let mut result = Image::new(image.width, FRAMES * TARGET_FRAME_HEIGHT)?;
    let check_padding = |row: i32| -> ConvResult<()> {
        for x in 0..image.width {
            require(
                image.rgba[image.offset(x, row) + 3] == 0,
                "PE sunflower frame padding is not transparent",
            )?;
        }
        Ok(())
    };
    let copy_bytes = (image.width as usize) * (TARGET_FRAME_HEIGHT as usize) * 4;
    for frame in 0..FRAMES {
        check_padding(frame * MOBILE_FRAME_HEIGHT)?;
        let src = image.offset(0, frame * MOBILE_FRAME_HEIGHT + 1);
        let dst = result.offset(0, frame * TARGET_FRAME_HEIGHT);
        result.rgba[dst..dst + copy_bytes].copy_from_slice(&image.rgba[src..src + copy_bytes]);
    }
    for row in (FRAMES * MOBILE_FRAME_HEIGHT)..image.height {
        check_padding(row)?;
    }
    Ok(result)
}

const MINIMAP_LAYOUTS: &[(&str, [i32; 4], [i32; 4])] = &[
    ("Default", [20, 18, 252, 160], [8, 14, 240, 246]),
    ("Golden", [18, 16, 254, 162], [8, 8, 244, 244]),
    ("Leaf", [26, 22, 246, 160], [22, 22, 246, 250]),
    ("Remix", [20, 18, 252, 160], [10, 10, 242, 242]),
    ("Retro", [20, 18, 252, 160], [10, 10, 242, 242]),
    ("Sticks", [22, 20, 250, 160], [12, 12, 240, 242]),
    ("StoneGold", [18, 16, 254, 160], [12, 12, 248, 248]),
    ("TwigLeaf", [20, 20, 252, 152], [32, 20, 246, 242]),
    ("Valkyrie", [20, 24, 252, 160], [10, 16, 242, 242]),
];

fn fit_slices(
    image: &Image,
    width: i32,
    height: i32,
    source_opening: [i32; 4],
    target_opening: [i32; 4],
) -> ConvResult<Image> {
    let src_x = [0, source_opening[0], source_opening[2], image.width];
    let src_y = [0, source_opening[1], source_opening[3], image.height];
    let dst_x = [0, target_opening[0], target_opening[2], width];
    let dst_y = [0, target_opening[1], target_opening[3], height];
    require(
        src_x[2] < image.width && src_y[2] < image.height && dst_x[2] < width && dst_y[2] < height,
        "Unexpected sliced texture dimensions",
    )?;
    let mut result = Image::new(width, height)?;
    let sample = |pos: i32, src: [i32; 4], dst: [i32; 4]| -> i32 {
        let seg = if pos < dst[1] {
            0
        } else if pos < dst[2] {
            1
        } else {
            2
        };
        src[seg] + (pos - dst[seg]) * (src[seg + 1] - src[seg]) / (dst[seg + 1] - dst[seg])
    };
    for y in 0..height {
        let sy = sample(y, src_y, dst_y);
        for x in 0..width {
            let sx = sample(x, src_x, dst_x);
            let s = image.offset(sx, sy);
            let d = result.offset(x, y);
            result.rgba[d..d + 4].copy_from_slice(&image.rgba[s..s + 4]);
        }
    }
    Ok(result)
}

fn fit_icon(image: &Image, width: i32, height: i32) -> ConvResult<Image> {
    let mut result = Image::new(width, height)?;
    let scale = 1.0f64
        .min((width as f64) / (image.width as f64))
        .min((height as f64) / (image.height as f64));
    let icon_width = (((image.width as f64) * scale) as i32).max(1);
    let icon_height = (((image.height as f64) * scale) as i32).max(1);
    let left = (width - icon_width) / 2;
    let top = (height - icon_height) / 2;
    for y in 0..icon_height {
        let sy = (2 * y + 1) * image.height / (2 * icon_height);
        for x in 0..icon_width {
            let sx = (2 * x + 1) * image.width / (2 * icon_width);
            let s = image.offset(sx, sy);
            let d = result.offset(left + x, top + y);
            result.rgba[d..d + 4].copy_from_slice(&image.rgba[s..s + 4]);
        }
    }
    Ok(result)
}

fn fit_bestiary_stat(image: &Image, width: i32, height: i32) -> ConvResult<Image> {
    let mut result = Image::new(width, height)?;
    let icon = fit_icon(image, 30, height)?;
    let copy_bytes = (icon.width as usize) * 4;
    for y in 0..height {
        let s = icon.offset(0, y);
        let d = result.offset(0, y);
        result.rgba[d..d + copy_bytes].copy_from_slice(&icon.rgba[s..s + copy_bytes]);
    }
    Ok(result)
}

fn is_panel(path: &str) -> bool {
    matches!(
        path,
        "Images/Chat_Back.xnb" | "Images/HairStyleBack.xnb" | "Images/ClothesStyleBack.xnb"
    )
}

fn is_map_mode_icon(path: &str) -> bool {
    path.len() == "Images/Map_0.xnb".len()
        && path.starts_with("Images/Map_")
        && matches!(path.as_bytes()[11], b'0'..=b'7')
}

fn is_minimap_zoom_button(path: &str) -> bool {
    path.starts_with("Images/UI/Minimap/")
        && (path.ends_with("/MinimapButton_ZoomIn.xnb")
            || path.ends_with("/MinimapButton_ZoomOut.xnb"))
}

struct CanvasAdjustment {
    path: &'static str,
    source_width: i32,
    source_height: i32,
    target_width: i32,
    target_height: i32,
    x: i32,
    y: i32,
    pixel_crc: u32,
}

const CANVAS_ADJUSTMENTS: &[CanvasAdjustment] = &[
    CanvasAdjustment {
        path: "Images/Glow_110.xnb",
        source_width: 50,
        source_height: 252,
        target_width: 64,
        target_height: 252,
        x: 12,
        y: 0,
        pixel_crc: 0x6575_96e9,
    },
    CanvasAdjustment {
        path: "Images/Glow_95.xnb",
        source_width: 28,
        source_height: 28,
        target_width: 32,
        target_height: 32,
        x: 2,
        y: 2,
        pixel_crc: 0x7711_81c3,
    },
    CanvasAdjustment {
        path: "Images/Tiles_552.xnb",
        source_width: 214,
        source_height: 36,
        target_width: 208,
        target_height: 36,
        x: 0,
        y: 0,
        pixel_crc: 0x49d4_74e8,
    },
];

fn adjusted_texture(item: &Required, image: &Image, format: TextureFormat) -> ConvResult<Vec<u8>> {
    let rule = CANVAS_ADJUSTMENTS
        .iter()
        .find(|r| r.path == item.path)
        .filter(|r| {
            image.width == r.source_width
                && image.height == r.source_height
                && item.width == r.target_width
                && item.height == r.target_height
        })
        .ok_or_else(|| "Unexpected texture dimensions".to_string())?;

    let mut canvas = Image::new(item.width, item.height)?;
    let copy_w = image.width.min(canvas.width - rule.x);
    let copy_h = image.height.min(canvas.height - rule.y);
    let row_bytes = (copy_w as usize) * 4;
    for y in 0..copy_h {
        let s = image.offset(0, y);
        let d = canvas.offset(rule.x, y + rule.y);
        canvas.rgba[d..d + row_bytes].copy_from_slice(&image.rgba[s..s + row_bytes]);
    }
    let pixel_bytes = canvas.rgba.len();
    let payload = texture_payload(canvas, format);
    let pixels = &payload[payload.len() - pixel_bytes..];
    require(
        crc32_bytes(pixels) == rule.pixel_crc,
        "Adjusted texture pixels differ from the target profile",
    )?;
    Ok(payload)
}

struct TexturePack {
    data: BufWriter<File>,
    index: BufWriter<File>,
    compressed: Vec<u8>,
    offset: u64,
}

impl TexturePack {
    fn open(output: &Path) -> ConvResult<Self> {
        Ok(Self {
            data: output_file(&output.join("textures.bin"))?,
            index: output_file(&output.join("textures.tsv"))?,
            compressed: Vec::new(),
            offset: 0,
        })
    }

    fn add(&mut self, item: &Required, raw: &[u8]) -> ConvResult<()> {
        require(
            item.width > 0
                && item.height > 0
                && raw.len() as u64 == 12 + (item.width as u64) * (item.height as u64) * 4
                && raw.len() <= LZ4_MAX_INPUT_SIZE,
            "Invalid raw texture length",
        )?;
        require(
            item.path.ends_with(".xnb")
                && !item
                    .path
                    .bytes()
                    .any(|b| matches!(b, b'\t' | b'\r' | b'\n')),
            "Invalid texture inventory path",
        )?;
        self.compressed.resize(raw.len() - 1, 0);
        let size = unsafe {
            LZ4_compress_default(
                raw.as_ptr() as *const c_char,
                self.compressed.as_mut_ptr() as *mut c_char,
                raw.len() as c_int,
                self.compressed.len() as c_int,
            )
        };
        let record = if size > 0 {
            &self.compressed[..size as usize]
        } else {
            raw
        };
        self.data
            .write_all(record)
            .map_err(|e| format!("Failed to write texture pack: {e}"))?;
        let stem = &item.path[..item.path.len() - 4];
        writeln!(
            self.index,
            "{stem}\t{}\t{}\t{}",
            self.offset,
            record.len(),
            raw.len()
        )
        .map_err(|e| format!("Failed to write texture pack index: {e}"))?;
        self.offset += record.len() as u64;
        Ok(())
    }

    fn close(mut self) -> ConvResult<()> {
        self.data
            .flush()
            .and_then(|_| self.index.flush())
            .map_err(|e| format!("Failed to close texture pack: {e}"))
    }
}

fn replace_ext_png(rel: &str) -> String {
    let slash = rel.rfind('/').map(|i| i + 1).unwrap_or(0);
    if let Some(dot) = rel[slash..].rfind('.') {
        format!("{}.png", &rel[..slash + dot])
    } else {
        format!("{rel}.png")
    }
}

fn filename_part(rel: &str) -> &str {
    match rel.rfind('/') {
        Some(idx) => &rel[idx + 1..],
        None => rel,
    }
}

fn resolve_entries<'a>(
    unity: &UnityResources,
    regions: &'a Regions,
    item: &Required,
) -> Option<&'a Vec<Region>> {
    let rel_png = replace_ext_png(&item.path[7..]);
    let mut entries = regions
        .get(&key(&rel_png))
        .or_else(|| regions.get(&key(filename_part(&rel_png))));

    let has_sheet = entries.map_or(false, |list| {
        list.iter().any(|r| unity.assets.contains_key(&r.sheet))
    });
    if !has_sheet {
        if let Some(&(_, sprite_hash)) = ATLAS_HASH_ALIASES.iter().find(|&&(dp, _)| dp == item.path)
        {
            if let Some(alt) = regions.get(&sprite_hash) {
                entries = Some(alt);
            }
        }
    }
    if entries.is_none() {
        if let Some(&(_, mobile_path)) = ATLAS_ALIASES.iter().find(|&&(dp, _)| dp == item.path) {
            entries = regions
                .get(&key(mobile_path))
                .or_else(|| regions.get(&key(filename_part(mobile_path))));
        }
    }
    if entries.is_none() && is_map_mode_icon(&item.path) {
        let state = (item.path.as_bytes()[11] - b'0') as i32;
        if state % 4 == 2 {
            let h = if state < 4 { 0xd2a2_c6bb } else { 0xd2d1_d2bc };
            entries = regions.get(&h);
        } else if state % 4 == 0 {
            entries = regions.get(&0x8098_7346);
        }
    }
    if entries.is_none() && is_minimap_zoom_button(&item.path) {
        let h = if item.path.ends_with("/MinimapButton_ZoomIn.xnb") {
            0xb0ab_9470
        } else {
            0xc5ab_9c74
        };
        entries = regions.get(&h);
    }
    if entries.is_none() {
        if let Some(&(_, sprite_hash)) = UI_ICON_ALIASES.iter().find(|&&(dp, _)| dp == item.path) {
            entries = regions.get(&sprite_hash);
        }
    }
    entries
}

pub fn convert(
    workspace: &Path,
    output: &Path,
    progress: &mut ProgressReporter<'_>,
    mode: ConversionMode,
) -> ConvResult<String> {
    let packing = mode == ConversionMode::TexturePack;
    let mut required = read_inventory(&workspace.join("inventory.tsv"))?;
    if mode != ConversionMode::Legacy {
        required.retain(|item| item.path.starts_with("Images/") == packing);
    }
    if packing {
        require(!required.is_empty(), "Texture inventory is empty")?;
    }

    let content = output.join("Content");
    fs::create_dir_all(if packing { output } else { &content })
        .map_err(|e| format!("Could not create output directory: {e}"))?;

    let mut unity = UnityResources::open(workspace, progress, !packing)?;
    let mut regions = read_atlas_regions(&unity)?;

    let control_recipes = workspace.join("control-recipes");
    let mut control_sprites = 0i32;
    if !packing && control_recipes.is_file() {
        control_sprites = extract_control_art(
            &unity,
            &regions,
            &control_recipes,
            &output.join("mobile-controls"),
        )?;
        purge_native_heap();
    }

    // Group image items by their atlas sheet so every sheet is decoded once with minimal RAM.
    let mut sheet_keys: Vec<&str> = vec![""; required.len()];
    for (i, item) in required.iter().enumerate() {
        if !item.path.starts_with("Images/") {
            continue;
        }
        let mobile = format!(
            "content/{}",
            item.path[..item.path.len() - 4].to_ascii_lowercase()
        );
        if matches!(unity.assets.get(&mobile), Some(a) if a.asset_type == ASSET_TEXTURE) {
            continue;
        }
        let Some(entries) = resolve_entries(&unity, &regions, item) else {
            continue;
        };
        let mut chosen: Option<&Region> = None;
        for region in entries {
            if entries.len() > 1
                && (region.width * region.divisor != item.width
                    || region.height * region.divisor != item.height)
            {
                continue;
            }
            if chosen.is_some() {
                chosen = None;
                break;
            }
            chosen = Some(region);
        }
        if let Some(ch) = chosen {
            if unity.assets.contains_key(&ch.sheet) {
                sheet_keys[i] = ch.sheet.as_str();
            }
        }
    }

    let mut order: Vec<usize> = (0..required.len()).collect();
    order.sort_by(|&a, &b| sheet_keys[a].cmp(sheet_keys[b]));

    const MAX_SHEET_CACHE_BYTES: usize = 64 * 1024 * 1024;
    let mut sheets: Vec<(String, Image)> = Vec::new();
    let mut sheets_bytes = 0usize;

    let mut images = 0i32;
    let mut sounds = 0i32;
    let mut fonts = 0i32;
    let mut pack = if packing {
        Some(TexturePack::open(output)?)
    } else {
        None
    };
    let format = if packing {
        TextureFormat::RawImage
    } else {
        TextureFormat::Xnb
    };
    let mut silent_item_sounds: Vec<i32> = Vec::new();

    for (step, &item_idx) in order.iter().enumerate() {
        progress.report("assets", step, order.len())?;
        let item = &required[item_idx];
        let mobile = format!(
            "content/{}",
            item.path[..item.path.len() - 4].to_ascii_lowercase()
        );
        let asset: Option<UnityAsset> = unity.assets.get(&mobile).copied();

        let item_res = (|| -> ConvResult<()> {
            if item.path.starts_with("Images/") {
                let mut image = if matches!(asset, Some(a) if a.asset_type == ASSET_TEXTURE) {
                    unity.texture(&asset.unwrap())?
                } else {
                    let entries = resolve_entries(&unity, &regions, item);
                    if entries.is_none() && is_map_mode_icon(&item.path) {
                        let state = (item.path.as_bytes()[11] - b'0') as i32;
                        if state % 4 == 1 {
                            load_atlas(&unity, "content/images/ui/minimapdefault/hideminimap")?
                        } else if state % 4 == 3 {
                            load_atlas(&unity, "content/images/ui/minimapdefault/showminimap")?
                        } else {
                            return Err("No atlas entry".to_string());
                        }
                    } else {
                        let entries = entries.ok_or_else(|| "No atlas entry".to_string())?;
                        let mut chosen: Option<&Region> = None;
                        for region in entries {
                            if entries.len() > 1
                                && (region.width * region.divisor != item.width
                                    || region.height * region.divisor != item.height)
                            {
                                continue;
                            }
                            require(chosen.is_none(), "Ambiguous atlas entry")?;
                            chosen = Some(region);
                        }
                        let chosen = chosen.ok_or_else(|| "No matching atlas entry".to_string())?;
                        if !unity.assets.contains_key(&chosen.sheet) {
                            shared_palette_texture(&unity, &regions, chosen, item)?
                        } else {
                            if let Some(pos) =
                                sheets.iter().position(|(name, _)| name == &chosen.sheet)
                            {
                                let entry = sheets.remove(pos);
                                sheets.insert(0, entry);
                            } else {
                                while !sheets.is_empty()
                                    && (sheets.len() >= 2 || sheets_bytes >= MAX_SHEET_CACHE_BYTES)
                                {
                                    let popped = sheets.pop().unwrap();
                                    sheets_bytes -= popped.1.rgba.len();
                                }
                                let loaded = load_atlas(&unity, &chosen.sheet)?;
                                let loaded_bytes = loaded.rgba.len();
                                while !sheets.is_empty()
                                    && sheets_bytes + loaded_bytes > MAX_SHEET_CACHE_BYTES
                                {
                                    let popped = sheets.pop().unwrap();
                                    sheets_bytes -= popped.1.rgba.len();
                                }
                                sheets.insert(0, (chosen.sheet.clone(), loaded));
                                sheets_bytes += loaded_bytes;
                            }
                            unpack_sprite(&sheets[0].1, chosen)?
                        }
                    }
                };

                if item.path == "Images/UI/Sunflower_Loading.xnb"
                    && item.width == 52
                    && item.height == 1007
                    && image.height != item.height
                {
                    image = repack_sunflower(&image)?;
                }
                if item.width == 22
                    && item.height == 22
                    && image.width == 32
                    && image.height == 32
                    && matches!(
                        item.path.as_str(),
                        "Images/UI/ButtonCloudActive.xnb"
                            | "Images/UI/ButtonCloudInactive.xnb"
                            | "Images/UI/ButtonFavoriteActive.xnb"
                            | "Images/UI/ButtonFavoriteInactive.xnb"
                    )
                {
                    image = fit_icon(&image, item.width, item.height)?;
                }
                if image.width != item.width || image.height != item.height {
                    let path = item.path.as_str();
                    if is_map_mode_icon(path)
                        || is_minimap_zoom_button(path)
                        || UI_ICON_ALIASES.iter().any(|&(dp, _)| dp == path)
                    {
                        image = fit_icon(&image, item.width, item.height)?;
                    } else if is_panel(path) && image.width == 32 && image.height == 32 {
                        image = fit_slices(
                            &image,
                            item.width,
                            item.height,
                            [8, 8, 24, 24],
                            [8, 8, item.width - 8, item.height - 8],
                        )?;
                    } else if path.starts_with("Images/UI/Bestiary/Stat_")
                        && image.width == 32
                        && image.height == 32
                        && item.height == 31
                        && (item.width == 47 || item.width == 96)
                    {
                        image = fit_bestiary_stat(&image, item.width, item.height)?;
                    } else if path == "Images/UI/Bestiary/Portrait_Front.xnb"
                        && image.width == 16
                        && image.height == 16
                        && item.width == 193
                        && item.height == 112
                    {
                        image = fit_slices(
                            &image,
                            item.width,
                            item.height,
                            [4, 4, 12, 12],
                            [4, 4, item.width - 4, item.height - 4],
                        )?;
                    } else if path.starts_with("Images/UI/Minimap/")
                        && path.ends_with("/MinimapFrame.xnb")
                        && image.width == 272
                        && image.height == 180
                    {
                        let rest = &path[18..];
                        let slash = rest
                            .find('/')
                            .ok_or_else(|| "Unknown minimap theme".to_string())?;
                        let theme = &rest[..slash];
                        let &(_, mobile_opening, target_opening) = MINIMAP_LAYOUTS
                            .iter()
                            .find(|&&(name, _, _)| name == theme)
                            .ok_or_else(|| "Unknown minimap theme".to_string())?;
                        image = fit_slices(
                            &image,
                            item.width,
                            item.height,
                            mobile_opening,
                            target_opening,
                        )?;
                    }
                }

                let payload = if image.width == item.width && image.height == item.height {
                    texture_payload(image, format)
                } else {
                    adjusted_texture(item, &image, format)?
                };
                if let Some(ref mut tp) = pack {
                    tp.add(item, &payload)?;
                } else {
                    write_xnb(&content.join(&item.path), &TEXTURE_READERS, &payload, true)?;
                }
                images += 1;
            } else if item.path.starts_with("Sounds/") {
                let audio = if let Some(a) = asset {
                    decode_fsb(workspace, unity.audio(&a)?)?
                } else {
                    const ITEM_PREFIX: &str = "content/sounds/item_";
                    if !mobile.starts_with(ITEM_PREFIX) {
                        return Err(format!("Missing Unity asset: {mobile}"));
                    }
                    let number: i32 = mobile[ITEM_PREFIX.len()..]
                        .parse()
                        .map_err(|_| format!("Missing Unity asset: {mobile}"))?;
                    if !(199..=210).contains(&number) {
                        return Err(format!("Missing Unity asset: {mobile}"));
                    }
                    silent_item_sounds.push(number);
                    Audio {
                        channels: 1,
                        rate: 22_050,
                        samples: vec![0u8; 220 * 2],
                    }
                };
                write_xnb(
                    &content.join(&item.path),
                    &SOUND_READERS,
                    &sound_payload(&audio),
                    false,
                )?;
                sounds += 1;
            } else {
                let payload = font_payload(&unity, &mobile)?;
                write_xnb(&content.join(&item.path), &FONT_READERS, &payload, true)?;
                fonts += 1;
            }
            Ok(())
        })();

        if let Err(err) = item_res {
            return Err(format!("{}: {err}", item.path));
        }
    }

    sheets.clear();
    sheets.shrink_to_fit();
    regions.clear();
    regions.shrink_to_fit();
    unity.release_unpacked(workspace)?;
    purge_native_heap();

    if let Some(tp) = pack {
        tp.close()?;
        return Ok(format!(
            "{{\"complete\":true,\"converted\":{{\"Images\":{images}}}}}"
        ));
    }

    let mut audio_setup_ids = BTreeSet::new();
    let tracks = convert_music(&unity, workspace, &content, progress, &mut audio_setup_ids)?;

    let mut report = format!(
        "{{\"complete\":true,\"missing\":[],\"required_files\":{},\"converted\":{{\"Images\":{images},\"Sounds\":{sounds},\"Fonts\":{fonts}}},\"music_tracks_from_apk\":{tracks},\"control_sprites\":{control_sprites},\"fallback_textures\":[],\"silent_item_sounds\":[",
        required.len() + 3
    );
    for (i, num) in silent_item_sounds.iter().enumerate() {
        if i > 0 {
            report.push(',');
        }
        report.push_str(&num.to_string());
    }
    report.push_str("],\"vorbis_setup_ids\":[");
    for (i, id) in audio_setup_ids.iter().enumerate() {
        if i > 0 {
            report.push(',');
        }
        report.push_str(&id.to_string());
    }
    report.push_str("]}\n");

    save_file(&output.join("conversion-report.json"), report.as_bytes())?;
    Ok(report)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn path_helpers_match_filesystem_behavior() {
        assert_eq!(replace_ext_png("NPC_107.xnb"), "NPC_107.png");
        assert_eq!(replace_ext_png("UI/ButtonPlay.xnb"), "UI/ButtonPlay.png");
        assert_eq!(filename_part("UI/ButtonPlay.png"), "ButtonPlay.png");
        assert_eq!(filename_part("NPC_107.png"), "NPC_107.png");
        assert!(is_map_mode_icon("Images/Map_0.xnb"));
        assert!(is_map_mode_icon("Images/Map_7.xnb"));
        assert!(!is_map_mode_icon("Images/Map_8.xnb"));
        assert!(is_minimap_zoom_button(
            "Images/UI/Minimap/Default/MinimapButton_ZoomIn.xnb"
        ));
        assert!(is_panel("Images/Chat_Back.xnb"));
    }
}
