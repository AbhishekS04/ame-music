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

// JNI bridge to the whole-track DSP analyzer and its resampler.
//
// AnalysisResult carries about twenty fields including strings, which is more
// than is worth marshalling field by field through JNI. It is serialized to
// JSON instead: analysis runs once per track, so the cost is irrelevant
// beside the decode around it, and a string is far easier to log and to test
// against than a hand-packed buffer.

#include <jni.h>

#include <cmath>
#include <cstdio>
#include <new>
#include <string>
#include <vector>

#include "analyzer/audio_analysis.h"
#include "analyzer/resampler.h"

namespace {

// Preserves printable ASCII and valid multi-byte UTF-8 sequences (such as the
// sharp '♯' and flat '♭' symbols emitted in key names like "C♯ minor" and
// "E♭ major"), while dropping control characters and unescaped quotes/backslashes.
void AppendString(std::string& out, const std::string& value) {
  out += '"';
  for (const unsigned char ch : value) {
    if ((ch >= 0x20 && ch < 0x7F && ch != '"' && ch != '\\') || ch >= 0x80) {
      out += static_cast<char>(ch);
    }
  }
  out += '"';
}

void AppendNumber(std::string& out, double value) {
  // Not finite means the field never got a defensible value; null reads as
  // absent on the Kotlin side, which is what every consumer already handles.
  if (!std::isfinite(value)) {
    out += "null";
    return;
  }
  char buffer[32];
  std::snprintf(buffer, sizeof(buffer), "%.6g", value);
  out += buffer;
}

void AppendDoubles(std::string& out, const std::vector<double>& values) {
  out += '[';
  for (size_t index = 0; index < values.size(); ++index) {
    if (index > 0) out += ',';
    AppendNumber(out, values[index]);
  }
  out += ']';
}

void AppendEnergyCurve(std::string& out, const std::vector<ame::smart::EnergyPoint>& points) {
  out += '[';
  for (size_t index = 0; index < points.size(); ++index) {
    if (index > 0) out += ',';
    out += "{\"t\":";
    AppendNumber(out, points[index].time);
    out += ",\"e\":";
    AppendNumber(out, points[index].energy);
    out += '}';
  }
  out += ']';
}

void AppendCuePoints(std::string& out, const std::vector<ame::smart::MixCuePoint>& points) {
  out += '[';
  for (size_t index = 0; index < points.size(); ++index) {
    if (index > 0) out += ',';
    out += "{\"t\":";
    AppendNumber(out, points[index].time);
    out += ",\"s\":";
    AppendNumber(out, points[index].score);
    out += ",\"y\":";
    AppendString(out, points[index].type);
    out += '}';
  }
  out += ']';
}

void AppendField(std::string& out, const char* name, double value, bool first = false) {
  if (!first) out += ',';
  out += '"';
  out += name;
  out += "\":";
  AppendNumber(out, value);
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_abhishek_ame_music_playback_smart_TrackFeatures_nativeAnalyze(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray samples,
    jdouble sample_rate,
    jdouble duration) {
  if (samples == nullptr || !std::isfinite(sample_rate) || sample_rate <= 0.0) {
    return env->NewStringUTF("{}");
  }
  const jsize count = env->GetArrayLength(samples);
  if (count <= 0) {
    return env->NewStringUTF("{}");
  }

  try {
    std::vector<float> input(static_cast<size_t>(count));
    env->GetFloatArrayRegion(samples, 0, count, input.data());
    if (env->ExceptionCheck()) {
      return nullptr;
    }

    const ame::smart::AnalysisResult result =
        ame::smart::AnalyzeAudio(input, sample_rate, duration);

    std::string json;
    json.reserve(8192 + result.energy_curve.size() * 24);

    json += '{';
    AppendField(json, "duration", result.duration, true);
    AppendField(json, "bpm", result.bpm);
    AppendField(json, "beatInterval", result.beat_interval);
    AppendField(json, "firstBeat", result.first_beat);
    AppendField(json, "beatConfidence", result.beat_confidence);
    AppendField(json, "keyConfidence", result.key_confidence);
    AppendField(json, "audibleStartTime", result.audible_start_time);
    AppendField(json, "pickupTime", result.pickup_time);
    AppendField(json, "introEndTime", result.intro_end_time);
    AppendField(json, "outroStartTime", result.outro_start_time);
    AppendField(json, "contentEndTime", result.content_end_time);
    AppendField(json, "mixInTime", result.mix_in_time);
    AppendField(json, "mixOutTime", result.mix_out_time);
    AppendField(json, "vocalProbability", result.vocal_probability);

    json += ",\"key\":";
    AppendString(json, result.key);
    json += ",\"downbeats\":";
    AppendDoubles(json, result.downbeats);
    json += ",\"phraseBoundaries\":";
    AppendDoubles(json, result.phrase_boundaries);
    json += ",\"vocalActivityMask\":";
    AppendDoubles(json, result.vocal_activity_mask);
    json += ",\"energyCurve\":";
    AppendEnergyCurve(json, result.energy_curve);
    json += ",\"lowEnergyCurve\":";
    AppendEnergyCurve(json, result.low_energy_curve);
    json += ",\"mixInCandidates\":";
    AppendCuePoints(json, result.mix_in_candidates);
    json += ",\"mixOutCandidates\":";
    AppendCuePoints(json, result.mix_out_candidates);
    json += '}';

    return env->NewStringUTF(json.c_str());
  } catch (const std::bad_alloc&) {
    return env->NewStringUTF("{}");
  }
}

JNIEXPORT jdouble JNICALL
Java_com_abhishek_ame_music_playback_smart_TrackFeatures_nativeSampleRate(
    JNIEnv* /* env */,
    jclass /* clazz */) {
  return 11025.0;
}

JNIEXPORT jfloatArray JNICALL
Java_com_abhishek_ame_music_playback_smart_TrackFeatures_nativeResample(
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
      return nullptr;  // OOM; Java exception is already pending.
    }
    if (produced > 0) {
      env->SetFloatArrayRegion(result, 0, produced, resampled.data());
    }
    return result;
  } catch (const std::bad_alloc&) {
    return env->NewFloatArray(0);
  }
}

}  // extern "C"
