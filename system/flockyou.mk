# Flock You - Device makefile include
#
# Include this file in your device.mk or vendor configuration to add
# Flock You as a privileged system app in your GrapheneOS/AOSP build.
#
# Usage in device.mk:
#   $(call inherit-product, vendor/flockyou/flockyou.mk)
#
# Or in BoardConfig.mk:
#   include vendor/flockyou/flockyou.mk
#
# Make sure to copy the built APK (FlockYou.apk) to vendor/flockyou/ first

FLOCKYOU_PATH := vendor/flockyou

# Add FlockYou to the build
PRODUCT_PACKAGES += \
    FlockYou

# Alternatively, for Soong-only builds, you may need:
# PRODUCT_SOONG_NAMESPACES += $(FLOCKYOU_PATH)

# SELinux policy (if custom policies are needed)
# BOARD_SEPOLICY_DIRS += $(FLOCKYOU_PATH)/sepolicy

# Runtime permission pre-grants (default-permissions-flockyou.xml), the privileged
# permission allowlist (privapp-permissions-flockyou.xml) and the Doze exemption
# (sysconfig-flockyou.xml) are installed automatically: they are `required` modules
# of FlockYou in Android.bp / Android.mk. Stock AOSP reads
# /system_ext/etc/default-permissions/ on first boot; no custom PermissionController
# or framework change is needed, and no PRODUCT_COPY_FILES entry is needed here.
