//! Compare both experimental profiles against browser Wasm output. KRF2 signs
//! the whole sample. The RTP tests exercise the native slot transform with
//! the codec prefix required by the WebRTC packetiser.
use super::*;

fn bytes(hex: &str) -> Vec<u8> {
    assert_eq!(hex.len() % 2, 0);
    (0..hex.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap())
        .collect()
}

#[test]
fn browser_and_native_agree_on_all_forwarded_roles() {
    let samples = include_str!("../../protocol/src/test/resources/forwarded-fleetwing.txt");
    let rows: Vec<_> = samples.lines().skip(1).collect();
    let roles = ["mic", "camera", "screen", "screen-audio"];
    assert_eq!(rows.len(), roles.len());
    for (index, row) in rows.iter().enumerate() {
        let fields: Vec<_> = row.split_ascii_whitespace().collect();
        assert_eq!(fields.len(), 5);
        assert_eq!(fields[0], roles[index]);
        let i = index as u8;
        let body = bytes(fields[3]);
        let packet = bytes(fields[4]);
        let metadata = [&packet[..34], &packet[38..50]].concat();
        assert_eq!(&metadata[..4], b"KRF2");
        let scope = signed::Scope {
            call: bytes(fields[1]).try_into().unwrap(),
            epoch: 7,
            track: [0xa1 + i; 16],
        };
        assert_eq!(scope.track, metadata[4..20]);
        let kid = u64::from_be_bytes(scope.track[..8].try_into().unwrap());
        let key = [0x10 + i; 32];
        let suite = Suite::Aes128GcmSha256;
        let mut tx = signed::Sender::new(suite, kid, &key, scope, &[0x20 + i; 32]).unwrap();
        assert_eq!(tx.public_key().as_slice(), bytes(fields[2]));
        let mut rx = signed::Receiver::new(suite, kid, &key, scope, &tx.public_key()).unwrap();
        let plain: Vec<_> = (i..i + 14).collect();
        let mut storage = [0; 14 + signed::OVERHEAD];
        storage[MAX_HEADER..MAX_HEADER + 14].copy_from_slice(&plain);
        let wire = tx.seal_in_place(&mut storage, 14, &metadata).unwrap();
        assert_eq!(wire, body.as_slice());
        let mut changed = metadata.clone();
        changed[34] ^= 1;
        assert!(rx.open_in_place(&mut body.clone(), &changed).is_err());
        let mut received = body.clone();
        assert_eq!(rx.open_in_place(&mut received, &metadata).unwrap(), plain);
        assert!(rx.open_in_place(&mut body.clone(), &metadata).is_err());
    }
}

#[test]
fn native_rtp_callbacks_match_browser_grants_and_codec_prefixes() {
    let samples = include_str!("../../protocol/src/test/resources/forwarded-rtp.txt");
    assert_eq!(samples.lines().count(), 5);
    for (i, row) in samples.lines().skip(1).enumerate() {
        let fields: Vec<_> = row.split_ascii_whitespace().collect();
        assert_eq!(fields.len(), 5);
        let role = fields[0];
        let video = matches!(role, "camera" | "screen");
        let aad = format!("kithmoot/forwarded/rtp/v1/{role}/");
        let mut record = [0u8; 112];
        record[..32].copy_from_slice(&bytes(fields[1]));
        record[32..48].fill(0xa1 + i as u8);
        record[48..80].fill(0x10 + i as u8);
        record[80..].fill(0x20 + i as u8);
        let mut tx = Slot::new(true, video, 7, &mut record, aad.as_bytes()).unwrap();
        assert_eq!(record[80..], bytes(fields[2]));
        let mut rx = Slot::new(false, video, 7, &mut record, aad.as_bytes()).unwrap();
        let plain = bytes(fields[3]);
        let mut buf = plain.clone();
        buf.resize(plain.len() + signed::OVERHEAD, 0);
        let n = tx.transform(&mut buf, plain.len()).unwrap();
        assert_eq!(buf[..n], bytes(fields[4]));
        let mut changed = buf.clone();
        changed[0] ^= 2;
        assert!(rx.transform(&mut changed, n).is_none());
        let mut replay = buf.clone();
        assert_eq!(rx.transform(&mut buf, n), Some(plain.len()));
        assert_eq!(buf[..plain.len()], plain);
        assert!(rx.transform(&mut replay, n).is_none());
    }
}

// Exercise the same in-place receive callback as the Android bridge.
// Generate the next batch separately so sender work is never billed to
// the listener. These are processor timings, not network or audio latency.
#[test]
#[ignore = "explicit native load measurement, run optimised with --nocapture"]
fn signed_audio_receiver_load() {
    use std::time::Instant;

    assert!(!cfg!(debug_assertions), "use the release profile");
    const AUDIO: usize = 60;
    const ROUNDS: usize = 100;
    for sources in [7, 13, 33, 36] {
        let mut slots = Vec::new();
        for i in 0..sources {
            // Disposable, distinct synthetic tracks. No account, room or device input.
            let mut record = [i as u8 + 1; 112];
            record[48..80].fill(64 + i as u8);
            record[80..].fill(128 + i as u8);
            let role = if i < sources - 2 {
                "mic"
            } else {
                "screen-audio"
            };
            let aad = format!("kithmoot/forwarded/rtp/v1/{role}/");
            let tx = Slot::new(true, false, 1, &mut record, aad.as_bytes()).unwrap();
            let rx = Slot::new(false, false, 1, &mut record, aad.as_bytes()).unwrap();
            slots.push((tx, rx));
        }
        let mut pending = vec![([0xf8; AUDIO + signed::OVERHEAD], 0); sources * ROUNDS];
        let mut times = Vec::new();
        for _ in 0..5 {
            for batch in pending.chunks_exact_mut(sources) {
                for ((tx, _), (buf, n)) in slots.iter_mut().zip(batch) {
                    buf.fill(0xf8);
                    *n = tx.transform(buf, AUDIO).unwrap();
                }
            }
            for batch in pending.chunks_exact_mut(sources) {
                let start = Instant::now();
                for ((_, rx), (buf, n)) in slots.iter_mut().zip(batch) {
                    assert_eq!(rx.transform(buf, *n), Some(AUDIO));
                    assert_eq!(buf[..AUDIO], [0xf8; AUDIO]);
                }
                times.push(start.elapsed().as_micros() as u64);
            }
        }
        times.sort_unstable();
        println!(
            "sources={sources} rounds={} frames_per_second={} mean_round_us={} p95_round_us={} max_round_us={} over_20ms={}",
            times.len(),
            sources * 50,
            times.iter().sum::<u64>() / times.len() as u64,
            times[times.len() * 95 / 100 - 1],
            times.last().unwrap(),
            times.iter().filter(|&&t| t > 20_000).count()
        );
    }
}
