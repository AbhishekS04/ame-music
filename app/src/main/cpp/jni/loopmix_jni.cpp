// JNI bridge for the Automix loop mix renderer (native/loopmix/). Every call
// but render() is made while the mix is being set up; render() runs on the
// player's playback thread, inside its audio sink.
//
// Copyright (C) 2026 Kushagra Singh. GPL-3.0-or-later, with the rest of BitChord.
#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <new>

#include "loopmix/loop_mix_renderer.h"

using ame::loopmix::Deck;
using ame::loopmix::Envelope;
using ame::loopmix::Renderer;

namespace {

constexpr jint kMinSampleRate = 8000;
constexpr jint kMaxSampleRate = 384000;
// 1024 stereo frames = 8 KB on the stack: matches PrecisionAudioSink::GENERATED_FRAMES
// in a single pass with zero heap allocations and without pinning ART GC via
// GetPrimitiveArrayCritical during Signalsmith Stretch STFT work.
constexpr jint kRenderChunkFrames = 1024;

inline bool IsFiniteDouble(double x) {
  uint64_t bits = 0;
  std::memcpy(&bits, &x, sizeof(bits));
  return (bits & 0x7ff0000000000000ull) != 0x7ff0000000000000ull;
}

inline bool IsFiniteFloat(float x) {
  uint32_t bits = 0;
  std::memcpy(&bits, &x, sizeof(bits));
  return (bits & 0x7f800000u) != 0x7f800000u;
}

Renderer* From(jlong handle) { return reinterpret_cast<Renderer*>(handle); }

Deck* DeckOf(jlong handle, jint index) {
  if (handle == 0 || index < 0 || index > 1) return nullptr;
  return &From(handle)->deck(index);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeCreate(
    JNIEnv*, jclass, jint sampleRate) {
  if (sampleRate < kMinSampleRate || sampleRate > kMaxSampleRate) return 0;
  return reinterpret_cast<jlong>(new (std::nothrow) Renderer(sampleRate));
}

JNIEXPORT void JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeDestroy(
    JNIEnv*, jclass, jlong handle) {
  if (handle == 0) return;
  delete From(handle);
}

JNIEXPORT void JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeSetDeck(
    JNIEnv* env, jclass, jlong handle, jint index, jfloatArray left, jfloatArray right,
    jdouble regionStart, jlong loopStart, jlong loopEnd, jdouble releaseAt,
    jdoubleArray knotFrames, jdoubleArray knotPositions, jboolean runOn, jdouble stopAt,
    jdouble preroll, jfloat level) {
  Deck* deck = DeckOf(handle, index);
  if (deck == nullptr || left == nullptr || right == nullptr ||
      knotFrames == nullptr || knotPositions == nullptr) {
    return;
  }

  const jsize frames = std::min(env->GetArrayLength(left), env->GetArrayLength(right));
  const jsize knots = std::min(env->GetArrayLength(knotFrames), env->GetArrayLength(knotPositions));
  if (frames <= 0 || knots < 2) {
    deck->left.clear();
    deck->right.clear();
    deck->knotTimes.clear();
    deck->knotPositions.clear();
    return;
  }

  try {
    deck->left.resize(static_cast<size_t>(frames));
    deck->right.resize(static_cast<size_t>(frames));
    deck->knotTimes.resize(static_cast<size_t>(knots));
    deck->knotPositions.resize(static_cast<size_t>(knots));
  } catch (const std::bad_alloc&) {
    deck->left.clear();
    deck->right.clear();
    deck->knotTimes.clear();
    deck->knotPositions.clear();
    return;
  }

  env->GetFloatArrayRegion(left, 0, frames, deck->left.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    deck->left.clear();
    deck->right.clear();
    return;
  }
  env->GetFloatArrayRegion(right, 0, frames, deck->right.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    deck->left.clear();
    deck->right.clear();
    return;
  }
  env->GetDoubleArrayRegion(knotFrames, 0, knots, deck->knotTimes.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    deck->knotTimes.clear();
    deck->knotPositions.clear();
    return;
  }
  env->GetDoubleArrayRegion(knotPositions, 0, knots, deck->knotPositions.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    deck->knotTimes.clear();
    deck->knotPositions.clear();
    return;
  }

  deck->regionStart = IsFiniteDouble(regionStart) ? regionStart : 0.0;
  deck->loopStart = std::max<int64_t>(0, loopStart);
  deck->loopEnd = std::clamp<int64_t>(loopEnd, deck->loopStart, static_cast<int64_t>(frames));
  deck->releaseAt = IsFiniteDouble(releaseAt) ? releaseAt : 1e18;
  deck->runOn = (runOn == JNI_TRUE);
  deck->stopAt = IsFiniteDouble(stopAt) ? stopAt : 1e18;
  deck->preroll = IsFiniteDouble(preroll) ? std::max(0.0, preroll) : 0.4;
  deck->level = IsFiniteFloat(level) ? std::clamp(level, 0.0f, 4.0f) : 1.0f;
}

JNIEXPORT void JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeSetEnvelope(
    JNIEnv* env, jclass, jlong handle, jint index, jint kind, jdoubleArray times, jfloatArray values,
    jboolean exponential) {
  Deck* deck = DeckOf(handle, index);
  if (deck == nullptr || times == nullptr || values == nullptr) return;
  Envelope* envelope =
      kind == 0 ? &deck->gain : kind == 1 ? &deck->lowDb : kind == 2 ? &deck->highPassHz : nullptr;
  if (envelope == nullptr) return;

  const jsize points = std::min(env->GetArrayLength(times), env->GetArrayLength(values));
  if (points <= 0) {
    envelope->times.clear();
    envelope->values.clear();
    envelope->exponential = false;
    return;
  }

  try {
    envelope->times.resize(static_cast<size_t>(points));
    envelope->values.resize(static_cast<size_t>(points));
  } catch (const std::bad_alloc&) {
    envelope->times.clear();
    envelope->values.clear();
    return;
  }

  env->GetDoubleArrayRegion(times, 0, points, envelope->times.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    envelope->times.clear();
    envelope->values.clear();
    return;
  }
  env->GetFloatArrayRegion(values, 0, points, envelope->values.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    envelope->times.clear();
    envelope->values.clear();
    return;
  }
  envelope->exponential = (exponential == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativePrepare(
    JNIEnv*, jclass, jlong handle) {
  if (handle == 0) return;
  try {
    From(handle)->prepare();
  } catch (const std::bad_alloc&) {
    // Leaves renderer unprepared; render() will output silence cleanly.
  }
}

JNIEXPORT jlong JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeFirstFrame(
    JNIEnv*, jclass, jlong handle) {
  return handle != 0 ? From(handle)->firstFrame() : 0;
}

JNIEXPORT void JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeRender(
    JNIEnv* env, jclass, jlong handle, jlong frame, jfloatArray interleaved, jint offsetFrames,
    jint frames) {
  if (handle == 0 || interleaved == nullptr || offsetFrames < 0 || frames <= 0) return;

  const jsize arrayLen = env->GetArrayLength(interleaved);
  const int64_t startSample = static_cast<int64_t>(offsetFrames) * 2;
  const int64_t totalSamples = static_cast<int64_t>(frames) * 2;
  if (startSample < 0 || startSample + totalSamples > static_cast<int64_t>(arrayLen)) {
    return;
  }

  Renderer* renderer = From(handle);
  float chunk[kRenderChunkFrames * 2];
  jint rendered = 0;
  while (rendered < frames) {
    const jint blockFrames = std::min(kRenderChunkFrames, frames - rendered);
    try {
      renderer->render(frame + rendered, chunk, blockFrames);
    } catch (const std::bad_alloc&) {
      std::fill(chunk, chunk + static_cast<size_t>(blockFrames) * 2, 0.0f);
    }
    env->SetFloatArrayRegion(
        interleaved,
        static_cast<jsize>(startSample + static_cast<int64_t>(rendered) * 2),
        blockFrames * 2,
        chunk);
    if (env->ExceptionCheck()) {
      env->ExceptionClear();
      return;
    }
    rendered += blockFrames;
  }
}

JNIEXPORT void JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeSetFadeOut(
    JNIEnv*, jclass, jlong handle, jint index, jdouble trackSeconds) {
  Deck* deck = DeckOf(handle, index);
  if (deck == nullptr) return;
  const double value =
      (!IsFiniteDouble(trackSeconds) || trackSeconds < 0.0)
          ? -1.0
          : deck->releasedPositionOf(trackSeconds, From(handle)->sampleRate());
  deck->fadeOutAt.store(value, std::memory_order_relaxed);
}

JNIEXPORT jdouble JNICALL
Java_com_abhishek_ame_music_playback_loopmix_LoopMixRenderer_nativeHeard(
    JNIEnv*, jclass, jlong handle, jint index) {
  Deck* deck = DeckOf(handle, index);
  return deck != nullptr ? deck->heard.load(std::memory_order_relaxed) : 0.0;
}

}  // extern "C"
