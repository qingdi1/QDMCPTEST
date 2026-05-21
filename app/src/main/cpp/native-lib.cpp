// =============================================================================
// 青帝 MCP 示例 native 层


#include <jni.h>
#include <string>
#include <android/log.h>

#include <nlohmann/json.hpp>

#define LOG_TAG "QDUnityMCP"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    LOGD("native lib loaded");

    JNIEnv* env;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}

/**
 * 示例：从 native 返回一个 JSON 字符串。
 *
 * 对应 Java 层：
 *   public static native String sampleJson(String input);
 *
 * 入参 input 会原样回填到响应里，方便上层验证 JNI 字符串往返链路。
 */
extern "C" JNIEXPORT jstring JNICALL
Java_com_qingdi_qdunitymcp_NativeBridge_sampleJson(
        JNIEnv* env, jclass /*clazz*/, jstring input) {

    std::string echo;
    if (input != nullptr) {
        const char* p = env->GetStringUTFChars(input, nullptr);
        if (p != nullptr) {
            echo = p;
            env->ReleaseStringUTFChars(input, p);
        }
    }

    nlohmann::json result = {
        {"success", true},
        {"message", "hello from native"},
        {"echo",    echo},
    };

    return env->NewStringUTF(result.dump().c_str());
}
