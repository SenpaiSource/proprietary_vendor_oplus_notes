LOCAL_PATH := vendor/oplus/notes/avalon

# Permissions & hiddenapi whitelist
PRODUCT_COPY_FILES += \
    vendor/oplus/notes/common/configs/permissions/privapp-permissions-oplus-notes.xml:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/permissions/privapp-permissions-oplus-notes.xml \
    vendor/oplus/notes/common/configs/sysconfig/hiddenapi-package-oplus-notes-whitelist.xml:$(TARGET_COPY_OUT_SYSTEM)/etc/sysconfig/hiddenapi-package-oplus-notes-whitelist.xml

# Region & AI properties (compatible with vendor/oplus/camera)
PRODUCT_PRODUCT_PROPERTIES += \
    ro.oplus.pipeline.region=US

# Inherit avalon prebuilt APKs
$(call inherit-product, vendor/oplus/notes/avalon/blobs/blobs-vendor.mk)
