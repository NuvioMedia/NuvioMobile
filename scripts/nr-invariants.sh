#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

failures=0

fail() {
  echo "INVARIANT FAILED: $1" >&2
  failures=$((failures + 1))
}

require_pattern() {
  local file="$1"
  local pattern="$2"
  local label="$3"
  if [[ ! -f "$file" ]]; then
    fail "$label (missing file: $file)"
    return
  fi
  if ! grep -Ev '^[[:space:]]*(#|//)' "$file" | grep -E -e "$pattern" >/dev/null; then
    fail "$label (pattern '$pattern' not found in $file)"
  fi
}

# 1. applicationId, release isDebuggable, and versionCode scaling
require_pattern "androidApp/build.gradle.kts" 'applicationId = "com\.nuvio\.nr"' "applicationId com.nuvio.nr"
require_pattern "androidApp/build.gradle.kts" 'isDebuggable = false' "release isDebuggable = false"
require_pattern "androidApp/build.gradle.kts" 'NUVIO_NR_BUILD' "versionCode NUVIO_NR_BUILD property"

# 2. SmartDpiManager.interceptor() in all network client builders
DPI_CLIENT_FILES=(
  "composeApp/src/androidMain/kotlin/com/nuvio/app/core/network/ApiHttpClient.android.kt"
  "composeApp/src/androidMain/kotlin/com/nuvio/app/NuvioApplication.kt"
  "composeApp/src/androidMain/kotlin/com/nuvio/app/features/addons/AddonPlatform.android.kt"
  "composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/PlayerPlaybackNetworking.kt"
  "composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/BuiltInSmartSubtitleEngine.android.kt"
  "composeApp/src/androidFull/kotlin/com/nuvio/app/features/plugins/cloudstream/CloudStreamBootstrap.kt"
  "composeApp/src/androidFull/kotlin/com/nuvio/app/features/plugins/cloudstream/ExternalExtensionLoader.kt"
)
for f in "${DPI_CLIENT_FILES[@]}"; do
  require_pattern "$f" 'SmartDpiManager\.interceptor\(' "SmartDpiManager.interceptor() in $f"
done

# 3. AndroidKeystoreCipher usage
KEYSTORE_FILES=(
  "composeApp/src/androidMain/kotlin/com/nuvio/app/features/debrid/DebridSettingsStorage.android.kt"
  "composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/SmartSubtitleSettingsStore.android.kt"
  "composeApp/src/androidMain/kotlin/com/nuvio/app/features/player/BuiltInSmartSubtitleEngine.android.kt"
)
for f in "${KEYSTORE_FILES[@]}"; do
  require_pattern "$f" 'AndroidKeystoreCipher\.' "AndroidKeystoreCipher in $f"
done

# 4. ProGuard / R8 keep rules for CloudStream DEX plugins & ByeDPI JNI
PROGUARD_FILE="composeApp/proguard-rules.pro"
KEEP_TOKENS=(
  '-keep class com\.lagradost\.\*\*'
  '-keep class kotlin\.\*\*'
  '-keep class kotlinx\.\*\*'
  '-keep class okhttp3\.\*\*'
  '-keep class okio\.\*\*'
  '-keep class com\.google\.gson\.\*\*'
  '-keep class org\.jsoup\.\*\*'
  '-keep class com\.fasterxml\.jackson\.\*\*'
  '-keep class com\.nuvio\.app\.core\.network\.dpi\.ByeDpiNative'
)
for tok in "${KEEP_TOKENS[@]}"; do
  require_pattern "$PROGUARD_FILE" "$tok" "ProGuard keep rule ($tok)"
done

# 5. ExternalExtensionLoader HTTPS + pinning invariants
EXT_LOADER="composeApp/src/androidFull/kotlin/com/nuvio/app/features/plugins/cloudstream/ExternalExtensionLoader.kt"
require_pattern "$EXT_LOADER" 'followSslRedirects\(false\)' "ExternalExtensionLoader followSslRedirects(false)"
require_pattern "$EXT_LOADER" 'startsWith\("https://"' "ExternalExtensionLoader HTTPS check"
require_pattern "$EXT_LOADER" 'evaluateExternalExtensionPin\(' "ExternalExtensionLoader evaluateExternalExtensionPin"

# 6. SentryNetworkBreadcrumbInterceptor path redaction
SENTRY_INT="composeApp/src/androidMain/kotlin/com/nuvio/app/core/diagnostics/SentryNetworkBreadcrumbInterceptor.kt"
require_pattern "$SENTRY_INT" 'redactEncodedPath\(' "SentryNetworkBreadcrumbInterceptor redactEncodedPath"

# 7. ByeDPI license present
if [[ ! -f "androidApp/src/main/cpp/byedpi/LICENSE" ]]; then
  fail "Missing androidApp/src/main/cpp/byedpi/LICENSE"
fi

# 8. Deleted upstream workflows and templates must stay absent
FORBIDDEN_WORKFLOWS=(
  "discontinue-legacy-main"
  "close-stale-issues"
  "close-unlabeled-issues"
  "stale-needs-info"
  "triage-needs-info"
  "update-store-source"
  "pr-template-check"
)
for wf in "${FORBIDDEN_WORKFLOWS[@]}"; do
  if [[ -e ".github/workflows/${wf}.yml" || -e ".github/workflows/${wf}.yaml" ]]; then
    fail "Forbidden upstream workflow restored: .github/workflows/${wf}.yml"
  fi
done
if [[ -e ".github/PULL_REQUEST_TEMPLATE.md" ]]; then
  fail "Forbidden upstream template restored: .github/PULL_REQUEST_TEMPLATE.md"
fi

# 9. No secrets / keystores / local.properties tracked in git
if git ls-files | grep -Eq '(^|/)local\.properties$|\.(jks|keystore)$'; then
  fail "Sensitive file (*.jks, *.keystore, or local.properties) is tracked by git"
fi

# 10. nuvio.dev.sideload must stay false in gradle.properties and absent from .github/
if ! grep -Eq '^nuvio\.dev\.sideload=false$' gradle.properties; then
  fail "gradle.properties must set nuvio.dev.sideload=false"
fi
if grep -rn 'nuvio\.dev\.sideload' .github/ >/dev/null 2>&1; then
  fail "nuvio.dev.sideload must not appear under .github/"
fi

if [[ "$failures" -gt 0 ]]; then
  echo "Total invariant failures: $failures" >&2
  exit 1
fi

echo "All NuvioMobile-NR invariants passed."
