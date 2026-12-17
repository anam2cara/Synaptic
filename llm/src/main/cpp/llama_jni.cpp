#include <jni.h>
#include <sys/stat.h>
#include <string>
#include <vector>
#include <thread>
#include <atomic>
#include <mutex>
#include <algorithm>
#include <cstring>
#include <chrono>
#include <cstdlib>
#include <limits>
#include <functional>
#include <fstream>
#include <stdexcept>
#include <android/log.h>
#include "llama.h"
#include "gguf.h"
#include "ggml.h"
#include "ggml-backend.h"
#include <sched.h>

#define TAG "SynapticJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

// SYNAPTIC_VULKAN_VALIDATION_PATCH_20261217
// Parsed from llama.cpp model-loader output: "offloaded X/Y layers to GPU".
static std::atomic<int> g_vulkanOffloadedLayers{0};
static std::atomic<int> g_vulkanTotalLayers{0};

// Redirect logging internal ggml/llama.cpp (default-nya fprintf ke stderr, muncul di
// logcat tanpa tag/format yang konsisten) ke __android_log_print dengan TAG yang sama
// supaya seluruh log inferensi LLM murni lewat satu jalur logcat yang rapi.
static void ggmlAndroidLogCallback(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    if (!text) return;
    size_t len = strlen(text);
    while (len > 0 && (text[len - 1] == '\n' || text[len - 1] == '\r')) len--;
    if (len == 0) return;

    android_LogPriority prio;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        case GGML_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        default: return; // GGML_LOG_LEVEL_NONE / GGML_LOG_LEVEL_CONT diabaikan
    }
    // Promote the actual llama.cpp offload summary to WARN so Android log filters
    // cannot hide the evidence. The counters are reset for every model load.
    const char * offloadMarker = std::strstr(text, "offloaded ");
    if (offloadMarker != nullptr) {
        const char * numberStart = offloadMarker + std::strlen("offloaded ");
        char * numberEnd = nullptr;
        const long offloaded = std::strtol(numberStart, &numberEnd, 10);
        if (numberEnd != numberStart && *numberEnd == '/') {
            char * totalEnd = nullptr;
            const long total = std::strtol(numberEnd + 1, &totalEnd, 10);
            if (totalEnd != numberEnd + 1 && offloaded >= 0 && total >= offloaded &&
                offloaded <= 100000 && total <= 100000) {
                g_vulkanOffloadedLayers.store(static_cast<int>(offloaded), std::memory_order_release);
                g_vulkanTotalLayers.store(static_cast<int>(total), std::memory_order_release);
                prio = ANDROID_LOG_WARN;
            }
        }
    }
    __android_log_print(prio, TAG, "%.*s", (int) len, text);
}

static std::once_flag g_nativeLogInitFlag;
static void ensureNativeLoggingInstalled() {
    std::call_once(g_nativeLogInitFlag, []() {
        llama_log_set(ggmlAndroidLogCallback, nullptr);
        ggml_log_set(ggmlAndroidLogCallback, nullptr);
    });
}

static void nativeBreadcrumb(JNIEnv* env, const char* event, const char* metadata = nullptr) {
    jclass cls = env->FindClass("com/synaptic/ai/llm/LlamaJNI");
    if (!cls) return;
    jmethodID mid = env->GetStaticMethodID(cls, "addBreadcrumb", "(Ljava/lang/String;Ljava/lang/String;)V");
    if (!mid) return;
    jstring jevent = env->NewStringUTF(event);
    jstring jmeta = metadata ? env->NewStringUTF(metadata) : nullptr;
    env->CallStaticVoidMethod(cls, mid, jevent, jmeta);
    if (jevent) env->DeleteLocalRef(jevent);
    if (jmeta) env->DeleteLocalRef(jmeta);
}

struct LlamaState {
    llama_model   * model   = nullptr;
    llama_context * ctx     = nullptr;
    llama_sampler * sampler = nullptr;
    bool            loaded  = false;
    int32_t         n_past  = 0;
};

static LlamaState g_state;
static std::recursive_mutex g_stateMutex;
static std::atomic<jlong> g_generationEpoch{0};

static void freeStateLocked() {
    if (g_state.sampler) { llama_sampler_free(g_state.sampler); g_state.sampler = nullptr; }
    if (g_state.ctx)     { llama_free(g_state.ctx);             g_state.ctx     = nullptr; }
    if (g_state.model)   { llama_model_free(g_state.model);     g_state.model   = nullptr; }
    g_state.loaded = false;
    g_state.n_past = 0;
}

// Filter UTF-8 Tanpa Typo
static bool isValidUtf8Sequence(
    const unsigned char * data,
    size_t len,
    size_t & consumed
) {
    consumed = 0;

    if (len == 0) return false;

    const unsigned char c0 = data[0];

    if (c0 <= 0x7F) {
        consumed = 1;
        return true;
    }

    if (c0 >= 0xC2 && c0 <= 0xDF) {
        if (len < 2) return false;

        const unsigned char c1 = data[1];
        if (c1 < 0x80 || c1 > 0xBF) return false;

        consumed = 2;
        return true;
    }

    if (c0 >= 0xE0 && c0 <= 0xEF) {
        if (len < 3) return false;

        const unsigned char c1 = data[1];
        const unsigned char c2 = data[2];

        if (c2 < 0x80 || c2 > 0xBF) return false;

        if (c0 == 0xE0) {
            if (c1 < 0xA0 || c1 > 0xBF) return false;
        } else if (c0 == 0xED) {
            if (c1 < 0x80 || c1 > 0x9F) return false;
        } else {
            if (c1 < 0x80 || c1 > 0xBF) return false;
        }

        consumed = 3;
        return true;
    }

    if (c0 >= 0xF0 && c0 <= 0xF4) {
        if (len < 4) return false;

        const unsigned char c1 = data[1];
        const unsigned char c2 = data[2];
        const unsigned char c3 = data[3];

        if (c2 < 0x80 || c2 > 0xBF) return false;
        if (c3 < 0x80 || c3 > 0xBF) return false;

        if (c0 == 0xF0) {
            if (c1 < 0x90 || c1 > 0xBF) return false;
        } else if (c0 == 0xF4) {
            if (c1 < 0x80 || c1 > 0x8F) return false;
        } else {
            if (c1 < 0x80 || c1 > 0xBF) return false;
        }

        consumed = 4;
        return true;
    }

    return false;
}

static size_t utf8SafePrefixLen(std::string & s) {
    size_t pos = 0;

    while (pos < s.size()) {
        size_t consumed = 0;

        if (!isValidUtf8Sequence(
                reinterpret_cast<const unsigned char *>(s.data() + pos),
                s.size() - pos,
                consumed)) {

            const unsigned char c0 =
                static_cast<unsigned char>(s[pos]);

            const size_t remaining = s.size() - pos;

            const bool possibleIncomplete =
                remaining <= 3 &&
                (
                    (c0 >= 0xC2 && c0 <= 0xDF) ||
                    (c0 >= 0xE0 && c0 <= 0xEF) ||
                    (c0 >= 0xF0 && c0 <= 0xF4)
                );

            if (possibleIncomplete) {
                return pos;
            }

            s.erase(pos, 1);
            continue;
        }

        pos += consumed;
    }

    return pos;
}

extern "C" {

JNIEXPORT jobject JNICALL
Java_com_synaptic_ai_llm_LlamaJNI_getModelMetadata(JNIEnv* env, jobject, jstring modelPath) {
    nativeBreadcrumb(env, "GET_METADATA_START");

    if (modelPath == nullptr) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "null model path");
        return nullptr;
    }

    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    if (path == nullptr) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "GetStringUTFChars failed");
        return nullptr;
    }

    struct stat st {};
    const int statResult = stat(path, &st);
    if (statResult != 0 || !S_ISREG(st.st_mode) || st.st_size < 16) {
        env->ReleaseStringUTFChars(modelPath, path);
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "file missing, unreadable, or too small");
        return nullptr;
    }

    std::ifstream input(path, std::ios::binary);
    env->ReleaseStringUTFChars(modelPath, path);
    if (!input.is_open()) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "cannot open model file");
        return nullptr;
    }

    auto readBytes = [&](void* output, size_t count) -> bool {
        input.read(static_cast<char*>(output), static_cast<std::streamsize>(count));
        return input.good() || static_cast<size_t>(input.gcount()) == count;
    };
    auto readU8 = [&](uint8_t& value) -> bool {
        return readBytes(&value, sizeof(value));
    };
    auto readU16 = [&](uint16_t& value) -> bool {
        uint8_t b[2];
        if (!readBytes(b, sizeof(b))) return false;
        value = static_cast<uint16_t>(b[0]) | (static_cast<uint16_t>(b[1]) << 8);
        return true;
    };
    auto readU32 = [&](uint32_t& value) -> bool {
        uint8_t b[4];
        if (!readBytes(b, sizeof(b))) return false;
        value = static_cast<uint32_t>(b[0]) |
                (static_cast<uint32_t>(b[1]) << 8) |
                (static_cast<uint32_t>(b[2]) << 16) |
                (static_cast<uint32_t>(b[3]) << 24);
        return true;
    };
    auto readU64 = [&](uint64_t& value) -> bool {
        uint8_t b[8];
        if (!readBytes(b, sizeof(b))) return false;
        value = 0;
        for (int i = 0; i < 8; ++i) value |= static_cast<uint64_t>(b[i]) << (i * 8);
        return true;
    };

    uint8_t magic[4];
    uint32_t version = 0;
    if (!readBytes(magic, sizeof(magic)) ||
        std::memcmp(magic, "GGUF", 4) != 0 || !readU32(version) ||
        version < 1 || version > GGUF_VERSION) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "invalid GGUF magic or version");
        return nullptr;
    }

    auto readLength = [&](uint64_t& value) -> bool {
        if (version == 1) {
            uint32_t v = 0;
            if (!readU32(v)) return false;
            value = v;
            return true;
        }
        return readU64(value);
    };

    uint64_t tensorCount = 0;
    uint64_t kvCount = 0;
    if (!readLength(tensorCount) || !readLength(kvCount) ||
        tensorCount == 0 || tensorCount > 1'000'000 ||
        kvCount == 0 || kvCount > 100'000) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "invalid GGUF tensor or metadata counts");
        return nullptr;
    }

    auto fixedValueSize = [](uint32_t type) -> uint64_t {
        switch (type) {
            case GGUF_TYPE_UINT8:
            case GGUF_TYPE_INT8:
            case GGUF_TYPE_BOOL: return 1;
            case GGUF_TYPE_UINT16:
            case GGUF_TYPE_INT16: return 2;
            case GGUF_TYPE_UINT32:
            case GGUF_TYPE_INT32:
            case GGUF_TYPE_FLOAT32: return 4;
            case GGUF_TYPE_UINT64:
            case GGUF_TYPE_INT64:
            case GGUF_TYPE_FLOAT64: return 8;
            default: return 0;
        }
    };

    auto seekBytes = [&](uint64_t count) -> bool {
        const std::streamoff current = static_cast<std::streamoff>(input.tellg());
        if (current < 0) return false;
        const uint64_t position = static_cast<uint64_t>(current);
        const uint64_t fileSize = static_cast<uint64_t>(st.st_size);
        if (position > fileSize || count > fileSize - position ||
            count > static_cast<uint64_t>(std::numeric_limits<std::streamoff>::max())) return false;
        input.seekg(static_cast<std::streamoff>(count), std::ios::cur);
        return input.good();
    };

    std::function<bool(uint32_t, int)> skipValue;
    skipValue = [&](uint32_t type, int depth) -> bool {
        const uint64_t fixedSize = fixedValueSize(type);
        if (fixedSize > 0) return seekBytes(fixedSize);

        if (type == GGUF_TYPE_STRING) {
            uint64_t length = 0;
            return readLength(length) && length <= static_cast<uint64_t>(st.st_size) && seekBytes(length);
        }

        if (type == GGUF_TYPE_ARRAY) {
            if (depth >= 4) return false;
            uint32_t elementType = 0;
            uint64_t count = 0;
            if (!readU32(elementType) || !readLength(count) || count > 32'000'000) return false;
            const uint64_t elementSize = fixedValueSize(elementType);
            if (elementSize > 0) {
                if (count > std::numeric_limits<uint64_t>::max() / elementSize) return false;
                return seekBytes(count * elementSize);
            }
            for (uint64_t i = 0; i < count; ++i) {
                if (!skipValue(elementType, depth + 1)) return false;
            }
            return true;
        }
        return false;
    };

    auto readStringValue = [&](std::string& value) -> bool {
        uint64_t length = 0;
        if (!readLength(length) || length > 65'536 ||
            length > static_cast<uint64_t>(st.st_size)) return false;
        value.assign(static_cast<size_t>(length), '\0');
        return length == 0 || readBytes(value.data(), static_cast<size_t>(length));
    };

    auto readIntegerValue = [&](uint32_t type, int64_t& value) -> bool {
        switch (type) {
            case GGUF_TYPE_UINT8: {
                uint8_t v = 0; if (!readU8(v)) return false; value = v; return true;
            }
            case GGUF_TYPE_INT8: {
                uint8_t v = 0; if (!readU8(v)) return false; value = static_cast<int8_t>(v); return true;
            }
            case GGUF_TYPE_UINT16: {
                uint16_t v = 0; if (!readU16(v)) return false; value = v; return true;
            }
            case GGUF_TYPE_INT16: {
                uint16_t v = 0; if (!readU16(v)) return false; value = static_cast<int16_t>(v); return true;
            }
            case GGUF_TYPE_UINT32: {
                uint32_t v = 0; if (!readU32(v)) return false; value = v; return true;
            }
            case GGUF_TYPE_INT32: {
                uint32_t v = 0; if (!readU32(v)) return false; value = static_cast<int32_t>(v); return true;
            }
            case GGUF_TYPE_UINT64: {
                uint64_t v = 0; if (!readU64(v)) return false;
                value = v > static_cast<uint64_t>(std::numeric_limits<int64_t>::max())
                    ? std::numeric_limits<int64_t>::max() : static_cast<int64_t>(v);
                return true;
            }
            case GGUF_TYPE_INT64: {
                uint64_t v = 0; if (!readU64(v)) return false; value = static_cast<int64_t>(v); return true;
            }
            default: return false;
        }
    };

    std::string architecture;
    std::string modelName;
    std::string layerArchitecture;
    std::string contextArchitecture;
    int64_t nParams = 0;
    int64_t nLayer = 0;
    int64_t nCtxTrain = 0;

    for (uint64_t i = 0; i < kvCount; ++i) {
        uint64_t keyLength = 0;
        if (!readLength(keyLength) || keyLength == 0 || keyLength > 4096) {
            nativeBreadcrumb(env, "GET_METADATA_ERROR", "invalid GGUF metadata key length");
            return nullptr;
        }
        std::string key(static_cast<size_t>(keyLength), '\0');
        if (!readBytes(key.data(), static_cast<size_t>(keyLength))) {
            nativeBreadcrumb(env, "GET_METADATA_ERROR", "truncated GGUF metadata key");
            return nullptr;
        }
        uint32_t valueType = 0;
        if (!readU32(valueType)) {
            nativeBreadcrumb(env, "GET_METADATA_ERROR", "truncated GGUF metadata type");
            return nullptr;
        }

        if (key == "general.architecture" && valueType == GGUF_TYPE_STRING) {
            if (!readStringValue(architecture)) return nullptr;
        } else if (key == "general.name" && valueType == GGUF_TYPE_STRING) {
            if (!readStringValue(modelName)) return nullptr;
        } else if (key == "general.parameter_count") {
            if (!readIntegerValue(valueType, nParams) && !skipValue(valueType, 0)) return nullptr;
        } else {
            const std::string blockSuffix = ".block_count";
            const std::string contextSuffix = ".context_length";
            if (key.size() > blockSuffix.size() &&
                key.compare(key.size() - blockSuffix.size(), blockSuffix.size(), blockSuffix) == 0) {
                int64_t parsed = 0;
                if (readIntegerValue(valueType, parsed)) {
                    nLayer = parsed;
                    layerArchitecture = key.substr(0, key.size() - blockSuffix.size());
                } else if (!skipValue(valueType, 0)) return nullptr;
            } else if (key.size() > contextSuffix.size() &&
                       key.compare(key.size() - contextSuffix.size(), contextSuffix.size(), contextSuffix) == 0) {
                int64_t parsed = 0;
                if (readIntegerValue(valueType, parsed)) {
                    nCtxTrain = parsed;
                    contextArchitecture = key.substr(0, key.size() - contextSuffix.size());
                } else if (!skipValue(valueType, 0)) return nullptr;
            } else if (!skipValue(valueType, 0)) {
                nativeBreadcrumb(env, "GET_METADATA_ERROR", "unsupported or malformed GGUF metadata value");
                return nullptr;
            }
        }
    }

    if (architecture.empty()) architecture = layerArchitecture.empty() ? contextArchitecture : layerArchitecture;
    if (!layerArchitecture.empty() && !architecture.empty() && layerArchitecture != architecture) nLayer = 0;
    if (!contextArchitecture.empty() && !architecture.empty() && contextArchitecture != architecture) nCtxTrain = 0;

    if (architecture.empty() || nLayer <= 0 || nCtxTrain <= 0) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "required architecture, block_count, or context_length metadata missing");
        LOGE("[GGUF] Required model metadata missing: architecture=%s layers=%lld train_ctx=%lld",
             architecture.c_str(), static_cast<long long>(nLayer), static_cast<long long>(nCtxTrain));
        return nullptr;
    }

    std::string description = modelName.empty() ? architecture : modelName;
    if (!architecture.empty() && description.find(architecture) == std::string::npos) {
        description += " (" + architecture + ")";
    }
    if (description.empty()) description = "GGUF model";

    jclass cls = env->FindClass("com/synaptic/ai/llm/LlamaJNI$ModelMetadata");
    if (cls == nullptr) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "ModelMetadata class not found");
        return nullptr;
    }
    jmethodID constructor = env->GetMethodID(cls, "<init>", "(JJLjava/lang/String;II)V");
    if (constructor == nullptr) {
        env->DeleteLocalRef(cls);
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "ModelMetadata constructor not found");
        return nullptr;
    }
    jstring jdesc = env->NewStringUTF(description.c_str());
    if (jdesc == nullptr) {
        env->DeleteLocalRef(cls);
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "NewStringUTF failed");
        return nullptr;
    }

    const int64_t maxJint = std::numeric_limits<jint>::max();
    const jint safeLayers = static_cast<jint>(std::max<int64_t>(0, std::min<int64_t>(nLayer, maxJint)));
    const jint safeContext = static_cast<jint>(std::max<int64_t>(0, std::min<int64_t>(nCtxTrain, maxJint)));
    jobject result = env->NewObject(
        cls, constructor,
        static_cast<jlong>(st.st_size),
        static_cast<jlong>(std::max<int64_t>(0, nParams)),
        jdesc, safeLayers, safeContext
    );
    env->DeleteLocalRef(jdesc);
    env->DeleteLocalRef(cls);

    if (result == nullptr) {
        nativeBreadcrumb(env, "GET_METADATA_ERROR", "ModelMetadata object creation failed");
        return nullptr;
    }

    nativeBreadcrumb(env, "GET_METADATA_SUCCESS", description.c_str());
    LOGI("[GGUF] Metadata parsed: %s | tensors=%llu | layers=%d | train_ctx=%d | bytes=%lld",
         description.c_str(),
         static_cast<unsigned long long>(tensorCount),
         safeLayers, safeContext, static_cast<long long>(st.st_size));
    return result;
}JNIEXPORT jboolean JNICALL
Java_com_synaptic_ai_llm_LlamaJNI_loadModel(JNIEnv* env, jobject, jstring modelPath, jint nGpuLayers, jint nCtx) {
    nativeBreadcrumb(env, "LOAD_START");
    try {
        std::lock_guard<std::recursive_mutex> lock(g_stateMutex);
        const char* path = env->GetStringUTFChars(modelPath, nullptr);
        freeStateLocked();

        ensureNativeLoggingInstalled();
        g_vulkanOffloadedLayers.store(0, std::memory_order_release);
        g_vulkanTotalLayers.store(0, std::memory_order_release);
        LOGW("[VULKAN_DIAG][SYNAPTIC_VULKAN_VALIDATION_PATCH_20261217] LOAD_ENTRY ctx=%d requested_gpu_layers=%d", nCtx, nGpuLayers);
        llama_backend_init();

        ggml_backend_load_all();
        const size_t backendCount = ggml_backend_reg_count();
        LOGW("[VULKAN_DIAG] backend_registry_count=%zu", backendCount);

        llama_model_params mparams = llama_model_default_params();
        mparams.use_mmap = true;
        mparams.use_mlock = false;

        mparams.n_gpu_layers = nGpuLayers;

        // Device list must remain alive through model loading.
        ggml_backend_dev_t vulkanDevices[2] = { nullptr, nullptr };
        if (nGpuLayers > 0) {
            LOGW("[VULKAN_DIAG] probing Vulkan backend; requested_gpu_layers=%d", nGpuLayers);
            ggml_backend_dev_t vulkanDevice = nullptr;
            bool vulkanRegistryFound = false;

            for (size_t i = 0; i < backendCount; ++i) {
                ggml_backend_reg_t reg = ggml_backend_reg_get(i);
                if (!reg) continue;

                const char * backendName = ggml_backend_reg_name(reg);
                if (!backendName) continue;
                const size_t deviceCount = ggml_backend_reg_dev_count(reg);
                LOGW("[VULKAN_DIAG] backend[%zu] name=%s devices=%zu", i, backendName, deviceCount);

                if (std::strcmp(backendName, "Vulkan") != 0) continue;
                vulkanRegistryFound = true;

                for (size_t d = 0; d < deviceCount; ++d) {
                    ggml_backend_dev_t candidate = ggml_backend_reg_dev_get(reg, d);
                    if (!candidate) continue;
                    const char * deviceName = ggml_backend_dev_name(candidate);
                    LOGW("[VULKAN_DIAG] Vulkan device[%zu]=%s", d, deviceName ? deviceName : "(unnamed)");
                    if (!vulkanDevice) vulkanDevice = candidate;
                }
            }

            if (!vulkanDevice) {
                LOGE("[VULKAN_DIAG] GPU_LOAD_REJECTED reason=%s; CPU fallback will be attempted by LlmManager",
                     vulkanRegistryFound ? "VULKAN_DEVICE_COUNT_ZERO" : "VULKAN_BACKEND_NOT_REGISTERED");
                env->ReleaseStringUTFChars(modelPath, path);
                return JNI_FALSE;
            }

            vulkanDevices[0] = vulkanDevice;
            mparams.devices = vulkanDevices;
            LOGW("[VULKAN_DIAG] selected_device=%s", ggml_backend_dev_name(vulkanDevice));
        }g_state.model = llama_model_load_from_file(path, mparams);
        env->ReleaseStringUTFChars(modelPath, path);
        if (!g_state.model) {
            LOGE("[ERROR] llama_model_load_from_file failed");
            return JNI_FALSE;
        }

        if (nGpuLayers > 0) {
            const int actualOffloaded = g_vulkanOffloadedLayers.load(std::memory_order_acquire);
            const int reportedTotal = g_vulkanTotalLayers.load(std::memory_order_acquire);
            if (actualOffloaded <= 0 || reportedTotal <= 0) {
                LOGE("[VULKAN_DIAG] GPU_LOAD_REJECTED reason=OFFLOAD_NOT_CONFIRMED requested=%d reported=%d/%d; CPU fallback will be attempted by LlmManager",
                     nGpuLayers, actualOffloaded, reportedTotal);
                freeStateLocked();
                return JNI_FALSE;
            }
            LOGW("[VULKAN_DIAG] OFFLOAD_CONFIRMED=%d/%d requested_gpu_layers=%d",
                 actualOffloaded, reportedTotal, nGpuLayers);
        } else {
            LOGW("[VULKAN_DIAG] CPU_LOAD_REQUESTED; no Vulkan offload requested");
        }

        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx   = nCtx > 0 ? nCtx : 512;
        cparams.n_threads = 4;
        cparams.n_threads_batch = 4;
        cparams.offload_kqv = true;

        cpu_set_t perfMask; CPU_ZERO(&perfMask); CPU_SET(4,&perfMask); CPU_SET(5,&perfMask); CPU_SET(6,&perfMask); CPU_SET(7,&perfMask);
        if (sched_setaffinity(0, sizeof(perfMask), &perfMask) != 0) { LOGE("[WARN] sched_setaffinity perf-core pin failed"); }
        cparams.n_outputs_max = 1;
        g_state.ctx = llama_init_from_model(g_state.model, cparams);
        if (!g_state.ctx) {
            LOGE("[ERROR] llama_init_from_model failed");
            freeStateLocked();
            return JNI_FALSE;
        }

        // SYNAPTIC_VULKAN_RECOVERY_V2: validate backend execution before reporting load success.
        {
            const llama_vocab* warmupVocab = llama_model_get_vocab(g_state.model);
            llama_token bosToken = llama_vocab_bos(warmupVocab);
            if (bosToken != LLAMA_TOKEN_NULL) {
                llama_batch warmupBatch = llama_batch_get_one(&bosToken, 1);
                const int warmupResult = llama_decode(g_state.ctx, warmupBatch);
                llama_memory_clear(llama_get_memory(g_state.ctx), true);
                if (warmupResult != 0) {
                    LOGE("[BACKEND_VALIDATION] warmup decode failed ret=%d", warmupResult);
                    throw std::runtime_error(
                        "NATIVE_DECODE_FAILURE stage=LOAD_WARMUP ret=" + std::to_string(warmupResult)
                    );
                }
                LOGW("[BACKEND_VALIDATION] warmup_decode=SUCCESS backend_requested_gpu_layers=%d", nGpuLayers);
            } else {
                LOGW("[BACKEND_VALIDATION] BOS token unavailable; warmup skipped");
            }
        }
        g_state.loaded = true;
        LOGI("[STAGE: LOAD] Success.");
        nativeBreadcrumb(env, "LOAD_SUCCESS");
        return JNI_TRUE;
    } catch (const std::exception& e) {
        {
            std::lock_guard<std::recursive_mutex> cleanupLock(g_stateMutex);
            freeStateLocked();
        }        LOGE("[CRITICAL] Native exception in loadModel: %s", e.what());
        nativeBreadcrumb(env, "LOAD_EXCEPTION", e.what());
        return JNI_FALSE;
    } catch (...) {
        {
            std::lock_guard<std::recursive_mutex> cleanupLock(g_stateMutex);
            freeStateLocked();
        }        LOGE("[CRITICAL] Unknown native error in loadModel");
        nativeBreadcrumb(env, "LOAD_ERROR_UNKNOWN");
        return JNI_FALSE;
    }
}

JNIEXPORT void JNICALL
Java_com_synaptic_ai_llm_LlamaJNI_generateStream(JNIEnv* env, jobject, jstring prompt, jstring grammar, jint maxTokens, jlong generationId, jobject callback) {
    nativeBreadcrumb(env, "GENERATE_START");
    try {
        std::unique_lock<std::recursive_mutex> lock(g_stateMutex);
        auto isCancelled = [&]() {
            return generationId != g_generationEpoch.load(std::memory_order_acquire);
        };
        jclass cbClass = env->GetObjectClass(callback);
        jmethodID onToken = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
        jmethodID onComplete = env->GetMethodID(cbClass, "onComplete", "(Ljava/lang/String;IIJ)V");
        jmethodID onError = env->GetMethodID(cbClass, "onError", "(Ljava/lang/String;)V");

        auto emitError = [&](const char * message) {
            if (onError) {
                jstring jm = env->NewStringUTF(message);
                if (jm) {
                    env->CallVoidMethod(callback, onError, jm);
                    env->DeleteLocalRef(jm);
                }
            }
        };

        if (!g_state.loaded) {
            emitError("Model native belum dimuat");
            env->DeleteLocalRef(cbClass);
            return;
        }

        const char* pStr = env->GetStringUTFChars(prompt, nullptr);
        const llama_vocab* vocab = llama_model_get_vocab(g_state.model);

        const size_t promptBytes = strlen(pStr);
        std::vector<llama_token> tokens(std::max<size_t>(promptBytes + 1, 128));

        int n_tokens = llama_tokenize(
            vocab, pStr, static_cast<int32_t>(promptBytes),
            tokens.data(), static_cast<int32_t>(tokens.size()), true, true
        );

        if (n_tokens < 0) {
            tokens.resize(static_cast<size_t>(-n_tokens));
            n_tokens = llama_tokenize(
                vocab, pStr, static_cast<int32_t>(promptBytes),
                tokens.data(), static_cast<int32_t>(tokens.size()), true, true
            );
        }

        env->ReleaseStringUTFChars(prompt, pStr);

        if (n_tokens > 0) {
            tokens.resize(static_cast<size_t>(n_tokens));
        }

        const int n_ctx = llama_n_ctx(g_state.ctx);
        if (n_tokens > n_ctx - 64) {
            LOGE("[STAGE: TOKENIZE] Prompt exceeds context: %d tokens, context=%d", n_tokens, n_ctx);
            emitError("Prompt terlalu panjang untuk context model. Kurangi riwayat percakapan.");
            env->DeleteLocalRef(cbClass);
            return;
        }

        if (n_tokens <= 0) {
            emitError("Tokenisasi prompt gagal");
            env->DeleteLocalRef(cbClass);
            return;
        }

        if (g_state.sampler) llama_sampler_free(g_state.sampler);

        // Buat sampler chain yang jauh lebih cerdas (Robus Sampling)
        llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
        // Sampler Sederhana (Paling Stabil untuk Android)
        g_state.sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(g_state.sampler, llama_sampler_init_temp(0.7f));
        llama_sampler_chain_add(g_state.sampler, llama_sampler_init_dist(time(NULL)));

        llama_memory_clear(llama_get_memory(g_state.ctx), true);
        g_state.n_past = 0;

        // Gunakan chunk size lebih kecil (8) untuk stabilitas GPU di Android 15
        constexpr int PREFILL_CHUNK_SIZE = 8;
        int processed = 0;

        while (processed < n_tokens) {
            if (isCancelled()) {
                LOGI("[STAGE: PREFILL] Dibatalkan pengguna pada token %d/%d", processed, n_tokens);
                llama_memory_clear(llama_get_memory(g_state.ctx), true);
                g_state.n_past = 0;
                nativeBreadcrumb(env, "PREFILL_CANCELLED");
                env->DeleteLocalRef(cbClass);
                return;
            }

            const int chunkSize = std::min(PREFILL_CHUNK_SIZE, n_tokens - processed);
            llama_batch batch = llama_batch_init(chunkSize, 0, 1);
            batch.n_tokens = chunkSize;

            for (int i = 0; i < chunkSize; i++) {
                const int tokenIndex = processed + i;
                batch.token[i] = tokens[tokenIndex];
                batch.pos[i] = tokenIndex;
                batch.n_seq_id[i] = 1;
                batch.seq_id[i][0] = 0;
                batch.logits[i] = (tokenIndex == n_tokens - 1);
            }

            const int decodeResult = llama_decode(g_state.ctx, batch);
            llama_batch_free(batch);

            if (decodeResult != 0) {
                LOGE("[STAGE: PREFILL] llama_decode gagal pada token %d, ret=%d", processed, decodeResult);
                const std::string errorMessage = "NATIVE_DECODE_FAILURE stage=PREFILL ret=" + std::to_string(decodeResult);
                emitError(errorMessage.c_str());
                env->DeleteLocalRef(cbClass);
                return;
            }

            processed += chunkSize;
            LOGI("[STAGE: PREFILL] processed=%d/%d", processed, n_tokens);
            // Berikan nafas kecil pada thread agar GPU tidak terblokir total
            std::this_thread::yield();
        }

        g_state.n_past = n_tokens;
        nativeBreadcrumb(env, "PREFILL_SUCCESS");
        std::string pending;
        llama_batch s_batch = llama_batch_init(1, 0, 1);
        s_batch.n_tokens = 1;
        s_batch.n_seq_id[0] = 1;
        s_batch.seq_id[0][0] = 0;
        s_batch.logits[0] = true;

        const int requestedGenerationLimit = std::min(std::max(static_cast<int>(maxTokens), 1), 1024);
        const int contextRemaining = n_ctx - n_tokens;
        const int generationLimit = std::min(requestedGenerationLimit, contextRemaining);
        int generatedTokenCount = 0;
        const char * stopReason = "limit_reached";
        const auto generationStart = std::chrono::steady_clock::now();

        for (int i = 0; i < generationLimit; i++) {
            if (isCancelled()) { stopReason = "cancelled"; break; }
            if (!g_state.sampler) {
                LOGE("[CRITICAL] g_state.sampler is null before sampling");
                emitError("Native sampler not initialized");
                llama_batch_free(s_batch);
                env->DeleteLocalRef(cbClass);
                return;
            }
            llama_token id = llama_sampler_sample(g_state.sampler, g_state.ctx, -1);
            llama_sampler_accept(g_state.sampler, id);
            if (llama_vocab_is_eog(vocab, id)) { stopReason = "eos"; break; }
            ++generatedTokenCount;

            char buf[256];
            int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, false);
            if (n > 0) {
                pending.append(buf, n);
                size_t safe = utf8SafePrefixLen(pending);
                if (safe > 0) {
                    jstring jp = env->NewStringUTF(pending.substr(0, safe).c_str());
                    if (jp) { env->CallVoidMethod(callback, onToken, jp); env->DeleteLocalRef(jp); }
                    pending.erase(0, safe);
                }
            }
            s_batch.token[0] = id;
            s_batch.pos[0] = g_state.n_past++;
            const int generationDecodeResult = llama_decode(g_state.ctx, s_batch);
            if (generationDecodeResult != 0) {
                LOGE("[STAGE: GENERATION] llama_decode gagal pada token %d, ret=%d", generatedTokenCount, generationDecodeResult);
                const std::string errorMessage = "NATIVE_DECODE_FAILURE stage=GENERATION ret=" + std::to_string(generationDecodeResult);
                emitError(errorMessage.c_str());
                llama_batch_free(s_batch);
                env->DeleteLocalRef(cbClass);
                return;
            }
        }
        if (isCancelled()) {
            LOGI("[STAGE: GEN] Dibatalkan pengguna");
            llama_batch_free(s_batch);
            llama_memory_clear(llama_get_memory(g_state.ctx), true);
            g_state.n_past = 0;
            nativeBreadcrumb(env, "GENERATE_CANCELLED");
            env->DeleteLocalRef(cbClass);
            return;
        }

        const size_t finalSafe = utf8SafePrefixLen(pending);
        if (finalSafe > 0) {
            jstring jp = env->NewStringUTF(pending.substr(0, finalSafe).c_str());
            if (jp) {
                env->CallVoidMethod(callback, onToken, jp);
                env->DeleteLocalRef(jp);
            }
            pending.erase(0, finalSafe);
        }

        llama_batch_free(s_batch);
        // SYNAPTIC_BACKEND_QUALITY_TRACE_V1
        if (std::strcmp(stopReason, "limit_reached") == 0) {
            stopReason = (contextRemaining <= requestedGenerationLimit) ? "context_limit" : "max_tokens";
        }
        if (isCancelled()) stopReason = "cancelled";
        const auto generationDurationMs = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - generationStart).count();
        LOGW("[BACKEND_QUALITY] finish_reason=%s prompt_tokens=%d generated_tokens=%d max_tokens=%d generation_limit=%d context_remaining=%d duration_ms=%lld",
             stopReason, n_tokens, generatedTokenCount, requestedGenerationLimit, generationLimit,
             contextRemaining, static_cast<long long>(generationDurationMs));        LOGI("[STAGE: GEN] Selesai.");
        nativeBreadcrumb(env, "GENERATE_SUCCESS");
        jstring jStopReason = env->NewStringUTF(stopReason);
        if (jStopReason != nullptr) {
            env->CallVoidMethod(callback, onComplete, jStopReason,
                                static_cast<jint>(n_tokens),
                                static_cast<jint>(generatedTokenCount),
                                static_cast<jlong>(generationDurationMs));
            env->DeleteLocalRef(jStopReason);
        } else {
            env->CallVoidMethod(callback, onComplete, nullptr,
                                static_cast<jint>(n_tokens),
                                static_cast<jint>(generatedTokenCount),
                                static_cast<jlong>(generationDurationMs));
        }
        env->DeleteLocalRef(cbClass);
    } catch (const std::exception& e) {
        {
            std::lock_guard<std::recursive_mutex> cleanupLock(g_stateMutex);
            freeStateLocked();
        }        LOGE("[CRITICAL] Native exception in generateStream: %s", e.what());
        nativeBreadcrumb(env, "GENERATE_EXCEPTION", e.what());
        // Emit error via callback if possible
        jclass cbClass = env->GetObjectClass(callback);
        jmethodID onError = env->GetMethodID(cbClass, "onError", "(Ljava/lang/String;)V");
        if (onError) {
            jstring jm = env->NewStringUTF(e.what());
            if (jm) { env->CallVoidMethod(callback, onError, jm); env->DeleteLocalRef(jm); }
        }
        env->DeleteLocalRef(cbClass);
    } catch (...) {
        {
            std::lock_guard<std::recursive_mutex> cleanupLock(g_stateMutex);
            freeStateLocked();
        }        LOGE("[CRITICAL] Unknown native error in generateStream");
        nativeBreadcrumb(env, "GENERATE_ERROR_UNKNOWN");
        jclass cbClass = env->GetObjectClass(callback);
        jmethodID onError = cbClass ? env->GetMethodID(cbClass, "onError", "(Ljava/lang/String;)V") : nullptr;
        if (onError) {
            jstring jm = env->NewStringUTF("NATIVE_UNKNOWN_FAILURE");
            if (jm) { env->CallVoidMethod(callback, onError, jm); env->DeleteLocalRef(jm); }
        }
        if (cbClass) env->DeleteLocalRef(cbClass);
    }
}

JNIEXPORT jstring JNICALL Java_com_synaptic_ai_llm_LlamaJNI_applyChatTemplate(
    JNIEnv* env, jobject, jobjectArray jRoles, jobjectArray jContents
) {
    std::lock_guard<std::recursive_mutex> lock(g_stateMutex);

    if (!g_state.loaded || !g_state.model) {
        LOGE("[CHAT TEMPLATE] Model belum dimuat");
        return nullptr;
    }

    if (!jRoles || !jContents) return nullptr;

    const jsize roleCount = env->GetArrayLength(jRoles);
    const jsize contentCount = env->GetArrayLength(jContents);

    if (roleCount <= 0 || roleCount != contentCount) {
        LOGE("[CHAT TEMPLATE] Jumlah role/content tidak valid");
        return nullptr;
    }

    const char* tmpl = llama_model_chat_template(g_state.model, nullptr);
    if (!tmpl || !*tmpl) {
        LOGE("[CHAT TEMPLATE] GGUF tidak menyediakan default template");
        return nullptr;
    }

    std::vector<std::string> roles;
    std::vector<std::string> contents;
    std::vector<llama_chat_message> messages;

    roles.reserve(roleCount);
    contents.reserve(roleCount);
    messages.reserve(roleCount);

    size_t totalChars = 0;

    for (jsize i = 0; i < roleCount; ++i) {
        jstring jr = (jstring) env->GetObjectArrayElement(jRoles, i);
        jstring jc = (jstring) env->GetObjectArrayElement(jContents, i);

        if (!jr || !jc) {
            if (jr) env->DeleteLocalRef(jr);
            if (jc) env->DeleteLocalRef(jc);
            return nullptr;
        }

        const char* r = env->GetStringUTFChars(jr, nullptr);
        const char* c = env->GetStringUTFChars(jc, nullptr);

        if (!r || !c) {
            if (r) env->ReleaseStringUTFChars(jr, r);
            if (c) env->ReleaseStringUTFChars(jc, c);
            env->DeleteLocalRef(jr);
            env->DeleteLocalRef(jc);
            return nullptr;
        }

        roles.emplace_back(r);
        contents.emplace_back(c);

        totalChars += roles.back().size() + contents.back().size();

        env->ReleaseStringUTFChars(jr, r);
        env->ReleaseStringUTFChars(jc, c);
        env->DeleteLocalRef(jr);
        env->DeleteLocalRef(jc);
    }

    for (size_t i = 0; i < roles.size(); ++i) {
        messages.push_back({
            roles[i].c_str(),
            contents[i].c_str()
        });
    }

    // Hindari alokasi berlebihan dari input yang tidak wajar.
    if (totalChars > 16 * 1024 * 1024) {
        LOGE("[CHAT TEMPLATE] Input terlalu besar");
        return nullptr;
    }

    size_t capacity = std::max<size_t>(4096, totalChars * 2 + 1024);
    std::vector<char> output(capacity, '\0');

    int32_t result = llama_chat_apply_template(
        tmpl, messages.data(), messages.size(),
        true, output.data(), static_cast<int32_t>(output.size())
    );

    if (result < 0) {
        LOGE("[CHAT TEMPLATE] Template tidak didukung atau gagal diterapkan");
        return nullptr;
    }

    if (static_cast<size_t>(result) >= output.size()) {
        output.resize(static_cast<size_t>(result) + 1, '\0');

        result = llama_chat_apply_template(
            tmpl, messages.data(), messages.size(),
            true, output.data(), static_cast<int32_t>(output.size())
        );
    }

    if (result < 0 || static_cast<size_t>(result) >= output.size()) {
        LOGE("[CHAT TEMPLATE] Gagal menghasilkan prompt");
        return nullptr;
    }

    return env->NewStringUTF(std::string(output.data(), result).c_str());
}
JNIEXPORT jlong JNICALL
Java_com_synaptic_ai_llm_LlamaJNI_beginGeneration(JNIEnv*, jobject) {
    return g_generationEpoch.fetch_add(1, std::memory_order_acq_rel) + 1;
}
JNIEXPORT void JNICALL
Java_com_synaptic_ai_llm_LlamaJNI_stopGeneration(JNIEnv*, jobject) {
    g_generationEpoch.fetch_add(1, std::memory_order_acq_rel);
}
JNIEXPORT void JNICALL Java_com_synaptic_ai_llm_LlamaJNI_freeModel(JNIEnv*, jobject) { std::lock_guard<std::recursive_mutex> lock(g_stateMutex); freeStateLocked(); }
JNIEXPORT jboolean JNICALL Java_com_synaptic_ai_llm_LlamaJNI_isLoaded(JNIEnv*, jobject) {
    std::lock_guard<std::recursive_mutex> lock(g_stateMutex);
    return g_state.loaded ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL Java_com_synaptic_ai_llm_LlamaJNI_clearCache(JNIEnv*, jobject) {
    std::lock_guard<std::recursive_mutex> lock(g_stateMutex);
    if (g_state.ctx) llama_memory_clear(llama_get_memory(g_state.ctx), true);
    g_state.n_past = 0;
}

}








