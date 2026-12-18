# Signs a release APK with AtmaRecomp's release key, with the proof of rotation from the old debug
# key (APK Signature Scheme v3), so installed copies signed by the debug key update in place.
#
#   powershell -File tools/sign_release.ps1 <apk> <apksigner.bat>
#
# Gradle runs it after assembleRelease (android/app/build.gradle.kts). The key lives outside the
# repository, in %USERPROFILE%\.atmarecomp-signing (or ATMA_SIGNING_DIR):
#   atmarecomp-release.p12         the release key (PKCS12, alias "atmarecomp")
#   release.pass.dpapi             its password, encrypted for this Windows account (DPAPI)
#   lineage-debug-to-release.bin   debug key -> release key; the debug key keeps only the app's
#                                  data, with no rollback: a debug-signed APK can't replace it
# Only the v3 block is written: every supported Android (10 and later, minSdk 29) verifies it, and it
# carries the rotation. A v2 block would have to be signed by the oldest key, the debug key.
# On any failure the APK is deleted, so a release build is never left signed by the debug key.
param([Parameter(Mandatory)] [string] $Apk, [Parameter(Mandatory)] [string] $ApkSigner)
# Continue: Windows PowerShell turns a native tool's stderr into errors; every step checks its
# own result instead.
$ErrorActionPreference = "Continue"

$dir = if ($env:ATMA_SIGNING_DIR) { $env:ATMA_SIGNING_DIR } else { Join-Path $env:USERPROFILE ".atmarecomp-signing" }
$key = Join-Path $dir "atmarecomp-release.p12"
$passFile = Join-Path $dir "release.pass.dpapi"
$lineage = Join-Path $dir "lineage-debug-to-release.bin"
$expected = "36ea8a15076db900a11590c74f4e07ed015ff961c709b1c38548f4241f81a085"   # release certificate SHA-256

function Fail([string] $message) {
    Remove-Item -LiteralPath $Apk -ErrorAction SilentlyContinue
    Write-Error "sign_release: $message The release APK was deleted. Build with -PatmaDebugSignedRelease for a local test build."
    exit 1
}

foreach ($f in $key, $passFile, $lineage) { if (-not (Test-Path -LiteralPath $f)) { Fail "$f is missing." } }
if (-not (Test-Path -LiteralPath $Apk)) { Fail "$Apk was not built." }

$secure = Get-Content -LiteralPath $passFile | ConvertTo-SecureString
if (-not $secure) { Fail "the key's password can't be read by this Windows account." }
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
$signed = "$Apk.signing"
try {
    $env:ATMA_RELEASE_PASS = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
    & $ApkSigner sign --ks $key --ks-key-alias atmarecomp --ks-pass env:ATMA_RELEASE_PASS `
        --lineage $lineage --rotation-min-sdk-version 28 `
        --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false `
        --out $signed $Apk
    if ($LASTEXITCODE -ne 0) {
        Remove-Item -LiteralPath $signed -ErrorAction SilentlyContinue
        Fail "apksigner sign failed ($LASTEXITCODE)."
    }
} finally {
    Remove-Item Env:ATMA_RELEASE_PASS -ErrorAction SilentlyContinue
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
}

$check = & $ApkSigner verify --print-certs $signed 2>&1 | Out-String
if ($LASTEXITCODE -ne 0 -or $check -notmatch "Signer #1 certificate SHA-256 digest: $expected") {
    Remove-Item -LiteralPath $signed -ErrorAction SilentlyContinue
    Fail "the signed APK did not verify with the release certificate."
}
Move-Item -LiteralPath $signed -Destination $Apk -Force
Write-Output "sign_release: $(Split-Path -Leaf $Apk) signed with the AtmaRecomp release key (rotated from the debug key)."
