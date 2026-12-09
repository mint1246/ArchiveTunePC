param(
    [Parameter(Mandatory = $true)][string]$AppImagePath,
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$Arch = "x86_64",
    [Parameter(Mandatory = $true)][string]$Bucket,
    [Parameter(Mandatory = $true)][string]$Endpoint,
    [Parameter(Mandatory = $true)][string]$PublicBaseUrl,
    [string]$ManifestPath = (Join-Path (Join-Path $PSScriptRoot "..") "release/latest-linux.json"),
    [string]$AwsProfile = "",
    [switch]$SkipUpload
)

$ErrorActionPreference = "Stop"
$env:AWS_DEFAULT_REGION = "auto"

$normalizedArch = switch ($Arch.Trim().ToLowerInvariant()) {
    "amd64" { "x86_64" }
    "x64" { "x86_64" }
    "arm64" { "aarch64" }
    default { $Arch.Trim().ToLowerInvariant() }
}

$resolvedAppImage = (Resolve-Path -LiteralPath $AppImagePath).Path
$fileName = [IO.Path]::GetFileName($resolvedAppImage)
$sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $resolvedAppImage).Hash.ToLowerInvariant()
$size = (Get-Item -LiteralPath $resolvedAppImage).Length
$publicBase = $PublicBaseUrl.TrimEnd('/')
$objectKey = "releases/linux/$fileName"
$aliasObjectKey = "releases/linux/latest-$normalizedArch.AppImage"
$downloadUrl = "${publicBase}/${objectKey}?sha256=$sha256"
$publishedAt = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")

$manifestMap = [ordered]@{}
$existingManifest = $null
$existingManifestUrl = "$publicBase/latest.json"

try {
    $existingManifest = Invoke-RestMethod -Uri $existingManifestUrl -Method Get -Headers @{ "Cache-Control" = "no-cache" }
} catch {
    if (-not $SkipUpload) {
        throw "Failed to read the live R2 latest.json before publishing Linux metadata: $($_.Exception.Message)"
    } elseif (Test-Path -LiteralPath $ManifestPath) {
        $existingManifest = Get-Content -Raw -LiteralPath $ManifestPath | ConvertFrom-Json
    } else {
        throw "Failed to read the existing R2 latest.json and no local manifest is available to merge: $($_.Exception.Message)"
    }
}

foreach ($property in $existingManifest.PSObject.Properties) {
    $manifestMap[$property.Name] = $property.Value
}

$artifacts = [ordered]@{}
$existingLinux = $existingManifest.linux
if (
    $null -ne $existingLinux -and
    $existingLinux.version -eq $Version -and
    $null -ne $existingLinux.artifacts
) {
    foreach ($property in $existingLinux.artifacts.PSObject.Properties) {
        $artifacts[$property.Name] = $property.Value
    }
}
$artifacts[$normalizedArch] = [ordered]@{
    url = $downloadUrl
    sha256 = $sha256
    size = $size
}

$manifestMap["linux"] = [ordered]@{
    schema = 1
    version = $Version
    arch = $normalizedArch
    url = $downloadUrl
    sha256 = $sha256
    size = $size
    publishedAt = $publishedAt
    artifacts = $artifacts
}

$manifestDirectory = Split-Path -Parent $ManifestPath
if ($manifestDirectory) {
    New-Item -ItemType Directory -Path $manifestDirectory -Force | Out-Null
}
$manifestJson = $manifestMap | ConvertTo-Json -Depth 30
[IO.File]::WriteAllText($ManifestPath, $manifestJson + [Environment]::NewLine, [Text.UTF8Encoding]::new($false))

if (-not $SkipUpload) {
    if ([string]::IsNullOrWhiteSpace($AwsProfile) -and (-not $env:AWS_ACCESS_KEY_ID -or -not $env:AWS_SECRET_ACCESS_KEY)) {
        throw "AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY must contain the R2 API credentials."
    }

    $awsCommonArgs = @("--endpoint-url", $Endpoint, "--region", "auto")
    if (-not [string]::IsNullOrWhiteSpace($AwsProfile)) {
        $awsCommonArgs += @("--profile", $AwsProfile)
    }

    aws s3 cp $resolvedAppImage "s3://$Bucket/$objectKey" @awsCommonArgs --content-type "application/octet-stream" --cache-control "no-cache"
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to upload the Linux AppImage to R2 (aws exit code $LASTEXITCODE)."
    }

    aws s3 cp $resolvedAppImage "s3://$Bucket/$aliasObjectKey" @awsCommonArgs --content-type "application/octet-stream" --cache-control "no-cache"
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to upload the Linux AppImage alias to R2 (aws exit code $LASTEXITCODE)."
    }

    aws s3 cp $ManifestPath "s3://$Bucket/latest.json" @awsCommonArgs --content-type "application/json" --cache-control "no-cache"
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to upload the merged latest.json to R2 (aws exit code $LASTEXITCODE)."
    }
}

Write-Host "Prepared ArchiveTune Linux AppImage $Version ($normalizedArch)"
Write-Host "AppImage SHA-256: $sha256"
Write-Host "Manifest: $ManifestPath"
if (-not $SkipUpload) {
    Write-Host "$publicBase/latest.json"
}
