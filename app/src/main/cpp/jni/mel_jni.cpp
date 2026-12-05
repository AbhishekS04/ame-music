/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard).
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

// JNI bridge to the mel front end.

#include <jni.h>

#include <cmath>
#include <new>
#include <vector>

#include "analyzer/mel_spectrogram.h"
#include "analyzer/resampler.h"

extern "C" {

JNIEXPORT jfloatArray JNICALL
Java_com_abhishek_ame_music_playback_smart_MelSpectrogram_nativeResample(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray samples,
    jdouble input_rate,
    jdouble output_rate) {
  if (samples == nullptr || !std::isfinite(input_rate) || !std::isfinite(output_rate) ||
      input_rate <= 0.0 || output_rate <= 0.0) {
    return env->NewFloatArray(0);
  }
  const jsize count = env->GetArrayLength(samples);
  if (count <= 0) {
    return env->NewFloatArray(0);
  }

  try {
    std::vector<float> input(static_cast<size_t>(count));
    env->GetFloatArrayRegion(samples, 0, count, input.data());
    if (env->ExceptionCheck()) {
      return nullptr;
    }

    const std::vector<float> resampled =
        ame::smart::Resample(input, input_rate, output_rate);

    const jsize produced = static_cast<jsize>(resampled.size());
    jfloatArray result = env->NewFloatArray(produced);
    if (result == nullptr) {
      return nullptr;
    }
    if (produced > 0) {
      env->SetFloatArrayRegion(result, 0, produced, resampled.data());
    }
    return result;
  } catch (const std::bad_alloc&) {
    return env->NewFloatArray(0);
  }
}

JNIEXPORT jfloatArray JNICALL
Java_com_abhishek_ame_music_playback_smart_MelSpectrogram_nativeCompute(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray samples,
    jdouble sample_rate) {
  if (samples == nullptr || !std::isfinite(sample_rate) || sample_rate <= 0.0) {
    return env->NewFloatArray(0);
  }
  const jsize count = env->GetArrayLength(samples);
  if (count <= 0) {
    return env->NewFloatArray(0);
  }

  try {
    std::vector<float> input(static_cast<size_t>(count));
    env->GetFloatArrayRegion(samples, 0, count, input.data());
    if (env->ExceptionCheck()) {
      return nullptr;
    }

    const ame::smart::BeatSpectrogram spectrogram =
        ame::smart::ComputeBeatSpectrogram(input, sample_rate);

    const jsize produced = static_cast<jsize>(spectrogram.values.size());
    jfloatArray result = env->NewFloatArray(produced);
    if (result == nullptr) {
      return nullptr;  // OOM; Java exception is already pending.
    }
    if (produced > 0) {
      env->SetFloatArrayRegion(result, 0, produced, spectrogram.values.data());
    }
    return result;
  } catch (const std::bad_alloc&) {
    return env->NewFloatArray(0);
  }
}

JNIEXPORT jint JNICALL
Java_com_abhishek_ame_music_playback_smart_MelSpectrogram_nativeMelCount(
    JNIEnv* /* env */,
    jclass /* clazz */) {
  return static_cast<jint>(ame::smart::kBeatSpectrogramMels);
}

JNIEXPORT jdouble JNICALL
Java_com_abhishek_ame_music_playback_smart_MelSpectrogram_nativeSampleRate(
    JNIEnv* /* env */,
    jclass /* clazz */) {
  return ame::smart::kBeatSpectrogramSampleRate;
}

JNIEXPORT jint JNICALL
Java_com_abhishek_ame_music_playback_smart_MelSpectrogram_nativeHop(
    JNIEnv* /* env */,
    jclass /* clazz */) {
  return static_cast<jint>(ame::smart::kBeatSpectrogramHop);
}

}  // extern "C"
