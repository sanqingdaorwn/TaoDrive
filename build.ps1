param([switch]$ApkOnly)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
function RunTool($tool){ & $tool @args; if($LASTEXITCODE -ne 0){throw "$tool failed"} }
if(!$env:JAVA_HOME){$env:JAVA_HOME='C:\Temp\jmd-jdk17\jdk-17.0.20.1+1'}
$env:Path="$env:JAVA_HOME\bin;$env:Path"
$sdk="$env:LOCALAPPDATA\Android\Sdk"
$bt="$sdk\build-tools\35.0.0"
$jar="$sdk\platforms\android-36\android.jar"
New-Item -ItemType Directory -Force release,build,build/app-v08|Out-Null
Copy-Item -LiteralPath $jar -Destination build/android.jar -Force
$jar="../build/android.jar"
Set-Location android
RunTool "$bt\aapt2.exe" compile --dir res -o ../build/res.zip
RunTool "$bt\aapt2.exe" link -o ../build/base.apk -I $jar --manifest AndroidManifest.xml ../build/res.zip
$src=(Get-ChildItem *.java).Name
RunTool javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $jar -classpath "zxing.jar;$bt\core-lambda-stubs.jar" -d ../build/app-v08 @src
Set-Location ../build
RunTool jar cf app.jar -C app-v08 .
RunTool java -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $jar --output . app.jar ../android/zxing.jar
RunTool jar uf base.apk classes.dex
RunTool "$bt\zipalign.exe" -f 4 base.apk aligned.apk
$keys="$env:LOCALAPPDATA\TaoDrive-sign"
New-Item -ItemType Directory -Force $keys|Out-Null
if(!(Test-Path "$keys\release.p12")){
$env:TAO_SIGN=[guid]::NewGuid().ToString('N')
Set-Content "$keys\password" $env:TAO_SIGN -Encoding ascii
RunTool keytool -genkeypair -alias tao -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=TaoDrive Local' -keystore "$keys\release.p12" '-storepass:env' TAO_SIGN
}
$env:TAO_SIGN=(Get-Content "$keys\password" -Raw).Trim()
RunTool java -jar "$bt\lib\apksigner.jar" sign --ks "$keys\release.p12" --ks-pass env:TAO_SIGN --out ../release/TaoDrive.apk aligned.apk
Set-Location ..
if($ApkOnly){return}
RunTool "$env:windir\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe /codepage:65001 /out:release\TaoDesk.exe /reference:System.Windows.Forms.dll /reference:System.Drawing.dll /reference:System.Web.Extensions.dll desktop\TaoDesk.cs
Set-Location server
RunTool go build -trimpath -o ../release/TaoDrive.exe .
Set-Location ..
