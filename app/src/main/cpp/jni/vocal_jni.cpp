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

// JNI bridge to the vocal-separation front end.

#include <jni.h>

#include <cmath>
#include <new>
#include <vector>

#include "analyzer/vocal_spectrogram.h"

extern "C" {

JNIEXPORT jfloatArray JNICALL
Java_com_abhishek_ame_music_playback_smart_VocalSpectrogram_nativeCompute(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray left,
    jfloatArray right,
    jdouble sample_rate) {
  if (left == nullptr || right == nullptr || !std::isfinite(sample_rate) || sample_rate <= 0.0) {
    return env->NewFloatArray(0);
  }
  const jsize left_count = env->GetArrayLength(left);
  const jsize right_count = env->GetArrayLength(right);
  if (left_count <= 0 || left_count != right_count) {
    return env->NewFloatArray(0);
  }

  try {
    std::vector<std::vector<float>> channels(2);
    channels[0].resize(static_cast<size_t>(left_count));
    channels[1].resize(static_cast<size_t>(right_count));
    env->GetFloatArrayRegion(left, 0, left_count, channels[0].data());
    if (env->ExceptionCheck()) return nullptr;
    env->GetFloatArrayRegion(right, 0, right_count, channels[1].data());
    if (env->ExceptionCheck()) return nullptr;

    const ame::smart::VocalSpectrogram spectrogram =
        ame::smart::ComputeVocalSpectrogram(channels, sample_rate);

    const jsize produced = static_cast<jsize>(spectrogram.values.size());
    jfloatArray result = env->NewFloatArray(produced);
    if (result == nullptr) return nullptr;
    if (produced > 0) {
      env->SetFloatArrayRegion(result, 0, produced, spectrogram.values.data());
    }
    return result;
  } catch (const std::bad_alloc&) {
    return env->NewFloatArray(0);
  }
}

JNIEXPORT jint JNICALL
Java_com_abhishek_ame_music_playback_smart_VocalSpectrogram_nativeBins(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(ame::smart::kVocalSpectrogramBins);
}

JNIEXPORT jdouble JNICALL
Java_com_abhishek_ame_music_playback_smart_VocalSpectrogram_nativeSampleRate(
    JNIEnv* /* env */, jclass /* clazz */) {
  return ame::smart::kVocalSpectrogramSampleRate;
}

JNIEXPORT jint JNICALL
Java_com_abhishek_ame_music_playback_smart_VocalSpectrogram_nativeHop(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(ame::smart::kVocalSpectrogramHop);
}

JNIEXPORT jint JNICALL
Java_com_abhishek_ame_music_playback_smart_VocalSpectrogram_nativeFftSize(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(ame::smart::kVocalSpectrogramFft);
}

}  // extern "C"
