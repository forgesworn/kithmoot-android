//! KithMoot's WebRTC profile. All cryptography and replay accounting live in Fleetwing.
//! The C++ owner serialises each context and holds it across native callbacks.
use forgesworn_sframe::{MAX_HEADER, Suite, signed};
use std::slice;
use zeroize::Zeroizing;

const LIMIT: usize = 8 * 1024 * 1024;
const _: () = assert!(signed::OVERHEAD == 97);

enum Cipher {
    Send(signed::Sender),
    Receive(signed::Receiver),
}

struct Slot {
    cipher: Cipher,
    metadata: [u8; signed::MAX_APP_METADATA],
    len: usize,
    video: bool,
}

impl Slot {
    // The last 32 bytes of a local record start as a fresh random signing
    // seed. Only the derived public key is allowed onto the signalling path.
    fn new(
        send: bool,
        video: bool,
        epoch: u64,
        record: &mut [u8; 112],
        aad: &[u8],
    ) -> Option<Self> {
        if aad.is_empty() || aad.len() > signed::MAX_APP_METADATA - 10 {
            return None;
        }
        let scope = signed::Scope {
            call: record[..32].try_into().ok()?,
            epoch,
            track: record[32..48].try_into().ok()?,
        };
        let kid = u64::from_be_bytes(scope.track[..8].try_into().ok()?);
        let key = &record[48..80];
        let signing = Zeroizing::new(<[u8; 32]>::try_from(&record[80..]).ok()?);
        let suite = Suite::Aes128GcmSha256;
        let cipher = if send {
            let tx = signed::Sender::new(suite, kid, key, scope, &signing).ok()?;
            record[80..].copy_from_slice(&tx.public_key());
            Cipher::Send(tx)
        } else {
            Cipher::Receive(signed::Receiver::new(suite, kid, key, scope, &signing).ok()?)
        };
        let mut metadata = [0; signed::MAX_APP_METADATA];
        metadata[..aad.len()].copy_from_slice(aad);
        Some(Self {
            cipher,
            metadata,
            len: aad.len(),
            video,
        })
    }

    fn transform(&mut self, buf: &mut [u8], size: usize) -> Option<usize> {
        if size == 0 || size > LIMIT || size > buf.len() {
            return None;
        }
        let prefix = if !self.video {
            1
        } else if buf[0] & 1 == 0 {
            10
        } else {
            3
        };
        let n = size.checked_sub(prefix)?;
        let (clear, payload) = buf.split_at_mut(prefix);
        self.metadata[self.len..self.len + prefix].copy_from_slice(clear);
        let aad = &self.metadata[..self.len + prefix];
        let (start, length) = match &mut self.cipher {
            Cipher::Send(sender) => {
                if payload.len() < n + signed::OVERHEAD {
                    return None;
                }
                payload.copy_within(..n, MAX_HEADER);
                let wire = sender.seal_in_place(payload, n, aad).ok()?;
                (n + signed::OVERHEAD - wire.len(), wire.len())
            }
            Cipher::Receive(receiver) => {
                let base = payload.as_ptr() as usize;
                let plain = receiver.open_in_place(&mut payload[..n], aad).ok()?;
                (plain.as_ptr() as usize - base, plain.len())
            }
        };
        payload.copy_within(start..start + length, 0);
        Some(prefix + length)
    }
}

// SAFETY contract for bridge.cpp: record is a private 112-byte mutable array,
// aad is a disjoint, readable span. Neither pointer is retained.
#[unsafe(no_mangle)]
unsafe extern "C" fn fw_new(
    send: bool,
    video: bool,
    epoch: u64,
    record: *mut [u8; 112],
    aad: *const u8,
    len: usize,
) -> *mut Slot {
    let slot = unsafe {
        Slot::new(
            send,
            video,
            epoch,
            &mut *record,
            slice::from_raw_parts(aad, len),
        )
    };
    slot.map_or(std::ptr::null_mut(), |s| Box::into_raw(Box::new(s)))
}

// SAFETY: caller holds the slot mutex and exclusive access to the initialised
// WebRTC destination. Zero always means drop, including every auth failure.
#[unsafe(no_mangle)]
unsafe extern "C" fn fw_transform(
    slot: *mut Slot,
    data: *mut u8,
    capacity: usize,
    size: usize,
) -> usize {
    unsafe { (&mut *slot).transform(slice::from_raw_parts_mut(data, capacity), size) }.unwrap_or(0)
}

// SAFETY: only after the owner has retired this context under the same lock.
#[unsafe(no_mangle)]
unsafe extern "C" fn fw_drop(slot: *mut Slot) {
    if !slot.is_null() {
        drop(unsafe { Box::from_raw(slot) });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    // Captured with the pinned web Wasm at KithMoot 77cf1257 using
    // FrameSender.signed(4, kid, key, call, 4n, track, seed). Each fixture
    // starts a fresh test sender. The three prefixes cover Opus and VP8.
    #[test]
    fn matches_browser_wasm() {
        for (first, expected) in [
            (
                0xf8,
                "f8f03d3d3d3d3d3d3d3d193a11924bc0a0fd049cb43ad0e8d61f5fb499792a8f3656b6aefe6095c81034b39bdf710ef8f8938a4eb373d8a8f074a5a092078be139824b38ed0081176dfba6d4105477e205f91267068695ea2d508c07fd7778a7ebe54dda1e7e03",
            ),
            (
                0x11,
                "112a2af03d3d3d3d3d3d3d3d193a11924bc0a0fd049cb44cb687c1310c036031d9749aefe428e9ca7632c1fbbb29b6b01fb19d93c98a16ef3ac4b77d6067869cb6133b58289c4b82d94940aea687cf11601acd747fde03828c7f27837a7f636408bb865c65dc02",
            ),
            (
                0x10,
                "102a2a2a2a2a2a2a2a2af03d3d3d3d3d3d3d3d193a1192e6dcdb54528d9a191621a4e816805fe996353dffc2edabcc92bf04420548e105b0bdef3c8152c3a16ba2b54f19fd0582cf343066e468c08b8efba433ee1ea2ed27c5cabb5ea7076a5ac0ac568bac4104",
            ),
        ] {
            let mut record = [61; 112];
            let mut tx = Slot::new(true, first != 0xf8, 4, &mut record, b"scope/").unwrap();
            let mut bytes = [42; 14 + signed::OVERHEAD];
            bytes[0] = first;
            let len = tx.transform(&mut bytes, 14).unwrap();
            let hex: String = bytes[..len].iter().map(|b| format!("{b:02x}")).collect();
            assert_eq!(hex, expected);
        }
    }

    #[test]
    fn round_trip_all_prefixes_and_reject_modified_or_repeated_input() {
        for (video, size, first) in [
            (false, 1, 0xf8),
            (false, 62, 0x80),
            (true, 1440, 0x10),
            (true, 30000, 0x11),
        ] {
            let mut record = [61; 112];
            let mut tx = Slot::new(true, video, 4, &mut record, b"scope/").unwrap();
            let mut rx = Slot::new(false, video, 4, &mut record, b"scope/").unwrap();
            let mut other = Slot::new(false, video, 4, &mut record, b"other/").unwrap();
            let mut bytes = vec![42; size + signed::OVERHEAD];
            bytes[0] = first;
            let plain = bytes[..size].to_vec();
            let n = tx.transform(&mut bytes, size).unwrap();
            bytes.truncate(n);
            assert!(other.transform(&mut bytes.clone(), n).is_none());
            for i in [0, n / 2, n - 1] {
                let mut changed = bytes.clone();
                changed[i] ^= 2;
                assert!(rx.transform(&mut changed, n).is_none());
            }
            let mut replay = bytes.clone();
            assert_eq!(rx.transform(&mut bytes, n), Some(size));
            assert_eq!(bytes[..size], plain);
            assert!(rx.transform(&mut replay, n).is_none());
        }
    }
}

#[cfg(test)]
mod forwarded_tests;
