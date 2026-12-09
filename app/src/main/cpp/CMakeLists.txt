cmake_minimum_required(VERSION 3.18)
project(lightcam C)

# libusb (LGPL-2.1) as its own shared library
set(USB ${CMAKE_CURRENT_SOURCE_DIR}/libusb)
add_library(usb1 SHARED
        ${USB}/libusb/core.c
        ${USB}/libusb/descriptor.c
        ${USB}/libusb/hotplug.c
        ${USB}/libusb/io.c
        ${USB}/libusb/sync.c
        ${USB}/libusb/strerror.c
        ${USB}/libusb/os/linux_usbfs.c
        ${USB}/libusb/os/events_posix.c
        ${USB}/libusb/os/threads_posix.c
        ${USB}/libusb/os/linux_netlink.c)
target_include_directories(usb1
        PUBLIC ${USB}/libusb
        PRIVATE ${USB}/android ${USB}/libusb/os)
target_compile_options(usb1 PRIVATE -pthread -fvisibility=hidden -Wno-everything)
target_link_libraries(usb1 log)

# libuvc (BSD)
set(UVC ${CMAKE_CURRENT_SOURCE_DIR}/libuvc)
add_library(uvc STATIC
        ${UVC}/src/ctrl.c
        ${UVC}/src/ctrl-gen.c
        ${UVC}/src/device.c
        ${UVC}/src/diag.c
        ${UVC}/src/frame.c
        ${UVC}/src/init.c
        ${UVC}/src/misc.c
        ${UVC}/src/stream.c)
target_include_directories(uvc PUBLIC ${UVC}/include ${CMAKE_CURRENT_SOURCE_DIR}/uvcconfig)
target_compile_options(uvc PRIVATE -Wno-everything)
set_target_properties(uvc PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_link_libraries(uvc usb1)

# JNI bridge
add_library(lightcam SHARED lightcam.c)
target_link_libraries(lightcam uvc usb1 log)
