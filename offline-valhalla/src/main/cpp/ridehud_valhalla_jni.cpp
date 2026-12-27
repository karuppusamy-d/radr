// Thin JNI bridge over valhalla::tyr::actor_t; JSON crosses as UTF-8 byte arrays because NewStringUTF expects modified UTF-8 and rejects names outside the Basic Multilingual Plane.

#include <jni.h>

#include <valhalla/baldr/rapidjson_utils.h>
#include <valhalla/config.h>
#include <valhalla/exceptions.h>
#include <valhalla/tyr/actor.h>

#include <boost/property_tree/ptree.hpp>

#include <atomic>
#include <exception>
#include <functional>
#include <limits>
#include <memory>
#include <new>
#include <sstream>
#include <stdexcept>
#include <string>
#include <string_view>

namespace {

// Must match ValhallaNativeException.CODE_* in Kotlin.
constexpr jint kCodeNativeFailure = -1;
constexpr jint kCodeInterrupted = -2;
constexpr jint kCodeInvalidHandle = -3;

constexpr const char* kExceptionClass = "net/techbuz/ridehud/offline/valhalla/ValhallaNativeException";

struct interrupted_error final : std::exception {
  const char* what() const noexcept override {
    return "Valhalla request interrupted";
  }
};

struct Engine {
  explicit Engine(const boost::property_tree::ptree& config)
      : reader(config.get_child("mjolnir")), interrupt([this] {
          if (interrupted.load(std::memory_order_relaxed)) {
            throw interrupted_error();
          }
        }), actor(config, reader, /*auto_cleanup=*/true) {
    // GraphReader silently falls back to directory mode when the tar has no usable tiles.
    if (reader.tile_extract().empty() && reader.GetTileSet().empty()) {
      throw std::runtime_error("No routing tiles found in the configured source");
    }
  }

  valhalla::baldr::GraphReader reader;
  std::atomic<bool> interrupted{false};
  // Workers keep a pointer to this between calls, so it lives as long as the actor.
  const std::function<void()> interrupt;
  valhalla::tyr::actor_t actor;
};

std::string to_string(JNIEnv* env, jbyteArray bytes) {
  if (bytes == nullptr) {
    return {};
  }
  const jsize length = env->GetArrayLength(bytes);
  std::string value(static_cast<size_t>(length), '\0');
  env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(value.data()));
  return value;
}

jbyteArray to_bytes(JNIEnv* env, std::string_view value) {
  if (value.size() > std::numeric_limits<jsize>::max()) {
    if (jclass type = env->FindClass("java/lang/OutOfMemoryError")) {
      env->ThrowNew(type, "Valhalla response exceeds the JNI array length limit");
    }
    return nullptr;
  }
  const auto length = static_cast<jsize>(value.size());
  jbyteArray bytes = env->NewByteArray(length);
  if (bytes != nullptr) {
    env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte*>(value.data()));
    if (env->ExceptionCheck()) {
      return nullptr;
    }
  }
  return bytes;
}

// Avoid allocating another std::string while handling std::bad_alloc.
void throw_engine_error(JNIEnv* env, jint code, jint http_status, std::string_view message) {
  if (env->ExceptionCheck()) {
    return;
  }
  jclass type = env->FindClass(kExceptionClass);
  if (type == nullptr) {
    return;
  }
  jmethodID constructor = env->GetMethodID(type, "<init>", "(II[B)V");
  if (constructor == nullptr) {
    return;
  }
  jbyteArray utf8 = to_bytes(env, message);
  if (utf8 != nullptr) {
    auto error = static_cast<jthrowable>(env->NewObject(type, constructor, code, http_status, utf8));
    if (error != nullptr) {
      env->Throw(error);
    }
  }
}

// Converts any C++ exception escaping Valhalla into a Kotlin ValhallaNativeException.
template <typename T, typename Body> T guarded(JNIEnv* env, T fallback, Body&& body) {
  try {
    return body();
  } catch (const valhalla::valhalla_exception_t& e) {
    throw_engine_error(env, static_cast<jint>(e.code), static_cast<jint>(e.http_code), e.message);
  } catch (const interrupted_error& e) {
    throw_engine_error(env, kCodeInterrupted, 499, e.what());
  } catch (const std::bad_alloc&) {
    throw_engine_error(env, kCodeNativeFailure, 500, "Valhalla ran out of memory");
  } catch (const std::exception& e) {
    throw_engine_error(env, kCodeNativeFailure, 500, e.what());
  } catch (...) {
    throw_engine_error(env, kCodeNativeFailure, 500, "Unknown native Valhalla failure");
  }
  return fallback;
}

Engine* from_handle(JNIEnv* env, jlong handle) {
  auto* engine = reinterpret_cast<Engine*>(handle);
  if (engine == nullptr) {
    throw_engine_error(env, kCodeInvalidHandle, 500, "Valhalla engine is closed");
  }
  return engine;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_net_techbuz_ridehud_offline_valhalla_ValhallaJni_nativeCreate(JNIEnv* env,
                                                                                jclass,
                                                                                jbyteArray config_json) {
  return guarded<jlong>(env, 0, [&]() -> jlong {
    boost::property_tree::ptree config;
    std::istringstream stream(to_string(env, config_json));
    rapidjson::read_json(stream, config);
    auto engine = std::make_unique<Engine>(config);
    return reinterpret_cast<jlong>(engine.release());
  });
}

JNIEXPORT jbyteArray JNICALL Java_net_techbuz_ridehud_offline_valhalla_ValhallaJni_nativeRoute(JNIEnv* env,
                                                                                    jclass,
                                                                                    jlong handle,
                                                                                    jbyteArray request) {
  Engine* engine = from_handle(env, handle);
  if (engine == nullptr) {
    return nullptr;
  }
  return guarded<jbyteArray>(env, nullptr, [&]() -> jbyteArray {
    engine->interrupted.store(false, std::memory_order_relaxed);
    return to_bytes(env, engine->actor.route(to_string(env, request), &engine->interrupt));
  });
}

JNIEXPORT jbyteArray JNICALL Java_net_techbuz_ridehud_offline_valhalla_ValhallaJni_nativeStatus(JNIEnv* env,
                                                                                     jclass,
                                                                                     jlong handle,
                                                                                     jbyteArray request) {
  Engine* engine = from_handle(env, handle);
  if (engine == nullptr) {
    return nullptr;
  }
  return guarded<jbyteArray>(env, nullptr, [&]() -> jbyteArray {
    engine->interrupted.store(false, std::memory_order_relaxed);
    return to_bytes(env, engine->actor.status(to_string(env, request), &engine->interrupt));
  });
}

JNIEXPORT void JNICALL Java_net_techbuz_ridehud_offline_valhalla_ValhallaJni_nativeInterrupt(JNIEnv*,
                                                                                  jclass,
                                                                                  jlong handle) {
  auto* engine = reinterpret_cast<Engine*>(handle);
  if (engine != nullptr) {
    engine->interrupted.store(true, std::memory_order_relaxed);
  }
}

JNIEXPORT void JNICALL Java_net_techbuz_ridehud_offline_valhalla_ValhallaJni_nativeDestroy(JNIEnv*,
                                                                                jclass,
                                                                                jlong handle) {
  delete reinterpret_cast<Engine*>(handle);
}

JNIEXPORT jstring JNICALL Java_net_techbuz_ridehud_offline_valhalla_ValhallaJni_nativeVersion(JNIEnv* env,
                                                                                   jclass) {
  return env->NewStringUTF(VALHALLA_PRINT_VERSION);
}

} // extern "C"
