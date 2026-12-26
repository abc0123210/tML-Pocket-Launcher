use std::cmp::Reverse;
use std::collections::BinaryHeap;
use std::os::raw::{c_char, c_int};

use crate::reader::{put_le, Reader};
use crate::{require, ConvResult, LZ4_compressBound, LZ4_compress_default};

// FNA reads independent bit frames with a 64 KiB LZX window and shared trees.
const FRAME_SIZE: usize = 32_768;
const MAIN_SYMBOLS: usize = 512;
const LENGTH_SYMBOLS: usize = 249;

#[inline]
const fn bit_width(x: u32) -> usize {
    (32 - x.leading_zeros()) as usize
}

struct BitWriter {
    data: Vec<u8>,
    pending: u64,
    used: usize,
}

impl BitWriter {
    fn new() -> Self {
        Self {
            data: Vec::new(),
            pending: 0,
            used: 0,
        }
    }

    #[inline]
    fn bits(&mut self, value: u32, count: usize) {
        if count == 0 {
            return;
        }
        self.pending = (self.pending << count) | (value as u64);
        self.used += count;
        while self.used >= 16 {
            self.used -= 16;
            put_le(&mut self.data, self.pending >> self.used, 2);
            self.pending &= (1u64 << self.used) - 1;
        }
    }

    fn reset(&mut self) {
        self.data.clear();
        self.pending = 0;
        self.used = 0;
    }

    fn finish_in_place(&mut self) -> &[u8] {
        if self.used > 0 {
            self.bits(0, 16 - self.used);
        }
        // The FNA decoder looks ahead by up to one word when reading a symbol.
        put_le(&mut self.data, 0, 2);
        &self.data
    }
}

#[derive(Clone)]
struct Huffman<const N: usize> {
    lengths: [u8; N],
    codes: [u16; N],
}

impl<const N: usize> Huffman<N> {
    fn zero() -> Self {
        Self {
            lengths: [0; N],
            codes: [0; N],
        }
    }

    fn assign_codes(&mut self) {
        let mut counts = [0u32; 17];
        let mut next = [0u32; 17];
        for &length in &self.lengths {
            if length > 0 {
                counts[length as usize] += 1;
            }
        }
        for i in 1..next.len() {
            next[i] = (next[i - 1] + counts[i - 1]) << 1;
        }
        for symbol in 0..N {
            let len = self.lengths[symbol] as usize;
            if len > 0 {
                self.codes[symbol] = next[len] as u16;
                next[len] += 1;
            }
        }
    }

    #[inline]
    fn emit(&self, writer: &mut BitWriter, symbol: usize) {
        writer.bits(self.codes[symbol] as u32, self.lengths[symbol] as usize);
    }
}

fn build_tree<const N: usize>(frequency: &[i32; N]) -> Huffman<N> {
    let mut tree = Huffman::<N>::zero();
    let mut parent = vec![-1i32; 2 * N - 1];
    let mut queue: BinaryHeap<Reverse<(i32, usize)>> = BinaryHeap::new();
    for i in 0..N {
        if frequency[i] > 0 {
            queue.push(Reverse((frequency[i], i)));
        }
    }
    if queue.is_empty() {
        return tree;
    }
    if queue.len() == 1 {
        let only = queue.peek().unwrap().0 .1;
        queue.push(Reverse((1, if only == 0 { 1 } else { 0 })));
    }
    let mut next = N;
    while queue.len() > 1 {
        let Reverse((left_weight, left)) = queue.pop().unwrap();
        let Reverse((right_weight, right)) = queue.pop().unwrap();
        parent[left] = next as i32;
        parent[right] = next as i32;
        queue.push(Reverse((left_weight + right_weight, next)));
        next += 1;
    }
    let mut depth = 0usize;
    for i in 0..N {
        let mut node = i as i32;
        while parent[node as usize] != -1 {
            tree.lengths[i] += 1;
            node = parent[node as usize];
        }
        depth = depth.max(tree.lengths[i] as usize);
    }
    if depth > 16 {
        // A complete balanced tree keeps all codes within the LZX limit.
        let upper = bit_width((N - 1) as u32);
        let short_codes = (1usize << upper) - N;
        for i in 0..N {
            tree.lengths[i] = if i < short_codes {
                (upper - 1) as u8
            } else {
                upper as u8
            };
        }
    }
    tree.assign_codes();
    tree
}

fn write_lengths(writer: &mut BitWriter, current: &[u8], previous: &[u8]) {
    let mut pretree = Huffman::<20>::zero();
    for i in 0..20 {
        pretree.lengths[i] = if i < 12 { 4 } else { 5 };
    }
    pretree.assign_codes();

    for &length in &pretree.lengths {
        writer.bits(length as u32, 4);
    }
    let mut index = 0usize;
    while index < current.len() {
        let mut zeros = 0usize;
        while zeros < 51 && index + zeros < current.len() && current[index + zeros] == 0 {
            zeros += 1;
        }
        if zeros >= 20 {
            pretree.emit(writer, 18);
            writer.bits((zeros - 20) as u32, 5);
            index += zeros;
        } else if zeros >= 4 {
            pretree.emit(writer, 17);
            writer.bits((zeros - 4) as u32, 4);
            index += zeros;
        } else {
            let sym = ((17 + previous[index] as usize - current[index] as usize) % 17) as usize;
            pretree.emit(writer, sym);
            index += 1;
        }
    }
}

struct Token {
    symbol: u16,
    length_code: i16,
    extra_offset: u32,
    offset_bits: u8,
}

fn add_match(tokens: &mut Vec<Token>, distance: i32, length: i32, recent: &mut [i32; 3]) {
    let slot: usize;
    let mut extra_offset = 0u32;
    let mut offset_bits = 0usize;

    if let Some(pos) = recent.iter().position(|&d| d == distance) {
        slot = pos;
        recent.swap(pos, 0);
    } else {
        let position = (distance + 2) as u32;
        if position <= 3 {
            slot = 3;
        } else {
            offset_bits = bit_width(position) - 2;
            slot = (offset_bits + 1) * 2 + (((position >> offset_bits) & 1) as usize);
            extra_offset = position & ((1u32 << offset_bits) - 1);
        }
        *recent = [distance, recent[0], recent[1]];
    }
    let primary = (length - 2).min(7) as usize;
    tokens.push(Token {
        symbol: (256 + 8 * slot + primary) as u16,
        length_code: if length >= 9 { (length - 9) as i16 } else { -1 },
        extra_offset,
        offset_bits: offset_bits as u8,
    });
}

fn tokenize(
    frame: &[u8],
    recent: &mut [i32; 3],
    packed: &mut Vec<u8>,
    tokens: &mut Vec<Token>,
) -> ConvResult<()> {
    let bound = unsafe { LZ4_compressBound(frame.len() as c_int) } as usize;
    if packed.len() < bound {
        packed.resize(bound, 0);
    }
    let size = unsafe {
        LZ4_compress_default(
            frame.as_ptr() as *const c_char,
            packed.as_mut_ptr() as *mut c_char,
            frame.len() as c_int,
            bound as c_int,
        )
    };
    require(size > 0, "Could not find XNB compression matches")?;

    let mut sequences = Reader::new(&packed[..size as usize]);
    tokens.clear();
    if tokens.capacity() < frame.len() {
        tokens.reserve(frame.len() - tokens.capacity());
    }

    let read_ext_len = |seq: &mut Reader<'_>, mut value: usize| -> ConvResult<usize> {
        if value != 15 {
            return Ok(value);
        }
        loop {
            let ext = seq.read_u8()? as usize;
            value += ext;
            if ext != 255 {
                break;
            }
        }
        Ok(value)
    };

    while sequences.pos < sequences.bytes.len() {
        let descriptor = sequences.read_u8()?;
        let lit_len = read_ext_len(&mut sequences, (descriptor >> 4) as usize)?;
        for &literal in sequences.take(lit_len)? {
            tokens.push(Token {
                symbol: literal as u16,
                length_code: -1,
                extra_offset: 0,
                offset_bits: 0,
            });
        }
        if sequences.pos == sequences.bytes.len() {
            break;
        }
        let distance = sequences.read_u16()? as i32;
        let mut remaining = (read_ext_len(&mut sequences, (descriptor & 15) as usize)? + 4) as i32;
        while remaining > 0 {
            // LZX spans at most 257 bytes and requires at least two.
            let count = if remaining == 258 {
                256
            } else {
                remaining.min(257)
            };
            add_match(tokens, distance, count, recent);
            remaining -= count;
        }
    }
    Ok(())
}

pub fn encode_xnb_lzx(input: &[u8]) -> ConvResult<Vec<u8>> {
    let mut encoded = Vec::with_capacity(input.len() / 2 + 256);
    let mut packed = Vec::new();
    let mut tokens = Vec::new();
    let mut writer = BitWriter::new();
    let mut previous_main = Huffman::<MAIN_SYMBOLS>::zero();
    let mut previous_lengths = Huffman::<LENGTH_SYMBOLS>::zero();
    let mut recent = [1i32, 1, 1];

    let mut offset = 0usize;
    while offset < input.len() {
        let frame_len = FRAME_SIZE.min(input.len() - offset);
        let frame = &input[offset..offset + frame_len];
        tokenize(frame, &mut recent, &mut packed, &mut tokens)?;

        let mut main_frequency = [0i32; MAIN_SYMBOLS];
        let mut length_frequency = [0i32; LENGTH_SYMBOLS];
        for token in &tokens {
            main_frequency[token.symbol as usize] += 1;
            if token.length_code >= 0 {
                length_frequency[token.length_code as usize] += 1;
            }
        }
        let main = build_tree(&main_frequency);
        let lengths = build_tree(&length_frequency);

        writer.reset();
        if offset == 0 {
            writer.bits(0, 1); // No Intel executable transform.
        }
        writer.bits(1, 3); // LZX verbatim block.
        writer.bits(frame.len() as u32, 24);
        write_lengths(
            &mut writer,
            &main.lengths[..256],
            &previous_main.lengths[..256],
        );
        write_lengths(
            &mut writer,
            &main.lengths[256..],
            &previous_main.lengths[256..],
        );
        write_lengths(&mut writer, &lengths.lengths, &previous_lengths.lengths);
        for token in &tokens {
            main.emit(&mut writer, token.symbol as usize);
            if token.length_code >= 0 {
                lengths.emit(&mut writer, token.length_code as usize);
            }
            writer.bits(token.extra_offset, token.offset_bits as usize);
        }
        let block = writer.finish_in_place();
        require(
            block.len() < 0xff00,
            "LZX block exceeds the XNB frame limit",
        )?;
        if frame.len() != FRAME_SIZE {
            encoded.push(0xff);
            encoded.push((frame.len() >> 8) as u8);
            encoded.push((frame.len() & 0xff) as u8);
        }
        encoded.push((block.len() >> 8) as u8);
        encoded.push((block.len() & 0xff) as u8);
        encoded.extend_from_slice(block);

        previous_main = main;
        previous_lengths = lengths;
        offset += FRAME_SIZE;
    }
    Ok(encoded)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_small_frame_with_xnb_header() {
        let data = b"Hello Terraria XNB LZX test payload!";
        let out = encode_xnb_lzx(data).unwrap();
        assert_eq!(out[0], 0xff);
        assert_eq!(u16::from_be_bytes([out[1], out[2]]) as usize, data.len());
        let block_len = u16::from_be_bytes([out[3], out[4]]) as usize;
        assert_eq!(out.len(), 5 + block_len);
    }
}
