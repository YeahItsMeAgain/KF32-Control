//! Dependency-free MJPEG AVI writer.
//!
//! The car's relay already depacketizes the stream into complete JPEG
//! frames, so recording writes those frames verbatim as `00dc` chunks
//! in an AVI container with `MJPG` compression — no re-encode, no new
//! dependencies, and verifiable on the host with a plain `Cursor`.
//!
//! Layout written by [`AviWriter::new`]:
//!
//! ```text
//! RIFF <size> "AVI "
//!   LIST "hdrl"
//!     avih (56 bytes, AVIMAINHEADER)
//!     LIST "strl"
//!       strh (56 bytes, AVISTREAMHEADER)
//!       strf (40 bytes, BITMAPINFOHEADER, compression "MJPG")
//!   LIST "movi"
//!     "00dc" <size> <jpeg bytes> [pad byte to even size]
//!     ...
//! idx1 <n*16>   (chunk id, flags 0x10 keyframe, offset, size)
//! ```
//!
//! Sizes that are only known at the end (RIFF total, `movi` list,
//! frame counts) are reserved as placeholders on creation and patched
//! by seeking in [`AviWriter::finish`]. Index offsets are relative to
//! the start of the `movi` LIST chunk (its `LIST` fourcc), per the AVI
//! spec. All multi-byte fields are little-endian.

use std::io::{self, Seek, SeekFrom, Write};

/// Standard header size before the first frame chunk: RIFF header
/// (12) + `hdrl` list (200) = 212, then the `movi` LIST header (12).
const HEADER_LEN: u64 = 224;
const AVIH_TOTAL_FRAMES_POS: u64 = 32 + 16;
const STRH_LENGTH_POS: u64 = 108 + 32;
const STRH_SUGGESTED_POS: u64 = 108 + 36;
const LIST_HDRL_SIZE_POS: u64 = 16;
const LIST_STRL_SIZE_POS: u64 = 92;
const LIST_MOVI_SIZE_POS: u64 = 216;
const RIFF_SIZE_POS: u64 = 4;

fn write_u32<W: Write>(w: &mut W, v: u32) -> io::Result<()> {
    w.write_all(&v.to_le_bytes())
}

fn write_u16<W: Write>(w: &mut W, v: u16) -> io::Result<()> {
    w.write_all(&v.to_le_bytes())
}

/// Extract `(width, height)` from the first SOF0/SOF1/SOF2 segment of a
/// JPEG frame. Scans markers from the start, handling `0xFF` fill
/// padding and standalone markers (SOI, RSTn, TEM, …); returns `None`
/// if an SOS/EOI segment or end of data is reached before any SOF.
pub fn jpeg_dimensions(jpeg: &[u8]) -> Option<(u16, u16)> {
    let mut i = 0usize;
    while i + 1 < jpeg.len() {
        if jpeg[i] != 0xFF {
            i += 1;
            continue;
        }
        // Skip 0xFF fill padding before the marker byte.
        let mut j = i + 1;
        while j < jpeg.len() && jpeg[j] == 0xFF {
            j += 1;
        }
        if j >= jpeg.len() {
            return None;
        }
        let marker = jpeg[j];
        match marker {
            0x00 => {
                // Stuffed 0xFF in entropy data, not a marker.
                i = j + 1;
                continue;
            }
            0xD9 => return None, // EOI before any SOF.
            0x01 | 0xD0..=0xD8 => {
                // Standalone markers (TEM, RST0-7, SOI): no length field.
                i = j + 1;
                continue;
            }
            0xDA => return None, // SOS: scan data starts, no SOF seen.
            _ => {}
        }
        // All other markers carry a big-endian segment length that
        // includes its own two bytes.
        if j + 2 >= jpeg.len() {
            return None;
        }
        let seg_len = ((jpeg[j + 1] as usize) << 8) | jpeg[j + 2] as usize;
        if seg_len < 2 {
            return None;
        }
        if (0xC0..=0xC2).contains(&marker) {
            // SOF payload: precision(1) height(2) width(2) …
            if j + 8 > jpeg.len() || seg_len < 7 {
                return None;
            }
            let height = ((jpeg[j + 4] as u16) << 8) | jpeg[j + 5] as u16;
            let width = ((jpeg[j + 6] as u16) << 8) | jpeg[j + 7] as u16;
            return Some((width, height));
        }
        i = j + 1 + seg_len;
    }
    None
}

/// MJPEG AVI writer over any `Write + Seek` sink (a `File` in the
/// recorder thread, a `Cursor<Vec<u8>>` in tests).
pub struct AviWriter<W: Write + Seek> {
    writer: W,
    /// Absolute stream position where the header started, so all
    /// patched positions work even if the sink wasn't at offset 0.
    base: u64,
    /// Absolute position of the `movi` LIST chunk (`LIST` fourcc);
    /// index offsets are stored relative to this.
    movi_list_start: u64,
    frames: Vec<(u32, u32)>, // (offset from movi list start, chunk size)
    max_frame_size: u32,
}

impl<W: Write + Seek> AviWriter<W> {
    /// Write the placeholder RIFF/AVI header at the writer's current
    /// position. `fps_num`/`fps_den` give the nominal frame rate
    /// (e.g. 20/1); zero values are sanitized to 20/1.
    pub fn new(
        mut writer: W,
        width: u32,
        height: u32,
        fps_num: u32,
        fps_den: u32,
    ) -> io::Result<Self> {
        let fps_num = if fps_num == 0 { 20 } else { fps_num };
        let fps_den = if fps_den == 0 { 1 } else { fps_den };
        let base = writer.stream_position()?;
        let movi_list_start = base + 212;

        // ---- main header data, written with placeholder totals ----
        let microsec_per_frame = (fps_den as u64 * 1_000_000 / fps_num as u64) as u32;

        // RIFF chunk header (size patched in finish()).
        writer.write_all(b"RIFF")?;
        write_u32(&mut writer, 0)?;
        writer.write_all(b"AVI ")?;

        // ---- hdrl LIST ----
        writer.write_all(b"LIST")?;
        write_u32(&mut writer, 192)?; // 4 (type) + 64 (avih) + 124 (strl)
        writer.write_all(b"hdrl")?;

        // avih: AVIMAINHEADER (56 bytes).
        writer.write_all(b"avih")?;
        write_u32(&mut writer, 56)?;
        write_u32(&mut writer, microsec_per_frame)?;
        write_u32(&mut writer, 0)?; // dwMaxBytesPerSec
        write_u32(&mut writer, 0)?; // dwPaddingGranularity
        write_u32(&mut writer, 0x10)?; // dwFlags: AVIF_HASINDEX
        write_u32(&mut writer, 0)?; // dwTotalFrames (patched)
        write_u32(&mut writer, 0)?; // dwInitialFrames
        write_u32(&mut writer, 1)?; // dwStreams
        write_u32(&mut writer, 0)?; // dwSuggestedBufferSize
        write_u32(&mut writer, width)?;
        write_u32(&mut writer, height)?;
        write_u32(&mut writer, 0)?; // dwReserved[0..4]
        write_u32(&mut writer, 0)?;
        write_u32(&mut writer, 0)?;
        write_u32(&mut writer, 0)?;

        // ---- strl LIST ----
        writer.write_all(b"LIST")?;
        write_u32(&mut writer, 116)?; // 4 (type) + 64 (strh) + 48 (strf)
        writer.write_all(b"strl")?;

        // strh: AVISTREAMHEADER (56 bytes).
        writer.write_all(b"strh")?;
        write_u32(&mut writer, 56)?;
        writer.write_all(b"vids")?;
        writer.write_all(b"MJPG")?;
        write_u32(&mut writer, 0)?; // dwFlags
        write_u16(&mut writer, 0)?; // wPriority
        write_u16(&mut writer, 0)?; // wLanguage
        write_u32(&mut writer, 0)?; // dwInitialFrames
        write_u32(&mut writer, fps_den)?; // dwScale
        write_u32(&mut writer, fps_num)?; // dwRate
        write_u32(&mut writer, 0)?; // dwStart
        write_u32(&mut writer, 0)?; // dwLength (patched)
        write_u32(&mut writer, 0)?; // dwSuggestedBufferSize (patched)
        write_u32(&mut writer, u32::MAX)?; // dwQuality: -1 (default)
        write_u32(&mut writer, 0)?; // dwSampleSize
        write_u16(&mut writer, 0)?; // rcFrame.left
        write_u16(&mut writer, 0)?; // rcFrame.top
        write_u16(&mut writer, width as u16)?; // rcFrame.right
        write_u16(&mut writer, height as u16)?; // rcFrame.bottom

        // strf: BITMAPINFOHEADER (40 bytes), compression "MJPG".
        writer.write_all(b"strf")?;
        write_u32(&mut writer, 40)?;
        write_u32(&mut writer, 40)?; // biSize
        write_u32(&mut writer, width)?; // biWidth
        write_u32(&mut writer, height)?; // biHeight
        write_u16(&mut writer, 1)?; // biPlanes
        write_u16(&mut writer, 24)?; // biBitCount
        writer.write_all(b"MJPG")?; // biCompression
        write_u32(&mut writer, width.saturating_mul(height).saturating_mul(3))?; // biSizeImage
        write_u32(&mut writer, 0)?; // biXPelsPerMeter
        write_u32(&mut writer, 0)?; // biYPelsPerMeter
        write_u32(&mut writer, 0)?; // biClrUsed
        write_u32(&mut writer, 0)?; // biClrImportant

        // ---- movi LIST (size patched in finish()) ----
        debug_assert_eq!(writer.stream_position()? - base, HEADER_LEN - 12);
        writer.write_all(b"LIST")?;
        write_u32(&mut writer, 4)?; // just the "movi" fourcc so far
        writer.write_all(b"movi")?;
        writer.flush()?;

        Ok(Self {
            writer,
            base,
            movi_list_start,
            frames: Vec::new(),
            max_frame_size: 0,
        })
    }

    /// Number of frames written so far.
    pub fn frame_count(&self) -> u64 {
        self.frames.len() as u64
    }

    /// Append one complete JPEG frame as a `00dc` chunk, padded with a
    /// single zero byte to an even size when needed. Returns the
    /// absolute stream offset at which the chunk header was written.
    pub fn write_frame(&mut self, jpeg: &[u8]) -> io::Result<u64> {
        let chunk_pos = self.writer.stream_position()?;
        self.writer.write_all(b"00dc")?;
        write_u32(&mut self.writer, jpeg.len() as u32)?;
        self.writer.write_all(jpeg)?;
        if jpeg.len() % 2 == 1 {
            self.writer.write_all(&[0])?;
        }
        let rel_offset = (chunk_pos - self.movi_list_start) as u32;
        if (jpeg.len() as u32) > self.max_frame_size {
            self.max_frame_size = jpeg.len() as u32;
        }
        self.frames.push((rel_offset, jpeg.len() as u32));
        Ok(chunk_pos)
    }

    fn patch_u32(&mut self, pos: u64, value: u32) -> io::Result<()> {
        self.writer.seek(SeekFrom::Start(pos))?;
        write_u32(&mut self.writer, value)
    }

    /// Append the `idx1` index, patch all reserved sizes/counts via
    /// seek, and return the underlying writer.
    pub fn finish(mut self) -> io::Result<W> {
        // ---- idx1 index at the current (end) position ----
        self.writer.seek(SeekFrom::End(0))?;
        self.writer.write_all(b"idx1")?;
        write_u32(&mut self.writer, (self.frames.len() * 16) as u32)?;
        for &(offset, size) in &self.frames {
            self.writer.write_all(b"00dc")?;
            write_u32(&mut self.writer, 0x10)?; // keyframe flag
            write_u32(&mut self.writer, offset)?;
            write_u32(&mut self.writer, size)?;
        }
        let final_end = self.writer.stream_position()?;

        // ---- patch placeholder fields ----
        let frame_count = self.frames.len() as u32;
        // movi_end is the position right before idx1.
        let idx_len = 8 + (self.frames.len() * 16) as u64;
        let movi_end = final_end - idx_len;
        let movi_size = (movi_end - (self.movi_list_start + 8)) as u32;

        self.patch_u32(
            self.base + RIFF_SIZE_POS,
            (final_end - self.base - 8) as u32,
        )?;
        self.patch_u32(self.base + LIST_HDRL_SIZE_POS, 192)?;
        self.patch_u32(self.base + LIST_STRL_SIZE_POS, 116)?;
        self.patch_u32(self.base + LIST_MOVI_SIZE_POS, movi_size)?;
        self.patch_u32(self.base + AVIH_TOTAL_FRAMES_POS, frame_count)?;
        self.patch_u32(self.base + STRH_LENGTH_POS, frame_count)?;
        self.patch_u32(self.base + STRH_SUGGESTED_POS, self.max_frame_size)?;

        self.writer.seek(SeekFrom::Start(final_end))?;
        self.writer.flush()?;
        Ok(self.writer)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    /// Minimal synthetic JPEG: SOI, an APP0 segment (to exercise
    /// segment skipping), a SOF0 segment carrying `width`x`height`,
    /// then `tag` filler bytes and EOI. Length parity follows `tag`
    /// length so callers can produce both odd and even frames.
    fn fake_jpeg(width: u16, height: u16, tag: &[u8]) -> Vec<u8> {
        let mut v = Vec::new();
        v.extend_from_slice(&[0xFF, 0xD8]); // SOI
                                            // APP0, segment length 16 (2 length bytes + 14 payload).
        v.extend_from_slice(&[0xFF, 0xE0, 0x00, 0x10]);
        v.extend_from_slice(b"JFIF\0");
        v.extend_from_slice(&[1, 1, 0, 0, 1, 0, 1, 0, 0]); // 9 payload bytes
                                                           // SOF0: length 17 = 2 + 1 precision + 2 height + 2 width
                                                           //       + 1 component count + 3*3 component specs.
        v.extend_from_slice(&[0xFF, 0xC0, 0x00, 0x11, 8]);
        v.extend_from_slice(&height.to_be_bytes());
        v.extend_from_slice(&width.to_be_bytes());
        v.push(3);
        v.extend_from_slice(&[1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1]);
        // Filler standing in for entropy data, then EOI.
        v.extend_from_slice(tag);
        v.extend_from_slice(&[0xFF, 0xD9]);
        v
    }

    fn find(haystack: &[u8], needle: &[u8]) -> usize {
        haystack
            .windows(needle.len())
            .position(|w| w == needle)
            .expect("needle present")
    }

    fn rd_u32(buf: &[u8], pos: usize) -> u32 {
        u32::from_le_bytes(buf[pos..pos + 4].try_into().unwrap())
    }

    #[test]
    fn jpeg_dimensions_parses_sof0_and_padding() {
        let frame = fake_jpeg(640, 480, b"abcd");
        assert_eq!(jpeg_dimensions(&frame), Some((640, 480)));

        // 0xFF fill padding before a marker must be skipped.
        let mut padded = vec![0xFF, 0xD8, 0xFF, 0xFF];
        padded.extend_from_slice(&frame[2..]);
        assert_eq!(jpeg_dimensions(&padded), Some((640, 480)));

        // No SOF before SOS/EOI (or no markers at all): None.
        assert_eq!(jpeg_dimensions(&[0xFF, 0xD8, 0xFF, 0xDA, 0, 8]), None);
        assert_eq!(jpeg_dimensions(b"not a jpeg"), None);
        assert_eq!(jpeg_dimensions(&[]), None);
    }

    #[test]
    fn writes_three_frames_with_index() {
        let frames = [
            fake_jpeg(640, 480, b"a"),   // odd length -> padded
            fake_jpeg(640, 480, b"bb"),  // even length
            fake_jpeg(640, 480, b"ccc"), // odd length -> padded
        ];
        assert_eq!(jpeg_dimensions(&frames[0]), Some((640, 480)));

        let mut w = AviWriter::new(Cursor::new(Vec::new()), 640, 480, 20, 1).unwrap();
        let mut reported_offsets = Vec::new();
        for f in &frames {
            reported_offsets.push(w.write_frame(f).unwrap());
        }
        assert_eq!(w.frame_count(), 3);
        let buf = w.finish().unwrap().into_inner();

        // RIFF / AVI magic and patched RIFF size.
        assert_eq!(&buf[0..4], b"RIFF");
        assert_eq!(&buf[8..12], b"AVI ");
        assert_eq!(rd_u32(&buf, 4) as usize, buf.len() - 8);

        // 'MJPG' compression inside strf (BITMAPINFOHEADER).
        let strf = find(&buf, b"strf");
        let compression = strf + 8 + 16; // chunk header + biSize/biWidth/biHeight/biPlanes/biBitCount
        assert_eq!(&buf[compression..compression + 4], b"MJPG");

        // avih total frames and strh length patched to 3.
        assert_eq!(rd_u32(&buf, AVIH_TOTAL_FRAMES_POS as usize), 3);
        assert_eq!(rd_u32(&buf, STRH_LENGTH_POS as usize), 3);

        // movi list size covers the fourcc plus all chunks.
        let movi = find(&buf, b"movi");
        let movi_list_start = movi - 8;
        let movi_size = rd_u32(&buf, LIST_MOVI_SIZE_POS as usize) as usize;
        let idx = find(&buf, b"idx1");
        assert_eq!(movi_list_start + 8 + movi_size, idx);

        // idx1: exactly three 16-byte entries pointing at "00dc".
        assert_eq!(rd_u32(&buf, idx + 4), 3 * 16);
        for (i, frame) in frames.iter().enumerate() {
            let e = idx + 8 + i * 16;
            assert_eq!(&buf[e..e + 4], b"00dc", "entry {i} chunk id");
            assert_eq!(rd_u32(&buf, e + 4), 0x10, "entry {i} keyframe flag");
            let offset = rd_u32(&buf, e + 8) as usize;
            let size = rd_u32(&buf, e + 12) as usize;
            assert_eq!(size, frame.len(), "entry {i} size");
            let chunk = movi_list_start + offset;
            assert_eq!(&buf[chunk..chunk + 4], b"00dc", "entry {i} points at 00dc");
            assert_eq!(chunk as u64, reported_offsets[i], "entry {i} offset");
            assert_eq!(rd_u32(&buf, chunk + 4) as usize, size);
            assert_eq!(&buf[chunk + 8..chunk + 8 + size], frame.as_slice());
        }

        // File ends right after idx1.
        assert_eq!(buf.len(), idx + 8 + 3 * 16);
    }

    #[test]
    fn empty_recording_finishes_cleanly() {
        let w = AviWriter::new(Cursor::new(Vec::new()), 640, 480, 20, 1).unwrap();
        assert_eq!(w.frame_count(), 0);
        let buf = w.finish().unwrap().into_inner();

        assert_eq!(&buf[0..4], b"RIFF");
        assert_eq!(&buf[8..12], b"AVI ");
        assert_eq!(rd_u32(&buf, 4) as usize, buf.len() - 8);
        assert_eq!(rd_u32(&buf, AVIH_TOTAL_FRAMES_POS as usize), 0);
        assert_eq!(rd_u32(&buf, STRH_LENGTH_POS as usize), 0);
        // movi holds only its fourcc; idx1 present but empty.
        assert_eq!(rd_u32(&buf, LIST_MOVI_SIZE_POS as usize), 4);
        let idx = find(&buf, b"idx1");
        assert_eq!(rd_u32(&buf, idx + 4), 0);
        assert_eq!(buf.len(), idx + 8);
    }
}
