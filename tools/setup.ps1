# AtmaRecomp: clones the pinned toolkits into external/ and re-applies our patches,
# then creates the Python environment the lift tools run in (.venv).
# Safe to re-run: each repo is reset to its pin before patching.
#
# Adapted from FF7Recomp tools/setup.ps1 (bhuiyah/ff7-recomp-android, GPL-3.0).
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$ext  = Join-Path $root 'external'
New-Item -ItemType Directory -Force $ext | Out-Null

$pins = @(
    # pcrecomp + FF7Recomp's 21 patches (0001-0014 from nfsu2-recompiled, 0015-0021 from FF7Recomp)
    @{ name = 'pcrecomp'; url = 'https://github.com/sp00nznet/pcrecomp.git'; rev = '35548b8d0fd8aa853da67edcf7cd6134f6b9cdc7'; patches = 'patches/pcrecomp' },
    # M2: the window/input layer (zlib) and desktop GL 1.x on GLES (MIT)
    @{ name = 'SDL2';     url = 'https://github.com/libsdl-org/SDL.git';     rev = 'c98c4fbff6d8f3016a3ce6685bf8f43433c3efcc'; patches = 'patches/SDL2' },   # release-2.30.9
    @{ name = 'gl4es';    url = 'https://github.com/ptitSeb/gl4es.git';      rev = '8b1a3da5d2331d0f88b70be25963182d46eed857'; patches = $null }
)

foreach ($p in $pins) {
    $dir = Join-Path $ext $p.name
    if (-not (Test-Path $dir)) { git clone -q $p.url $dir; if (-not $?) { throw "clone $($p.name) failed" } }
    git -C $dir fetch -q origin
    git -C $dir reset -q --hard
    git -C $dir clean -qfd
    git -C $dir checkout -q $p.rev
    if (-not $?) { throw "checkout $($p.name)@$($p.rev) failed" }
    if ($p.patches) {
        $pd = Join-Path $root $p.patches
        Get-ChildItem $pd -Filter '*.patch' -ErrorAction SilentlyContinue | Sort-Object Name | ForEach-Object {
            git -C $dir apply --whitespace=nowarn $_.FullName
            if (-not $?) { throw "patch $($_.Name) failed on $($p.name)" }
            Write-Host "  applied $($p.name)/$($_.Name)"
        }
    }
    Write-Host "$($p.name) @ $(git -C $dir rev-parse --short HEAD)"
}

# Python environment for the lift tools (capstone, pefile).
$venv = Join-Path $root '.venv'
if (-not (Test-Path (Join-Path $venv 'Scripts\python.exe'))) {
    py -3 -m venv $venv
    if (-not $?) { throw 'venv creation failed' }
}
& (Join-Path $venv 'Scripts\python.exe') -m pip install -q --disable-pip-version-check -r (Join-Path $root 'tools\requirements.txt')
if (-not $?) { throw 'pip install failed' }
Write-Host "python env ready: $venv"
