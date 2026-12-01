LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := openhc_usbalt
LOCAL_SRC_FILES := usbalt.c
LOCAL_CFLAGS := -Os -fvisibility=hidden -Wall -Wextra -Werror
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)
