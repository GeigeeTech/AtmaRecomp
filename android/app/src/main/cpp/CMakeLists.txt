cmake_minimum_required(VERSION 3.22)
project(AtmaRecomp C CXX)         # C++: SDL2's HIDAPI controller code

get_filename_component(FF6_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)

# Keep host paths out of native diagnostics and debug information in packaged libraries.
add_compile_options("-ffile-prefix-map=${FF6_ROOT}=.")
if(CMAKE_ANDROID_NDK)
  add_compile_options("-ffile-prefix-map=${CMAKE_ANDROID_NDK}=android-ndk")
endif()

# ---- libff6recomp.so: the launcher's JNI (build info, on-device probes). Main process. ----------
add_library(ff6recomp SHARED ff6_jni.c)
target_compile_options(ff6recomp PRIVATE -Wall -O2)
target_link_libraries(ff6recomp log)

option(FF6_DESKTOP_LIFT "Package a local desktop lift for development" OFF)
# ---- M2: SDL2 (zlib) for the window, GLES context and input; gl4es (MIT) for OpenGL 1.x -------
# Both come from the pinned checkouts in external/ (tools/setup.ps1).
set(SDL_SHARED ON  CACHE BOOL "" FORCE)
set(SDL_STATIC OFF CACHE BOOL "" FORCE)
set(SDL_TEST   OFF CACHE BOOL "" FORCE)
add_subdirectory("${FF6_ROOT}/external/SDL2" sdl2)

# gl4es as a static library with hidden symbols and no loader: its gl* stay private to
# libff6game.so, and it finds GLES through the lookup src/gfx/ff6_gl4es.c gives it.
foreach(opt NOX11 NOEGL STATICLIB NO_LOADER NO_INIT_CONSTRUCTOR USE_ANDROID_LOG)
  set(${opt} ON CACHE BOOL "" FORCE)
endforeach()
set(GBM OFF CACHE BOOL "" FORCE)
add_subdirectory("${FF6_ROOT}/external/gl4es" gl4es)
# gl4es writes its library into its own source tree by default: keep the build out of it
set_target_properties(GL PROPERTIES ARCHIVE_OUTPUT_DIRECTORY "${CMAKE_CURRENT_BINARY_DIR}/gl4es/lib"
                                    POSITION_INDEPENDENT_CODE ON)
set(GL4ES_DEFS ANDROID NOX11 NOEGL NO_GBM DEFAULT_ES=2 STATICLIB NO_LOADER NO_INIT_CONSTRUCTOR
               USE_ANDROID_LOG)

set(RT   "${FF6_ROOT}/external/pcrecomp/runtime")
set(GEN  "${FF6_ROOT}/gen")
set(HOST "${FF6_ROOT}/src/host")
set(FF6_GUEST_DEFS RECOMP_FLAT_MEMORY RECOMP_STRICT_ICALL)
# The engine runs either lift: guest memory at its own addresses, or shifted (src/host/guest_shift.h)
set(FF6_ENGINE_DEFS RECOMP_STRICT_ICALL)

# The build kit includes this archive and gl4es. The phone links them with its lift of FF6.exe.
add_library(ff6engine STATIC
    ff6_game_jni.c
    "${RT}/win32hle/host_lite.c"
    "${RT}/win32hle/host.c"
    "${RT}/win32hle/pe_loader.c"
    "${RT}/win32hle/guest_alloc.c"
    "${RT}/win32hle/kernel32.c"
    "${RT}/win32hle/kernel32_ext.c"
    "${RT}/win32hle/kernel32_crt.c"
    "${RT}/win32hle/gdi32.c"
    "${RT}/win32hle/user32.c"
    "${HOST}/ff6_boot.c"
    "${HOST}/ff6_runtime_hooks.c"
    "${HOST}/ff6_overrides.c"
    "${HOST}/ff6_data_imports.c"
    "${HOST}/ff6_paths.c"
    "${HOST}/ff6_modules.c"
    "${HOST}/ff6_mods.c"
    "${HOST}/ff6_debug.c"
    "${HOST}/ff6_companion.c"
    "${HOST}/ff6_cheats.c"
    "${HOST}/ff6_battle_menu.c"
    "${HOST}/ff6_language.c"
    "${FF6_ROOT}/src/hle/ff6_hle.c"
    "${FF6_ROOT}/src/hle/ff6_kernel32.c"
    "${FF6_ROOT}/src/hle/ff6_msvcr120.c"
    "${FF6_ROOT}/src/hle/ff6_msvcr120_ext.c"
    "${FF6_ROOT}/src/hle/ff6_msvcp120.c"
    "${FF6_ROOT}/src/hle/ff6_sdl2.c"
    "${FF6_ROOT}/src/hle/ff6_opengl32.c"
    "${FF6_ROOT}/src/hle/ff6_ole32.c"
    "${FF6_ROOT}/src/hle/ff6_xaudio2.c"
    "${FF6_ROOT}/src/hle/ff6_steam.c"
    "${FF6_ROOT}/src/gfx/ff6_gl4es.c")
set_target_properties(ff6engine PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_include_directories(ff6engine PRIVATE "${RT}/recomp32" "${RT}/win32hle" "${HOST}"
                             "${FF6_ROOT}/src/hle" "${FF6_ROOT}/src/gfx" "${FF6_ROOT}/external/gl4es/include")
target_compile_definitions(ff6engine PRIVATE ${FF6_ENGINE_DEFS})
target_compile_options(ff6engine PRIVATE -O1 -g0 -Wall -Wno-unused-function -Wno-unused-but-set-variable)
set_source_files_properties("${FF6_ROOT}/src/gfx/ff6_gl4es.c" PROPERTIES
  COMPILE_DEFINITIONS "${GL4ES_DEFS}"
  INCLUDE_DIRECTORIES "${FF6_ROOT}/external/gl4es/src;${FF6_ROOT}/external/gl4es/src/util;${FF6_ROOT}/external/gl4es/src/glx")
target_link_libraries(ff6engine PRIVATE SDL2::SDL2 GL)

if(FF6_DESKTOP_LIFT)
  target_compile_definitions(ff6engine PRIVATE FF6_DESKTOP_LIFT)
  foreach(prefix "" msvcp120_ ftgl_)
    if(NOT EXISTS "${GEN}/${prefix}recomp_dispatch.c")
      message(FATAL_ERROR "Missing ${prefix}recomp_dispatch.c in gen/ for FF6_DESKTOP_LIFT")
    endif()
  endforeach()
  file(GLOB FF6_GEN_SOURCES CONFIGURE_DEPENDS "${GEN}/recomp_*.c" "${GEN}/msvcp120_recomp_*.c"
       "${GEN}/ftgl_recomp_*.c")
  add_library(ff6game SHARED ${FF6_GEN_SOURCES})
  target_include_directories(ff6game PRIVATE "${RT}/recomp32" "${GEN}")
  target_compile_definitions(ff6game PRIVATE ${FF6_GUEST_DEFS})
  target_compile_options(ff6game PRIVATE -O1 -g0 -w -fno-strict-aliasing -ffp-contract=off
                         -include "${HOST}/portable_guest.h")
  target_link_libraries(ff6game PRIVATE -Wl,--whole-archive ff6engine -Wl,--no-whole-archive
                        SDL2::SDL2 GL log m dl android aaudio)
  target_link_options(ff6game PRIVATE "-Wl,--exclude-libs,libGL.a")
endif()
