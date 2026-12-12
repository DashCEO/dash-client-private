param([Parameter(Mandatory=$true)][string]$RuntimeJar)
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$fixture = Join-Path $PSScriptRoot 'minecraft-jar-instance'
$mcHome = 'C:\Users\USER\Desktop\.minecraft'
$fabricHome = [IO.Path]::GetFullPath((Join-Path $repo '..\..\outputs\DashClient-RTX-Local\runtime'))
$java = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot\bin\java.exe'
$listener = Join-Path $repo 'loader\build-mingw\dash_runtime_session_tests.exe'
$RuntimeJar = (Resolve-Path -LiteralPath $RuntimeJar).Path
if (-not (Test-Path -LiteralPath $listener -PathType Leaf)) { throw 'Native RuntimeSession test listener is missing' }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($RuntimeJar)
try {
    $reader = [IO.StreamReader]::new($archive.GetEntry('fabric.mod.json').Open())
    try { $runtime = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
    if ($runtime.id -ne 'dash-client') { throw 'Expected actual Dash Client mod JAR' }
    if ($null -eq $archive.GetEntry('com/dash/client/client/runtime/LoaderRuntimeBridge.class')) { throw 'Runtime bridge is missing from this JAR' }
} finally { $archive.Dispose() }
$sha = (Get-FileHash -LiteralPath $RuntimeJar -Algorithm SHA256).Hash.ToLowerInvariant()
$meta = Get-Content -LiteralPath (Join-Path $mcHome 'versions/1.21.11/1.21.11.json') -Raw | ConvertFrom-Json
if ($meta.id -ne '1.21.11') { throw 'Wrong cached vanilla Minecraft version' }
New-Item -ItemType Directory -Path (Join-Path $fixture 'mods'),(Join-Path $fixture 'natives') -Force | Out-Null
$fixture = [IO.Path]::GetFullPath($fixture)
Copy-Item -LiteralPath $RuntimeJar -Destination (Join-Path $fixture 'mods/dash-client.jar') -Force
foreach ($name in @('fabric-api-0.141.6+1.21.11.jar','sodium-fabric-0.8.14+mc1.21.11.jar')) {
    Copy-Item -LiteralPath (Join-Path $fabricHome ('mods/' + $name)) -Destination (Join-Path $fixture ('mods/' + $name)) -Force
}
# Fixture-only vanilla library selection. No launcher scripts or authentication stores are read.
function Test-CachedWindowsLibrary($library) {
    if ($library.name -match ':natives-windows-(?:x86|arm64)$') { return $false }
    if (-not $library.rules) { return $true }
    $allowed = $false
    foreach ($rule in $library.rules) {
        if ($rule.features -or ($rule.os.name -and $rule.os.name -ne 'windows') -or
            ($rule.os.arch -and 'amd64' -notmatch $rule.os.arch) -or
            ($rule.os.version -and [Environment]::OSVersion.Version.ToString() -notmatch $rule.os.version)) { continue }
        $allowed = $rule.action -eq 'allow'
    }
    return $allowed
}
function Convert-JavaArg([string]$value) { return '"' + $value.Replace('\','\\').Replace('"','\"') + '"' }
$classpath = [Collections.Generic.List[string]]::new()
foreach ($coordinate in @('org.ow2.asm:asm:9.10.1','org.ow2.asm:asm-analysis:9.10.1','org.ow2.asm:asm-commons:9.10.1',
        'org.ow2.asm:asm-tree:9.10.1','org.ow2.asm:asm-util:9.10.1','net.fabricmc:sponge-mixin:0.17.4+mixin.0.8.7',
        'net.fabricmc:intermediary:1.21.11','net.fabricmc:fabric-loader:0.19.5')) {
    $group,$name,$version = $coordinate.Split(':')
    $relative = $group.Replace('.','/') + '/' + $name + '/' + $version + '/' + $name + '-' + $version
    $alternatives = @(($relative + '.jar'), ($relative + '-v2.jar'))
    $found = $null
    foreach ($base in @((Join-Path $fabricHome 'libraries'),(Join-Path $mcHome 'libraries'))) {
        foreach ($candidate in $alternatives) {
            $file = Join-Path $base $candidate
            if (Test-Path -LiteralPath $file -PathType Leaf) { $found = [IO.Path]::GetFullPath($file); break }
        }
        if ($found) { break }
    }
    if (-not $found) { throw "Cached Fabric dependency is missing: $coordinate" }
    $classpath.Add($found)
}
foreach ($library in $meta.libraries) {
    if (-not (Test-CachedWindowsLibrary $library) -or -not $library.downloads.artifact.path) { continue }
    $file = Join-Path $mcHome ('libraries/' + $library.downloads.artifact.path)
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw 'A required cached Minecraft dependency is missing' }
    $classpath.Add($file)
}
$classpath.Add((Join-Path $mcHome 'versions/1.21.11/1.21.11.jar'))
$native = Join-Path $fixture 'natives'
$gameArgs = @('--enable-native-access=ALL-UNNAMED','-Xmx3G',('-Djava.library.path=' + $native),
    ('-Dorg.lwjgl.system.SharedLibraryExtractPath=' + $native),('-Djna.tmpdir=' + $native),('-Dio.netty.native.workdir=' + $native),
    '-Ddash.rtxBorderless=false','-Ddash.rtxFpsCap=60','-Ddash.skipStartupIntro=true','-Dfabric.debug.disableModIds=vulkanmod',
    '-Dhttp.proxyHost=127.0.0.1','-Dhttp.proxyPort=1','-Dhttps.proxyHost=127.0.0.1','-Dhttps.proxyPort=1',
    '-cp',($classpath -join ';'),'net.fabricmc.loader.impl.launch.knot.KnotClient',
    '--username','DashRuntimeQA','--version','1.21.11','--gameDir',$fixture,'--assetsDir',(Join-Path $mcHome 'assets'),
    '--assetIndex',([string]$meta.assetIndex.id),'--accessToken','0','--versionType','release','--disableMultiplayer',
    '--width','960','--height','540')
$argsFile = Join-Path $PSScriptRoot 'minecraft-jar.args'
$utf8 = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllLines($argsFile, [string[]]@($gameArgs | ForEach-Object { Convert-JavaArg $_ }), $utf8)
[IO.File]::WriteAllText((Join-Path $fixture 'options.txt'), "version:4671`nfullscreen:false`nmaxFps:60`nguiScale:2`nrenderDistance:6`nsimulationDistance:6`npauseOnLostFocus:false`nsoundCategory_master:0.0`n", $utf8)

function Start-OwnedProcess([string]$executable, [string[]]$arguments) {
    $start = [Diagnostics.ProcessStartInfo]::new($executable)
    foreach ($argument in $arguments) { $start.ArgumentList.Add($argument) }
    $start.WorkingDirectory = $fixture; $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.WindowStyle = [Diagnostics.ProcessWindowStyle]::Hidden
    $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    return [Diagnostics.Process]::Start($start)
}

$server = Start-OwnedProcess $listener @('--listen',$fixture,[string]$runtime.version,$sha)
$game = $null
$verified = $false
$gameExit = $null
$forcedStop = $false
try {
    $lineTask = $server.StandardOutput.ReadLineAsync()
    if (-not $lineTask.Wait(10000)) { throw 'Native listener did not create the test intent' }
    $firstLine = $lineTask.Result
    if ($firstLine -notlike 'LISTEN *') { throw 'Unexpected native listener startup status' }
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'minecraft-listener-start.txt'), $firstLine, $utf8)
    $serverOutput = $server.StandardOutput.ReadToEndAsync(); $serverError = $server.StandardError.ReadToEndAsync()
    $game = Start-OwnedProcess $java @('@' + $argsFile)
    $gameOutput = $game.StandardOutput.ReadToEndAsync(); $gameError = $game.StandardError.ReadToEndAsync()
    if (-not $server.WaitForExit(190000)) { throw 'Native listener timed out' }
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'minecraft-receipt.txt'), ($serverOutput.GetAwaiter().GetResult()), $utf8)
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'minecraft-listener-error.txt'), ($serverError.GetAwaiter().GetResult()), $utf8)
    if ($server.ExitCode -ne 0) { throw 'Native runtime verification did not succeed; retained listener logs explain the failure' }
    $jsonLine = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'minecraft-receipt.txt') | Where-Object { $_.Trim().StartsWith('{') } | Select-Object -Last 1
    if (-not $jsonLine) { throw 'Native listener did not emit a verified receipt JSON line' }
    $receipt = $jsonLine | ConvertFrom-Json
    if ($receipt.pid -ne $game.Id) { throw 'Native receipt belongs to a different Java process' }
    if (Test-Path -LiteralPath (Join-Path $fixture '.dash-loader/launch-session.json')) { throw 'Verified session retained its secret intent' }
    # Observe ordinary startup before closing; CLIENT_STARTED can precede the asynchronous font/atlas reload.
    Start-Sleep -Seconds 10
    if ($game.HasExited) { throw 'The test game exited during startup observation' }
    $verified = $true
    Write-Output ('Actual Minecraft/Fabric JAR receipt verified for process ' + $game.Id)
} finally {
    if ($null -ne $game) {
        if (-not $game.HasExited) { $game.CloseMainWindow() | Out-Null }
        if (-not $game.WaitForExit(15000)) { $forcedStop = $true; $game.Kill($true); $game.WaitForExit() }
        $gameExit = $game.ExitCode
        if ($null -ne $gameOutput) { [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'minecraft-jar.stdout.log'), $gameOutput.GetAwaiter().GetResult(), $utf8) }
        if ($null -ne $gameError) { [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'minecraft-jar.stderr.log'), $gameError.GetAwaiter().GetResult(), $utf8) }
        $game.Dispose()
    }
    if (-not $server.HasExited) { $server.Kill($true); $server.WaitForExit() }
    $server.Dispose()
    if ($verified -and ($forcedStop -or $gameExit -ne 0)) { throw ('The verified test client did not exit cleanly: ' + $gameExit) }
}
