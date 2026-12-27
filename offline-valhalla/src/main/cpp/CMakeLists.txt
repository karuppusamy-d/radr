cmake_minimum_required(VERSION 3.22.1)
project(ridehud_valhalla LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT RIDEHUD_VALHALLA_PREBUILT_DIR)
  message(FATAL_ERROR "RIDEHUD_VALHALLA_PREBUILT_DIR is not set; run offline-valhalla/native/build-android-deps.sh")
endif()
set(prebuilt "${RIDEHUD_VALHALLA_PREBUILT_DIR}/${ANDROID_ABI}")
if(NOT EXISTS "${prebuilt}/lib/libvalhalla.a")
  message(FATAL_ERROR "No Valhalla prebuilt for ${ANDROID_ABI} in ${RIDEHUD_VALHALLA_PREBUILT_DIR}")
endif()

add_library(valhalla_static STATIC IMPORTED)
set_target_properties(valhalla_static PROPERTIES IMPORTED_LOCATION "${prebuilt}/lib/libvalhalla.a")
add_library(protobuf_lite_static STATIC IMPORTED)
set_target_properties(protobuf_lite_static PROPERTIES IMPORTED_LOCATION "${prebuilt}/lib/libprotobuf-lite.a")

add_library(ridehud_valhalla SHARED ridehud_valhalla_jni.cpp)

target_include_directories(ridehud_valhalla SYSTEM PRIVATE
  "${prebuilt}/include"
  "${prebuilt}/include/valhalla"
  "${prebuilt}/include/valhalla/third_party"
  "${RIDEHUD_VALHALLA_PREBUILT_DIR}/boost")

# Same defines libvalhalla was compiled with, so header-only Boost and date code agree with the archive.
target_compile_definitions(ridehud_valhalla PRIVATE
  HAS_REMOTE_API=0 AUTO_DOWNLOAD=0
  BOOST_NO_CXX11_SCOPED_ENUMS BOOST_ALLOW_DEPRECATED_HEADERS BOOST_BIND_GLOBAL_PLACEHOLDERS)

target_compile_options(ridehud_valhalla PRIVATE
  -fvisibility=hidden -fvisibility-inlines-hidden -ffunction-sections -fdata-sections -Wall -Wextra)

# Every ABI, including 32-bit armeabi-v7a, is linked for 16 KB pages so one check covers the whole APK.
target_link_options(ridehud_valhalla PRIVATE
  -Wl,-z,max-page-size=16384
  -Wl,--gc-sections
  -Wl,--exclude-libs,ALL
  -Wl,--no-undefined)

target_link_libraries(ridehud_valhalla PRIVATE valhalla_static protobuf_lite_static z log)
