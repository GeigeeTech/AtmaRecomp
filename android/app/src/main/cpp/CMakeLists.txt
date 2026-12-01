cmake_minimum_required(VERSION 3.22)
project(ff6recomp C CXX)          # C++: SDL2's HIDAPI controller code

get_filename_component(FF6_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)

# ---- libff6recomp.so: the launcher's JNI (build info, on-device probes). Main process. ----------
add_library(ff6recomp SHARED ff6_jni.c)
target_compile_options(ff6recomp PRIVATE -Wall -O2)
target_link_libraries(ff6recomp log)

# ---- libff6game.so: the lifted FF6.exe + pcrecomp's win32hle runtime + the FF6 host. ------------
# Loaded only in the ":game" process (GameActivity). Development builds link the lift made on
# this PC from the developer's own FF6.exe; that APK must never be distributed. Releases will
# lift and compile on the device instead (docs/ROADMAP.md, M5).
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

if(EXISTS "${GEN}/recomp_dispatch.c")
  # Generated code: -O1 keeps compile time sane; no FP contraction so results round like the
  # original; no debug info (7M lines of it would only slow the build).
  # FF6.exe's lift, and its second modules' (msvcp120.dll: run_lift.py --prefix msvcp120_)
  # ftgl.dll's (--prefix ftgl_, from a copy rebased to 0x10100000: tools/ff6_rebase.py)
  file(GLOB FF6_GEN_SOURCES CONFIGURE_DEPENDS "${GEN}/recomp_*.c" "${GEN}/msvcp120_recomp_*.c"
       "${GEN}/ftgl_recomp_*.c")
  add_library(ff6_guest OBJECT ${FF6_GEN_SOURCES})
  target_include_directories(ff6_guest PRIVATE "${RT}/recomp32" "${GEN}")
  target_compile_definitions(ff6_guest PRIVATE ${FF6_GUEST_DEFS})
  target_compile_options(ff6_guest PRIVATE -O1 -g0 -w -fno-strict-aliasing -ffp-contract=off
                         -include "${HOST}/portable_guest.h")

  add_library(ff6game SHARED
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
    "${FF6_ROOT}/src/gfx/ff6_gl4es.c"
    $<TARGET_OBJECTS:ff6_guest>)
  target_include_directories(ff6game PRIVATE "${RT}/recomp32" "${RT}/win32hle" "${GEN}" "${HOST}"
                             "${FF6_ROOT}/src/hle" "${FF6_ROOT}/src/gfx" "${FF6_ROOT}/external/gl4es/include")
  target_compile_definitions(ff6game PRIVATE ${FF6_GUEST_DEFS})
  target_compile_options(ff6game PRIVATE -O1 -g -Wall -Wno-unused-function -Wno-unused-but-set-variable)
  # the glue reads gl4es's own state: same definitions and headers as gl4es
  set_source_files_properties("${FF6_ROOT}/src/gfx/ff6_gl4es.c" PROPERTIES
    COMPILE_DEFINITIONS "${GL4ES_DEFS}"
    INCLUDE_DIRECTORIES "${FF6_ROOT}/external/gl4es/src;${FF6_ROOT}/external/gl4es/src/util;${FF6_ROOT}/external/gl4es/src/glx")
  target_link_libraries(ff6game SDL2::SDL2 GL log m dl android aaudio)
  # gl4es's symbols stay inside this library
  target_link_options(ff6game PRIVATE "-Wl,--exclude-libs,ALL")
else()
  message(WARNING "gen/ has no lift: building the launcher only (run tools/run_lift.py lift)")
endif()
