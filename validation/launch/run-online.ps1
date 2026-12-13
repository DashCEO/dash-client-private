param(
    [Parameter(Mandatory=$true)][string]$Exe,
    [Parameter(Mandatory=$true)][string]$ReleaseFolder,
    [Parameter(Mandatory=$true)][string]$Java,
    [string]$PreviousFolder,
    [switch]$Probe
)
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$manifest = Get-Content -LiteralPath "$ReleaseFolder\dash-release.json" -Raw | ConvertFrom-Json
$expectedExe = (Get-FileHash -LiteralPath "$ReleaseFolder\DashClientLoader.exe").Hash
$expectedManifest = (Get-FileHash -LiteralPath "$ReleaseFolder\dash-release.json").Hash
$expectedSig = (Get-FileHash -LiteralPath "$ReleaseFolder\dash-release.sig.json").Hash
$expectedJar = $manifest.runtime.sha256
$expectedApi = $manifest.dependencies[0].sha256
$apiFile = $manifest.dependencies[0].file
$Upgrade = !!$PreviousFolder
$sandbox = Join-Path ([IO.Path]::GetTempPath()) ('dash-online-' + [guid]::NewGuid().ToString('N'))
if ($Upgrade) { $sandbox = Join-Path $sandbox ('Тест оновлення ' + ('x' * 48)) }
function Assert-DashHash([string]$Path, [string]$Digest) {
    if ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ne $Digest) { throw "Unexpected SHA-256 for $Path" }
}
function Write-DashFixture([string]$Path, [string]$Text) {
    if (![IO.Path]::GetFullPath($Path).StartsWith($sandbox + '\',[StringComparison]::OrdinalIgnoreCase)) {throw 'Invalid test path'}
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($Path)) | Out-Null
    [IO.File]::WriteAllText($Path,$Text,[Text.UTF8Encoding]::new($false))
}
function Wait-DashFixture([scriptblock]$Condition,[string]$What,[int]$Seconds=100) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while (!(& $Condition)) {
        if ($loader.HasExited) { throw "Unexpected Loader exit $($loader.ExitCode) waiting for $What" }
        if ($timer.Elapsed.TotalSeconds -ge $Seconds) {throw "Timeout waiting for $What under $sandbox"}
        Start-Sleep -Milliseconds 250
    }
}
if (Test-Path -LiteralPath $sandbox) {throw 'Fixture exists'}
Assert-DashHash $Exe $expectedExe
if (!(Test-Path -LiteralPath $Java -PathType Leaf)) {throw "Missing test JDK $Java"}
Write-Output "Fixture: $sandbox"
$bin = Join-Path $sandbox 'standalone'
[IO.Directory]::CreateDirectory($bin) | Out-Null
$program = Join-Path $bin 'DashClientLoader.exe'
if ($Probe) {
    $probeFile = Join-Path $repo 'loader\build-mingw\dash_upgrade_probe.exe'
    Copy-Item -LiteralPath $probeFile -Destination $program
    if ((Get-FileHash -LiteralPath $program).Hash -eq $expectedExe) {throw 'Probe unexpectedly matches release'}
} else {
    Copy-Item -LiteralPath $Exe -Destination $program
    Assert-DashHash $program $expectedExe
}
if ((Test-Path -LiteralPath "$bin\SignedRuntime") -or @(Get-ChildItem -LiteralPath $bin -Force).Count -ne 1) {throw 'Expected EXE only'}
if ($Upgrade) {
    $smoke = Join-Path $repo 'loader\build-mingw\dash_release_smoke.exe'
    $prev = (Resolve-Path -LiteralPath $PreviousFolder).Path
    $baseline = Get-Content -LiteralPath "$prev\dash-release.json" -Raw | ConvertFrom-Json
    & $smoke $prev $sandbox
    if ($LASTEXITCODE -ne 0) {throw 'Signed baseline installation failed'}
    $root = (Get-ChildItem -LiteralPath $sandbox -Directory -Filter 'actual-release-*' | Select-Object -First 1).FullName
} else { $root = Join-Path $sandbox 'fresh' }
$game = Join-Path $root 'Minecraft-instance'
$data = Join-Path $root 'Loader'
$jar = Join-Path $game 'mods\dash-client.jar'
$session = Join-Path $game '.dash-loader\launch-session.json'
$id = 'fabric-loader-0.19.5-1.21.11'
Write-DashFixture "$game\versions\1.21.11\1.21.11.json" '{"id":"1.21.11","javaVersion":{"majorVersion":21}}'
Write-DashFixture "$game\versions\$id\$id.json" (@{id=$id;inheritsFrom='1.21.11';mainClass='net.fabricmc.loader.impl.launch.knot.KnotClient'} | ConvertTo-Json)
Write-DashFixture "$data\settings.json" (@{schema=1;instanceDir=$game;metadataRoot=$game;versionId=$id;manualLaunch=$true;javaPath=$Java} | ConvertTo-Json)
if ($Upgrade) {
    Assert-DashHash $jar $baseline.runtime.sha256
    Write-Output 'PASS previous signed JAR preinstalled'
} elseif (Test-Path -LiteralPath $jar) { throw 'Unexpected preinstalled JAR' }
$jarCache = Join-Path $data "cache\$expectedJar\$($manifest.runtime.file)"
if (Test-Path -LiteralPath $jarCache) {throw 'Unexpected cached JAR'}
if (!('DashWindowQA' -as [type])) {
    $qa = [IO.File]::ReadAllText((Join-Path $repo 'validation\launch\run-removal.ps1'))
    $start = $qa.IndexOf('using System;')
    $end = $qa.IndexOf("'@", $start)
    if ($start -lt 0 -or $end -le $start) {throw 'Cannot find Window QA methods'}
    Add-Type -TypeDefinition $qa.Substring($start,$end-$start)
}
$loader = Start-Process -FilePath $program -WorkingDirectory $bin -ArgumentList ('--data-dir "' + $data + '"') -WindowStyle Hidden -PassThru
try {
    if ($Probe) {
        $firstPID = $loader.Id
        if (!$loader.WaitForExit(120000) -or $loader.ExitCode -ne 0) {throw 'Loader failed to hand over to update'}
        $matchesByPath = @(Get-Process -Name 'DashClientLoader' -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $program })
        if ($matchesByPath.Count -ne 1) {throw 'Expected a single updated process in the QA folder'}
        $loader = $matchesByPath[0]
        # Get-Process attaches by PID. Pin its handle while it is alive so
        # ExitCode is available even after Windows releases the child PID.
        $retainedHandle = $loader.Handle
        Assert-DashHash $program $expectedExe
        Assert-DashHash "$data\cache\$($expectedExe.ToLowerInvariant())\DashClientLoader.exe" $expectedExe
        Wait-DashFixture { @(Get-ChildItem -LiteralPath $bin -Force).Count -eq 1 } 'old EXE backup removal' 35
        Write-Output "PASS automatic EXE replacement, PID $firstPID to $($loader.Id), installed public EXE SHA-256 $expectedExe"
    }
    Wait-DashFixture { [DashWindowQA]::Window($loader.Id) -ne [IntPtr]::Zero } 'isolated Loader window' 25
    Wait-DashFixture {
        $button=[DashWindowQA]::Primary($loader.Id)
        [DashWindowQA]::IsWindowEnabled($button) -and [DashWindowQA]::Caption($button) -eq 'Запустити DashClient'
    } 'Launch button after startup'
    $statePath = Join-Path $data 'trusted-release-state.json'
    if (!(Test-Path -LiteralPath $statePath)) {throw 'No verified release metadata after startup scan'}
    $state = Get-Content -LiteralPath $statePath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($state.version -ne $manifest.version -or $state.sequence -ne $manifest.releaseSequence -or $state.manifestSha256 -ne $expectedManifest) {throw "Unexpected Latest $($state.version) or manifest hash"}
    Assert-DashHash "$data\manifests\$expectedManifest.json" $expectedManifest
    Assert-DashHash "$data\manifests\$expectedManifest.sig.json" $expectedSig
    Write-Output 'PASS EXE only, GitHub Latest, trusted signed manifest and signature match expected hashes'
    $button = [DashWindowQA]::Primary($loader.Id)
    if (![DashWindowQA]::PostMessage($button,0xF5,[IntPtr]::Zero,[IntPtr]::Zero)) { throw 'BM_CLICK failed' }
    $click = [Diagnostics.Stopwatch]::StartNew()
    Wait-DashFixture {
        if (Test-Path -LiteralPath $session -PathType Leaf) {return $true}
        if ($click.Elapsed.TotalSeconds -gt 5 -and [DashWindowQA]::IsWindowEnabled([DashWindowQA]::Primary($loader.Id))) {
            throw 'Launch preparation failed before session creation'
        }
        return $false
    } 'network download and installation before manual Fabric launch' 180
    Assert-DashHash $jarCache $expectedJar
    Assert-DashHash $jar $expectedJar
    Assert-DashHash "$game\mods\$apiFile" $expectedApi
    if (@(Get-ChildItem -LiteralPath "$game\mods" -Filter '*.jar' -File).Count -ne 2) {throw 'Unexpected JAR count'}
    if ((Test-Path -LiteralPath "$bin\SignedRuntime") -or !(Test-Path -LiteralPath "$game\.dash-loader\control.json")) {throw 'Unexpected bundled Runtime or missing instance grant'}
    Write-Output "PASS Standalone Loader $($manifest.version) via real button. Upgrade=$Upgrade. Runtime cache and installed SHA-256 $expectedJar, Fabric API SHA-256 $expectedApi, instance control and launch session present. Manual launch stopped before game startup."
} finally {
    if (!$loader.HasExited) {
        $hwnd = [DashWindowQA]::Window($loader.Id)
        if ($hwnd -eq [IntPtr]::Zero -or ![DashWindowQA]::PostMessage($hwnd,0x10,[IntPtr]::Zero,[IntPtr]::Zero)) {throw 'Failed to close QA Loader window normally'}
        if (!$loader.WaitForExit(25000) -or $loader.ExitCode -ne 0) {throw 'Loader did not exit normally'}
    }
}
if (Test-Path -LiteralPath $session) {throw 'Temporary session still active'}
Write-Output "PASS Loader closed with exit code $($loader.ExitCode) and revoked pending launch session"
