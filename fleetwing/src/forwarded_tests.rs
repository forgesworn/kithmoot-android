//! The experimental forwarded profile signs the full sample, without the
//! clear codec prefix used by WebRTC slots. Check the pinned native library
//! against the actual Wasm output without touching the WebRTC callbacks.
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
