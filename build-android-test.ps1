param(
    [string]$BuildTools="$env:LOCALAPPDATA\Android\Sdk\build-tools\35.0.0",
    [string]$AndroidJar="$env:LOCALAPPDATA\Android\Sdk\platforms\android-36\android.jar",
    [string]$TestKey=""
)
# The original-package output is unsigned. Only the separate preview can use a test key.
$ErrorActionPreference='Stop'
function Invoke-AndroidTool($tool){ & $tool @args; if($LASTEXITCODE){throw "$tool failed"} }
Push-Location $PSScriptRoot
try {
    if(!$env:JAVA_HOME){$env:JAVA_HOME='C:\Temp\jmd-jdk17\jdk-17.0.20.1+1'}
    $env:Path="$env:JAVA_HOME\bin;$env:Path"
    $src="android"
    $stage="build\android-test"
    $classes="$stage\classes-"+[Guid]::NewGuid().ToString("N")
    New-Item -ItemType Directory -Force $classes,"$stage\dex",release | Out-Null
    Copy-Item -LiteralPath $AndroidJar -Destination "$stage\android.jar" -Force
    $AndroidJar="$stage\android.jar"
    $sources=(Get-ChildItem "$src\*.java").FullName
    Invoke-AndroidTool javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $AndroidJar -classpath "$src\zxing.jar;$BuildTools\core-lambda-stubs.jar" -d "$classes" @sources
    Invoke-AndroidTool jar cf "$stage\app.jar" -C $classes .
    Invoke-AndroidTool java -cp "$BuildTools\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib "$AndroidJar" --output "$stage\dex" "$stage\app.jar" "$src\zxing.jar"
    Invoke-AndroidTool "$BuildTools\aapt2.exe" compile --dir "$src\res" -o "$stage\res.zip"
    foreach($kind in @("original","test")){
        $xml=Get-Content "$src\AndroidManifest.xml" -Raw -Encoding UTF8
        if($kind -eq "test"){
            $xml=$xml.Replace('package="cn.taodrive"','package="cn.taodrive.preview091"').Replace('cn.taodrive.verifiedapk','cn.taodrive.preview091.verifiedapk').Replace('android:name=".','android:name="cn.taodrive.').Replace('android:label="桃夭云盘"','android:label="桃夭云盘·预览 0913"')
        }
        [IO.File]::WriteAllText("$PSScriptRoot\$stage\AndroidManifest.xml",$xml,[Text.UTF8Encoding]::new($false))
        Invoke-AndroidTool "$BuildTools\aapt2.exe" link -o "$stage\base.apk" -I "$AndroidJar" --manifest "$stage\AndroidManifest.xml" "$stage\res.zip"
        Invoke-AndroidTool jar uf "$stage\base.apk" -C "$stage\dex" classes.dex
        Invoke-AndroidTool "$BuildTools\zipalign.exe" -f 4 "$stage\base.apk" "$stage\$kind-aligned.apk"
    }
    if($TestKey){
        if(!$env:TAO_TEST_PASS){throw 'Set TAO_TEST_PASS for the local test key'}
        Invoke-AndroidTool java -jar "$BuildTools\lib\apksigner.jar" sign --ks "$TestKey" --ks-pass env:TAO_TEST_PASS --out release/TaoDrive-0.9.13-preview.apk "$stage\test-aligned.apk"
        Invoke-AndroidTool java -jar "$BuildTools\lib\apksigner.jar" verify --verbose release/TaoDrive-0.9.13-preview.apk
    }
} finally {Pop-Location}
