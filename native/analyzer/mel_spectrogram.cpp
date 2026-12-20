/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard), whose native mel
 * front end this file is adapted from almost unchanged.
 *
 * Copyright (C) 2026 SFG545 (original Orchard implementation)
 * Copyright (C) 2026 Kushagra Singh (BitChord adaptation)
 *
 * Orchard's original source is licensed under the GNU Affero General Public
 * License, version 3 or later. Per AGPLv3 section 13, this file is combined
 * here into Ame -- a work licensed under the GNU General Public
 * License, version 3 or later -- and remains itself governed by the AGPLv3
 * as part of that combination.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

#include "mel_spectrogram.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace ame::smart {
namespace {

constexpr double kPi = 3.14159265358979323846;

constexpr double kMinHz = 30.0;
constexpr double kMaxHz = 11000.0;
// The model was trained on log1p(1000 * magnitude); the multiplier is what
// spreads quiet detail across the network's useful input range, so it is
// part of the model contract rather than a taste setting.
constexpr float kLogMultiplier = 1000.0f;
constexpr float kAmplitudeFloor = 1e-10f;

// Slaney mel scale: linear below 1 kHz, logarithmic above. This is the
// variant torchaudio uses by default, and it is not interchangeable with
// the HTK formula -- picking the wrong one silently shifts every filter.
double HzToMel(double hz) {
  constexpr double f_sp = 200.0 / 3.0;
  constexpr double min_log_hz = 1000.0;
  const double min_log_mel = min_log_hz / f_sp;
  const double logstep = std::log(6.4) / 27.0;
  if (hz >= min_log_hz) return min_log_mel + std::log(hz / min_log_hz) / logstep;
  return hz / f_sp;
}

double MelToHz(double mel) {
  constexpr double f_sp = 200.0 / 3.0;
  constexpr double min_log_hz = 1000.0;
  const double min_log_mel = min_log_hz / f_sp;
  const double logstep = std::log(6.4) / 27.0;
  if (mel >= min_log_mel) return min_log_hz * std::exp(logstep * (mel - min_log_mel));
  return f_sp * mel;
}

// One triangular mel filter, stored as the run of FFT bins it actually
// covers.
struct MelFilter {
  size_t first_bin = 0;
  std::vector<float> weights;
};

struct BeatFftTables {
  std::vector<size_t> bit_rev;
  std::vector<float> twiddle_re;
  std::vector<float> twiddle_im;
  std::vector<float> window;
  std::vector<MelFilter> filters;

  BeatFftTables() {
    constexpr size_t n = kBeatSpectrogramFft;
    bit_rev.resize(n);
    for (size_t i = 0; i < n; ++i) {
      size_t x = i;
      size_t r = 0;
      for (size_t bit = n >> 1; bit > 0; bit >>= 1) {
        r = (r << 1) | (x & 1u);
        x >>= 1;
      }
      bit_rev[i] = r;
    }

    twiddle_re.reserve(n);
    twiddle_im.reserve(n);
    for (size_t length = 2; length <= n; length <<= 1) {
      const size_t half = length >> 1;
      const double step = -2.0 * kPi / static_cast<double>(length);
      for (size_t k = 0; k < half; ++k) {
        const double angle = step * static_cast<double>(k);
        twiddle_re.push_back(static_cast<float>(std::cos(angle)));
        twiddle_im.push_back(static_cast<float>(std::sin(angle)));
      }
    }

    // Periodic Hann, matching torch.hann_window(periodic=True).
    window.resize(n);
    for (size_t index = 0; index < n; ++index) {
      window[index] = static_cast<float>(
        0.5 - 0.5 * std::cos(2.0 * kPi * static_cast<double>(index) / static_cast<double>(n))
      );
    }

    // Triangular filters, deliberately *not* area-normalized (`norm=None`).
    const size_t bins = kBeatSpectrogramFft / 2 + 1;
    const double mel_min = HzToMel(kMinHz);
    const double mel_max = HzToMel(kMaxHz);
    const double sample_rate = kBeatSpectrogramSampleRate;

    std::vector<double> edges(kBeatSpectrogramMels + 2);
    for (size_t index = 0; index < edges.size(); ++index) {
      edges[index] = MelToHz(
        mel_min + (mel_max - mel_min) * static_cast<double>(index) / (kBeatSpectrogramMels + 1)
      );
    }

    filters.resize(kBeatSpectrogramMels);
    for (size_t mel = 0; mel < kBeatSpectrogramMels; ++mel) {
      const double left = edges[mel];
      const double centre = edges[mel + 1];
      const double right = edges[mel + 2];
      const auto to_bin = [&](double hz) {
        return hz * kBeatSpectrogramFft / sample_rate;
      };
      const size_t first = static_cast<size_t>(std::max(0.0, std::floor(to_bin(left))));
      const size_t last = std::min(bins - 1, static_cast<size_t>(std::ceil(to_bin(right))));
      if (last < first) continue;

      MelFilter filter;
      filter.first_bin = first;
      filter.weights.reserve(last - first + 1);
      for (size_t bin = first; bin <= last; ++bin) {
        const double hz = static_cast<double>(bin) * sample_rate / kBeatSpectrogramFft;
        const double rising = centre > left ? (hz - left) / (centre - left) : 0.0;
        const double falling = right > centre ? (right - hz) / (right - centre) : 0.0;
        filter.weights.push_back(static_cast<float>(std::max(0.0, std::min(rising, falling))));
      }
      filters[mel] = std::move(filter);
    }
  }
};

const BeatFftTables& Tables() {
  static const BeatFftTables kTables;
  return kTables;
}

void FftFloat(float* re, float* im, const BeatFftTables& tables) {
  constexpr size_t n = kBeatSpectrogramFft;
  const size_t* rev = tables.bit_rev.data();
  for (size_t i = 0; i < n; ++i) {
    const size_t j = rev[i];
    if (i < j) {
      std::swap(re[i], re[j]);
      std::swap(im[i], im[j]);
    }
  }

  const float* w_re = tables.twiddle_re.data();
  const float* w_im = tables.twiddle_im.data();
  size_t tw_offset = 0;
  for (size_t length = 2; length <= n; length <<= 1) {
    const size_t half = length >> 1;
    const float* wr_stage = w_re + tw_offset;
    const float* wi_stage = w_im + tw_offset;
    for (size_t start = 0; start < n; start += length) {
      float* r0 = re + start;
      float* i0 = im + start;
      float* r1 = r0 + half;
      float* i1 = i0 + half;
      for (size_t k = 0; k < half; ++k) {
        const float wr = wr_stage[k];
        const float wi = wi_stage[k];
        const float or_val = r1[k] * wr - i1[k] * wi;
        const float oi_val = r1[k] * wi + i1[k] * wr;
        const float er_val = r0[k];
        const float ei_val = i0[k];
        r0[k] = er_val + or_val;
        i0[k] = ei_val + oi_val;
        r1[k] = er_val - or_val;
        i1[k] = ei_val - oi_val;
      }
    }
    tw_offset += half;
  }
}

void WriteMelRow(
  const float* magnitude,
  const std::vector<MelFilter>& filters,
  float* row
) {
  for (size_t mel = 0; mel < kBeatSpectrogramMels; ++mel) {
    const auto& filter = filters[mel];
    float energy = 0.0f;
    const float* weights = filter.weights.data();
    const size_t count = filter.weights.size();
    const float* mag = magnitude + filter.first_bin;
    for (size_t offset = 0; offset < count; ++offset) {
      energy += mag[offset] * weights[offset];
    }
    row[mel] = std::log1p(kLogMultiplier * std::max(energy, kAmplitudeFloor));
  }
}

}  // namespace

BeatSpectrogram ComputeBeatSpectrogram(
  const std::vector<float>& samples,
  double sample_rate
) {
  BeatSpectrogram result;
  if (std::abs(sample_rate - kBeatSpectrogramSampleRate) > 1.0) return result;

  // torchaudio's stft(center=True, pad_mode="reflect") centres frame f on
  // sample f * hop, which is what puts a predicted beat at f / 50 seconds
  // rather than half a window later.
  const size_t pad = kBeatSpectrogramFft / 2;
  if (samples.size() <= pad + 1) return result;

  std::vector<float> padded;
  padded.reserve(samples.size() + 2 * pad);
  for (size_t index = pad; index >= 1; --index) padded.push_back(samples[index]);
  padded.insert(padded.end(), samples.begin(), samples.end());
  for (size_t index = 1; index <= pad; ++index) {
    padded.push_back(samples[samples.size() - 1 - index]);
  }

  if (padded.size() < kBeatSpectrogramFft) return result;
  const size_t frames = (padded.size() - kBeatSpectrogramFft) / kBeatSpectrogramHop + 1;

  const auto& tables = Tables();
  const float* win = tables.window.data();
  constexpr size_t n = kBeatSpectrogramFft;
  constexpr size_t half = n / 2;
  constexpr size_t bins = half + 1;
  // torchaudio's `normalized=True` divides the transform by sqrt(n_fft).
  const float inv_norm = 1.0f / std::sqrt(static_cast<float>(n));

  result.frames = frames;
  result.values.assign(frames * kBeatSpectrogramMels, 0.0f);

  std::vector<float> re(n);
  std::vector<float> im(n);
  std::vector<float> mag0(bins);
  std::vector<float> mag1(bins);
  const float* src = padded.data();

  // Pack pairs of real frames (frame, frame + 1) into real/imag of a single
  // complex FFT to cut FFT work in half while keeping bit-accurate magnitudes.
  size_t frame = 0;
  for (; frame + 1 < frames; frame += 2) {
    const float* s0 = src + frame * kBeatSpectrogramHop;
    const float* s1 = src + (frame + 1) * kBeatSpectrogramHop;
    for (size_t index = 0; index < n; ++index) {
      const float w = win[index];
      re[index] = s0[index] * w;
      im[index] = s1[index] * w;
    }
    FftFloat(re.data(), im.data(), tables);

    mag0[0] = std::fabs(re[0]) * inv_norm;
    mag1[0] = std::fabs(im[0]) * inv_norm;
    mag0[half] = std::fabs(re[half]) * inv_norm;
    mag1[half] = std::fabs(im[half]) * inv_norm;

    for (size_t bin = 1; bin < half; ++bin) {
      const size_t mirror = n - bin;
      const float zr_k = re[bin];
      const float zi_k = im[bin];
      const float zr_m = re[mirror];
      const float zi_m = im[mirror];

      const float xr = 0.5f * (zr_k + zr_m);
      const float xi = 0.5f * (zi_k - zi_m);
      const float yr = 0.5f * (zi_k + zi_m);
      const float yi = 0.5f * (zr_m - zr_k);

      mag0[bin] = std::sqrt(xr * xr + xi * xi) * inv_norm;
      mag1[bin] = std::sqrt(yr * yr + yi * yi) * inv_norm;
    }

    WriteMelRow(mag0.data(), tables.filters, result.values.data() + frame * kBeatSpectrogramMels);
    WriteMelRow(mag1.data(), tables.filters, result.values.data() + (frame + 1) * kBeatSpectrogramMels);
  }

  if (frame < frames) {
    const float* s0 = src + frame * kBeatSpectrogramHop;
    for (size_t index = 0; index < n; ++index) {
      re[index] = s0[index] * win[index];
      im[index] = 0.0f;
    }
    FftFloat(re.data(), im.data(), tables);
    for (size_t bin = 0; bin < bins; ++bin) {
      mag0[bin] = std::sqrt(re[bin] * re[bin] + im[bin] * im[bin]) * inv_norm;
    }
    WriteMelRow(mag0.data(), tables.filters, result.values.data() + frame * kBeatSpectrogramMels);
  }

  return result;
}

}  // namespace ame::smart
