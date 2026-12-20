cmake_minimum_required(VERSION 3.22)
project(hades_wsi C)
set(CMAKE_C_STANDARD 11)
if(ANDROID)
    if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
        message(FATAL_ERROR "The guest bridge requires arm64-v8a")
    endif()
    add_library(hades_wsi STATIC bridge.c wsi.c)
    target_compile_definitions(hades_wsi PUBLIC HADES_VK_DYNAMIC VK_NO_PROTOTYPES)
    target_link_libraries(hades_wsi PUBLIC android dl)
    target_compile_options(hades_wsi PRIVATE -Wall -Wextra -Werror)
else()
    enable_testing()
    find_path(VULKAN_HEADERS vulkan/vulkan_android.h REQUIRED)
    add_executable(wsi_test test.c wsi.c)
    target_include_directories(wsi_test PRIVATE "${VULKAN_HEADERS}")
    add_test(NAME hades_wsi COMMAND wsi_test)
endif()

# Developer-only executable. Point BOX64 at a built v0.4.4 tree and ADRENOTOOLS at a libadrenotools checkout.
if(ANDROID AND BOX64)
    if(NOT ADRENOTOOLS)
        message(FATAL_ERROR "Set ADRENOTOOLS to a libadrenotools checkout")
    endif()
    enable_language(CXX)
    set(BLD "${BOX64}/build-a64" CACHE PATH "Box64 build directory")
    set(SRC "${CMAKE_CURRENT_SOURCE_DIR}/../unity-runner/il2cpp/src")
    file(GLOB_RECURSE BXOBJ "${BLD}/CMakeFiles/mainobj.dir/*.o" "${BLD}/CMakeFiles/interpreter.dir/*.o")
    list(FILTER BXOBJ EXCLUDE REGEX "/main[.]c[.]o$")
    if(NOT BXOBJ OR NOT EXISTS "${BLD}/libdynarec.a")
        message(FATAL_ERROR "Build Box64 for Android arm64 first")
    endif()
    add_library(adrenotools STATIC
        ${ADRENOTOOLS}/src/driver.cpp
        ${ADRENOTOOLS}/lib/linkernsbypass/android_linker_ns.cpp
        ${ADRENOTOOLS}/lib/linkernsbypass/elf_soname_patcher.cpp)
    target_compile_features(adrenotools PRIVATE cxx_std_20)
    target_include_directories(adrenotools PUBLIC
        ${ADRENOTOOLS}/include ${ADRENOTOOLS} ${ADRENOTOOLS}/lib/linkernsbypass)
    target_compile_options(adrenotools PRIVATE -O2 -fPIC -fvisibility=hidden)
    add_library(probe_core OBJECT probe.c video.c input.c ../macos-runner/src/sdl.c stdio_win.c dispatch.c present.c display.c
        launch.c crt.c math_win.c platform.c audio.c vkload.c widescreen.c
        ${SRC}/embed.c ${SRC}/peload.c ${SRC}/shim_core.c
        ${SRC}/shim_misc.c ${SRC}/shim_extra.c diagnostics.c)
    target_compile_definitions(probe_core PRIVATE HADES_VK_DYNAMIC VK_NO_PROTOTYPES)
    target_include_directories(probe_core PRIVATE ${SRC} ${ADRENOTOOLS}/include)
    set_source_files_properties(${SRC}/embed.c PROPERTIES
        INCLUDE_DIRECTORIES "${BOX64}/src/include;${BOX64}/src;${BOX64}/src/wrapped/generated"
        COMPILE_DEFINITIONS "ANDROID;ARM64;CONFIG_64BIT;DYNAREC" COMPILE_OPTIONS "-O1")
    add_executable(hades-probe cli.c ${BXOBJ})
    add_library(hadesprobe SHARED activity.c ${BXOBJ})
    foreach(target hades-probe hadesprobe)
        target_compile_definitions(${target} PRIVATE HADES_VK_DYNAMIC VK_NO_PROTOTYPES)
        target_link_options(${target} PRIVATE -Wl,--wrap=shim_lookup -Wl,--wrap=bx_import_bridge -Wl,--gc-sections)
        set_target_properties(${target} PROPERTIES LINKER_LANGUAGE CXX)
        target_link_options(${target} PRIVATE -static-libstdc++)
        target_link_libraries(${target} PRIVATE probe_core hades_wsi adrenotools "${BLD}/libdynarec.a" mediandk m dl log)
    endforeach()
    add_custom_command(OUTPUT stub-x64 COMMAND ${CMAKE_C_COMPILER} --target=x86_64-linux-gnu
        -O2 -nostdlib -static -fuse-ld=lld -Wl,-e,_start ${SRC}/stub.c -o stub-x64 DEPENDS ${SRC}/stub.c)
    add_custom_target(guest-stub ALL DEPENDS stub-x64)
endif()
