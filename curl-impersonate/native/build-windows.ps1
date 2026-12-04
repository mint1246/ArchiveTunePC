param(
    [Parameter(Mandatory = $true)]
    [string]$OutputDir
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$CurlImpVersion = "v2.3.3"
$ArchiveName = "libcurl-impersonate-$CurlImpVersion.x86_64-win32.tar.gz"
$ArchiveUrl = "https://github.com/lexiforest/curl-impersonate/releases/download/$CurlImpVersion/$ArchiveName"
$ExpectedSha256 = "cdb265dc6d491aa82944c26870f0a964baa09f012f74479db2e7ff33efb0be70"

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$CacheDir = Join-Path (Split-Path -Parent $OutputDir) "downloads"
New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null
$ArchivePath = Join-Path $CacheDir $ArchiveName

if (-not (Test-Path -LiteralPath $ArchivePath)) {
    Write-Host "Downloading $ArchiveName..."
    $Part = "$ArchivePath.part"
    & curl.exe --fail --location --retry 6 --retry-all-errors --retry-delay 3 --output $Part $ArchiveUrl
    if ($LASTEXITCODE -ne 0) { throw "Failed to download $ArchiveUrl (exit $LASTEXITCODE)" }
    Move-Item -LiteralPath $Part -Destination $ArchivePath -Force
}

$sha256 = [System.Security.Cryptography.SHA256]::Create()
try {
    $stream = [System.IO.File]::OpenRead($ArchivePath)
    try {
        $ActualSha = ([System.BitConverter]::ToString($sha256.ComputeHash($stream)) -replace '-', '').ToLowerInvariant()
    } finally {
        $stream.Dispose()
    }
} finally {
    $sha256.Dispose()
}
if ($ActualSha -ne $ExpectedSha256) {
    Remove-Item -LiteralPath $ArchivePath -Force -ErrorAction SilentlyContinue
    throw "SHA-256 mismatch for $ArchiveName : expected $ExpectedSha256, got $ActualSha"
}

$ExtractDir = Join-Path $CacheDir "extract-win-x64"
if (Test-Path -LiteralPath $ExtractDir) { Remove-Item -Recurse -Force -LiteralPath $ExtractDir }
New-Item -ItemType Directory -Force -Path $ExtractDir | Out-Null

& tar.exe -xzf $ArchivePath -C $ExtractDir "lib/libcurl-impersonate.dll"
if ($LASTEXITCODE -ne 0) { throw "Failed to extract libcurl-impersonate.dll (exit $LASTEXITCODE)" }

Copy-Item -LiteralPath (Join-Path $ExtractDir "lib/libcurl-impersonate.dll") -Destination (Join-Path $OutputDir "libcurl-impersonate.dll") -Force

$SourceC = Join-Path $ScriptDir "archivetune_curl_impersonate.c"
$OutDll = Join-Path $OutputDir "archivetune-curl-impersonate.dll"

# Find MSVC cl.exe (via current VS environment or vswhere)
$cl = Get-Command cl.exe -ErrorAction SilentlyContinue
if (-not $cl) {
    $vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
    if (Test-Path -LiteralPath $vswhere) {
        $vsPath = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
        if ($vsPath) {
            $vcvars = Join-Path $vsPath "VC\Auxiliary\Build\vcvars64.bat"
            if (Test-Path -LiteralPath $vcvars) {
                $cmd = "`"$vcvars`" >nul && cl.exe /nologo /O2 /LD /std:c11 /W3 /I`"$ScriptDir`" `"$SourceC`" /Fe:`"$OutDll`" /Fo:`"$OutputDir\archivetune_curl_impersonate.obj`""
                cmd.exe /c $cmd
                if ($LASTEXITCODE -ne 0) { throw "MSVC cl.exe failed (exit $LASTEXITCODE)" }
                Remove-Item -LiteralPath (Join-Path $OutputDir "archivetune_curl_impersonate.obj") -Force -ErrorAction SilentlyContinue
                Remove-Item -LiteralPath (Join-Path $OutputDir "archivetune-curl-impersonate.exp") -Force -ErrorAction SilentlyContinue
                Remove-Item -LiteralPath (Join-Path $OutputDir "archivetune-curl-impersonate.lib") -Force -ErrorAction SilentlyContinue
                Write-Host "Built: $OutDll"
                exit 0
            }
        }
    }
    throw "MSVC cl.exe not found; run from a Visual Studio x64 Developer shell or install VC++ x64 build tools."
}

& cl.exe /nologo /O2 /LD /std:c11 /W3 "/I$ScriptDir" $SourceC "/Fe:$OutDll" "/Fo:$OutputDir\archivetune_curl_impersonate.obj"
if ($LASTEXITCODE -ne 0) { throw "MSVC cl.exe failed (exit $LASTEXITCODE)" }
Remove-Item -LiteralPath (Join-Path $OutputDir "archivetune_curl_impersonate.obj") -Force -ErrorAction SilentlyContinue
Remove-Item -LiteralPath (Join-Path $OutputDir "archivetune-curl-impersonate.exp") -Force -ErrorAction SilentlyContinue
Remove-Item -LiteralPath (Join-Path $OutputDir "archivetune-curl-impersonate.lib") -Force -ErrorAction SilentlyContinue
Write-Host "Built: $OutDll"
