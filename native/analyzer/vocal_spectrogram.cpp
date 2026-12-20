/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard), whose native STFT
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

#include "vocal_spectrogram.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace ame::smart {
namespace {

constexpr double kPi = 3.14159265358979323846;

struct VocalFftTables {
  std::vector<size_t> bit_rev;
  std::vector<float> twiddle_re;
  std::vector<float> twiddle_im;
  std::vector<float> window;

  VocalFftTables() {
    constexpr size_t n = kVocalSpectrogramFft;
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

    // Flat per-stage twiddle table: stage length L has L/2 twiddles, total N - 1 entries.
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

    // Periodic Hann, matching torch.hann_window(periodic=True) -- the divisor is
    // the window length, not length - 1.
    window.resize(n);
    for (size_t index = 0; index < n; ++index) {
      window[index] = static_cast<float>(
        0.5 - 0.5 * std::cos(2.0 * kPi * static_cast<double>(index) / static_cast<double>(n))
      );
    }
  }
};

const VocalFftTables& Tables() {
  static const VocalFftTables kTables;
  return kTables;
}

// In-place radix-2 float FFT using split real/imag arrays and precomputed
// twiddle tables so Clang auto-vectorizes cleanly to NEON/SSE.
void FftFloat(float* re, float* im, const VocalFftTables& tables) {
  constexpr size_t n = kVocalSpectrogramFft;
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

}  // namespace

VocalSpectrogram ComputeVocalSpectrogram(
  const std::vector<std::vector<float>>& channels,
  double sample_rate
) {
  VocalSpectrogram result;
  if (std::abs(sample_rate - kVocalSpectrogramSampleRate) > 1.0) return result;
  if (channels.size() != kVocalSpectrogramChannels) return result;
  const size_t input_length = channels.front().size();
  if (channels[1].size() != input_length) return result;

  // torch.stft(center=True, pad_mode="reflect") centres frame f on sample
  // f * hop, matching the mel front end's identical padding.
  const size_t pad = kVocalSpectrogramFft / 2;
  if (input_length <= pad + 1) return result;

  const auto& tables = Tables();
  const float* win = tables.window.data();

  std::vector<std::vector<float>> padded(kVocalSpectrogramChannels);
  for (size_t channel = 0; channel < kVocalSpectrogramChannels; ++channel) {
    auto& out = padded[channel];
    const auto& in = channels[channel];
    out.reserve(input_length + 2 * pad);
    for (size_t index = pad; index >= 1; --index) out.push_back(in[index]);
    out.insert(out.end(), in.begin(), in.end());
    for (size_t index = 1; index <= pad; ++index) out.push_back(in[input_length - 1 - index]);
  }

  const size_t padded_length = padded.front().size();
  if (padded_length < kVocalSpectrogramFft) return result;
  const size_t frames = (padded_length - kVocalSpectrogramFft) / kVocalSpectrogramHop + 1;

  result.frames = frames;
  result.values.assign(kVocalSpectrogramChannels * frames * kVocalSpectrogramBins, 0.0f);

  const float* left_src = padded[0].data();
  const float* right_src = padded[1].data();
  float* left_dst = result.values.data();
  float* right_dst = result.values.data() + kVocalSpectrogramBins * frames;

  // Pack Left into real and Right into imag of one complex FFT, then unpack both
  // real spectra by Hermitian symmetry — computing both channels in half the FFTs.
  std::vector<float> re(kVocalSpectrogramFft);
  std::vector<float> im(kVocalSpectrogramFft);
  constexpr size_t n = kVocalSpectrogramFft;
  constexpr size_t half = n / 2;

  for (size_t frame = 0; frame < frames; ++frame) {
    const size_t start = frame * kVocalSpectrogramHop;
    const float* l_frame = left_src + start;
    const float* r_frame = right_src + start;
    for (size_t index = 0; index < n; ++index) {
      const float w = win[index];
      re[index] = l_frame[index] * w;
      im[index] = r_frame[index] * w;
    }
    FftFloat(re.data(), im.data(), tables);

    // DC (bin 0) and Nyquist (bin N/2):
    left_dst[frame] = std::fabs(re[0]);
    right_dst[frame] = std::fabs(im[0]);
    left_dst[half * frames + frame] = std::fabs(re[half]);
    right_dst[half * frames + frame] = std::fabs(im[half]);

    // Bins 1 .. N/2 - 1:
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

      const size_t out_idx = bin * frames + frame;
      left_dst[out_idx] = std::sqrt(xr * xr + xi * xi);
      right_dst[out_idx] = std::sqrt(yr * yr + yi * yi);
    }
  }
  return result;
}

}  // namespace ame::smart
