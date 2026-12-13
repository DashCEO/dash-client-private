param(
    [Parameter(Mandatory=$true)][string]$Bundle,
    [Parameter(Mandatory=$true)][string]$Java,
    [ValidateSet('receipt','remove','removeKeep','pause','noDash')][string]$Scenario='receipt',
    [string]$World, [string]$FabricJar, [switch]$FocusCycles, [switch]$Restart,
    [ValidateRange(10,1800)][int]$Duration=300
)
$ErrorActionPreference = 'Stop'
if ($Restart -and $Scenario -notin 'remove','removeKeep') { throw 'Restart expects confirmed removal' }
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$Bundle = (Resolve-Path -LiteralPath $Bundle).Path
if (Test-Path -LiteralPath "$Bundle\SignedRuntime") { $Bundle = Join-Path $Bundle 'SignedRuntime' }
$Java = (Resolve-Path -LiteralPath $Java).Path
$bin = Split-Path -LiteralPath $Java
$manifest = Get-Content -LiteralPath "$Bundle\dash-release.json" -Raw -Encoding UTF8 | ConvertFrom-Json
$smoke = Join-Path $repo 'loader\build-mingw\dash_release_smoke.exe'
$native = Join-Path $repo 'loader\build-mingw\dash_launch_coordinator_tests.exe'
$id = [guid]::NewGuid().ToString('N')
$sandbox = Join-Path ([IO.Path]::GetTempPath()) "dash-cached-$id"
if (Test-Path -LiteralPath $sandbox) { throw 'Fixture already exists' }
$template = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'minecraft-jar.args'))
$old = (Resolve-Path -LiteralPath "$PSScriptRoot\minecraft-jar-instance").Path
$oldEscaped = $old.Replace('\','\\')
if (!$template.Contains($oldEscaped) -or !$template.Contains('"--disableMultiplayer"') -or
        $template -notmatch '"--accessToken"\s+"0"' -or $template -match 'quickPlay|--server|javaagent|agentlib|fabric\.(modsFolder|addMods)') {
    throw 'Expected the existing isolated offline test argument file'
}
$cp = [regex]::Match($template, '"-cp"\s+"([^"]+)"').Groups[1].Value.Replace('\\','\')
$fabric = @($cp.Split(';') | Where-Object { $_ -like '*\fabric-loader-0.19.5.jar' })
if ($fabric.Count -ne 1) { throw 'Expected the Fabric 0.19.5 QA classpath' }
$soak = $Scenario -ne 'receipt'
$dash = $Scenario -ne 'noDash'
if ($FabricJar) {
    $path = (Resolve-Path -LiteralPath $FabricJar).Path
    if ([IO.Path]::GetFileName($path) -ne 'fabric-loader-0.20.1.jar') { throw 'Expected Fabric 0.20.1' }
    $template = $template.Replace($fabric[0].Replace('\','\\'),$path.Replace('\','\\'))
    $fabric[0]=$path
}
$utf8 = [Text.UTF8Encoding]::new($false)
function Write-Fixture([string]$Path, [string]$Text) {
    if (![IO.Path]::GetFullPath($Path).StartsWith($sandbox + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Unsafe fixture path' }
    [IO.File]::WriteAllText($Path,$Text,$utf8)
}
function Assert-Hash([string]$Path, [string]$Expected) {
    if ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ne $Expected) { throw "Unexpected hash $Path" }
}
function Wait-Fixture([scriptblock]$Condition, [string]$Stage, [int]$Seconds = 40) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while (!(& $Condition)) {
        if ($client -and $client.HasExited) { throw "Minecraft stopped at $Stage (exit $($client.ExitCode))" }
        if ($listener -and $listener.HasExited -and $listener.ExitCode -ne 0) { throw "Coordinator failed at $Stage. See $sandbox" }
        if (Test-Path -LiteralPath "$game\failed-qa") { throw "QA probe failed at $Stage. See $sandbox" }
        if ($timer.Elapsed.TotalSeconds -gt $Seconds) { throw "Timeout at $Stage. See $sandbox" }
        Start-Sleep -Milliseconds 150
    }
}
Write-Output "Fixture $sandbox"
& $smoke $Bundle $sandbox
if ($LASTEXITCODE -ne 0) { throw 'Cannot install the signed release' }
$root = (Get-ChildItem -LiteralPath $sandbox -Directory -Filter 'actual-release-*' | Select-Object -First 1).FullName
$game = Join-Path $root 'Minecraft-instance'
$data = Join-Path $root 'Loader'
$jar = Join-Path $game 'mods\dash-client.jar'
$api = Join-Path "$game\mods" $manifest.dependencies[0].file
$cache = Join-Path "$data\cache" "$($manifest.runtime.sha256)\$($manifest.runtime.file)"
$probe = Join-Path $game 'mods\CachedProbe.jar'
$classes = Join-Path $sandbox 'classes'
[IO.Directory]::CreateDirectory($classes) | Out-Null
[IO.Directory]::CreateDirectory("$game\natives") | Out-Null
Copy-Item -LiteralPath "$old\options.txt" -Destination "$game\options.txt"
Write-Fixture "$game\control-qa" $id
Assert-Hash $jar $manifest.runtime.sha256
Assert-Hash $api $manifest.dependencies[0].sha256
if (!$soak) {
    & "$bin\javac.exe" --release 21 -encoding UTF-8 -proc:none -cp "$($fabric[0]);$jar" -d $classes "$PSScriptRoot\CachedProbe.java"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot compile test mod' }
    Write-Fixture "$classes\fabric.mod.json" '{"schemaVersion":1,"id":"dash_cached_probe","version":"1.0.0","environment":"client","entrypoints":{"client":["validation.CachedProbe"]},"depends":{"dash-client":"*","fabric-api":"*"}}'
} else {
    $worldPath = (Resolve-Path -LiteralPath $World).Path
    if (!$worldPath.StartsWith("$repo\validation\radius\run\",[StringComparison]::OrdinalIgnoreCase) -or
        $worldPath -notmatch '\\[a-f0-9]{32}\\run\\saves\\radius-\d+$' -or
        !(Test-Path -LiteralPath "$worldPath\level.dat")) {throw 'Use the generated offline Radius QA world only'}
    if (Get-ChildItem -LiteralPath $worldPath -Recurse -Attributes ReparsePoint) {throw 'Unexpected link in QA world'}
    [IO.Directory]::CreateDirectory("$game\saves") | Out-Null
    Copy-Item -LiteralPath $worldPath -Destination "$game\saves\DashQA" -Recurse
    [IO.Directory]::CreateDirectory("$game\config\dash-client") | Out-Null
    Write-Fixture "$game\config\fixture-check" $id
    Write-Fixture "$game\config\dash-client\guide-seen" "true"
    $options = [IO.File]::ReadAllText("$game\options.txt") -replace '(?m)^renderDistance:\d+', 'renderDistance:5' -replace '(?m)^simulationDistance:\d+', 'simulationDistance:5'
    Write-Fixture "$game\options.txt" ($options.Replace('onboardAccessibility:true','onboardAccessibility:false').Replace('tutorialStep:movement','tutorialStep:none'))
    $template=$template.Replace('"-Xmx3G"','"-Xmx2G"').Replace('"960"','"720"').Replace('"540"','"405"')
    & "$bin\javac.exe" --release 21 -encoding UTF-8 -proc:none -cp $fabric[0] -d $classes "$PSScriptRoot\SoakProbe.java"
    if ($LASTEXITCODE -ne 0) {throw 'Cannot compile soak probe'}
    Write-Fixture "$classes\fabric.mod.json" '{"schemaVersion":1,"id":"dash_soak_probe","version":"1.0.0","environment":"client","entrypoints":{"client":["validation.SoakProbe"]},"depends":{"fabric-api":"*"}}'
    if (!$dash) { [IO.File]::Move($jar,(Join-Path $sandbox 'unused-dash.jar')) }
}
& "$bin\jar.exe" --create --file $probe -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'Cannot build test mod' }
$probeHash = (Get-FileHash -LiteralPath $probe).Hash
$stdout = Join-Path $sandbox 'coordinator.log'
$client = $null
$listener = $null
$mode = if ($Scenario -eq 'pause') { '--pause-only' } else { '--session' }
if ($dash) {
    $listener = Start-Process -FilePath $native -ArgumentList ($mode + ' "' + $game + '" "' + $data + '"') -WorkingDirectory $game -WindowStyle Hidden -PassThru -RedirectStandardOutput $stdout -RedirectStandardError "$sandbox\coordinator.err"
}
try {
    if ($dash) {
    Wait-Fixture { Select-String -LiteralPath $stdout -Pattern '^READY [0-9a-f]{32}$' -Quiet } 'session preparation'
    $session = (Select-String -LiteralPath $stdout -Pattern '^READY ([0-9a-f]{32})$').Matches[0].Groups[1].Value
    Assert-Hash $cache $manifest.runtime.sha256
    $folder = ".dash-loader/fabric-$session"
    }
    $arguments = @(
        "-Ddash.qa.cached=$id"
        if ($dash) {
            "-Dfabric.modsFolder=$folder"
            "-Dfabric.addMods=@$folder/mods.txt"
        }
        if ($soak) {
            '-XX:ActiveProcessorCount=4'
            "-Ddash.qa.scenario=$Scenario"
            "-Ddash.qa.seconds=$Duration"
            "-Ddash.qa.focus=$($FocusCycles.IsPresent)"
        }
        $template.Replace($oldEscaped, $game.Replace('\','\\'))
    ) -join [Environment]::NewLine
    $argFile = Join-Path $sandbox 'offline.args'
    Write-Fixture $argFile $arguments
    $client = Start-Process -FilePath $Java -ArgumentList ('"@' + $argFile + '"') -WorkingDirectory $game -WindowStyle Hidden -PassThru -RedirectStandardOutput "$sandbox\game.log" -RedirectStandardError "$sandbox\game.err"
    if ($soak) {
        Wait-Fixture { Test-Path -LiteralPath "$game\ready-qa" } 'world entry and test action' 175
        if ($dash) {
            if (!$listener.WaitForExit(8000) -or $listener.ExitCode -ne 0) {throw 'Session failed'}
            if (!(Select-String -LiteralPath $stdout -Pattern "^RECEIPT $($client.Id)$" -Quiet)) {throw 'Missing receipt'}
            Assert-Hash $cache $manifest.runtime.sha256
        }
        Write-Output "WORLD $Scenario focus=$FocusCycles pid=$($client.Id) $([DateTime]::Now.ToString('T'))"
        if (!$client.WaitForExit(($Duration + 75)*1000)) {throw 'Test game timeout'}
        if ($client.ExitCode -ne 0 -or !(Test-Path -LiteralPath "$game\survived-qa")) {throw "Soak failure $($client.ExitCode)"}
        Assert-Hash $api $manifest.dependencies[0].sha256
        Assert-Hash $probe $probeHash
        if ($Scenario -eq 'pause') {Assert-Hash $jar $manifest.runtime.sha256}
        elseif (Test-Path -LiteralPath $jar) {throw 'Unexpected Runtime JAR'}
        $expected = if ($Scenario -eq 'removeKeep') { "$game\config" } else { "$game\preserved-config" }
        if ([IO.File]::ReadAllText("$expected\fixture-check") -ne $id) {throw 'Test config changed'}
        if ($Scenario -ne 'removeKeep' -and (Test-Path -LiteralPath "$game\config")) {throw 'Unexpected config recreation before restart'}
        Write-Output "PASS $([IO.File]::ReadAllText("$game\survived-qa")) afterExit=$(Test-Path -LiteralPath "$game\config") exit=$($client.ExitCode)"
        if ($Restart) {
            $restartFile = Join-Path $sandbox 'restart.args'
            Write-Fixture $restartFile (@("-Ddash.qa.cached=$id",'-Ddash.qa.scenario=restart','-XX:ActiveProcessorCount=4',
                $template.Replace($oldEscaped, $game.Replace('\','\\'))) -join [Environment]::NewLine)
            $client = Start-Process -FilePath $Java -ArgumentList ('"@' + $restartFile + '"') -WorkingDirectory $game -WindowStyle Hidden -PassThru -RedirectStandardOutput "$sandbox\restart.log" -RedirectStandardError "$sandbox\restart.err"
            Wait-Fixture { Test-Path -LiteralPath "$game\restarted-qa" } 'restarting without Dash' 175
            if (!$client.WaitForExit(30000) -or $client.ExitCode -ne 0 -or [IO.File]::ReadAllText("$game\restarted-qa") -ne $id) { throw 'Restart failed' }
            Assert-Hash $api $manifest.dependencies[0].sha256
            Assert-Hash $probe $probeHash
            Write-Output "PASS restarted same world without Dash, exit=$($client.ExitCode)"
        }
        return
    }
    Wait-Fixture { Select-String -LiteralPath $stdout -Pattern "^RECEIPT $($client.Id)$" -Quiet } 'authenticated Minecraft receipt' 120
    Wait-Fixture { !(Test-Path -LiteralPath "$game\.dash-loader\launch-session.json") } 'launch intent cleanup' 10
    Write-Fixture "$game\pause-qa" $id
    Wait-Fixture { Select-String -LiteralPath $stdout -Pattern '^PAUSED$' -Quiet } 'pause acknowledgement'
    Assert-Hash $jar $manifest.runtime.sha256
    if (Test-Path -LiteralPath "$game\.dash-loader\remove.json") { throw 'Pause requested uninstall without confirmation' }
    Write-Fixture "$game\confirm-qa" $id
    Wait-Fixture { Select-String -LiteralPath $stdout -Pattern '^REMOVED$' -Quiet } 'live removal'
    if ((Test-Path -LiteralPath $jar) -or (Test-Path -LiteralPath "$game\.dash-loader\remove.json")) { throw 'Incomplete removal' }
    Write-Fixture "$game\verify-qa" $id
    Wait-Fixture { (Test-Path -LiteralPath "$game\verified-qa") -and [IO.File]::ReadAllText("$game\verified-qa") -eq $id } 'Java confirmation'
    if (!$listener.WaitForExit(10000) -or $listener.ExitCode -ne 0) { throw 'Coordinator did not complete successfully' }
    Start-Sleep -Seconds 6
    Assert-Hash $api $manifest.dependencies[0].sha256
    Assert-Hash $cache $manifest.runtime.sha256
    Assert-Hash $probe $probeHash
    if ($client.HasExited -or (Test-Path -LiteralPath $jar)) { throw 'Minecraft stopped or the installation JAR returned' }
    Write-Output "PASS Fabric Minecraft PID $($client.Id), authenticated cached Runtime $($manifest.version), Pause notification, confirmed live removal, Fabric API and QA mod unchanged, game alive"
} finally {
    if ($client -and !$client.HasExited) {
        $client.CloseMainWindow() | Out-Null
        if (!$client.WaitForExit(25000)) { throw 'Isolated QA Minecraft has not stopped yet' }
        if ($client.ExitCode -ne 0) { throw "QA Minecraft exit $($client.ExitCode)" }
        Write-Output 'PASS clean Minecraft shutdown'
    }
}
