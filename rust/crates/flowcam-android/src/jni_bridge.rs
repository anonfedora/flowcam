//! Zero-copy JNI hot path. Kotlin side: `app.flowcam.net.NativeBridge`.
//!
//! `pushVideo` is called from the MediaCodec async callback thread with the codec's own
//! *direct* output ByteBuffer. We read it in place via GetDirectBufferAddress, so the
//! bitstream is never copied into a Java byte[] and nothing is allocated on the Java heap.

use crate::sender::Shared;
use jni::objects::{JByteBuffer, JClass};
use jni::sys::{jint, jlong};
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_app_flowcam_net_NativeBridge_pushVideo(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    buffer: JByteBuffer,
    offset: jint,
    size: jint,
    pts_us: jlong,
    flags: jint,
) {
    if handle == 0 || size <= 0 || offset < 0 {
        return;
    }
    // SAFETY: handle comes from FlowSender::native_handle(); Kotlin keeps the FlowSender alive
    // for as long as the encoder can call pushVideo.
    let shared = unsafe { &*(handle as usize as *const Shared) };
    let Ok(base) = env.get_direct_buffer_address(&buffer) else {
        return;
    };
    let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
        return;
    };
    let (off, len) = (offset as usize, size as usize);
    if off + len > cap {
        return;
    }
    // SAFETY: bounds checked against the buffer capacity above.
    let data = unsafe { std::slice::from_raw_parts(base.add(off), len) };
    shared.push_video(data, pts_us, flags as u8);
}
