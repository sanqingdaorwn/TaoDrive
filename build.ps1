param([switch]$ApkOnly,[switch]$Unsigned)
$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
$priorPass = $env:TAO_SIGN
try {
    if (!$env:JAVA_HOME) { $env:JAVA_HOME='C:\Temp\jmd-jdk17\jdk-17.0.20.1+1' }
    $env:Path="$env:JAVA_HOME\bin;$env:Path"
    & "$PSScriptRoot\build-android-test.ps1"
    $stage=Join-Path $PSScriptRoot 'build\android-test'
    New-Item -ItemType Directory -Force signing | Out-Null
    Copy-Item -LiteralPath "$stage\original-aligned.apk" -Destination signing\original-aligned.apk -Force
    if (!$Unsigned) {
        $keys="$env:LOCALAPPDATA\TaoDrive-sign"
        if (!(Test-Path -LiteralPath "$keys\release.p12") -or !(Test-Path -LiteralPath "$keys\password")) {
            throw "Original signing key missing. Use -Unsigned to build without changing the signing identity."
        }
        $env:TAO_SIGN=(Get-Content -LiteralPath "$keys\password" -Raw).Trim()
        $signer="$env:LOCALAPPDATA\Android\Sdk\build-tools\35.0.0\lib\apksigner.jar"
        foreach($item in @(@{input="original";file="TaoDrive.apk"},@{input="test";file="TaoDrive-0.9.13-preview.apk"})) {
            & java -jar $signer sign --ks "$keys\release.p12" --ks-pass env:TAO_SIGN --out "release\$($item.file)" "$stage\$($item.input)-aligned.apk"
            if ($LASTEXITCODE) { throw "APK signing failed" }
        }
    }
    $env:TAO_SIGN=$priorPass
    if(!$ApkOnly){ & "$PSScriptRoot\build-windows.ps1" }
} finally { $env:TAO_SIGN=$priorPass; Pop-Location }
