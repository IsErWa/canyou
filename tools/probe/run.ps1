# Phase 0 probe runner (A0-1 / A0-2 / A0-3).
#
# Pure JVM + local Go only: no Android SDK, no Gradle.
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/probe/run.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools/probe/run.ps1 -FullLog
#
# Keep this file ASCII-only: Windows PowerShell 5.1 decodes .ps1 without a BOM
# using the ANSI codepage, which corrupts non-ASCII literals and breaks parsing.
param([switch]$FullLog)

$ErrorActionPreference = 'Stop'
# Java emits UTF-8 (-Dstdout.encoding=UTF-8); without this PS 5.1 decodes the
# child stream with the ANSI codepage and the report becomes mojibake.
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
$probe = $PSScriptRoot
$repo = (Resolve-Path (Join-Path $probe '..\..')).Path
Set-Location $repo

# JDK selection: this probe uses records, switch expressions and pattern-matching
# instanceof, so javac must be 17+. JAVA_HOME on this machine points at JDK 11,
# therefore never trust it blindly - always verify the compiler version.
function Get-JavacMajor([string]$jdkHome) {
    if (-not $jdkHome) { return 0 }
    $exe = Join-Path $jdkHome 'bin\javac.exe'
    if (-not (Test-Path $exe)) { return 0 }
    $line = (& $exe -version 2>&1 | Select-Object -First 1)
    # forms: "javac 17.0.10" / "javac 11.0.16" / "javac 21.0.12.1"
    if ($line -match 'javac\s+(\d+)(?:\.(\d+))?') {
        $major = [int]$Matches[1]
        if ($major -eq 1 -and $Matches[2]) { $major = [int]$Matches[2] }
        return $major
    }
    return 0
}

$jdk = $null
$candidates = @()
if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
$jdksRoot = Join-Path $env:USERPROFILE '.jdks'
if (Test-Path $jdksRoot) {
    $preferred = @('corretto-17.0.10', 'order_jdk-17.0.14', 'graalvm-jdk-17.0.12', 'corretto-21.0.12.1')
    foreach ($p in $preferred) { $candidates += (Join-Path $jdksRoot $p) }
    $candidates += @(Get-ChildItem $jdksRoot -Directory | Sort-Object Name -Descending | ForEach-Object { $_.FullName })
}
foreach ($c in $candidates) {
    if ((Get-JavacMajor $c) -ge 17) { $jdk = $c; break }
}
if (-not $jdk) {
    throw 'No JDK 17+ found. Checked: ' + ($candidates -join '; ')
}
$javac = Join-Path $jdk 'bin\javac.exe'
$java = Join-Path $jdk 'bin\java.exe'

$out = Join-Path $probe 'out'
foreach ($d in @('a0', 'a2', 'a3', 'classes')) {
    New-Item -ItemType Directory -Force -Path (Join-Path $out $d) | Out-Null
}

Write-Output "JDK: $jdk"
Write-Output "Go: $(go version)"

# Go reference artifacts: zip manifest, HTTP oracle, WS interop peer.
go run ./tools/probe/gozip -root (Join-Path $out 'a0') `
    -zip (Join-Path $out 'a0\ref-store.zip') -manifest (Join-Path $out 'a0\ref-store.tsv')
if ($LASTEXITCODE) { throw 'gozip failed' }
go build -o (Join-Path $out 'gohttp.exe') ./tools/probe/gohttp
if ($LASTEXITCODE) { throw 'go build gohttp failed' }

$wsclient = Join-Path $out 'wsclient.exe'
$haveWsPeer = Test-Path (Join-Path $repo 'tools/probe/wsclient')
if ($haveWsPeer) {
    go build -o $wsclient ./tools/probe/wsclient
    $haveWsPeer = ($LASTEXITCODE -eq 0)
}

$sources = @(Get-ChildItem -Path (Join-Path $probe 'java') -Filter *.java -File | ForEach-Object { $_.FullName })
& $javac -encoding UTF-8 -nowarn -d (Join-Path $out 'classes') @sources
if ($LASTEXITCODE) { throw 'javac failed' }

$argList = @(
    '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
    '-cp', (Join-Path $out 'classes'), 'Probe',
    '--manifest', (Join-Path $out 'a0\ref-store.tsv'),
    '--ref', (Join-Path $out 'a0\ref-store.zip'),
    '--out', (Join-Path $out 'a0\java-store.zip'),
    '--gohttp', (Join-Path $out 'gohttp.exe')
)
if ($haveWsPeer) { $argList += @('--wsclient', $wsclient) }

$log = Join-Path $out 'phase0.txt'
& $java @argList 2>&1 | Out-File -Encoding utf8 $log
$code = $LASTEXITCODE
Get-Content $log -Encoding UTF8
Write-Output "exit=$code log=$log"
exit $code
