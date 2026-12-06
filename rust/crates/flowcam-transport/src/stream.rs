//! USB link: TCP (through `adb reverse tcp:PORT tcp:PORT`).
//!
//! Record format: `[channel u8][len u32 LE][payload]`, channel 0 = media, 1 = control.
//! * TCP_NODELAY (no Nagle delay).
//! * Small bounded media queue (default 3 frames): if the PC falls behind we DROP, never queue.
//! * Control is prioritized over media (biased select).
//! * Writes are batched in a BufWriter and flushed when the queue drains (fewer syscalls).

use crate::{Inbound, LinkKind, LinkTx, MediaTx};
use bytes::Bytes;
use flowcam_proto::ControlMsg;
use tokio::io::{AsyncReadExt, AsyncWriteExt, BufReader, BufWriter};
use tokio::net::tcp::{OwnedReadHalf, OwnedWriteHalf};
use tokio::net::TcpStream;
use tokio::sync::mpsc;

const CH_MEDIA: u8 = 0;
const CH_CONTROL: u8 = 1;
const MAX_RECORD: u32 = 16 * 1024 * 1024;

pub fn spawn(stream: TcpStream, media_queue: usize) -> (LinkTx, mpsc::Receiver<Inbound>) {
    let _ = stream.set_nodelay(true);
    let (rd, wr) = stream.into_split();
    let (media_tx, media_rx) = mpsc::channel::<Bytes>(media_queue);
    let (ctrl_tx, ctrl_rx) = mpsc::unbounded_channel::<ControlMsg>();
    let (in_tx, in_rx) = mpsc::channel(512);
    tokio::spawn(writer(wr, media_rx, ctrl_rx));
    tokio::spawn(reader(rd, in_tx));
    (
        LinkTx {
            kind: LinkKind::Usb,
            media: MediaTx::Tcp {
                tx: media_tx,
                cap: media_queue,
            },
            ctrl: ctrl_tx,
        },
        in_rx,
    )
}

pub async fn connect(
    addr: std::net::SocketAddr,
    media_queue: usize,
) -> std::io::Result<(LinkTx, mpsc::Receiver<Inbound>)> {
    let s = TcpStream::connect(addr).await?;
    Ok(spawn(s, media_queue))
}

async fn write_record(
    w: &mut BufWriter<OwnedWriteHalf>,
    ch: u8,
    payload: &[u8],
) -> std::io::Result<()> {
    let mut hdr = [0u8; 5];
    hdr[0] = ch;
    hdr[1..5].copy_from_slice(&(payload.len() as u32).to_le_bytes());
    w.write_all(&hdr).await?;
    w.write_all(payload).await
}

async fn writer(
    wr: OwnedWriteHalf,
    mut media_rx: mpsc::Receiver<Bytes>,
    mut ctrl_rx: mpsc::UnboundedReceiver<ControlMsg>,
) {
    let mut w = BufWriter::with_capacity(256 * 1024, wr);
    loop {
        let res = tokio::select! {
            biased;
            Some(c) = ctrl_rx.recv() => write_record(&mut w, CH_CONTROL, &c.encode()).await,
            Some(m) = media_rx.recv() => write_record(&mut w, CH_MEDIA, &m).await,
            else => break,
        };
        if res.is_err() {
            break;
        }
        if media_rx.is_empty() && ctrl_rx.is_empty() && w.flush().await.is_err() {
            break;
        }
    }
    let _ = w.shutdown().await;
}

async fn reader(rd: OwnedReadHalf, tx: mpsc::Sender<Inbound>) {
    let mut r = BufReader::with_capacity(256 * 1024, rd);
    let reason = loop {
        let ch = match r.read_u8().await {
            Ok(c) => c,
            Err(e) => break e.to_string(),
        };
        let len = match r.read_u32_le().await {
            Ok(l) if l <= MAX_RECORD => l as usize,
            Ok(_) => break "record too large".into(),
            Err(e) => break e.to_string(),
        };
        let mut buf = vec![0u8; len];
        if let Err(e) = r.read_exact(&mut buf).await {
            break e.to_string();
        }
        let msg = match ch {
            CH_MEDIA => Inbound::Media(Bytes::from(buf)),
            CH_CONTROL => match ControlMsg::decode(&buf) {
                Ok(m) => Inbound::Control(m),
                Err(e) => {
                    tracing::warn!("bad control record: {e}");
                    continue;
                }
            },
            _ => continue,
        };
        if tx.send(msg).await.is_err() {
            return;
        }
    };
    let _ = tx.send(Inbound::Closed(reason)).await;
}
