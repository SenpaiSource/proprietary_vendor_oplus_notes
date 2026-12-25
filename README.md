# Oplus Notes Port (`vendor/oplus/notes`)

Stock OnePlus/Oplus Notes (`OppoNote2`) + `AIWriter` port for **avalon** (OnePlus Nord 4) and **audi** (OnePlus 12R / Ace 3) in a single branch (`lunaris-clo-17`).

## What's included
- `OppoNote2` (`com.oneplus.note`) patched for custom ROMs:
  - Strips `oplus.permission.OPLUS_COMPONENT_SAFE` / `oppo.permission.OPPO_COMPONENT_SAFE` component gates.
  - Strips Mind Space (`com.oplus.aimemory` / `NoteListViewModel.isSupportAiAsk()`).
- `AIWriter` (`com.oplus.aiwriter`) patched & installed as `system_ext/priv-app` for AI Writer, Polish, Format, Continue writing, Elaborate, Shorten, and Clean up (works alongside `AIUnit`, `OcrScanner`, and `oplus-fwk` from `vendor/oplus/camera`).
- Privileged permissions & hiddenapi whitelist for `com.oneplus.note` and `com.oplus.aiwriter`.

## Integration
In your device makefile (`device/oneplus/<device>/device.mk`):
```makefile
$(call inherit-product-if-exists, vendor/oplus/notes/<device>/oplusnotes.mk)
```
