//! Fragmentation (sender) and ordered reassembly with loss detection (receiver).
//!
//! Optimizations:
//! * Fragments sized to the live QUIC `max_datagram_size` (PMTU discovery), so no IP fragmentation.
//! * Frames are released strictly in order (decoders need that), but a missing frame never
//!   blocks the pipeline for more than `max_wait_us` or a few later frames: it is declared lost,
//!   skipped, and the caller requests a (rate-limited) keyframe / relies on intra-refresh.
//! * Late packets for already-skipped frames are discarded instead of corrupting the decoder.

use crate::packet::{MediaHeader, MediaKind, HEADER_LEN};
use crate::time::seq_lt;
use bytes::{Bytes, BytesMut};
use std::collections::BTreeMap;

/// Split one encoded frame into datagrams.
pub fn fragment(hdr: MediaHeader, payload: &[u8], max_datagram: usize) -> Vec<Bytes> {
    let chunk = max_datagram.saturating_sub(HEADER_LEN).max(64);
    let count = payload.len().div_ceil(chunk).max(1);
    assert!(count <= u16::MAX as usize, "frame too large");
    let mut out = Vec::with_capacity(count);
    for i in 0..count {
        let start = i * chunk;
        let end = (start + chunk).min(payload.len());
        let mut b = BytesMut::with_capacity(HEADER_LEN + (end - start));
        MediaHeader {
            frag_idx: i as u16,
            frag_count: count as u16,
            ..hdr
        }
        .write(&mut b);
        b.extend_from_slice(&payload[start..end]);
        out.push(b.freeze());
    }
    out
}

#[derive(Debug, Clone)]
pub struct Frame {
    pub kind: MediaKind,
    pub flags: u8,
    pub frame_id: u32,
    pub pts_us: i64,
    pub data: Bytes,
}

#[derive(Debug)]
pub enum Event {
    Frame(Frame),
    /// `count` frames starting at `first` will never arrive.
    Lost {
        first: u32,
        count: u32,
    },
}

struct Partial {
    hdr: MediaHeader,
    frags: Vec<Option<Bytes>>,
    received: u16,
}

#[derive(Default, Clone, Copy, Debug)]
pub struct ReasmStats {
    pub frames: u64,
    pub lost: u64,
    pub late: u64,
}

pub struct Reassembler {
    next_id: Option<u32>,
    partial: BTreeMap<u32, Partial>,
    complete: BTreeMap<u32, Frame>,
    gap_since_us: Option<i64>,
    max_wait_us: i64,
    max_ahead: usize,
    pub stats: ReasmStats,
}

impl Reassembler {
    pub fn new(max_wait_us: i64) -> Self {
        Self {
            next_id: None,
            partial: BTreeMap::new(),
            complete: BTreeMap::new(),
            gap_since_us: None,
            max_wait_us,
            max_ahead: 4,
            stats: ReasmStats::default(),
        }
    }

    pub fn reset(&mut self) {
        self.next_id = None;
        self.partial.clear();
        self.complete.clear();
        self.gap_since_us = None;
    }

    pub fn push(&mut self, hdr: MediaHeader, payload: &[u8], now_us: i64, out: &mut Vec<Event>) {
        if let Some(next) = self.next_id {
            if seq_lt(hdr.frame_id, next) {
                self.stats.late += 1;
                return;
            }
        }
        if hdr.frag_count == 1 {
            self.complete.insert(
                hdr.frame_id,
                Frame {
                    kind: hdr.kind,
                    flags: hdr.flags,
                    frame_id: hdr.frame_id,
                    pts_us: hdr.pts_us,
                    data: Bytes::copy_from_slice(payload),
                },
            );
        } else {
            let p = self.partial.entry(hdr.frame_id).or_insert_with(|| Partial {
                hdr,
                frags: vec![None; hdr.frag_count as usize],
                received: 0,
            });
            let idx = hdr.frag_idx as usize;
            if idx < p.frags.len() && p.frags[idx].is_none() {
                p.frags[idx] = Some(Bytes::copy_from_slice(payload));
                p.received += 1;
            }
            if p.received == p.hdr.frag_count {
                let p = self.partial.remove(&hdr.frame_id).unwrap();
                let total: usize = p
                    .frags
                    .iter()
                    .map(|f| f.as_ref().map_or(0, |b| b.len()))
                    .sum();
                let mut data = BytesMut::with_capacity(total);
                for f in p.frags.into_iter().flatten() {
                    data.extend_from_slice(&f);
                }
                self.complete.insert(
                    hdr.frame_id,
                    Frame {
                        kind: p.hdr.kind,
                        flags: p.hdr.flags,
                        frame_id: hdr.frame_id,
                        pts_us: p.hdr.pts_us,
                        data: data.freeze(),
                    },
                );
            }
        }
        if self.next_id.is_none() {
            if let Some((&first, _)) = self.complete.iter().next() {
                self.next_id = Some(first);
            }
        }
        self.drain(now_us, out);
    }

    /// Call periodically (e.g. every 10-20 ms) so gaps time out even if no packets arrive.
    pub fn tick(&mut self, now_us: i64, out: &mut Vec<Event>) {
        self.drain(now_us, out);
    }

    fn drain(&mut self, now_us: i64, out: &mut Vec<Event>) {
        let Some(mut next) = self.next_id else { return };
        loop {
            if let Some(f) = self.complete.remove(&next) {
                self.stats.frames += 1;
                out.push(Event::Frame(f));
                next = next.wrapping_add(1);
                self.gap_since_us = None;
                continue;
            }
            let later_exists =
                !self.complete.is_empty() || self.partial.keys().any(|&k| seq_lt(next, k));
            if !later_exists {
                break;
            }
            let since = *self.gap_since_us.get_or_insert(now_us);
            if now_us - since >= self.max_wait_us || self.complete.len() >= self.max_ahead {
                self.partial.remove(&next);
                self.stats.lost += 1;
                out.push(Event::Lost {
                    first: next,
                    count: 1,
                });
                next = next.wrapping_add(1);
                self.gap_since_us = None;
                continue;
            }
            break;
        }
        self.next_id = Some(next);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hdr(id: u32) -> MediaHeader {
        MediaHeader::new(MediaKind::Video, 0, id, id as i64 * 33_333)
    }

    #[test]
    fn fragment_and_reassemble_in_order() {
        let payload: Vec<u8> = (0..5000u32).map(|i| i as u8).collect();
        let mut r = Reassembler::new(50_000);
        let mut ev = Vec::new();
        let mut frags = fragment(hdr(0), &payload, 1200);
        frags.reverse(); // out-of-order arrival
        for d in frags {
            let (h, p) = MediaHeader::parse(&d).unwrap();
            r.push(h, p, 0, &mut ev);
        }
        assert_eq!(ev.len(), 1);
        match &ev[0] {
            Event::Frame(f) => assert_eq!(&f.data[..], &payload[..]),
            _ => panic!(),
        }
    }

    #[test]
    fn gap_is_declared_lost_after_timeout() {
        let mut r = Reassembler::new(20_000);
        let mut ev = Vec::new();
        r.push(hdr(0), b"a", 0, &mut ev);
        // frame 1 never arrives
        r.push(hdr(2), b"c", 1_000, &mut ev);
        assert_eq!(ev.len(), 1);
        r.tick(25_000, &mut ev);
        assert!(matches!(ev[1], Event::Lost { first: 1, .. }));
        assert!(matches!(ev[2], Event::Frame(Frame { frame_id: 2, .. })));
        // late arrival of frame 1 is ignored
        r.push(hdr(1), b"b", 26_000, &mut ev);
        assert_eq!(ev.len(), 3);
        assert_eq!(r.stats.late, 1);
    }
}
