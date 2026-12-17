# Native part of the aircraft receiver (docs/ADSB_RECEIVER.md, phase 2): libusb and librtlsdr
# built from the pinned sources in third_party/ (see third_party/README.md), linked statically
# into one JNI library, libflockyou_rtlsdr.so. No prebuilt binaries.
#
# app/build.gradle.kts builds this for every flavor and leaves the library out of the APK when
# the ADS-B feature is off (-POEM_FEATURE_ADSB_ENABLED=false).
cmake_minimum_required(VERSION 3.22.1)
project(flockyou_rtlsdr C)

set(THIRD_PARTY ${CMAKE_CURRENT_SOURCE_DIR}/third_party)
set(LIBUSB_DIR ${THIRD_PARTY}/libusb)
set(RTLSDR_DIR ${THIRD_PARTY}/rtl-sdr)

# ---- libusb 1.0.29: Linux usbfs backend, the file list of upstream android/jni/libusb.mk ----
add_library(usb1 STATIC
    ${LIBUSB_DIR}/libusb/core.c
    ${LIBUSB_DIR}/libusb/descriptor.c
    ${LIBUSB_DIR}/libusb/hotplug.c
    ${LIBUSB_DIR}/libusb/io.c
    ${LIBUSB_DIR}/libusb/sync.c
    ${LIBUSB_DIR}/libusb/strerror.c
    ${LIBUSB_DIR}/libusb/os/linux_usbfs.c
    ${LIBUSB_DIR}/libusb/os/events_posix.c
    ${LIBUSB_DIR}/libusb/os/threads_posix.c
    ${LIBUSB_DIR}/libusb/os/linux_netlink.c
)
# android/config.h is upstream's configuration for Android builds
target_include_directories(usb1
    PRIVATE ${LIBUSB_DIR}/android ${LIBUSB_DIR}/libusb/os
    PUBLIC ${LIBUSB_DIR}/libusb
)
target_compile_options(usb1 PRIVATE -fvisibility=hidden -pthread -Wno-unused-parameter)
target_link_libraries(usb1 PUBLIC log)

# ---- librtlsdr 2.0.3: tuner drivers; librtlsdr.c itself is compiled inside rtlsdr_fd_open.c ----
add_library(rtlsdr_tuners STATIC
    ${RTLSDR_DIR}/src/tuner_e4k.c
    ${RTLSDR_DIR}/src/tuner_fc0012.c
    ${RTLSDR_DIR}/src/tuner_fc0013.c
    ${RTLSDR_DIR}/src/tuner_fc2580.c
    ${RTLSDR_DIR}/src/tuner_r82xx.c
)
target_include_directories(rtlsdr_tuners PUBLIC ${RTLSDR_DIR}/include)
target_compile_definitions(rtlsdr_tuners PUBLIC rtlsdr_STATIC)
target_compile_options(rtlsdr_tuners PRIVATE -fvisibility=hidden)

# ---- JNI library ----
add_library(flockyou_rtlsdr SHARED
    rtlsdr_fd_open.c
    rtlsdr_jni.c
)
target_include_directories(flockyou_rtlsdr PRIVATE ${RTLSDR_DIR}/src ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(flockyou_rtlsdr PRIVATE -fvisibility=hidden)
target_link_libraries(flockyou_rtlsdr PRIVATE rtlsdr_tuners usb1 log)
# Only the JNI entry points are exported
target_link_options(flockyou_rtlsdr PRIVATE -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
