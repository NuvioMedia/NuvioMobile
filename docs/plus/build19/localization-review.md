# Build 19 localization review (#150)

- Original nine placeholder fixes and Bengali registration are preserved.
- Hebrew is now exposed in Android system locales, consistent with AppLanguage and existing resources.
- Tamil: 32 original XML resource files consolidated into one; all 2,708 resource names preserved, with no duplicate names in the source scan. The 2,499 entries in the numbered main files matched the English main file's string-format arguments in the pre-commit scan. Complete XML parsing, cross-locale checks and Android build are still required.
- Indonesian: canonical id and legacy in have identical keys; one obsolete sentence differed and now follows the current English text. Keep the legacy alias until Android 9 and current Android / Compose resource selection prove removal safe. Both folders must remain equal in the meantime.
- Added an all-locales CI regression test, separate from the existing full Arabic coverage requirement. Missing translations in other languages may use the normal English fallback; this does not assert complete human translation quality.

Release gate: verify actual language switching and RTL on devices, Tamil selection, Indonesian on old/new Android, full Android build and PortKit evidence on the new commit. Do not label these pending checks as passed.
