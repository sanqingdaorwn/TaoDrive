# Package an existing build. The allowlists keep signing keys, vaults, test output and logs outside both zips.
$ErrorActionPreference="Stop"
Push-Location $PSScriptRoot
try {
    $output=Split-Path $PSScriptRoot -Parent
    $version="0.9.15"
    # The new Windows client is independent of the NAS service and Android packages.
    $releaseVersion="0.9.18"
    if ((Get-Item -LiteralPath 'release\TaoClient.exe').VersionInfo.FileVersion -ne "$releaseVersion.0"){throw "Windows client version differs"}
    $windowsVersion="0.9.17"
    $windowsBuild=26
    $metadata=[xml](Get-Content -LiteralPath android\AndroidManifest.xml -Raw -Encoding UTF8)
    $code=[int]$metadata.manifest.GetAttribute("versionCode","http://schemas.android.com/apk/res/android")
    if($code -lt 1 -or $metadata.manifest.GetAttribute("versionName","http://schemas.android.com/apk/res/android") -ne $version){throw "Android version differs"}
    $patch=[ordered]@{Version=$windowsBuild;Name=$windowsVersion;Desktop=(Get-FileHash -LiteralPath 'release\TaoDesk.exe').Hash.ToLowerInvariant();Server=(Get-FileHash -LiteralPath 'release\TaoDrive.exe').Hash.ToLowerInvariant()}
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'release\TaoPatch.json'),($patch | ConvertTo-Json -Compress),[Text.UTF8Encoding]::new($false))
    $inputs=@{
        "release\TaoDrive.apk"="TaoDrive-$version.apk"
        "release\TaoDrive-$version-preview.apk"="TaoDrive-$version-preview.apk"
        "release\TaoClient.exe"="TaoClient.exe"
        "release\TaoClient-Setup-$releaseVersion.exe"="TaoClient-Setup-$releaseVersion.exe"
        "release\TaoClient-update-$releaseVersion.zip"="TaoClient-update-$releaseVersion.zip"
        "使用与交接.md"="使用与交接.md"
        "TSD.md"="TSD.md"
        "界面设计.md"="界面设计.md"
    }
    foreach($src in $inputs.Keys) {
        Copy-Item -LiteralPath $src -Destination (Join-Path $output $inputs[$src]) -Force
    }
    Copy-Item -LiteralPath 'release\video' -Destination $output -Recurse -Force
    Compress-Archive -LiteralPath 'release\TaoClient.exe','release\video' -DestinationPath "$output\TaoClient-Portable-$releaseVersion.zip" -CompressionLevel Optimal -Force
    $common=@("release\00-一键启动服务端.cmd","release\ZXing-LICENSE.txt","release\x-image-LICENSE.txt","release\go-qrcode-LICENSE.txt","release\使用说明.txt","release\存储与备份.txt","release\升级前先读.txt","release\核验归档.cmd")
    $win=@("release\TaoDesk.exe","release\TaoDrive.exe","release\tools","使用与交接.md")+$common
    Compress-Archive -LiteralPath $win -DestinationPath "$output\TaoDrive-Windows-$windowsVersion.zip" -CompressionLevel Fastest -Force
    Compress-Archive -LiteralPath "release\TaoDesk.exe","release\TaoDrive.exe","release\TaoPatch.json","release\00-一键启动服务端.cmd" -DestinationPath "$output\TaoDrive-$windowsVersion-服务端升级补丁.zip" -CompressionLevel Fastest -Force
    # Preserve relative folders in the source archive.
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zipPath="$output\TaoDrive-source-$releaseVersion.zip"
    $sourceFiles=@(Get-ChildItem -LiteralPath "server","desktop","android","client","qa","signing" -File -Recurse | Where-Object { $_.FullName -notmatch '[\\/](build|\.gradle|\.git)[\\/]' -and $_.Extension -in '.go','.mod','.sum','.cs','.ico','.java','.jar','.xml','.ps1','.gradle','.py','.txt','.apk' })
    $sourceFiles+=Get-Item -LiteralPath ($common+@("使用与交接.md","TSD.md","界面设计.md","build.ps1","build-windows.ps1","build-server.ps1","build-apk.ps1","build-android-test.ps1","CheckQR.java","selftest.py","package.ps1","installer\client.iss","build-installer.ps1","build-video.ps1","installer\LibVLC-LICENSE.txt","installer\LibVLC-NOTICE.txt"))
    $outStream=[IO.File]::Open($zipPath,[IO.FileMode]::Create,[IO.FileAccess]::Write)
    try {
        $zip=[IO.Compression.ZipArchive]::new($outStream,[IO.Compression.ZipArchiveMode]::Create,$true,[Text.Encoding]::UTF8)
        try {
            foreach ($f in $sourceFiles) {
                $name=$f.FullName.Substring($PSScriptRoot.Length+1).Replace('\','/')
                [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$f.FullName,$name)
            }
        } finally { $zip.Dispose() }
    } finally { $outStream.Dispose() }
} finally { Pop-Location }
