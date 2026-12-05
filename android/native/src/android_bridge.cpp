#include "android_bridge.hpp"
#include "cpu_scheduling.hpp"

#include <algorithm>
#include <atomic>
#include <cstring>
#include <deque>
#include <mutex>
#include <string>

#include <jni.h>

#include "adpf_manager.hpp"
#include "jni_entry.hpp"
#include "swappy_manager.hpp"

namespace {

constexpr std::size_t kMaxEvents = 1024;
static_assert(TML_POCKET_ANDROID_EVENT_LAUNCHER_ACTION == 7);
static_assert(TML_POCKET_ANDROID_EVENT_IME_COMMIT == 8);
static_assert(TML_POCKET_ANDROID_EVENT_IME_COMPOSITION == 9);
static_assert(TML_POCKET_ANDROID_EVENT_IME_VISIBILITY == 10);

struct QueuedAndroidEvent {
    TmlPocketAndroidEvent event;
    std::string text;
};

struct BridgeMethods {
    jmethodID open_url = nullptr;
    jmethodID get_clipboard_text = nullptr;
    jmethodID set_clipboard_text = nullptr;
    jmethodID set_orientation = nullptr;
    jmethodID get_display_size = nullptr;
    jmethodID set_fullscreen = nullptr;
    jmethodID set_ime_visible = nullptr;
    jmethodID show_toast = nullptr;
    jmethodID set_startup_status = nullptr;
    jmethodID set_discord_presence = nullptr;
    jmethodID report_frame_rate = nullptr;
    jmethodID set_game_state = nullptr;
    jmethodID report_java_hint_work_duration = nullptr;
    jmethodID recent_process_pss_kib = nullptr;
    jmethodID hide_startup_status = nullptr;
    jmethodID has_permission = nullptr;
    jmethodID request_permission = nullptr;
    jmethodID show_text_prompt = nullptr;
    jmethodID open_control_properties = nullptr;
    jmethodID open_control_name = nullptr;
    jmethodID close_control_name = nullptr;
};

std::mutex g_bridge_mutex;
jobject g_activity = nullptr;
jclass g_bridge_class = nullptr;
BridgeMethods g_bridge_methods{};
std::deque<QueuedAndroidEvent> g_queued_events;
// Only game-thread polling removes commands. Activity destruction discards pending gestures.
constexpr std::size_t kMaxEditorCommands = 128;
constexpr int kMaxEditorCommandBytes = 4095;
std::deque<std::string> g_editor_commands;
std::atomic_bool g_touch_mouse_enabled{false};
std::atomic_bool g_back_requested{false};
std::atomic_bool g_keyboard_requested{false};
// Requests made by the launcher survive the title and player/world selection screens.
constexpr int title_editor = 4;
std::atomic<int> g_editor_request{0};
std::atomic_bool g_world_editor_available{false};
std::atomic_bool g_title_editor_available{false};
thread_local std::string g_last_event_text;
thread_local std::string g_last_clipboard_text;

void clear_exception(JNIEnv* env) {
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

jmethodID resolve_static_method(JNIEnv* env, jclass cls, const char* name, const char* signature) {
    const jmethodID method = env->GetStaticMethodID(cls, name, signature);
    if (method == nullptr) {
        clear_exception(env);
    }
    return method;
}

jclass acquire_bridge_call(
    JNIEnv* env,
    jmethodID BridgeMethods::*cached_member,
    const char* name,
    const char* signature,
    jmethodID* out_method) {
    jclass local_class = nullptr;
    jmethodID method = nullptr;
    {
        std::lock_guard lock(g_bridge_mutex);
        if (g_bridge_class == nullptr) return nullptr;
        local_class = static_cast<jclass>(env->NewLocalRef(g_bridge_class));
        if (cached_member != nullptr) {
            method = g_bridge_methods.*cached_member;
        }
    }
    if (local_class == nullptr) return nullptr;
    if (method == nullptr) {
        method = resolve_static_method(env, local_class, name, signature);
        if (method == nullptr) {
            env->DeleteLocalRef(local_class);
            return nullptr;
        }
    }
    *out_method = method;
    return local_class;
}

int call_int(
    JNIEnv* env,
    jmethodID BridgeMethods::*cached_member,
    const char* name,
    const char* signature,
    jvalue* arguments) {
    jmethodID method = nullptr;
    jclass bridge_class = acquire_bridge_call(env, cached_member, name, signature, &method);
    if (bridge_class == nullptr) return -1;

    const jint result = env->CallStaticIntMethodA(bridge_class, method, arguments);
    env->DeleteLocalRef(bridge_class);
    if (env->ExceptionCheck()) {
        clear_exception(env);
        return -1;
    }
    return result;
}

std::int64_t call_long(
    JNIEnv* env,
    jmethodID BridgeMethods::*cached_member,
    const char* name,
    const char* signature,
    jvalue* arguments) {
    jmethodID method = nullptr;
    jclass bridge_class = acquire_bridge_call(env, cached_member, name, signature, &method);
    if (bridge_class == nullptr) return 0;

    const jlong result = env->CallStaticLongMethodA(bridge_class, method, arguments);
    env->DeleteLocalRef(bridge_class);
    if (env->ExceptionCheck()) {
        clear_exception(env);
        return 0;
    }
    return static_cast<std::int64_t>(result);
}

bool call_bool(
    JNIEnv* env,
    jmethodID BridgeMethods::*cached_member,
    const char* name,
    const char* signature,
    jvalue* arguments) {
    jmethodID method = nullptr;
    jclass bridge_class = acquire_bridge_call(env, cached_member, name, signature, &method);
    if (bridge_class == nullptr) return false;

    const jboolean result = env->CallStaticBooleanMethodA(bridge_class, method, arguments);
    env->DeleteLocalRef(bridge_class);
    if (env->ExceptionCheck()) {
        clear_exception(env);
        return false;
    }
    return result == JNI_TRUE;
}

jstring make_string(JNIEnv* env, const char* value) {
    return value == nullptr ? nullptr : env->NewStringUTF(value);
}

int call_string_int(
    jmethodID BridgeMethods::*cached_member,
    const char* name,
    const char* signature,
    const char* value,
    int number) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;

    jstring java_value = make_string(env, value);
    if (java_value == nullptr) {
        mobile_launcher_detach_current_thread();
        return -1;
    }

    jvalue arguments[2]{};
    arguments[0].l = java_value;
    arguments[1].i = number;
    const int result = call_int(env, cached_member, name, signature, arguments);
    env->DeleteLocalRef(java_value);
    mobile_launcher_detach_current_thread();
    return result;
}

int call_string_two_int(
    jmethodID BridgeMethods::*cached_member,
    const char* name,
    const char* signature,
    const char* value,
    int first,
    int second) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;

    jstring java_value = make_string(env, value);
    if (java_value == nullptr) {
        mobile_launcher_detach_current_thread();
        return -1;
    }

    jvalue arguments[3]{};
    arguments[0].l = java_value;
    arguments[1].i = first;
    arguments[2].i = second;
    const int result = call_int(env, cached_member, name, signature, arguments);
    env->DeleteLocalRef(java_value);
    mobile_launcher_detach_current_thread();
    return result;
}

int call_two_string_int(
    jmethodID BridgeMethods::*cached_member,
    const char* name,
    const char* signature,
    const char* first,
    const char* second,
    int number) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;

    jstring java_first = make_string(env, first);
    jstring java_second = make_string(env, second);
    if (java_first == nullptr || java_second == nullptr) {
        if (java_first != nullptr) env->DeleteLocalRef(java_first);
        if (java_second != nullptr) env->DeleteLocalRef(java_second);
        mobile_launcher_detach_current_thread();
        return -1;
    }

    jvalue arguments[3]{};
    arguments[0].l = java_first;
    arguments[1].l = java_second;
    arguments[2].i = number;
    const int result = call_int(env, cached_member, name, signature, arguments);
    env->DeleteLocalRef(java_first);
    env->DeleteLocalRef(java_second);
    mobile_launcher_detach_current_thread();
    return result;
}


}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeRegisterBridgeActivity(
    JNIEnv* env,
    jclass,
    jobject activity) {
    {
        std::lock_guard lock(g_bridge_mutex);

        if (g_activity != nullptr) {
            env->DeleteGlobalRef(g_activity);
            g_activity = nullptr;
        }
        if (g_bridge_class != nullptr) {
            env->DeleteGlobalRef(g_bridge_class);
            g_bridge_class = nullptr;
        }
        g_bridge_methods = BridgeMethods{};

        if (activity == nullptr) return;

        g_activity = env->NewGlobalRef(activity);
        const jclass local_class = env->FindClass("app/com/tmlpocket/core/platform/AndroidBridge");
        if (local_class != nullptr) {
            g_bridge_class = static_cast<jclass>(env->NewGlobalRef(local_class));
            g_bridge_methods.open_url = resolve_static_method(env, local_class, "openUrl", "(Ljava/lang/String;)I");
            g_bridge_methods.get_clipboard_text = resolve_static_method(env, local_class, "getClipboardText", "()Ljava/lang/String;");
            g_bridge_methods.set_clipboard_text = resolve_static_method(env, local_class, "setClipboardText", "(Ljava/lang/String;)I");
            g_bridge_methods.set_orientation = resolve_static_method(env, local_class, "setOrientation", "(I)I");
            g_bridge_methods.get_display_size = resolve_static_method(env, local_class, "getDisplaySize", "()J");
            g_bridge_methods.set_fullscreen = resolve_static_method(env, local_class, "setFullscreen", "(I)I");
            g_bridge_methods.set_ime_visible = resolve_static_method(env, local_class, "setImeVisible", "(I)I");
            g_bridge_methods.show_toast = resolve_static_method(env, local_class, "showToast", "(Ljava/lang/String;I)I");
            g_bridge_methods.set_startup_status = resolve_static_method(env, local_class, "setStartupStatus", "(Ljava/lang/String;Ljava/lang/String;I)I");
            g_bridge_methods.set_discord_presence = resolve_static_method(env, local_class, "setDiscordPresence", "(Ljava/lang/String;Ljava/lang/String;I)I");
            g_bridge_methods.report_frame_rate = resolve_static_method(env, local_class, "reportFrameRate", "(I)I");
            g_bridge_methods.set_game_state = resolve_static_method(env, local_class, "setGameState", "(II)I");
            g_bridge_methods.report_java_hint_work_duration = resolve_static_method(env, local_class, "reportJavaHintWorkDuration", "(IJJ)I");
            g_bridge_methods.recent_process_pss_kib = resolve_static_method(env, local_class, "recentProcessPssKiB", "()I");
            g_bridge_methods.hide_startup_status = resolve_static_method(env, local_class, "hideStartupStatus", "()I");
            g_bridge_methods.has_permission = resolve_static_method(env, local_class, "hasPermission", "(Ljava/lang/String;)Z");
            g_bridge_methods.request_permission = resolve_static_method(env, local_class, "requestPermission", "(Ljava/lang/String;I)I");
            g_bridge_methods.show_text_prompt = resolve_static_method(env, local_class, "showTextPrompt", "(Ljava/lang/String;II)I");
            g_bridge_methods.open_control_properties = resolve_static_method(env, local_class, "openControlProperties", "(Ljava/lang/String;)I");
            g_bridge_methods.open_control_name = resolve_static_method(env, local_class, "openControlName", "(Ljava/lang/String;I)I");
            g_bridge_methods.close_control_name = resolve_static_method(env, local_class, "closeControlName", "(I)I");
            env->DeleteLocalRef(local_class);
        }
        clear_exception(env);
    }
    mobile_launcher::swappy_reset_for_activity();
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeClearBridgeActivity(
    JNIEnv* env,
    jclass) {
    {
        std::lock_guard lock(g_bridge_mutex);
        if (g_activity != nullptr) {
            env->DeleteGlobalRef(g_activity);
            g_activity = nullptr;
        }
        if (g_bridge_class != nullptr) {
            env->DeleteGlobalRef(g_bridge_class);
            g_bridge_class = nullptr;
        }
        g_bridge_methods = BridgeMethods{};
        g_queued_events.clear();
        g_editor_commands.clear();
        g_back_requested.store(false);
        g_keyboard_requested.store(false);
        g_editor_request.store(0);
        g_world_editor_available.store(false);
        g_title_editor_available.store(false);
    }
    mobile_launcher::adpf_shutdown();
    mobile_launcher::swappy_shutdown();
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeSetAdpfPaused(
    JNIEnv*,
    jclass,
    jboolean paused) {
    mobile_launcher::adpf_set_paused(paused == JNI_TRUE);
    if (paused == JNI_FALSE) {
        mobile_launcher::swappy_request_reset();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeUpdateThermalState(
    JNIEnv*,
    jclass,
    jint pressure_level,
    jfloat headroom) {
    mobile_launcher::adpf_update_thermal_state(
        static_cast<std::int32_t>(pressure_level),
        static_cast<float>(headroom));
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativePostAndroidEvent(
    JNIEnv* env,
    jclass,
    jint kind,
    jlong timestamp_nanos,
    jstring text,
    jint key_code,
    jboolean pressed,
    jint pointer_id,
    jfloat x,
    jfloat y,
    jint action,
    jboolean focused,
    jboolean paused,
    jint request_code,
    jboolean granted) {
    if (kind == TML_POCKET_ANDROID_EVENT_BACK) {
        g_back_requested.store(true);
        return;
    }
    if (kind == TML_POCKET_ANDROID_EVENT_KEYBOARD_REQUEST) {
        g_keyboard_requested.store(true);
        return;
    }
    std::string text_value;
    if (text != nullptr) {
        const char* chars = env->GetStringUTFChars(text, nullptr);
        if (chars != nullptr) {
            text_value = chars;
            env->ReleaseStringUTFChars(text, chars);
        }
    }

    std::lock_guard lock(g_bridge_mutex);
    if (g_queued_events.size() >= kMaxEvents) {
        g_queued_events.pop_front();
    }
    TmlPocketAndroidEvent event{
        .kind = kind,
        .action = action,
        .timestamp_nanos = timestamp_nanos,
        .key_code = key_code,
        .pointer_id = pointer_id,
        .x = x,
        .y = y,
        .pressed = pressed == JNI_TRUE ? 1 : 0,
        .focused = focused == JNI_TRUE ? 1 : 0,
        .paused = paused == JNI_TRUE ? 1 : 0,
        .request_code = request_code,
        .granted = granted == JNI_TRUE ? 1 : 0,
        .text = nullptr
    };
    g_queued_events.push_back(QueuedAndroidEvent{event, std::move(text_value)});
}

extern "C" int tml_pocket_bridge_open_url(const char* url) {
    return call_string_int(&BridgeMethods::open_url, "openUrl", "(Ljava/lang/String;)I", url, 0);
}

extern "C" const char* tml_pocket_bridge_get_clipboard_text() {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return nullptr;

    g_last_clipboard_text.clear();
    jmethodID method = nullptr;
    jclass bridge_class = acquire_bridge_call(
        env,
        &BridgeMethods::get_clipboard_text,
        "getClipboardText",
        "()Ljava/lang/String;",
        &method);
    if (bridge_class == nullptr) {
        mobile_launcher_detach_current_thread();
        return nullptr;
    }

    const auto value = static_cast<jstring>(env->CallStaticObjectMethod(bridge_class, method));
    env->DeleteLocalRef(bridge_class);
    if (env->ExceptionCheck()) {
        clear_exception(env);
    } else if (value != nullptr) {
        const char* chars = env->GetStringUTFChars(value, nullptr);
        if (chars != nullptr) {
            g_last_clipboard_text = chars;
            env->ReleaseStringUTFChars(value, chars);
        }
        env->DeleteLocalRef(value);
    }
    mobile_launcher_detach_current_thread();
    return g_last_clipboard_text.empty() ? nullptr : g_last_clipboard_text.c_str();
}

extern "C" int tml_pocket_bridge_set_clipboard_text(const char* text) {
    return call_string_int(&BridgeMethods::set_clipboard_text, "setClipboardText", "(Ljava/lang/String;)I", text, 0);
}

extern "C" int tml_pocket_bridge_set_orientation(int landscape) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[1]{};
    arguments[0].i = landscape;
    const int result = call_int(env, &BridgeMethods::set_orientation, "setOrientation", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" std::int64_t tml_pocket_bridge_get_display_size() {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return 0;
    const std::int64_t result = call_long(env, &BridgeMethods::get_display_size, "getDisplaySize", "()J", nullptr);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_set_fullscreen(int fullscreen) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[1]{};
    arguments[0].i = fullscreen;
    const int result = call_int(env, &BridgeMethods::set_fullscreen, "setFullscreen", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_set_ime_visible(int visible) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[1]{};
    arguments[0].i = visible;
    const int result = call_int(env, &BridgeMethods::set_ime_visible, "setImeVisible", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_show_toast(const char* message, int long_duration) {
    return call_string_int(&BridgeMethods::show_toast, "showToast", "(Ljava/lang/String;I)I", message, long_duration);
}

extern "C" int tml_pocket_bridge_set_startup_status(
    const char* title,
    const char* detail,
    int progress_percent) {
    return call_two_string_int(
        &BridgeMethods::set_startup_status,
        "setStartupStatus",
        "(Ljava/lang/String;Ljava/lang/String;I)I",
        title,
        detail,
        progress_percent);
}

extern "C" int tml_pocket_bridge_set_discord_presence(
    const char* details,
    const char* state,
    int reset_timestamp) {
    return call_two_string_int(
        &BridgeMethods::set_discord_presence,
        "setDiscordPresence",
        "(Ljava/lang/String;Ljava/lang/String;I)I",
        details ? details : "",
        state ? state : "",
        reset_timestamp);
}

extern "C" void tml_pocket_bridge_report_frame_rate(int fps) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return;
    jvalue arguments[1]{};
    arguments[0].i = fps;
    call_int(env, &BridgeMethods::report_frame_rate, "reportFrameRate", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
}

extern "C" int tml_pocket_bridge_set_game_state(int is_loading, int mode) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[2]{};
    arguments[0].i = is_loading;
    arguments[1].i = mode;
    const int result = call_int(env, &BridgeMethods::set_game_state, "setGameState", "(II)I", arguments);
    mobile_launcher_detach_current_thread();
    if (is_loading == 0) {
        mobile_launcher::swappy_request_reset();
    }
    return result;
}

extern "C" void tml_pocket_bridge_report_frame_work(
    std::int64_t target_duration_nanos,
    std::int64_t actual_duration_nanos) {
    mobile_launcher::adpf_report_frame_work(target_duration_nanos, actual_duration_nanos);
}

extern "C" int tml_pocket_bridge_get_thermal_pressure() {
    return mobile_launcher::adpf_get_thermal_pressure();
}

extern "C" float tml_pocket_bridge_get_thermal_headroom() {
    return mobile_launcher::adpf_get_thermal_headroom();
}

extern "C" int tml_pocket_bridge_is_frame_pacing_active() {
    return mobile_launcher::swappy_is_active() ? 1 : 0;
}

extern "C" void tml_pocket_bridge_set_target_frame_rate(int fps) {
    mobile_launcher::swappy_set_target_fps(static_cast<std::int32_t>(fps));
}

jobject mobile_launcher_get_activity_local_ref(JNIEnv* env) {
    if (env == nullptr) return nullptr;
    std::lock_guard lock(g_bridge_mutex);
    if (g_activity == nullptr) return nullptr;
    return env->NewLocalRef(g_activity);
}

namespace mobile_launcher {

int adpf_java_report_frame_work(
    std::int32_t tid,
    std::int64_t target_duration_nanos,
    std::int64_t actual_duration_nanos) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[3]{};
    arguments[0].i = static_cast<jint>(tid);
    arguments[1].j = static_cast<jlong>(target_duration_nanos);
    arguments[2].j = static_cast<jlong>(actual_duration_nanos);
    const int result = call_int(
        env,
        &BridgeMethods::report_java_hint_work_duration,
        "reportJavaHintWorkDuration",
        "(IJJ)I",
        arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

}  // namespace mobile_launcher

extern "C" int tml_pocket_bridge_recent_process_pss_kib() {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    const int result = call_int(env, &BridgeMethods::recent_process_pss_kib, "recentProcessPssKiB", "()I", nullptr);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_hide_startup_status() {
    // Called synchronously by the game loop after its first presented frame.
    mobile_launcher::configure_game_thread_scheduling();
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    const int result = call_int(env, &BridgeMethods::hide_startup_status, "hideStartupStatus", "()I", nullptr);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_has_permission(const char* permission) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return 0;
    jstring java_permission = make_string(env, permission);
    if (java_permission == nullptr) {
        mobile_launcher_detach_current_thread();
        return 0;
    }
    jvalue arguments[1]{};
    arguments[0].l = java_permission;
    const bool granted = call_bool(env, &BridgeMethods::has_permission, "hasPermission", "(Ljava/lang/String;)Z", arguments);
    env->DeleteLocalRef(java_permission);
    mobile_launcher_detach_current_thread();
    return granted ? 1 : 0;
}

extern "C" int tml_pocket_bridge_request_permission(const char* permission, int request_code) {
    return call_string_int(&BridgeMethods::request_permission, "requestPermission", "(Ljava/lang/String;I)I", permission, request_code);
}

extern "C" int tml_pocket_bridge_begin_text_prompt(
    const char* title,
    int password,
    int request_code) {
    return call_string_two_int(
        &BridgeMethods::show_text_prompt,
        "showTextPrompt",
        "(Ljava/lang/String;II)I",
        title,
        password,
        request_code);
}

extern "C" int tml_pocket_bridge_poll_event(TmlPocketAndroidEvent* event) {
    if (event == nullptr) return 0;
    std::lock_guard lock(g_bridge_mutex);
    if (g_queued_events.empty()) return 0;

    auto queued = std::move(g_queued_events.front());
    g_queued_events.pop_front();
    g_last_event_text = std::move(queued.text);
    *event = queued.event;
    event->text = g_last_event_text.empty() ? nullptr : g_last_event_text.c_str();
    return 1;
}

extern "C" int tml_pocket_bridge_take_back() {
    return g_back_requested.exchange(false) ? 1 : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativePostEditorCommand(
    JNIEnv* env, jclass, jbyteArray command) {
    if (command == nullptr) return JNI_FALSE;
    const auto size = env->GetArrayLength(command);
    if (size <= 0 || size > kMaxEditorCommandBytes) return JNI_FALSE;
    std::string text(size, '\0');
    env->GetByteArrayRegion(command, 0, size, reinterpret_cast<jbyte*>(text.data()));
    if (env->ExceptionCheck()) return JNI_FALSE;
    std::lock_guard lock(g_bridge_mutex);
    if (g_activity == nullptr || g_editor_commands.size() >= kMaxEditorCommands) return JNI_FALSE;
    g_editor_commands.push_back(std::move(text));
    return JNI_TRUE;
}

extern "C" int tml_pocket_bridge_poll_editor_command(char* buffer, int capacity) {
    if (buffer == nullptr || capacity <= 0) return 0;
    std::lock_guard lock(g_bridge_mutex);
    if (g_editor_commands.empty()) return 0;
    const auto& command = g_editor_commands.front();
    if (command.size() >= static_cast<std::size_t>(capacity)) return 0;
    const auto size = static_cast<int>(command.size());
    std::memcpy(buffer, command.c_str(), size + 1);
    g_editor_commands.pop_front();
    return size;
}

extern "C" int tml_pocket_bridge_open_control_properties(const char* token) {
    if (token == nullptr || std::strlen(token) != 32) return 0;
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return 0;
    auto text = env->NewStringUTF(token);
    int delivered = 0;
    if (text != nullptr) {
        jvalue args[1]{};
        args[0].l = text;
        delivered = call_int(
            env,
            &BridgeMethods::open_control_properties,
            "openControlProperties",
            "(Ljava/lang/String;)I",
            args);
        env->DeleteLocalRef(text);
    }
    clear_exception(env);
    mobile_launcher_detach_current_thread();
    return delivered;
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeSetTouchMouseEnabled(JNIEnv*, jclass, jboolean enabled) {
    g_touch_mouse_enabled.store(enabled == JNI_TRUE);
}

extern "C" int tml_pocket_bridge_touch_mouse_enabled() {
    return g_touch_mouse_enabled.load() ? 1 : 0;
}

extern "C" int tml_pocket_bridge_take_keyboard_request() {
    return g_keyboard_requested.exchange(false) ? 1 : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeRequestControlEditor(JNIEnv*, jclass, jint editor, jboolean wait_for_scene) {
    if (editor < 1 || editor > title_editor) return JNI_FALSE;
    if (!wait_for_scene && !(editor == title_editor ? g_title_editor_available : g_world_editor_available).load()) return JNI_FALSE;
    g_editor_request.store(editor);
    return JNI_TRUE;
}

extern "C" int tml_pocket_bridge_poll_control_editor(int available) {
    g_world_editor_available.store(available != 0);
    if (!available) return 0;
    auto request = g_editor_request.load();
    return request >= 1 && request < title_editor && g_editor_request.compare_exchange_strong(request, 0) ? request : 0;
}

extern "C" int tml_pocket_bridge_take_title_editor(int available) {
    g_title_editor_available.store(available != 0);
    int request = title_editor;
    return available && g_editor_request.compare_exchange_strong(request, 0) ? 1 : 0;
}

// UTF-16 snapshots retain Android composing text, selections and deletions as edited by the IME.
namespace {
std::mutex name_mutex;
int name_session = 0;
bool name_dirty = false, name_done = false;
std::u16string name_value;
int name_start = 0, name_end = 0;
}

extern "C" int tml_pocket_name_open(const char* options, int id) {
    {
        std::lock_guard lock(name_mutex);
        name_session = id;
        name_value.clear();
        name_start = name_end = 0;
        name_dirty = name_done = false;
    }
    return call_string_int(&BridgeMethods::open_control_name, "openControlName", "(Ljava/lang/String;I)I", options, id);
}

extern "C" JNIEXPORT void JNICALL Java_app_com_tmlpocket_feature_game_InlineControlName_publish(
    JNIEnv* env, jobject, jint id, jstring text, jint start, jint end, jboolean done) {
    std::lock_guard lock(name_mutex);
    if (id != name_session || !text) return;
    auto len = std::min<jsize>(64, env->GetStringLength(text));
    jchar chars[64];
    env->GetStringRegion(text, 0, len, chars);
    name_value.assign(chars, chars + len);
    name_start = std::clamp(start, 0, len);
    name_end = std::clamp(end, 0, len);
    name_dirty = true;
    name_done = done;
}

extern "C" int tml_pocket_name_read(int id, char16_t* out, int* length, int* start, int* end) {
    std::lock_guard lock(name_mutex);
    if (id != name_session || !name_dirty || !out || !length || !start || !end) return 0;
    std::copy(name_value.begin(), name_value.end(), out);
    *length = static_cast<int>(name_value.size());
    *start = name_start;
    *end = name_end;
    name_dirty = false;
    return name_done ? 2 : 1;
}

extern "C" void tml_pocket_name_close(int id) {
    JNIEnv* env = mobile_launcher_get_env();
    if (!env) return;
    jvalue args[1]{}; args[0].i = id;
    call_int(env, &BridgeMethods::close_control_name, "closeControlName", "(I)I", args);
    mobile_launcher_detach_current_thread();
}
