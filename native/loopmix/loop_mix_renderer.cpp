// Ame: the Automix loop mix's renderer. See loop_mix_renderer.h.
//
// Copyright (C) 2026 Kushagra Singh. GPL-3.0-or-later, with the rest of BitChord.
#include "loopmix/loop_mix_renderer.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace ame::loopmix {

namespace {

/** Filter coefficients are recomputed at most this often; gains ramp per sample. */
constexpr int kControlFrames = 64;
/** The incoming deck's last fade, to its own player: identical audio crossed this fast is heard as one. */
constexpr double kFadeSeconds = 0.025;
constexpr double kPi = 3.14159265358979323846;

/** Pre-allocated audio-thread working buffer size (matches PrecisionAudioSink::DEFAULT_CAPACITY_FRAMES). */
constexpr int kInitialBlockFrames = 4096;
/** Equal-power micro-crossfade across loop wraps (~11ms) so bar repeats never click. */
constexpr double kLoopSeamSeconds = 0.011;
/** Maximum safe double-to-int64 conversion ceiling (well below INT64_MAX). */
constexpr double kMaxInt64Release = 4.0e18;

/**
 * Bit-level finite check that remains reliable even when compiled with -ffast-math.
 * Replaces NaN / Inf with 0.0f and clamps extreme values to avoid poisoning downstream IIR stages.
 */
inline float SanitizeSample(float x) {
  uint32_t bits = 0;
  std::memcpy(&bits, &x, sizeof(bits));
  if ((bits & 0x7f800000u) == 0x7f800000u) return 0.0f;
  if (x > 8.0f) return 8.0f;
  if (x < -8.0f) return -8.0f;
  return x;
}

inline bool IsFiniteDouble(double x) {
  uint64_t bits = 0;
  std::memcpy(&bits, &x, sizeof(bits));
  return (bits & 0x7ff0000000000000ull) != 0x7ff0000000000000ull;
}

}  // namespace

float Envelope::at(double time) const {
  const size_t count = std::min(times.size(), values.size());
  if (count == 0) return 0.f;
  if (time <= times[0]) return values[0];
  if (time >= times[count - 1]) return values[count - 1];
  // Envelopes are a handful of points; a linear scan beats a search's branches.
  size_t i = 1;
  while (i < count && times[i] < time) ++i;
  if (i >= count) return values[count - 1];
  const double t0 = times[i - 1], t1 = times[i];
  const double f = t1 > t0 ? std::clamp((time - t0) / (t1 - t0), 0.0, 1.0) : 1.0;
  const double v0 = values[i - 1], v1 = values[i];
  if (exponential && v0 > 0 && v1 > 0) return float(v0 * std::pow(v1 / v0, f));
  return float(v0 + (v1 - v0) * f);
}

void Biquad::lowShelf(double sampleRate, double frequency, double gainDb) {
  if (sampleRate <= 0.0 || !IsFiniteDouble(frequency) || !IsFiniteDouble(gainDb)) {
    bypass();
    return;
  }
  const double safeFreq = std::clamp(frequency, 10.0, sampleRate * 0.45);
  const double safeDb = std::clamp(gainDb, -48.0, 24.0);
  // RBJ cookbook, shelf slope 1: the Web Audio lowshelf the web player's EQ uses.
  const double a = std::pow(10.0, safeDb / 40.0);
  const double w0 = 2.0 * kPi * safeFreq / sampleRate;
  const double cosw = std::cos(w0), sinw = std::sin(w0);
  const double alpha = sinw / 2.0 * std::sqrt(2.0);
  const double sq = 2.0 * std::sqrt(a) * alpha;
  const double a0 = (a + 1.0) + (a - 1.0) * cosw + sq;
  if (std::abs(a0) < 1e-12) {
    bypass();
    return;
  }
  b0 = float(a * ((a + 1.0) - (a - 1.0) * cosw + sq) / a0);
  b1 = float(2.0 * a * ((a - 1.0) - (a + 1.0) * cosw) / a0);
  b2 = float(a * ((a + 1.0) - (a - 1.0) * cosw - sq) / a0);
  a1 = float(-2.0 * ((a - 1.0) + (a + 1.0) * cosw) / a0);
  a2 = float(((a + 1.0) + (a - 1.0) * cosw - sq) / a0);
}

void Biquad::highPass(double sampleRate, double frequency, double q) {
  if (sampleRate <= 0.0 || !IsFiniteDouble(frequency) || !IsFiniteDouble(q) || q <= 0.0) {
    bypass();
    return;
  }
  const double safeFreq = std::clamp(frequency, 10.0, sampleRate * 0.45);
  const double safeQ = std::clamp(q, 0.1, 10.0);
  const double w0 = 2.0 * kPi * safeFreq / sampleRate;
  const double cosw = std::cos(w0), sinw = std::sin(w0);
  const double alpha = sinw / (2.0 * safeQ);
  const double a0 = 1.0 + alpha;
  if (std::abs(a0) < 1e-12) {
    bypass();
    return;
  }
  b0 = float((1.0 + cosw) / 2.0 / a0);
  b1 = float(-(1.0 + cosw) / a0);
  b2 = b0;
  a1 = float(-2.0 * cosw / a0);
  a2 = float((1.0 - alpha) / a0);
}

int64_t Deck::sampleAt(int64_t unwrapped) const {
  int64_t index = unwrapped;
  const int64_t length = loopEnd - loopStart;
  if (length > 0 && unwrapped >= loopEnd) {
    if (!IsFiniteDouble(releaseAt) || releaseAt >= kMaxInt64Release ||
        double(unwrapped) < releaseAt) {
      index = loopStart + (unwrapped - loopStart) % length;
    } else {
      // Let go: the song carries on from the loop's end.
      const int64_t releaseSample = int64_t(std::llround(releaseAt));
      index = loopEnd + (unwrapped - releaseSample);
    }
  }
  const int64_t available = int64_t(std::min(left.size(), right.size()));
  return (index >= 0 && index < available) ? index : -1;
}

void Deck::readSample(int64_t unwrapped, int64_t seamFrames, float& outL, float& outR) const {
  const int64_t index = sampleAt(unwrapped);
  if (index < 0) {
    outL = 0.f;
    outR = 0.f;
    return;
  }
  float l = left[index];
  float r = right[index];

  // Smooth equal-power loop-wrap splice: over the final [seamFrames] before any
  // wrap (never on the final release pass), blend into the actual pre-roll audio
  // immediately preceding [loopStart] so waveform phase & slope match seamlessly.
  const int64_t length = loopEnd - loopStart;
  const int64_t safeSeam = std::min(seamFrames, length / 8);
  if (safeSeam > 8 && loopStart >= safeSeam && unwrapped >= loopStart) {
    const bool willRelease = IsFiniteDouble(releaseAt) && releaseAt < kMaxInt64Release &&
                             double(unwrapped + safeSeam) >= releaseAt;
    if (!willRelease) {
      const int64_t pos = (unwrapped - loopStart) % length;
      const int64_t fadeStart = length - safeSeam;
      if (pos >= fadeStart) {
        const int64_t preIndex = loopStart - safeSeam + (pos - fadeStart);
        const int64_t available = int64_t(std::min(left.size(), right.size()));
        if (preIndex >= 0 && preIndex < available) {
          const double t = double(pos - fadeStart) / double(safeSeam);
          const float angle = float(t * (kPi * 0.5));
          const float gOut = std::cos(angle);
          const float gIn = std::sin(angle);
          l = l * gOut + left[preIndex] * gIn;
          r = r * gOut + right[preIndex] * gIn;
        }
      }
    }
  }
  outL = l;
  outR = r;
}

double Deck::trackSecondsAt(double unwrapped, double sampleRate) const {
  if (sampleRate <= 0.0) return regionStart;
  double position = unwrapped;
  const double length = double(loopEnd - loopStart);
  if (length > 0.0 && unwrapped >= double(loopEnd)) {
    if (unwrapped < releaseAt) {
      position = loopStart + std::fmod(unwrapped - loopStart, length);
    } else {
      position = loopEnd + (unwrapped - releaseAt);
    }
  }
  return regionStart + position / sampleRate;
}

double Deck::releasedPositionOf(double seconds, double sampleRate) const {
  return releaseAt + ((seconds - regionStart) * sampleRate - double(loopEnd));
}

double Deck::knotHeard(double t) const {
  const size_t count = std::min(knotTimes.size(), knotPositions.size());
  if (count == 0) return 0.0;
  if (t <= knotTimes[0]) {
    return knotPositions[0] + (t - knotTimes[0]) * knotRate(knotTimes[0]);
  }
  if (t >= knotTimes[count - 1]) return knotPositions[count - 1];
  auto begin = knotTimes.begin();
  auto end = begin + static_cast<std::ptrdiff_t>(count);
  size_t i = static_cast<size_t>(std::upper_bound(begin, end, t) - begin);
  i = std::clamp<size_t>(i, 1, count - 1);
  const double dt = knotTimes[i] - knotTimes[i - 1];
  const double f = dt > 1e-9 ? std::clamp((t - knotTimes[i - 1]) / dt, 0.0, 1.0) : 1.0;
  return knotPositions[i - 1] + (knotPositions[i] - knotPositions[i - 1]) * f;
}

double Deck::knotRate(double t) const {
  const size_t count = std::min(knotTimes.size(), knotPositions.size());
  if (count < 2) return 1.0;
  auto begin = knotTimes.begin();
  auto end = begin + static_cast<std::ptrdiff_t>(count);
  size_t i = static_cast<size_t>(std::upper_bound(begin, end, t) - begin);
  i = std::clamp<size_t>(i, 1, count - 1);
  const double dt = knotTimes[i] - knotTimes[i - 1];
  if (dt <= 1e-9) return 1.0;
  return std::clamp((knotPositions[i] - knotPositions[i - 1]) / dt, 0.125, 4.0);
}

Renderer::Renderer(int sampleRate) : sampleRate_(sampleRate) {}

void Renderer::prepare() {
  prepared_ = false;
  if (sampleRate_ <= 0) {
    for (Deck& deck : decks_) {
      deck.started = false;
      deck.finished = true;
    }
    return;
  }

  int maxSeekLength = 0;
  for (Deck& deck : decks_) {
    // The cheaper preset with its computation spread evenly: the mix is
    // written well ahead of the speaker, so latency costs nothing, and an even
    // load keeps the playback thread's blocks short.
    deck.stretch.presetCheaper(2, float(sampleRate_), true);
    maxSeekLength = std::max(maxSeekLength, std::max(0, deck.stretch.seekLength()));
    deck.started = false;
    const size_t audioLen = std::min(deck.left.size(), deck.right.size());
    const size_t knots = std::min(deck.knotTimes.size(), deck.knotPositions.size());
    deck.finished = (audioLen == 0 || knots < 2 || deck.loopEnd <= deck.loopStart);
    deck.shelf.bypass();
    deck.highPass.bypass();
    deck.shelfDb = 0.f;
    deck.highPassFreq = 0.f;
  }

  // Pre-allocate scratch buffers off the audio thread so render() never allocates in steady state.
  const size_t initialIn = static_cast<size_t>(std::max(maxSeekLength, kInitialBlockFrames * 4));
  const size_t initialOut = static_cast<size_t>(kInitialBlockFrames);
  inLeft_.assign(std::max<size_t>(1, initialIn), 0.f);
  inRight_.assign(std::max<size_t>(1, initialIn), 0.f);
  outLeft_.assign(initialOut, 0.f);
  outRight_.assign(initialOut, 0.f);
  mixLeft_.assign(initialOut, 0.f);
  mixRight_.assign(initialOut, 0.f);
  prepared_ = true;
}

int64_t Renderer::firstFrame() const {
  if (!prepared_ || sampleRate_ <= 0) return 0;
  double first = 0.0;
  for (const Deck& deck : decks_) {
    if (deck.knotTimes.empty()) continue;
    const double latency = deck.stretch.outputLatency() / double(sampleRate_);
    first = std::min(first, deck.knotTimes.front() / double(sampleRate_) - deck.preroll - latency);
  }
  return int64_t(std::floor(first * double(sampleRate_)));
}

void Renderer::render(int64_t frame, float* interleaved, int frames) {
  if (interleaved == nullptr || frames <= 0) return;
  if (!prepared_ || sampleRate_ <= 0) {
    std::fill(interleaved, interleaved + static_cast<size_t>(frames) * 2, 0.f);
    return;
  }
  if (int(mixLeft_.size()) < frames) {
    mixLeft_.resize(static_cast<size_t>(frames));
    mixRight_.resize(static_cast<size_t>(frames));
  }
  std::fill(mixLeft_.begin(), mixLeft_.begin() + frames, 0.f);
  std::fill(mixRight_.begin(), mixRight_.begin() + frames, 0.f);
  for (Deck& deck : decks_) renderDeck(deck, frame, frames);
  for (int i = 0; i < frames; ++i) {
    interleaved[2 * i] = SanitizeSample(mixLeft_[i]);
    interleaved[2 * i + 1] = SanitizeSample(mixRight_[i]);
  }
}

void Renderer::renderDeck(Deck& deck, int64_t frame, int frames) {
  if (deck.finished) return;
  const size_t knots = std::min(deck.knotTimes.size(), deck.knotPositions.size());
  if (knots < 2) {
    deck.finished = true;
    return;
  }
  const double sr = double(sampleRate_);
  const double blockStart = double(frame) / sr;
  const double blockEnd = double(frame + frames) / sr;
  if (blockStart >= deck.stopAt) {
    deck.finished = true;
    return;
  }
  const double inLatency = double(deck.stretch.inputLatency());
  const double outLatency = double(deck.stretch.outputLatency());
  const double startTime = deck.knotTimes.front() / sr - deck.preroll - outLatency / sr;
  const double frameStart = double(frame);
  const double frameEnd = double(frame + frames);
  const int64_t seamFrames = std::max<int64_t>(0, int64_t(std::llround(kLoopSeamSeconds * sr)));
  if (!deck.started) {
    if (blockEnd <= startTime) return;
    // Seeded at this block's start, its read pointer the stretch's own latency
    // ahead of what will be heard: the first outLatency samples are pre-roll,
    // over by the time the deck's gain opens.
    const double rate = deck.knotRate(frameStart);
    deck.heardPos = deck.knotHeard(frameStart);
    deck.readPos = deck.heardPos + inLatency + rate * outLatency;
    const int seekLength = std::max(0, deck.stretch.seekLength());
    if (int(inLeft_.size()) < std::max(1, seekLength)) {
      const size_t sz = static_cast<size_t>(std::max(1, seekLength));
      inLeft_.resize(sz);
      inRight_.resize(sz);
    }
    const int64_t first = int64_t(std::llround(deck.readPos)) - seekLength;
    for (int i = 0; i < seekLength; ++i) {
      deck.readSample(first + i, seamFrames, inLeft_[i], inRight_[i]);
    }
    float* seekInput[2] = {inLeft_.data(), inRight_.data()};
    deck.stretch.reset();
    if (seekLength > 0) {
      deck.stretch.seek(seekInput, seekLength, rate);
    }
    deck.readPos = double(first + seekLength);
    deck.started = true;
  }

  // Where the block must end, heard: on the knots, or (past the last one, the
  // incoming song running on) at rate 1.
  double heardEnd;
  double rateEnd;
  const double lastKnot = deck.knotTimes[knots - 1];
  if (frameEnd <= lastKnot) {
    heardEnd = deck.knotHeard(frameEnd);
    rateEnd = deck.knotRate(frameEnd - 1.0);
  } else if (deck.runOn) {
    const double from = std::max(frameStart, lastKnot);
    const double base = frameStart < lastKnot ? deck.knotPositions[knots - 1] : deck.heardPos;
    heardEnd = base + (frameEnd - from);
    rateEnd = 1.0;
  } else {
    heardEnd = deck.knotPositions[knots - 1];
    rateEnd = deck.knotRate(lastKnot - 1.0);
  }
  const double readEnd = heardEnd + inLatency + rateEnd * outLatency;
  const double rawNeeded = std::floor(readEnd - deck.readPos);
  const int inputSamples = IsFiniteDouble(rawNeeded)
                               ? int(std::clamp(rawNeeded, 0.0, double(frames) * 8.0))
                               : 0;
  if (int(inLeft_.size()) < std::max(1, inputSamples)) {
    const size_t sz = static_cast<size_t>(std::max(1, inputSamples));
    inLeft_.resize(sz);
    inRight_.resize(sz);
  }
  const int64_t readFrom = int64_t(std::floor(deck.readPos));
  for (int i = 0; i < inputSamples; ++i) {
    deck.readSample(readFrom + i, seamFrames, inLeft_[i], inRight_[i]);
  }
  deck.readPos += double(inputSamples);

  if (int(outLeft_.size()) < frames) {
    outLeft_.resize(static_cast<size_t>(frames));
    outRight_.resize(static_cast<size_t>(frames));
  }
  float* input[2] = {inLeft_.data(), inRight_.data()};
  float* output[2] = {outLeft_.data(), outRight_.data()};
  deck.stretch.process(input, inputSamples, output, frames);

  const double heardStart = deck.heardPos;
  deck.heardPos = heardEnd;
  deck.heard.store(deck.trackSecondsAt(heardEnd, sr), std::memory_order_relaxed);

  // Gain, bass shelf and high-pass, in control blocks; the gain ramps per sample.
  const double fadeAt = deck.fadeOutAt.load(std::memory_order_relaxed);
  const double fadeSamples = std::max(1.0, kFadeSeconds * sr);
  for (int at = 0; at < frames; at += kControlFrames) {
    const int count = std::min(kControlFrames, frames - at);
    const double t0 = double(frame + at) / sr;
    const double t1 = double(frame + at + count) / sr;
    if (!deck.lowDb.empty()) {
      const float db = deck.lowDb.at((t0 + t1) * 0.5);
      if (std::abs(db - deck.shelfDb) > 0.01f) {
        deck.shelfDb = db;
        if (std::abs(db) < 0.01f) {
          deck.shelf.bypass();
        } else {
          deck.shelf.lowShelf(sr, 250.0, db);
        }
      }
    }
    if (!deck.highPassHz.empty()) {
      const float hz = deck.highPassHz.at((t0 + t1) * 0.5);
      if (std::abs(hz - deck.highPassFreq) > 0.5f) {
        deck.highPassFreq = hz;
        if (hz <= 20.5f) {
          deck.highPass.bypass();
        } else {
          deck.highPass.highPass(sr, hz, 0.7);
        }
      }
    }
    const float g0 = deck.gain.empty() ? 1.f : deck.gain.at(t0);
    const float g1 = deck.gain.empty() ? 1.f : deck.gain.at(t1);
    const float invCount = 1.f / float(count);
    const double invFrames = 1.0 / double(frames);
    for (int i = 0; i < count; ++i) {
      const int n = at + i;
      float g = (g0 + (g1 - g0) * (float(i) * invCount)) * deck.level;
      if (fadeAt >= 0.0) {
        const double heard = heardStart + (heardEnd - heardStart) * (double(n) * invFrames);
        const double fade = std::clamp((fadeAt + fadeSamples - heard) / fadeSamples, 0.0, 1.0);
        g *= float(fade);
      }
      float l = deck.shelf.tick(0, SanitizeSample(outLeft_[n]));
      float r = deck.shelf.tick(1, SanitizeSample(outRight_[n]));
      l = deck.highPass.tick(0, l);
      r = deck.highPass.tick(1, r);
      mixLeft_[n] += l * g;
      mixRight_[n] += r * g;
    }
  }
  if (fadeAt >= 0.0 && heardStart > fadeAt + fadeSamples) deck.finished = true;
}

}  // namespace ame::loopmix
