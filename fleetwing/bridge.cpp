// WebRTC owns a reference for as long as a callback can run. Kotlin owns
// another, so retiring a pair can stop and erase it before WebRTC lets go.
#include "api/crypto/frame_decryptor_interface.h"
#include "api/crypto/frame_encryptor_interface.h"
#include <atomic>
#include <cstring>
#include <jni.h>
#include <mutex>

extern "C" {
struct Slot;
Slot* fw_new(bool, bool, uint64_t, uint8_t*, const uint8_t*, size_t);
size_t fw_transform(Slot*, uint8_t*, size_t, size_t);
void fw_drop(Slot*);
}

namespace {
using namespace webrtc;
constexpr size_t overhead = 97;

template<class Interface>
class Callback : public Interface {
 public:
  explicit Callback(bool video, bool enabled = true) : video_(video), enabled_(enabled) {}
  void AddRef() const override { ++refs_; }
  RefCountReleaseStatus Release() const override {
    if (--refs_ != 0) return RefCountReleaseStatus::kOtherRefsRemained;
    delete this;
    return RefCountReleaseStatus::kDroppedLastRef;
  }
  bool initialise(bool send, uint64_t epoch, uint8_t* record, const uint8_t* aad, size_t len) {
    std::lock_guard lock(mutex_);
    if (slot_ || retired_) return false;
    slot_ = fw_new(send, video_, epoch, record, aad, len);
    return slot_ != nullptr;
  }
  // The publication owner may revoke capture while retaining the signed
  // generation. Serialize with transform and stop, including callbacks
  // already queued on the WebRTC worker. Never revive a retired record.
  bool setEnabled(bool enabled) {
    std::lock_guard lock(mutex_);
    if (!slot_ || retired_) return false;
    enabled_ = enabled;
    return true;
  }
  void stop() {
    std::lock_guard lock(mutex_);
    retired_ = true;
    fw_drop(slot_);
    slot_ = nullptr;
  }
  uint64_t count() const { return count_.load(); }
 protected:
  ~Callback() override { fw_drop(slot_); }
  size_t process(MediaType type, std::span<const uint8_t> in, std::span<uint8_t> out, size_t extra) {
    if (type != (video_ ? MediaType::VIDEO : MediaType::AUDIO) ||
        in.empty() || in.size() > 8 * 1024 * 1024 || out.size() < in.size() + extra) return 0;
    std::lock_guard lock(mutex_);
    if (!slot_ || !enabled_) return 0;
    // WebRTC can use overlapping views when decrypting.
    memmove(out.data(), in.data(), in.size());
    if (extra) memset(out.data() + in.size(), 0, extra);
    const auto n = fw_transform(slot_, out.data(), in.size() + extra, in.size());
    if (n) ++count_;
    return n;
  }
 private:
  mutable std::atomic<int> refs_{1};
  const bool video_;
  bool enabled_;
  std::mutex mutex_;
  bool retired_ = false;
  Slot* slot_ = nullptr;
  std::atomic<uint64_t> count_{0};
};

class Sender final : public Callback<FrameEncryptorInterface> {
 public:
  using Callback::Callback;
  int Encrypt(MediaType type, uint32_t, std::span<const uint8_t>, std::span<const uint8_t> in,
              std::span<uint8_t> out, size_t* written) override {
    *written = process(type, in, out, overhead);
    return *written ? 0 : 1;
  }
  size_t GetMaxCiphertextByteSize(MediaType, size_t n) override { return n + overhead; }
};

class Receiver final : public Callback<FrameDecryptorInterface> {
 public:
  using Callback::Callback;
  Result Decrypt(MediaType type, const std::vector<uint32_t>&, std::span<const uint8_t>,
                 std::span<const uint8_t> in, std::span<uint8_t> out) override {
    size_t n = process(type, in, out, 0);
    return {n ? Status::kOk : Status::kFailedToDecrypt, n};
  }
  size_t GetMaxPlaintextByteSize(MediaType, size_t n) override { return n; }
};
} // namespace

#define JNI(name) Java_dev_forgesworn_kithmoot_media_FleetwingNative_##name
extern "C" JNIEXPORT jlong JNICALL JNI(create)(JNIEnv*, jobject, jboolean send, jboolean video) {
  if (send) return reinterpret_cast<jlong>(new Sender(video));
  return reinterpret_cast<jlong>(new Receiver(video));
}

// Forwarded senders are dormant even after key installation. A negotiated
// slot is not permission to encrypt output from a shared native recorder.
extern "C" JNIEXPORT jlong JNICALL JNI(createDormantSender)(JNIEnv*, jobject, jboolean video) {
  return reinterpret_cast<jlong>(new Sender(video, false));
}
extern "C" JNIEXPORT jboolean JNICALL JNI(allowPublication)(JNIEnv*, jobject, jlong ptr, jboolean enabled) {
  return ptr && reinterpret_cast<Sender*>(ptr)->setEnabled(enabled);
}

extern "C" JNIEXPORT jboolean JNICALL JNI(initialise)(JNIEnv* env, jobject, jlong ptr, jboolean send,
    jint epoch, jbyteArray data, jbyteArray meta) {
  auto len = env->GetArrayLength(meta);
  if (!ptr || epoch < 0 || env->GetArrayLength(data) != 112 || len <= 0 || len > 512) return false;
  uint8_t record[112], aad[512];
  env->GetByteArrayRegion(data, 0, 112, reinterpret_cast<jbyte*>(record));
  env->GetByteArrayRegion(meta, 0, len, reinterpret_cast<jbyte*>(aad));
  bool ok = send ? reinterpret_cast<Sender*>(ptr)->initialise(true, epoch, record, aad, len)
                 : reinterpret_cast<Receiver*>(ptr)->initialise(false, epoch, record, aad, len);
  if (send && ok) env->SetByteArrayRegion(data, 80, 32, reinterpret_cast<jbyte*>(record + 80));
  for (volatile uint8_t& byte : record) byte = 0;
  return ok;
}

extern "C" JNIEXPORT jlong JNICALL JNI(count)(JNIEnv*, jobject, jlong ptr, jboolean send) {
  return send ? reinterpret_cast<Sender*>(ptr)->count() : reinterpret_cast<Receiver*>(ptr)->count();
}
extern "C" JNIEXPORT void JNICALL JNI(retire)(JNIEnv*, jobject, jlong ptr, jboolean send) {
  if (send) {
    auto* tx = reinterpret_cast<Sender*>(ptr);
    tx->stop();
    tx->Release();
  } else {
    auto* rx = reinterpret_cast<Receiver*>(ptr);
    rx->stop();
    rx->Release();
  }
}
