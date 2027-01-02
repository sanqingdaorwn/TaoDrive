param([string]$Package=$env:TAO_LIBVLC_PACKAGE)
$ErrorActionPreference="Stop"
Push-Location $PSScriptRoot
try {
    # Native LGPL runtime from the VideoLAN project. Copy loadable x64 modules only.
    $expected='3DA3F37EE2B2B10E5C788D830A3B513658C36521EA1B0F966ED86EB69F41EF3C'
    if(!$Package) {
        $null=New-Item -ItemType Directory -Path build -Force
        $Package=Join-Path $PSScriptRoot 'build\videolan.libvlc.windows.3.0.24.nupkg'
        if(!(Test-Path -LiteralPath $Package)) {
            $url='https://api.nuget.org/v3-flatcontainer/videolan.libvlc.windows/3.0.24/videolan.libvlc.windows.3.0.24.nupkg'
            Invoke-WebRequest -Uri $url -OutFile $Package
        }
    }
    if((Get-FileHash -LiteralPath $Package -Algorithm SHA256).Hash -ne $expected){throw 'Unexpected VideoLAN package digest.'}
    $root=Join-Path $PSScriptRoot 'release\video'
    $null=New-Item -ItemType Directory -Path $root -Force
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $z=[IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Package).Path)
    try {
        foreach($entry in $z.Entries) {
            if($entry.FullName -notmatch '^build/x64/(libvlc(core)?\.dll|plugins/[a-z0-9_]+/[a-z0-9_.-]+\.dll)$'){continue}
            $relative=$Matches[1]
            if($relative -match '^plugins/(lua|keystore|access_output|stream_out|services_discovery|mux|stream_extractor|vlc)/'){continue}
            if($relative -match '^plugins/access/' -and $relative -notmatch '/lib(access_imem|imem|attachment)_plugin\.dll$'){continue}
            if($relative -match '/lib(playlist|adaptive|podcast|directory|upnp)_plugin\.dll$'){continue}
            $file=Join-Path $root $relative
            $null=New-Item -ItemType Directory -Path (Split-Path $file -Parent) -Force
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,$file,$true)
        }
    } finally {$z.Dispose()}
    foreach($n in 'libvlc.dll','libvlccore.dll','plugins\access\libaccess_imem_plugin.dll','plugins\demux\libmp4_plugin.dll','plugins\codec\libavcodec_plugin.dll'){
        if(!(Test-Path -LiteralPath (Join-Path $root $n))){throw "Missing decoder module $n"}
    }
    Copy-Item -LiteralPath 'installer\LibVLC-LICENSE.txt','installer\LibVLC-NOTICE.txt' -Destination $root -Force
} finally { Pop-Location }
