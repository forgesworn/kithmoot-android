# Live persistent admission codecs

The protocol module implements the opt-in `persistent-live-v1` descriptor,
request and answer profile from fold-kit. Its source specification is
[the shared wire profile](https://github.com/forgesworn/fold-kit/blob/476edf3/docs/live-persistent-admission.md). The verbatim synthetic
fixture is `protocol/src/test/resources/live-persistent-vectors.json`.

This is a codec prerequisite for fresh offline entry. No app route invokes it
yet. Saved-room nearby reopening continues to use its existing path.

The challenge uses a fresh one-use key and a distinct bearer-derived request
key. Only the original persistent link's root may answer. The response binds
the original request, expected room and expiry, and carries the unchanged
signed kind 1463 invitation. There is no delegation. `epochHint` remains
separate from the invitation's epoch-zero secret. Readers bound inputs and
refuse duplicate tags, duplicate JSON fields, noncanonical numbers, wrong
authority/room/request/key, stale responses and malformed nested invitations.
`parseLivePersistentEvent` is the bounded raw JSON reader; use it before a
generic event parser can discard extra fields or coerce strings to numbers.

Before exposing fresh Nearby joining:

- Recover the root's durable active/retired/closed/pending invitation state and
  enforce one logical authority writer. A legacy keeper file alone is not
  sufficient. Serialise response handoff with retirement, closure and rekey.
- Own challenge cancellation, monotonic deadline, retries, replay consumption,
  key deletion and global resource budgets. A stateless codec does not do this.
- Require fresh authenticated epoch admission even when the hint is zero.
  The existing settle-delay fast path cannot prove this. Unknown and removed
  participants keep their current policy; obtaining epoch zero never calls
  `letIn` using an unproved identity claim.
- Carry the separate discovery descriptor alongside the original invitation,
  select Nearby before opening any transport, and preserve permissions and
  zero-fallback behaviour on all failures. Signed relay hints do not choose a
  different route. No implicit control forwarding is enabled.
- Measure actual new RoomSession admission, cold keeper recovery, UI/network
  isolation and physical BLE. The unit/vector tests do not establish these.

The request/answer reuse ephemeral kinds 20466/20467 with a distinct encrypted
profile. Existing persistent and legacy delegation vectors remain unchanged.
No radio, public relay, MeshCore data type or production room is involved.

Local validation: all 390 protocol tests pass, including 24 shared fixtures
and four additional boundary tests. Request/answer encoders reproduce the
TypeScript ciphertext, event ID and signature with the fixture nonces and
BIP-340 auxiliary randomness. Fixture source: fold-kit `476edf3`; SHA-256
`3797de22214968fc91b4e052d22f496b7ab982c8a0ee9307784de596a54f3a9a`.
App build/lint and hosted checks are recorded by the pull request, separately
from this local JVM proof.

## Joining over a real Bluetooth link

Two phones could not complete a join on 29 December 2026 (Galaxy A32 keeping,
Pixel 10 Pro XL joining), though every fixture passed. The fixtures delivered
in a millisecond over a link that was always up. `SlowMeshPair` stands in for
the measured one, and `NearbyJoinSlowLinkTest` joins over it.

- **Nothing is signed before it can be sent.** The joiner waits up to 90 s for
  a link, then starts the challenge and its own 90 s.
- **The proof starts the second stage and no more.** The shared profile calls a
  verified answer "evidence of the root's state at the time it was signed, not
  a lease", and leaves an unknown participant "pending for the existing
  admission decision". So the proof must be live when the stage starts, and
  then a person has three minutes. Entry still needs the root's own unexpired
  grant for the joiner's latest question. A retired link still ends the wait.
- **The keeper answers when the person is let in.** A question refused as
  "unknown" is answered again once its asker is approved, as `hostRoomEpoch`
  in fold-kit does. The approval is saved first and stands if the answer can't
  be sent. The next question gets it, or with the allowance below spent, the
  next one after some of it returns.
- **Both screens stay on.** The keeping phone stops keeping the room when its
  screen goes off, so it stays on while a request waits for an answer. The
  joining phone stays on for the whole wait.
- **Questions are few.** The keeper may send 48 KB nearby in 62 minutes. The
  same question repeats every 15 s only until anything answers it, goes again
  if a lost link returns, and is renewed after 60 s. A join costs the keeper
  about 8 KB, and a wait nobody answers about 17 KB.
- **The keeper announces itself once a heartbeat.** Its five-second self-check
  used to announce each time, which filled the link.
