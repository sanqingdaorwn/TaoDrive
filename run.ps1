param([switch]$Legacy)
$ErrorActionPreference="Stop"
Set-Location "$PSScriptRoot/../build/ui-test"
if(!$env:JAVA_HOME){$env:JAVA_HOME='C:\Temp\jmd-jdk17\jdk-17.0.20.1+1'}
$env:Path="$env:JAVA_HOME\bin;$env:Path"
New-Item -ItemType Directory -Force tests|Out-Null
$code=Get-Content -Raw -Encoding utf8 ../../qa/MediaFlowTest.java
if($Legacy){$code=$code.Replace('Mode.NATIVE','Mode.LEGACY').Replace('int w=a.dp(width),h=a.dp(height);','if(width>0)return;int w=a.dp(width),h=a.dp(height);')}
$code|Set-Content -Encoding utf8 MediaFlowTest.java
& javac -encoding UTF-8 -cp "lib/*;../android.jar;../app.jar;../../android/zxing.jar" -d tests MediaFlowTest.java
if($LASTEXITCODE){throw "Test compilation failed"}
& java -Xmx1600m "-Dfile.encoding=UTF-8" "-Drobolectric.offline=true" "-Drobolectric.usePreinstrumentedJars=false" "-Drobolectric.dependency.dir=resolved" -cp "lib/*;resolved/*;tests;../app.jar;../../android/zxing.jar" org.junit.runner.JUnitCore cn.taodrive.MediaFlowTest
if($LASTEXITCODE){throw "Android tests failed"}
