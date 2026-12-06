# Minimal FindFFmpeg: creates FFmpeg::<component> imported targets.
# Looks in CMAKE_PREFIX_PATH (obs-deps on Windows/macOS) and falls back to pkg-config (Linux).

find_package(PkgConfig QUIET)

foreach(comp IN LISTS FFmpeg_FIND_COMPONENTS)
  if(PKG_CONFIG_FOUND)
    pkg_check_modules(PC_${comp} QUIET lib${comp})
  endif()
  find_path(FFmpeg_${comp}_INCLUDE_DIR NAMES lib${comp}/${comp}.h
    HINTS ${PC_${comp}_INCLUDE_DIRS} PATH_SUFFIXES include)
  find_library(FFmpeg_${comp}_LIBRARY NAMES ${comp} lib${comp}
    HINTS ${PC_${comp}_LIBRARY_DIRS} PATH_SUFFIXES lib)
  if(FFmpeg_${comp}_INCLUDE_DIR AND FFmpeg_${comp}_LIBRARY)
    set(FFmpeg_${comp}_FOUND TRUE)
    if(NOT TARGET FFmpeg::${comp})
      add_library(FFmpeg::${comp} UNKNOWN IMPORTED)
      set_target_properties(FFmpeg::${comp} PROPERTIES
        IMPORTED_LOCATION "${FFmpeg_${comp}_LIBRARY}"
        INTERFACE_INCLUDE_DIRECTORIES "${FFmpeg_${comp}_INCLUDE_DIR}")
    endif()
  endif()
endforeach()

include(FindPackageHandleStandardArgs)
find_package_handle_standard_args(FFmpeg HANDLE_COMPONENTS
  REQUIRED_VARS FFmpeg_avcodec_LIBRARY FFmpeg_avcodec_INCLUDE_DIR)
