param([string]$Source = 'D:/WujinLAN/dist/WujinZhidou-v1.0.0-rc2-arm64.apk')

$ErrorActionPreference = 'Stop'
$SourcePath = (Resolve-Path -LiteralPath $Source).Path
$Project = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$Dist = (Resolve-Path (Join-Path $Project 'dist')).Path
if (-not $SourcePath.StartsWith($Dist + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Refusing to replace a delivery file outside this project's dist directory: $SourcePath"
}

$targetRoot = [IO.Path]::GetFullPath('C:/wujinzhidou')
$target = [IO.Path]::GetFullPath((Join-Path $targetRoot (Split-Path -Leaf $SourcePath)))
if (-not $target.StartsWith($targetRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Refusing to write an APK outside the requested HBuilderX project directory: $target"
}
if (-not (Test-Path -LiteralPath $targetRoot -PathType Container)) {
    throw 'The HBuilderX project directory does not exist.'
}

$destinationDir = Split-Path -Parent $target
if (-not (Test-Path -LiteralPath $destinationDir -PathType Container)) { New-Item -ItemType Directory -Path $destinationDir | Out-Null }
$copy = $target + ".pending-$PID"
if (Test-Path -LiteralPath $target) { throw "Refusing to replace an existing versioned APK: $target" }
if (Test-Path -LiteralPath $copy) { throw "Temporary delivery file already exists: $copy" }
Copy-Item -LiteralPath $SourcePath -Destination $copy
if ((Get-FileHash -LiteralPath $SourcePath -Algorithm SHA256).Hash -ne (Get-FileHash -LiteralPath $copy -Algorithm SHA256).Hash) {
    Remove-Item -LiteralPath $copy -Force
    throw 'Copied APK checksum did not match the verified build output.'
}
Move-Item -LiteralPath $copy -Destination $target
$file = Get-Item -LiteralPath $target
Write-Host "Verified test APK: $($file.FullName)"
Write-Host "Bytes: $($file.Length)"
Write-Host "SHA-256: $((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash)"
