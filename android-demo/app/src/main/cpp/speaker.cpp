#include <jni.h>
#include <neutts.h>

#include <chrono>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

static neutts_model *g_model = nullptr;
static neutts_voice *g_voice = nullptr;

static std::chrono::steady_clock::time_point g_t0;
static double g_first_chunk_ms = -1.0;
static std::vector<float> g_buf;
static volatile bool g_stop = false;

struct WordTime {
    std::string text;
    double start;
    double end;
};
static std::vector<WordTime> g_words;

// non-zero keeps the stream going; 0 stops it (also how a cancellation takes effect)
static int on_audio(const float *samples, size_t n, void *) {
    if (g_first_chunk_ms < 0.0) {
        g_first_chunk_ms = std::chrono::duration<double, std::milli>(
                               std::chrono::steady_clock::now() - g_t0).count();
    }
    g_buf.insert(g_buf.end(), samples, samples + n);
    return g_stop ? 0 : 1;
}

static void on_word(int, const char *text, double start, double end, void *) {
    WordTime w;
    w.text = text ? text : "";
    w.start = start;
    w.end = end;
    g_words.push_back(w);
}

static std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return std::string();
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    env->ReleaseStringUTFChars(s, c);
    return out;
}

static jstring new_jstr(JNIEnv *env, const std::string &s) {
    return env->NewStringUTF(s.c_str());
}

// Opens the backbone + decoder with the text front-end data taken from <folder>/neutts-data.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_neuttsdemo_Speaker_nativeOpenModel(JNIEnv *env, jobject, jstring folder) {
    std::string dir = jstr(env, folder) + "/";
    std::string data = dir + "neutts-data";
    neutts_options options = neutts_options_default();
    options.data_dir = data.c_str();
    options.telemetry = 0; // this build has no telemetry provider, and we never count
    std::string backbone = dir + "neutts-backbone-q8_0.gguf";
    std::string decoder = dir + "neutts-decoder-q8_0.gguf";
    if (neutts_model_open(backbone.c_str(), decoder.c_str(), &options, &g_model) != NEUTTS_OK) {
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_neuttsdemo_Speaker_nativeOpenVoice(JNIEnv *env, jobject, jstring mtvPath,
                                                    jstring transcript, jstring lang) {
    if (!g_model) return JNI_FALSE;
    if (g_voice) { neutts_voice_close(g_voice); g_voice = nullptr; }
    std::string path = jstr(env, mtvPath);
    std::string text = jstr(env, transcript);
    std::string language = jstr(env, lang);
    if (neutts_voice_open(g_model, path.c_str(), text.c_str(), language.c_str(), &g_voice) != NEUTTS_OK) {
        g_voice = nullptr;
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

// Makes a .mtv from a recording: mono float samples at sampleRate. Returns the NEUTTS_VOICE_WARN_* bitmask, or -1.
extern "C" JNIEXPORT jint JNICALL
Java_com_example_neuttsdemo_Speaker_nativeCreateVoice(JNIEnv *env, jobject, jstring encoderPath,
                                                      jfloatArray samples, jint sampleRate,
                                                      jstring transcript, jstring lang,
                                                      jstring outPath) {
    if (!g_model) return -1;
    jsize n = env->GetArrayLength(samples);
    if (n <= 0) return -1;
    std::vector<float> pcm((size_t) n);
    env->GetFloatArrayRegion(samples, 0, n, pcm.data());
    std::string encoder = jstr(env, encoderPath);
    std::string text = jstr(env, transcript);
    std::string language = jstr(env, lang);
    std::string out = jstr(env, outPath);
    uint32_t warnings = 0;
    neutts_status st = neutts_voice_create_ex(g_model, encoder.c_str(), pcm.data(), pcm.size(),
                                              (int) sampleRate, text.c_str(), language.c_str(),
                                              out.c_str(), &warnings);
    if (st != NEUTTS_OK) return -1;
    return (jint) warnings;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_neuttsdemo_Speaker_nativeClose(JNIEnv *, jobject) {
    if (g_voice) { neutts_voice_close(g_voice); g_voice = nullptr; }
    if (g_model) { neutts_model_close(g_model); g_model = nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_neuttsdemo_Speaker_nativeStop(JNIEnv *, jobject) {
    g_stop = true; // the audio callback returns 0 from now on
}

// stream = true: neutts_synthesize_stream (word timings via on_word when words = true).
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_neuttsdemo_Speaker_nativeSynth(JNIEnv *env, jobject, jbyteArray text, jstring lang,
                                                jboolean stream, jboolean words) {
    if (!g_model || !g_voice) return nullptr;
    std::string utf8(env->GetArrayLength(text), '\0');
    env->GetByteArrayRegion(text, 0, (jsize) utf8.size(), (jbyte *) utf8.data());
    std::string language = jstr(env, lang);

    g_buf.clear();
    g_words.clear();
    g_stop = false;
    g_first_chunk_ms = -1.0;
    g_t0 = std::chrono::steady_clock::now();

    if (stream) {
        neutts_audio *audio = nullptr;
        neutts_status st = words
            ? neutts_synthesize_stream_words(g_model, g_voice, utf8.c_str(), language.c_str(),
                                             0, on_audio, on_word, nullptr, &audio)
            : neutts_synthesize_stream(g_model, g_voice, utf8.c_str(), language.c_str(),
                                       0, on_audio, nullptr, &audio);
        if (st != NEUTTS_OK) { if (audio) neutts_audio_free(audio); return nullptr; }
        if (audio) {
            size_t n = 0;
            const float *p = neutts_audio_samples(audio, &n);
            if (g_buf.empty() && n) g_buf.assign(p, p + n);  // fallback if no chunks arrived
            neutts_audio_free(audio);
        }
    } else {
        neutts_audio *audio = nullptr;
        if (neutts_synthesize(g_model, g_voice, utf8.c_str(), language.c_str(), 0, &audio) != NEUTTS_OK) {
            return nullptr;
        }
        size_t n = 0;
        const float *p = neutts_audio_samples(audio, &n);
        g_buf.assign(p, p + n);
        if (words) {
            int wc = neutts_audio_word_count(audio);
            for (int i = 0; i < wc; i++) {
                const char *wt = nullptr;
                double ws = 0, we = 0;
                if (neutts_audio_word(audio, i, &wt, &ws, &we) == NEUTTS_OK) {
                    WordTime w;
                    w.text = wt ? wt : "";
                    w.start = ws;
                    w.end = we;
                    g_words.push_back(w);
                }
            }
        }
        g_first_chunk_ms = std::chrono::duration<double, std::milli>(
                               std::chrono::steady_clock::now() - g_t0).count();
        neutts_audio_free(audio);
    }
    jfloatArray out = env->NewFloatArray((jsize) g_buf.size());
    env->SetFloatArrayRegion(out, 0, (jsize) g_buf.size(), g_buf.data());
    return out;
}

// One line per word: "start\tend\ttext"
extern "C" JNIEXPORT jstring JNICALL
Java_com_example_neuttsdemo_Speaker_nativeWordDump(JNIEnv *env, jobject) {
    std::string out;
    char buf[64];
    for (const WordTime &w : g_words) {
        snprintf(buf, sizeof(buf), "%.3f\t%.3f\t", w.start, w.end);
        out += buf;
        out += w.text;
        out += "\n";
    }
    return new_jstr(env, out);
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_example_neuttsdemo_Speaker_nativeFirstChunkMs(JNIEnv *, jobject) {
    return g_first_chunk_ms;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_neuttsdemo_Speaker_nativeVersion(JNIEnv *env, jobject) {
    return new_jstr(env, neutts_version());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_neuttsdemo_Speaker_nativeLastError(JNIEnv *env, jobject) {
    const char *e = neutts_last_error();
    return new_jstr(env, e ? e : "");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_neuttsdemo_Speaker_nativeSupportsLanguage(JNIEnv *env, jobject, jstring lang) {
    if (!g_model) return JNI_FALSE;
    return neutts_supports_language(g_model, jstr(env, lang).c_str()) ? JNI_TRUE : JNI_FALSE;
}
