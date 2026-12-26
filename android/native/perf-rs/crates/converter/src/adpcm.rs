use std::io::Write;

use crate::reader::put_le;
use crate::{require, ConvResult};

// Terraria's PC streaming wave bank uses 70 bytes per channel per block.
pub const ADPCM_BYTES_PER_CHANNEL: usize = 70;
pub const ADPCM_FRAMES_PER_BLOCK: usize = (ADPCM_BYTES_PER_CHANNEL - 6) * 2; // 128

const COEFF1: [i32; 7] = [256, 512, 0, 192, 240, 460, 392];
const COEFF2: [i32; 7] = [0, -256, 0, 64, 0, -208, -232];
const ADAPT: [i32; 16] = [
    230, 230, 230, 230, 307, 409, 512, 614, 768, 614, 512, 409, 307, 230, 230, 230,
];

#[inline]
fn prediction(predictor: usize, previous: i32, older: i32) -> i32 {
    (previous * COEFF1[predictor] + older * COEFF2[predictor]) / 256
}

struct Channel {
    samples: [i32; ADPCM_FRAMES_PER_BLOCK],
    predictor: usize,
    delta: i32,
    previous: i32,
    older: i32,
}

impl Channel {
    fn new() -> Self {
        Self {
            samples: [0; ADPCM_FRAMES_PER_BLOCK],
            predictor: 0,
            delta: 16,
            previous: 0,
            older: 0,
        }
    }

    fn start(&mut self) {
        const PROBE: usize = 16;
        let mut best = i32::MAX;
        for candidate in 0..COEFF1.len() {
            let mut error = 0i32;
            for i in 2..PROBE {
                error += (self.samples[i]
                    - prediction(candidate, self.samples[i - 1], self.samples[i - 2]))
                .abs();
            }
            if error < best {
                best = error;
                self.predictor = candidate;
            }
        }
        self.delta = (best / (2 * (PROBE as i32 - 2))).clamp(16, 32767);
        self.older = self.samples[0];
        self.previous = self.samples[1];
    }

    fn encode(&mut self, index: usize) -> u8 {
        let predicted = prediction(self.predictor, self.previous, self.older);
        let residual = self.samples[index] - predicted;
        let half = if residual < 0 {
            -self.delta / 2
        } else {
            self.delta / 2
        };
        let code = ((residual + half) / self.delta).clamp(-8, 7);
        self.older = self.previous;
        self.previous = (predicted + code * self.delta).clamp(-32768, 32767);
        let nibble = (code & 15) as usize;
        // FAudio stores the adapted delta as a signed 16-bit value.
        let raw_delta = (ADAPT[nibble] * self.delta / 256) as u16 as i16 as i32;
        self.delta = raw_delta.max(16);
        nibble as u8
    }
}

fn encode_block(pcm: &[u8], frames: usize, start: usize, channels: usize, output: &mut Vec<u8>) {
    let mut state = [Channel::new(), Channel::new()];
    for position in 0..ADPCM_FRAMES_PER_BLOCK {
        let frame = (start + position).min(frames - 1);
        for channel in 0..channels {
            let index = 2 * (frame * channels + channel);
            let sample = u16::from_le_bytes([pcm[index], pcm[index + 1]]) as i16 as i32;
            state[channel].samples[position] = sample;
        }
    }
    for ch in &mut state[..channels] {
        ch.start();
        output.push(ch.predictor as u8);
    }
    for ch in &state[..channels] {
        put_le(output, (ch.delta as i16 as u16) as u64, 2);
    }
    for ch in &state[..channels] {
        put_le(output, (ch.previous as i16 as u16) as u64, 2);
    }
    for ch in &state[..channels] {
        put_le(output, (ch.older as i16 as u16) as u64, 2);
    }
    if channels == 2 {
        for i in 2..ADPCM_FRAMES_PER_BLOCK {
            let hi = state[0].encode(i);
            let lo = state[1].encode(i);
            output.push((hi << 4) | lo);
        }
    } else {
        let mut i = 2;
        while i < ADPCM_FRAMES_PER_BLOCK {
            let hi = state[0].encode(i);
            let lo = state[0].encode(i + 1);
            output.push((hi << 4) | lo);
            i += 2;
        }
    }
}

pub struct AdpcmStreamResult {
    pub encoded_bytes: u64,
    pub frames: u32,
}

pub struct MsAdpcmStreamEncoder<'a, W: Write> {
    output: &'a mut W,
    channels: usize,
    pending: [u8; ADPCM_FRAMES_PER_BLOCK * 4],
    pending_bytes: usize,
    out_buf: Vec<u8>,
    written_bytes: u64,
    total_blocks: u64,
}

impl<'a, W: Write> MsAdpcmStreamEncoder<'a, W> {
    pub fn new(output: &'a mut W) -> Self {
        Self {
            output,
            channels: 0,
            pending: [0u8; ADPCM_FRAMES_PER_BLOCK * 4],
            pending_bytes: 0,
            out_buf: Vec::with_capacity(64 * 1024),
            written_bytes: 0,
            total_blocks: 0,
        }
    }

    fn flush_out(&mut self) -> ConvResult<()> {
        if self.out_buf.is_empty() {
            return Ok(());
        }
        self.output
            .write_all(&self.out_buf)
            .map_err(|e| format!("Failed to write ADPCM audio: {e}"))?;
        self.written_bytes += self.out_buf.len() as u64;
        self.out_buf.clear();
        Ok(())
    }

    pub fn feed(&mut self, pcm: &[u8], ch: i32) -> ConvResult<()> {
        require(ch == 1 || ch == 2, "Invalid PCM data for ADPCM")?;
        let ch = ch as usize;
        if self.channels == 0 {
            self.channels = ch;
        } else {
            require(self.channels == ch, "Mismatched PCM channels")?;
        }

        let block_bytes = ADPCM_FRAMES_PER_BLOCK * self.channels * 2;
        let mut pos = 0usize;
        while pos < pcm.len() {
            if self.pending_bytes == 0 && pcm.len() - pos >= block_bytes {
                let full_blocks = (pcm.len() - pos) / block_bytes;
                let full_frames = full_blocks * ADPCM_FRAMES_PER_BLOCK;
                let slice_view = &pcm[pos..pos + full_blocks * block_bytes];
                let mut start = 0usize;
                while start < full_frames {
                    encode_block(
                        slice_view,
                        full_frames,
                        start,
                        self.channels,
                        &mut self.out_buf,
                    );
                    self.total_blocks += 1;
                    if self.out_buf.len() >= 60 * 1024 {
                        self.flush_out()?;
                    }
                    start += ADPCM_FRAMES_PER_BLOCK;
                }
                pos += full_blocks * block_bytes;
                continue;
            }
            let take = (block_bytes - self.pending_bytes).min(pcm.len() - pos);
            self.pending[self.pending_bytes..self.pending_bytes + take]
                .copy_from_slice(&pcm[pos..pos + take]);
            self.pending_bytes += take;
            pos += take;
            if self.pending_bytes == block_bytes {
                encode_block(
                    &self.pending[..block_bytes],
                    ADPCM_FRAMES_PER_BLOCK,
                    0,
                    self.channels,
                    &mut self.out_buf,
                );
                self.pending_bytes = 0;
                self.total_blocks += 1;
                if self.out_buf.len() >= 60 * 1024 {
                    self.flush_out()?;
                }
            }
        }
        Ok(())
    }

    pub fn finish(mut self) -> ConvResult<AdpcmStreamResult> {
        require(
            self.channels == 1 || self.channels == 2,
            "Invalid PCM data for ADPCM",
        )?;
        let frame_bytes = self.channels * 2;
        if self.pending_bytes > 0 {
            require(
                self.pending_bytes % frame_bytes == 0,
                "Truncated PCM frames",
            )?;
            let frames_in_block = self.pending_bytes / frame_bytes;
            encode_block(
                &self.pending[..self.pending_bytes],
                frames_in_block,
                0,
                self.channels,
                &mut self.out_buf,
            );
            self.pending_bytes = 0;
            self.total_blocks += 1;
        }
        self.flush_out()?;
        let encoded_frames = self.total_blocks * (ADPCM_FRAMES_PER_BLOCK as u64);
        require(
            self.total_blocks > 0 && encoded_frames < (1u64 << 28),
            "XACT ADPCM track exceeds the sample limit",
        )?;
        Ok(AdpcmStreamResult {
            encoded_bytes: self.written_bytes,
            frames: encoded_frames as u32,
        })
    }
}

pub fn encode_ms_adpcm(pcm: &[u8], channels: i32) -> ConvResult<Vec<u8>> {
    require(
        (channels == 1 || channels == 2)
            && !pcm.is_empty()
            && pcm.len() % (2 * channels as usize) == 0,
        "Invalid PCM data for ADPCM",
    )?;
    let ch = channels as usize;
    let frames = pcm.len() / (2 * ch);
    let blocks = (frames + ADPCM_FRAMES_PER_BLOCK - 1) / ADPCM_FRAMES_PER_BLOCK;
    let mut output = Vec::with_capacity(blocks * ADPCM_BYTES_PER_CHANNEL * ch);
    let mut start = 0usize;
    while start < frames {
        encode_block(pcm, frames, start, ch, &mut output);
        start += ADPCM_FRAMES_PER_BLOCK;
    }
    Ok(output)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_stereo_block_to_exact_140_bytes() {
        let mut pcm = Vec::with_capacity(ADPCM_FRAMES_PER_BLOCK * 4);
        for i in 0..ADPCM_FRAMES_PER_BLOCK {
            let s = ((i as i16).wrapping_mul(123)) as i16;
            pcm.extend_from_slice(&s.to_le_bytes());
            pcm.extend_from_slice(&(-s).to_le_bytes());
        }
        let encoded = encode_ms_adpcm(&pcm, 2).unwrap();
        assert_eq!(encoded.len(), ADPCM_BYTES_PER_CHANNEL * 2);

        let mut streamed = Vec::new();
        let mut enc = MsAdpcmStreamEncoder::new(&mut streamed);
        enc.feed(&pcm[..100], 2).unwrap();
        enc.feed(&pcm[100..], 2).unwrap();
        let res = enc.finish().unwrap();
        assert_eq!(res.encoded_bytes as usize, encoded.len());
        assert_eq!(res.frames as usize, ADPCM_FRAMES_PER_BLOCK);
        assert_eq!(streamed, encoded);
    }
}
