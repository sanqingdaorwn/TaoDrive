$ErrorActionPreference = 'Stop'
Push-Location (Split-Path $PSScriptRoot)
try {
    New-Item -ItemType Directory -Path build -Force | Out-Null
    & "$env:windir\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:exe /platform:x64 /codepage:65001 /out:build\ClientFlow.exe /win32icon:client\TaoClient.ico /main:ClientFlow /reference:System.Windows.Forms.dll /reference:System.Drawing.dll /reference:System.Web.Extensions.dll /reference:System.Security.dll client\*.cs qa\ClientFlow.cs
    if ($LASTEXITCODE) {throw 'Client QA compilation failed'}
    $env:TAO_CLIENT_QA=(Resolve-Path 'build\ClientFlow.exe').Path
    Set-Location server
    go test -v -count=1 ./...
    if ($LASTEXITCODE) {throw 'Tests failed'}
} finally { $env:TAO_CLIENT_QA=$null; Pop-Location }
