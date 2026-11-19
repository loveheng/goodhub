// rich_text Rust 核心的 JNI 桥（native-migration P4 解析器切片四）：
// 运行时 dlopen librich_text_uniffi.so（避免链接期依赖，与 rich_text 包
// Dart 侧 ffi.dart 的 DynamicLibrary.open 同口径）——扁平 C-ABI 两函数：
// rt_parse_to_json / rt_free_string（编辑回写口 rt_serialize_blocks_from_json
// 随消费端落位再接）。
//
// .so 分发：app jniLibs（随 APK 打包），来源 = rich_text 仓 native 构建产物。
#include <jni.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>

typedef const char *(*parse_to_json_t)(const char *);
typedef void (*free_string_t)(char *);

static void *g_lib = NULL;
static parse_to_json_t g_parse = NULL;
static free_string_t g_free = NULL;

static int load_core(void) {
    if (g_parse) return 0;
    g_lib = dlopen("librich_text_uniffi.so", RTLD_NOW | RTLD_LOCAL);
    if (!g_lib) return -1;
    g_parse = (parse_to_json_t)dlsym(g_lib, "rt_parse_to_json");
    g_free = (free_string_t)dlsym(g_lib, "rt_free_string");
    if (!g_parse || !g_free) return -1;
    return 0;
}

JNIEXPORT jstring JNICALL
Java_com_zzh_goodhub_ui_richtext_RichTextCore_parseToJsonNative(
        JNIEnv *env, jclass clazz, jbyteArray input) {
    if (load_core() != 0) return NULL;
    jsize len = (*env)->GetArrayLength(env, input);
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    char *cstr = (char *)malloc((size_t)len + 1);
    memcpy(cstr, bytes, (size_t)len);
    cstr[len] = '\0';
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);

    const char *out = g_parse(cstr);
    free(cstr);
    if (!out) return NULL;

    // 标准 UTF-8 → Java String：NewStringUTF 走 modified UTF-8 通道，rich_text
    // 子集文档为中日韩 BMP 内文本（无四字节表面）安全；emoji 输入面由调用方
    // 按双向等价性 fuzz 兜底复验。
    jstring result = (*env)->NewStringUTF(env, out);
    g_free((char *)out);
    return result;
}
