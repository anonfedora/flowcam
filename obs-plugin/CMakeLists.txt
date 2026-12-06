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

# libobs's exported CMake target still lists "-framework AGL" (Apple's old, fully
# removed-from-the-SDK-and-runtime OpenGL framework) as a link requirement, even though nothing
# in this plugin calls into it — a stale legacy reference. A trivial empty dylib satisfies the
# linker. Giving it an explicit @loader_path-relative install name (rather than letting the
# linker default to the stub's own on-disk build path) means the load command baked into
# flowcam.so always resolves relative to wherever the plugin bundle itself ends up — not to
# wherever it happened to be built — so it works on an end user's machine, not just in CI.
#
# Must run BEFORE find_package(libobs REQUIRED) below: libobs's exported config resolves
# "-framework AGL" to a concrete path via its own find_library() call made AT THE MOMENT
# find_package(libobs) executes, using CMAKE_FRAMEWORK_PATH's value right then — not a later,
# lazy lookup at link time. Registering the stub afterward (as two earlier attempts at this did)
# means libobs's own find_library(AGL) already failed by the time ours runs, and no later
# CMAKE_FRAMEWORK_PATH update fixes the unresolved "-framework AGL" token it falls back to.
if(APPLE)
  # Flat AGL.framework/AGL, no Versions/ nesting or symlinks — matches the structure already
  # proven (in an earlier, CI-YAML-only version of this workaround) to satisfy ld's -framework
  # search; a later attempt to build a "proper" versioned bundle here via file(CREATE_LINK ...)
  # broke the build ("ld: framework 'AGL' not found") because those two symlink creations were
  # never checked for success, and if either silently failed the top-level AGL.framework/AGL
  # path ld actually looks for never existed.
  set(_agl_stub_dir "${CMAKE_BINARY_DIR}/agl-stub")
  set(_agl_stub_lib "${_agl_stub_dir}/AGL.framework/AGL")
  if(NOT EXISTS "${_agl_stub_lib}")
    file(MAKE_DIRECTORY "${_agl_stub_dir}/AGL.framework")
    execute_process(COMMAND cc -dynamiclib
      -install_name "@loader_path/../Frameworks/AGL.framework/AGL"
      -o "${_agl_stub_lib}" -x c /dev/null
      RESULT_VARIABLE _agl_cc_result
      OUTPUT_VARIABLE _agl_cc_out ERROR_VARIABLE _agl_cc_err)
    if(NOT _agl_cc_result EQUAL 0)
      message(FATAL_ERROR "AGL stub: cc failed (${_agl_cc_result}): ${_agl_cc_out} ${_agl_cc_err}")
    endif()
  endif()
  # A plain list(APPEND CMAKE_FRAMEWORK_PATH ...) only shadows it as a normal variable, which is
  # not reliably what the linker's -framework resolution consults — forcing it into the cache
  # matches the one mechanism already confirmed (via -D on the command line) to actually work.
  set(CMAKE_FRAMEWORK_PATH "${CMAKE_FRAMEWORK_PATH};${_agl_stub_dir}" CACHE STRING "" FORCE)
  message(STATUS "AGL stub framework path: ${_agl_stub_dir} (CMAKE_FRAMEWORK_PATH=${CMAKE_FRAMEWORK_PATH})")
endif()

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
  install(DIRECTORY "${_agl_stub_dir}/AGL.framework" DESTINATION flowcam.plugin/Contents/Frameworks USE_SOURCE_PERMISSIONS)
else()
  install(TARGETS flowcam LIBRARY DESTINATION ${CMAKE_INSTALL_LIBDIR}/obs-plugins)
  install(DIRECTORY data/ DESTINATION ${CMAKE_INSTALL_DATAROOTDIR}/obs/obs-plugins/flowcam)
endif()
