param(
    [switch]$Release
)

$ErrorActionPreference = "Stop"
$root = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $root

# The GNU target needs a MinGW GCC with libgcc, which WinLibs provides. Its folder is put ahead
# of the LLVM-MinGW one so both cargo and build scripts link with it.
$winlibs = Get-ChildItem (Join-Path $env:LOCALAPPDATA "Microsoft\WinGet\Packages") `
    -Directory -Filter "BrechtSanders.WinLibs.POSIX.UCRT_*" -ErrorAction SilentlyContinue |
    Select-Object -First 1
if ($winlibs) {
    $env:PATH = (Join-Path $winlibs.FullName "mingw64\bin") + ";" + $env:PATH
}
$env:CC = "x86_64-w64-mingw32-gcc"
$env:CXX = "x86_64-w64-mingw32-g++"

if ($Release) {
    cargo build -p sonora --release
    $profile = "release"
} else {
    cargo build -p sonora
    $profile = "debug"
}

$build = Join-Path $root "target\$profile"
$install = Join-Path $env:LOCALAPPDATA "Programs\Sonora Remix"
New-Item -ItemType Directory -Force $install | Out-Null

Copy-Item (Join-Path $build "sonora-remix.exe") $install -Force
foreach ($dll in "libgcc_s_seh-1.dll", "libstdc++-6.dll", "libwinpthread-1.dll") {
    Copy-Item (Join-Path $build $dll) $install -Force
}
Copy-Item (Join-Path $root "COPYING") (Join-Path $install "LICENSE") -Force
Copy-Item (Join-Path $root "docs\THIRD-PARTY.md") $install -Force
Copy-Item (Join-Path $root "assets\windows\sonora.ico") $install -Force

$readme = @"
Sonora Remix
============

Fork de Sonora que reúne Spotify, YouTube Music y archivos locales en un solo Centro local. Las playlists pueden mezclar canciones de varias fuentes.

- Datos y ajustes: %LOCALAPPDATA%\sonora-remix y %APPDATA%\sonora-remix
- No comparte biblioteca, sesiones ni ajustes con Sonora.
- Las actualizaciones automáticas están desactivadas: esta copia no se reemplaza por Sonora.

Para desinstalar: borra esta carpeta y los accesos directos. Tus datos quedan en las carpetas de arriba.
"@
Set-Content -Path (Join-Path $install "README.txt") -Value $readme -Encoding UTF8

$shell = New-Object -ComObject WScript.Shell
$links = @(
    (Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\Sonora Remix.lnk"),
    (Join-Path ([Environment]::GetFolderPath("Desktop")) "Sonora Remix.lnk")
)
foreach ($link in $links) {
    $shortcut = $shell.CreateShortcut($link)
    $shortcut.TargetPath = Join-Path $install "sonora-remix.exe"
    $shortcut.WorkingDirectory = $install
    $shortcut.IconLocation = (Join-Path $install "sonora.ico") + ",0"
    $shortcut.Description = "Sonora Remix - fork de Sonora con playlists mixtas"
    $shortcut.Save()
}

Write-Output "Sonora Remix $profile installed in $install"
