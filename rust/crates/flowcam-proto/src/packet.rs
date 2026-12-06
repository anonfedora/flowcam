//! Media packet header (20 bytes, little endian).
//!
//! ```text
//! 0      1      2        4          6         8          12                20
//! +------+------+--------+----------+---------+----------+-----------------+
//! | kind | flags| fragIdx| fragCount| reserved| frameId  | pts_us (i64)    |
//! +------+------+--------+----------+---------+----------+-----------------+
//! ```
//! Over QUIC each datagram = header + one fragment (sized to the path MTU).
//! Over TCP/USB each frame is sent whole (fragCount = 1) inside a length-prefixed record.

use crate::ProtoError;
use bytes::{BufMut, BytesMut};

pub const HEADER_LEN: usize = 20;

pub mod flags {
    /// IDR / sync frame: decoder can start here.
    pub const KEYFRAME: u8 = 1 << 0;
    /// Codec config (SPS/PPS/VPS) only.
    pub const CONFIG: u8 = 1 << 1;
    /// Bitstream is HEVC (otherwise H.264).
    pub const HEVC: u8 = 1 << 2;
    /// Sender dropped data before this frame (receiver should reset smoothing).
    pub const DISCONTINUITY: u8 = 1 << 3;
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum MediaKind {
    Video = 1,
    Audio = 2,
}

impl MediaKind {
    pub fn from_u8(v: u8) -> Result<Self, ProtoError> {
        match v {
            1 => Ok(Self::Video),
            2 => Ok(Self::Audio),
            other => Err(ProtoError::UnknownKind(other)),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct MediaHeader {
    pub kind: MediaKind,
    pub flags: u8,
    pub frag_idx: u16,
    pub frag_count: u16,
    pub frame_id: u32,
    pub pts_us: i64,
}

impl MediaHeader {
    pub fn new(kind: MediaKind, flags: u8, frame_id: u32, pts_us: i64) -> Self {
        Self {
            kind,
            flags,
            frag_idx: 0,
            frag_count: 1,
            frame_id,
            pts_us,
        }
    }

    #[inline]
    pub fn write(&self, out: &mut BytesMut) {
        out.put_u8(self.kind as u8);
        out.put_u8(self.flags);
        out.put_u16_le(self.frag_idx);
        out.put_u16_le(self.frag_count);
        out.put_u16_le(0);
        out.put_u32_le(self.frame_id);
        out.put_i64_le(self.pts_us);
    }

    #[inline]
    pub fn parse(buf: &[u8]) -> Result<(Self, &[u8]), ProtoError> {
        if buf.len() < HEADER_LEN {
            return Err(ProtoError::TooShort);
        }
        let kind = MediaKind::from_u8(buf[0])?;
        let flags = buf[1];
        let frag_idx = u16::from_le_bytes([buf[2], buf[3]]);
        let frag_count = u16::from_le_bytes([buf[4], buf[5]]);
        let frame_id = u32::from_le_bytes(buf[8..12].try_into().unwrap());
        let pts_us = i64::from_le_bytes(buf[12..20].try_into().unwrap());
        if frag_count == 0 || frag_idx >= frag_count {
            return Err(ProtoError::BadFragment);
        }
        Ok((
            Self {
                kind,
                flags,
                frag_idx,
                frag_count,
                frame_id,
                pts_us,
            },
            &buf[HEADER_LEN..],
        ))
    }

    pub fn is_key(&self) -> bool {
        self.flags & (flags::KEYFRAME | flags::CONFIG) != 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip() {
        let h = MediaHeader {
            kind: MediaKind::Video,
            flags: flags::KEYFRAME,
            frag_idx: 2,
            frag_count: 5,
            frame_id: 77,
            pts_us: -1234567,
        };
        let mut b = BytesMut::new();
        h.write(&mut b);
        b.extend_from_slice(b"abc");
        let (p, rest) = MediaHeader::parse(&b).unwrap();
        assert_eq!(p, h);
        assert_eq!(rest, b"abc");
    }
}
