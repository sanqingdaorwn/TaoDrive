$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try {
    $out=Split-Path $PSScriptRoot -Parent
    $patch=@("release\00-一键启动服务端.cmd","release\TaoDesk.exe","release\TaoDrive.exe")
    $full=$patch+@("release\tools","服务端更新说明.txt","使用与交接.md","release\升级前先读.txt","release\使用说明.txt","release\存储与备份.txt","release\核验归档.cmd","release\go-qrcode-LICENSE.txt","release\x-image-LICENSE.txt","release\ZXing-LICENSE.txt")
    Compress-Archive -LiteralPath $patch -CompressionLevel Fastest -DestinationPath "$out\TaoDrive-0.9.2-升级补丁.zip" -Force
    Compress-Archive -LiteralPath $full -CompressionLevel Fastest -DestinationPath "$out\TaoDrive-Windows-0.9.2.zip" -Force
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $files=@(Get-ChildItem -LiteralPath 'desktop','server','client' -File -Recurse | Where-Object { $_.Extension -in '.go','.mod','.sum','.cs','.ico' })
    $files+=Get-Item -LiteralPath @("TSD.md","使用与交接.md","服务端更新说明.txt","package-server.ps1","build-windows.ps1","build-server.ps1")
    $files+=Get-ChildItem -LiteralPath release -File | Where-Object { $_.Extension -in '.cmd','.txt' }
    $stream=[IO.File]::Open("$out\TaoDrive-Windows-source-0.9.2.zip",[IO.FileMode]::Create,[IO.FileAccess]::Write)
    try {
        $zip=[IO.Compression.ZipArchive]::new($stream,[IO.Compression.ZipArchiveMode]::Create,$true,[Text.Encoding]::UTF8)
        try {
            foreach ($f in $files) {
                $name=$f.FullName.Substring($PSScriptRoot.Length+1).Replace('\','/')
                [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$f.FullName,$name)
            }
        } finally { $zip.Dispose() }
    } finally { $stream.Dispose() }
} finally { Pop-Location }
