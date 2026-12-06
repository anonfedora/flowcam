cmake_minimum_required(VERSION 3.22)
project(flowcam-obs VERSION 0.1.0 LANGUAGES C CXX)

# -----------------------------------------------------------------------------
# FlowCam OBS plugin.
#  * C++17 OBS source + Qt pairing dialog
#  * Rust core (rust/crates/flowcam-ffi) linked as a static library via Corrosion
#  * FFmpeg (libavcodec/libavutil) for hardware decoding
#
# Standalone build:  cmake -B build -DCMAKE_PREFIX_PATH=<obs install or obs-deps> && cmake --build build
# For release packaging/signing per platform, drop src/ data/ and this file into
# obsproject/obs-plugintemplate (see docs/BUILDING.md).
# -----------------------------------------------------------------------------

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
list(APPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_SOURCE_DIR}/cmake")

find_package(libobs REQUIRED)
find_package(obs-frontend-api REQUIRED)
find_package(Qt6 REQUIRED COMPONENTS Widgets)
find_package(FFmpeg REQUIRED COMPONENTS avcodec avutil)

# ---- Rust core via Corrosion -------------------------------------------------
option(FLOWCAM_USE_SYSTEM_CORROSION "Use an installed Corrosion instead of fetching it" OFF)
if(FLOWCAM_USE_SYSTEM_CORROSION)
  find_package(Corrosion REQUIRED)
else()
  include(FetchContent)
  FetchContent_Declare(Corrosion
    GIT_REPOSITORY https://github.com/corrosion-rs/corrosion.git
    GIT_TAG v0.5.2)
  FetchContent_MakeAvailable(Corrosion)
endif()

corrosion_import_crate(
  MANIFEST_PATH ${CMAKE_CURRENT_SOURCE_DIR}/../rust/Cargo.toml
  CRATES flowcam-ffi
  CRATE_TYPES staticlib
  PROFILE release)

# ---- plugin ------------------------------------------------------------------
add_library(flowcam MODULE
  src/plugin-main.cpp
  src/flowcam-source.cpp
  src/decoder.cpp
  src/adb-manager.cpp
  src/pairing-dialog.cpp)

target_include_directories(flowcam PRIVATE src)
target_link_libraries(flowcam PRIVATE
  OBS::libobs
  OBS::obs-frontend-api
  Qt6::Widgets
  FFmpeg::avcodec
  FFmpeg::avutil
  flowcam_ffi)

if(WIN32)
  # System libs the Rust std/tokio/quinn/mdns code needs.
  target_link_libraries(flowcam PRIVATE ws2_32 userenv bcrypt ntdll iphlpapi crypt32 secur32)
  target_compile_definitions(flowcam PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
elseif(APPLE)
  target_link_libraries(flowcam PRIVATE "-framework CoreFoundation" "-framework Security" "-framework SystemConfiguration")
else()
  target_link_libraries(flowcam PRIVATE pthread dl m)
endif()

if(MSVC)
  target_compile_options(flowcam PRIVATE /W4 /O2)
else()
  target_compile_options(flowcam PRIVATE -Wall -Wextra -O2)
endif()

set_target_properties(flowcam PROPERTIES PREFIX "")

# ---- install -------------------------------------------------------------------
include(GNUInstallDirs)
if(WIN32)
  install(TARGETS flowcam LIBRARY DESTINATION obs-plugins/64bit)
  install(DIRECTORY data/ DESTINATION data/obs-plugins/flowcam)
elseif(APPLE)
  install(TARGETS flowcam LIBRARY DESTINATION flowcam.plugin/Contents/MacOS)
  install(DIRECTORY data/ DESTINATION flowcam.plugin/Contents/Resources)
else()
  install(TARGETS flowcam LIBRARY DESTINATION ${CMAKE_INSTALL_LIBDIR}/obs-plugins)
  install(DIRECTORY data/ DESTINATION ${CMAKE_INSTALL_DATAROOTDIR}/obs/obs-plugins/flowcam)
endif()
