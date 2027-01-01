<#
.SYNOPSIS
    One-command Bilvro release script (bumps version, tests, builds Windows + Android,
    updates website/README, commits & pushes, creates GitHub Release, and triggers Linux/macOS CI).

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\release.ps1 -Version 0.5.4 -VersionCode 6 -Notes "Bug fixes and improvements"
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Version,

    [Parameter(Mandatory = $true)]
    [int]$VersionCode,

    [string]$Notes = "Bug fixes and performance improvements.",

    [switch]$SkipAndroid,
    [switch]$SkipWindows,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $RepoRoot

$Tag = "v$Version"
Write-Host "=== Preparing Bilvro $Tag (versionCode=$VersionCode) ===" -ForegroundColor Cyan

# 1. Bump version files
(Get-Content "Cargo.toml" -Raw) -replace '(?m)^version = "[^"]+"', "version = `"$Version`"" |
    Set-Content "Cargo.toml" -NoNewline

(Get-Content "apps/android/Cargo.toml" -Raw) -replace '(?m)^version = "[^"]+"', "version = `"$Version`"" |
    Set-Content "apps/android/Cargo.toml" -NoNewline

$gradle = Get-Content "apps/android/android/app/build.gradle.kts" -Raw
$gradle = $gradle -replace '(?m)versionCode = \d+', "versionCode = $VersionCode"
$gradle = $gradle -replace '(?m)versionName = "[^"]+"', "versionName = `"$Version`""
Set-Content "apps/android/android/app/build.gradle.kts" $gradle -NoNewline

(Get-Content "apps/app/ui/main.slint" -Raw) -replace '(?m)app-version: "[^"]+"', "app-version: `"$Version`"" |
    Set-Content "apps/app/ui/main.slint" -NoNewline

if ($DryRun) {
    Write-Host "DryRun complete — version files updated locally, skipping build/push." -ForegroundColor Yellow
    exit 0
}

# 2. Run core tests
Write-Host "=== Running transfer-core tests ===" -ForegroundColor Cyan
cargo test -p transfer-core
if ($LASTEXITCODE -ne 0) { throw "transfer-core tests failed" }

$Assets = @()

# 3. Build Windows release
if (-not $SkipWindows) {
    Write-Host "=== Building Windows release ===" -ForegroundColor Cyan
    cargo build --release -p lan-transfer-app
    if ($LASTEXITCODE -ne 0) { throw "Windows build failed" }

    Stop-Process -Name "lan-transfer-app","transfer-cli" -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 600
    $winDir = Join-Path $RepoRoot "dist\bilvro-windows-x64"
    New-Item -ItemType Directory -Force -Path $winDir | Out-Null
    Copy-Item -Force "target\release\lan-transfer-app.exe" "$winDir\lan-transfer-app.exe"
    if (Test-Path "target\release\transfer-cli.exe") {
        Copy-Item -Force "target\release\transfer-cli.exe" "$winDir\transfer-cli.exe"
    }
    $winZip = Join-Path $RepoRoot "dist\Bilvro-windows-x64.zip"
    Compress-Archive -Path "$winDir\*" -DestinationPath $winZip -Force
    $Assets += $winZip
}

# 4. Build Android release-signed APK
if (-not $SkipAndroid) {
    Write-Host "=== Building Android release APK ===" -ForegroundColor Cyan
    powershell -ExecutionPolicy Bypass -File "$RepoRoot\scripts\build-android.ps1"
    if ($LASTEXITCODE -ne 0) { throw "Android native .so build failed" }

    $gradleBat = Get-ChildItem -Path "$env:USERPROFILE\.gradle" -Filter "gradle.bat" -Recurse -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
    if (-not $gradleBat) { throw "gradle.bat not found under $env:USERPROFILE\.gradle" }

    Push-Location "$RepoRoot\apps\android\android"
    & $gradleBat assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) { Pop-Location; throw "Gradle assembleRelease failed" }
    Pop-Location

    $apkDst = Join-Path $RepoRoot "dist\Bilvro-android-arm64.apk"
    Copy-Item -Force "$RepoRoot\apps\android\android\app\build\outputs\apk\release\app-release.apk" $apkDst
    $Assets += $apkDst
}

# 5. Update website/version.json (without breaking older updaters)
$manifest = [ordered]@{
    version         = $Version
    notes           = $Notes
    html_url        = "https://github.com/Mohammadhabibullah0070/bilvro/releases/tag/$Tag"
    apk_url         = "https://github.com/Mohammadhabibullah0070/bilvro/releases/download/$Tag/Bilvro-android-arm64.apk"
    windows_zip_url = "https://github.com/Mohammadhabibullah0070/bilvro/releases/download/$Tag/Bilvro-windows-x64.zip"
}
$manifest | ConvertTo-Json -Depth 3 | Set-Content "$RepoRoot\website\version.json" -Encoding UTF8

# 6. Update download links in website/index.html & README.md
(Get-Content "website/index.html" -Raw) -replace 'v\d+\.\d+\.\d+', $Tag -replace '"softwareVersion": "\d+\.\d+\.\d+"', "`"softwareVersion`": `"$Version`"" |
    Set-Content "website/index.html" -NoNewline
(Get-Content "README.md" -Raw) -replace 'v\d+\.\d+\.\d+', $Tag |
    Set-Content "README.md" -NoNewline

# 7. Commit & push
git add -A
git commit -m "Release $Tag"
git pull --rebase origin master
git push origin master

# 8. Publish GitHub Release & trigger macOS / Linux builds
$notesFile = Join-Path $env:TEMP "bilvro-release-$Tag.md"
Set-Content -Path $notesFile -Value $Notes -Encoding UTF8
gh release create $Tag @Assets --title "Bilvro $Tag" --notes-file $notesFile
Remove-Item -Force $notesFile -ErrorAction SilentlyContinue

Start-Sleep -Seconds 2
gh workflow run release.yml -f tag=$Tag
Write-Host "=== Done! Bilvro $Tag published and macOS/Linux CI triggered. ===" -ForegroundColor Green
