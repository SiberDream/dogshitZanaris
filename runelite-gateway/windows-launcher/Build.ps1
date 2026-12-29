param(
    [uri]$ConfigUrl = 'http://127.0.0.1:43594/gateway/jav_config.ws',
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]+$')][string]$GatewayPublicKey,
    [ValidatePattern('^[a-zA-Z0-9][a-zA-Z0-9-]*\.exe$')][string]$InstallerName = 'dogshitZanaris-Setup.exe',
    [string]$JavaDirectory = (Split-Path (Split-Path (Get-Command javac.exe -ErrorAction Stop).Source)),
    [string]$RsproxRepository = (Join-Path ([Environment]::GetFolderPath('UserProfile')) '.rsprox/launcher/repository')
)

$ErrorActionPreference = 'Stop'
if (!$ConfigUrl.IsAbsoluteUri -or $ConfigUrl.Scheme -notin 'http','https' -or $ConfigUrl.UserInfo -or $ConfigUrl.Query -or $ConfigUrl.Fragment) {
    throw 'Use an absolute HTTP or HTTPS startup configuration URL without credentials, a query, or a fragment.'
}

$gateway = Split-Path $PSScriptRoot
$output = Join-Path $gateway 'build/windows-launcher'
$stage = Join-Path $output ([Guid]::NewGuid().ToString('N'))
$payload = Join-Path $stage 'payload'
$rsprox = Join-Path $payload 'rsprox'
$classes = Join-Path $payload 'launcher'
$profile = Join-Path $payload 'profile/.rsprox'
New-Item -ItemType Directory -Path $rsprox,$classes,$profile -Force | Out-Null

if (!(Test-Path -LiteralPath (Join-Path $RsproxRepository 'proxy-tool-1.0.6.jar'))) {
    throw 'The RSProx 1.0.6 launcher repository is required. Open the official RSProx launcher once and use its repository folder.'
}
Get-ChildItem -LiteralPath $RsproxRepository -File -Filter '*.jar' | Copy-Item -Destination $rsprox
$notice = Join-Path $gateway 'build/rsprox/LICENSE'
Copy-Item -LiteralPath $notice -Destination (Join-Path $rsprox 'RSProx-LICENSE.txt')
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'log4j2.xml') -Destination $payload
Set-Content -LiteralPath (Join-Path $payload 'server-url.txt') -Value $ConfigUrl.AbsoluteUri -Encoding ascii
$yamlUrl = $ConfigUrl.AbsoluteUri.Replace("'", "''")
@"
config:
  - name: dogshitZanaris League X
    jav_config_url: '$yamlUrl'
    revision: 243.1
    game_server_port: 1337
    modulus: $GatewayPublicKey
    export_binaries: false
"@ | Set-Content -LiteralPath (Join-Path $profile 'proxy-targets.yaml') -Encoding ascii

& (Join-Path $JavaDirectory 'bin/javac.exe') -proc:none -classpath "$rsprox/*" -d $classes (Join-Path $PSScriptRoot 'Launch.java')
if ($LASTEXITCODE) { throw 'Java launcher compilation failed.' }
& (Join-Path $JavaDirectory 'bin/jlink.exe') --add-modules ALL-MODULE-PATH --strip-debug --no-header-files --no-man-pages --output (Join-Path $payload 'java')
if ($LASTEXITCODE) { throw 'The bundled Java runtime could not be built.' }

$compiler = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
$source = Join-Path $PSScriptRoot 'Windows.cs'
$refs = @('/nologo','/target:winexe','/reference:System.Windows.Forms.dll','/reference:System.IO.Compression.dll','/reference:System.IO.Compression.FileSystem.dll','/reference:Microsoft.CSharp.dll')
& $compiler @refs "/out:$payload/dogshitZanaris.exe" $source
if ($LASTEXITCODE) { throw 'Windows launcher compilation failed.' }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $stage 'launcher.zip'
[IO.Compression.ZipFile]::CreateFromDirectory($payload, $zip, [IO.Compression.CompressionLevel]::Fastest, $false)
$setup = Join-Path $output $InstallerName
& $compiler @refs '/define:INSTALLER' "/resource:$zip,launcher.zip" "/out:$setup" $source
if ($LASTEXITCODE) { throw 'Windows installer compilation failed.' }
$bundle = Join-Path $stage 'installer-bundle'
New-Item -ItemType Directory -Path $bundle | Out-Null
& $compiler @refs '/define:INSTALLER;EXTERNAL_PAYLOAD' "/out:$bundle/Setup.exe" $source
if ($LASTEXITCODE) { throw 'Windows ZIP installer compilation failed.' }
Copy-Item -LiteralPath $zip -Destination $bundle
Set-Content -LiteralPath (Join-Path $bundle 'Read me.txt') -Value 'Extract this entire ZIP to a folder. Run Setup.exe from that folder with launcher.zip beside it.' -Encoding ascii
$bundlePath = Join-Path $output ([IO.Path]::ChangeExtension($InstallerName, '.zip'))
$pendingBundle = Join-Path $stage 'distribution.zip'
[IO.Compression.ZipFile]::CreateFromDirectory($bundle, $pendingBundle, [IO.Compression.CompressionLevel]::NoCompression, $false)
Move-Item -LiteralPath $pendingBundle -Destination $bundlePath -Force
Write-Output "Installer: $setup"
Write-Output "ZIP installer: $bundlePath"
Write-Output "Staged client: $payload"
