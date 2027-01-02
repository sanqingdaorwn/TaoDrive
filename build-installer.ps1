param([string]$Compiler=$env:TAO_ISCC,[switch]$Publish)
$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try{
    if(!$Compiler){$Compiler=(Get-Command ISCC.exe).Source}
    $version='0.9.17';$build=26
    if((Get-Item .\release\TaoClient.exe).VersionInfo.FileVersion -ne "$version.0"){throw 'Compile TaoClient first.'}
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
        $info=[ordered]@{Package='cn.taodrive.windows.x64';Name=$version;Version=$build;Size=$file.Length;SHA256=(Get-FileHash -LiteralPath $file.FullName).Hash.ToLowerInvariant();Notes='新增中文安装向导与 NAS 下发更新。连接后自动检查，也可点击左下角「检查更新」。下载支持续传，安装前核对发布签名，保留原有配对。'}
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
