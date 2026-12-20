cmake_minimum_required(VERSION 3.22)
project(kdprobe C)
set(CMAKE_C_STANDARD 11)

if(ANDROID)
    if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
        message(FATAL_ERROR "The guest bridge requires arm64-v8a")
    endif()
    add_library(kd_wsi STATIC bridge.c wsi.c)
    target_link_libraries(kd_wsi PUBLIC android vulkan)
    target_include_directories(kd_wsi PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(kd_wsi PRIVATE -Wall -Wextra -Werror)

    set(BLD "${BOX64}/build-a64" CACHE PATH "Box64 build directory")
    set(SRC "${CMAKE_CURRENT_SOURCE_DIR}/../unity-runner/il2cpp/src")
    file(GLOB_RECURSE BXOBJ "${BLD}/CMakeFiles/mainobj.dir/*.o" "${BLD}/CMakeFiles/interpreter.dir/*.o")
    list(FILTER BXOBJ EXCLUDE REGEX "/main[.]c[.]o$")
    if(NOT BXOBJ OR NOT EXISTS "${BLD}/libdynarec.a")
        message(FATAL_ERROR "Build Box64 for Android arm64 first")
    endif()
    add_library(probe_core OBJECT
        probe.c
        input.c
        kd_shims.c
        kd_audio.c
        kd_crt.c
        kd_dxvk.c
        shim_core.c
        peload.c
        present.c
        dispatch.c
        display.c
        platform.c
        crt.c
        stdio_win.c
        math_win.c
        diagnostics.c
        ${SRC}/embed.c
        ${SRC}/shim_misc.c ${SRC}/shim_extra.c)
    target_include_directories(probe_core PRIVATE ${SRC} ${CMAKE_CURRENT_SOURCE_DIR} ../hades-runner)
    set_source_files_properties(${SRC}/embed.c PROPERTIES
        INCLUDE_DIRECTORIES "${BOX64}/src/include;${BOX64}/src;${BOX64}/src/wrapped/generated"
        COMPILE_DEFINITIONS "ANDROID;ARM64;CONFIG_64BIT;DYNAREC" COMPILE_OPTIONS "-O1")
    add_library(kdprobe SHARED activity.c ${BXOBJ})
    target_link_options(kdprobe PRIVATE -Wl,--wrap=shim_lookup -Wl,--wrap=bx_import_bridge -Wl,--gc-sections -Wl,-z,max-page-size=16384)
    target_link_libraries(kdprobe PRIVATE probe_core kd_wsi "${BLD}/libdynarec.a" mediandk aaudio m dl log)
    target_include_directories(kdprobe PRIVATE ${SRC} ${CMAKE_CURRENT_SOURCE_DIR})
    add_library(kdvkloader SHARED vkloader.c)
    target_link_libraries(kdvkloader PRIVATE log dl android)
    add_custom_command(OUTPUT stub-x64 COMMAND ${CMAKE_C_COMPILER} --target=x86_64-linux-gnu
        -O2 -nostdlib -static -fuse-ld=lld -Wl,-e,_start ${SRC}/stub.c -o stub-x64 DEPENDS ${SRC}/stub.c)
    add_custom_target(guest-stub ALL DEPENDS stub-x64)
endif()
