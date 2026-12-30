param(
    [string]$AndroidJar="$env:LOCALAPPDATA\Android\Sdk\platforms\android-36\android.jar",
    [string]$Gradle="gradle",
    [switch]$Offline
)
$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try {
    if(!(Test-Path ../build/android-test/classes/cn/taodrive/SafetyService.class)){throw "Run build-android-test.ps1 first"}
    if(!$Offline){
        & $Gradle --no-daemon libraries safetyDependencies
        if($LASTEXITCODE){throw "Dependency resolution failed"}
    }
    Set-Location ../build/ui-test
    New-Item -ItemType Directory -Force tests |Out-Null
    & javac -encoding UTF-8 -cp "lib/*;$AndroidJar;../android-test/classes;../../android/zxing.jar" -d tests ../../qa/SafetyFlowTest.java
    if($LASTEXITCODE){throw "Test compilation failed"}
    & java -Xmx1800m "-Dfile.encoding=UTF-8" "-Drobolectric.offline=true" "-Drobolectric.usePreinstrumentedJars=false" "-Drobolectric.dependency.dir=resolved" -cp "lib/*;resolved/*;tests;../android-test/classes;../../android/zxing.jar" org.junit.runner.JUnitCore cn.taodrive.SafetyFlowTest
    if($LASTEXITCODE){throw "Android tests failed"}
} finally {Pop-Location}
