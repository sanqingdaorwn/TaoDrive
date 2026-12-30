$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try {
    New-Item -ItemType Directory -Path release -Force | Out-Null
    $compiler="$env:windir\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
    & $compiler /nologo /target:winexe /platform:x64 /codepage:65001 /optimize+ /out:release\TaoDesk.exe /reference:System.Windows.Forms.dll /reference:System.Drawing.dll /reference:System.Web.Extensions.dll /reference:System.IO.Compression.dll /reference:System.Management.dll /reference:System.Windows.Forms.DataVisualization.dll desktop\*.cs
    if ($LASTEXITCODE) {throw 'Could not compile TaoDesk'}
    Set-Location server
    & go build -trimpath -buildvcs=false -o ../release/TaoDrive.exe .
    if ($LASTEXITCODE) {throw 'Could not compile TaoDrive'}
} finally {Pop-Location}
