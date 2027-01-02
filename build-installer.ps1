param([string]$Compiler=$env:TAO_ISCC,[switch]$Publish)
$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try{
    if(!$Compiler){$Compiler=(Get-Command ISCC.exe).Source}
    $version='0.9.18';$build=27
    if((Get-Item .\release\TaoClient.exe).VersionInfo.FileVersion -ne "$version.0"){throw 'Compile TaoClient first.'}
    if(!(Test-Path -LiteralPath 'release\video\plugins\access\libaccess_imem_plugin.dll')){& "$PSScriptRoot\build-video.ps1"}
    & $Compiler '/Qp' 'installer\client.iss'
    if($LASTEXITCODE){throw 'Setup compilation failed.'}
    $file=Get-Item "release\TaoClient-Setup-$version.exe"
    if(!$Publish){return}
    $id='TaoDrive.Windows.Release.2027.v1'
    if(![Security.Cryptography.CngKey]::Exists($id)){throw 'No matching local release key. Standalone installer built.'}
    $key=[Security.Cryptography.CngKey]::Open($id)
    $rsa=[Security.Cryptography.RSACng]::new($key)
    try{
        $pub=[Convert]::ToBase64String($rsa.ExportParameters($false).Modulus)
        if(!(Get-Content -LiteralPath client\WindowsRelease.cs -Raw -Encoding UTF8).Contains('"'+$pub+'"')){throw 'Unexpected release key'}
        $info=[ordered]@{Package='cn.taodrive.windows.x64';Name=$version;Version=$build;Size=$file.Length;SHA256=(Get-FileHash -LiteralPath $file.FullName).Hash.ToLowerInvariant();Notes='双击 NAS 视频即可在线播放原画，可拖动进度、暂停、全屏，支持切换到 1080p、720p 或 480p 兼容转码。新版导航和工具栏位置固定，内容区切换时轻微滑动淡入。列表可见区域按需加载封面。内置播放组件，无需另装 VLC。'}
        $bytes=[Text.Encoding]::UTF8.GetBytes((@($info.Package,$version,$build,$file.Length,$info.SHA256)-join [char]10))
        $sig=$rsa.SignData($bytes,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
        $info.Signature=[Convert]::ToBase64String($sig)
    }finally{$rsa.Dispose();$key.Dispose()}
    $folder=Join-Path $PSScriptRoot 'release\windows-update'
    $null=New-Item -ItemType Directory -Path $folder -Force
    $meta=Join-Path $folder 'windows.json'
    [IO.File]::WriteAllText($meta,($info|ConvertTo-Json -Compress),[Text.UTF8Encoding]::new($false))
    $exe=Join-Path $folder 'TaoClientSetup.exe'
    Copy-Item -LiteralPath $file.FullName -Destination $exe -Force
    Compress-Archive -LiteralPath $meta,$exe -DestinationPath "release\TaoClient-update-$version.zip" -CompressionLevel NoCompression -Force
}finally{Pop-Location}
