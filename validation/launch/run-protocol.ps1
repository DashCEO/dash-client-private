$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$javaBin = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot\bin'
$cp = (Get-Content -LiteralPath (Join-Path $repo 'validation/helper/classpath.txt') -Raw).Trim().Replace('\', '/')
$classes = Join-Path $PSScriptRoot 'classes'
New-Item -ItemType Directory -Path $classes -Force | Out-Null
$source = (Join-Path $repo 'src/client/java/com/dash/client/client/runtime/LoaderRuntimeBridge.java').Replace('\', '/')
$control = (Join-Path $repo 'src/client/java/com/dash/client/client/runtime/LoaderControl.java').Replace('\', '/')
$test = (Join-Path $PSScriptRoot 'BridgeProtocolTest.java').Replace('\', '/')
$compile = Join-Path $PSScriptRoot 'compile.args'
$utf8 = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllText($compile, "-encoding`nUTF-8`n--release`n21`n-cp`n`"$cp`"`n-d`n`"$($classes.Replace('\','/'))`"`n`"$source`"`n`"$control`"`n`"$test`"", $utf8)
& (Join-Path $javaBin 'javac.exe') ('@' + $compile)
if ($LASTEXITCODE -ne 0) { throw 'Bridge protocol test compilation failed' }
$runtimeCp = $classes.Replace('\','/') + ';' + $cp
$argfile = Join-Path $PSScriptRoot 'unit.args'
$game = Join-Path $PSScriptRoot 'unit-game'
[IO.File]::WriteAllText($argfile, "-cp`n`"$runtimeCp`"`ncom.dash.client.client.runtime.BridgeProtocolTest`nunit`n`"$($game.Replace('\','/'))`"", $utf8)
& (Join-Path $javaBin 'java.exe') ('@' + $argfile)
if ($LASTEXITCODE -ne 0) { throw 'Bridge parser/HMAC tests failed' }

foreach ($mode in @('valid', 'malformed', 'blocked', 'timeout')) {
    $session = [Guid]::NewGuid().ToString('N')
    $pipeShort = 'DashClient.Runtime.v1.' + $session
    $server = [IO.Pipes.NamedPipeServerStream]::new($pipeShort, [IO.Pipes.PipeDirection]::InOut, 1,
        [IO.Pipes.PipeTransmissionMode]::Byte, ([IO.Pipes.PipeOptions]::Asynchronous -bor [IO.Pipes.PipeOptions]::CurrentUserOnly))
    $gameDir = Join-Path $PSScriptRoot ('pipe-game-' + $mode)
    New-Item -ItemType Directory -Path (Join-Path $gameDir '.dash-loader') -Force | Out-Null
    $gameDir = [IO.Path]::GetFullPath($gameDir)
    $secret = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    $intentPath = Join-Path $gameDir '.dash-loader/launch-session.json'
    $intent = [ordered]@{schema=1;application='DashClientLoader';sessionId=$session;pipeName=('\\.\pipe\' + $pipeShort);
        secret=[Convert]::ToHexString($secret).ToLowerInvariant();expiresUnix=[DateTimeOffset]::UtcNow.ToUnixTimeSeconds()+300;gameDirectory=$gameDir;loaderPid=$PID}
    [IO.File]::WriteAllText($intentPath, ($intent | ConvertTo-Json -Compress), $utf8)
    $clientArgs = Join-Path $PSScriptRoot ('pipe-' + $mode + '.args')
    $extra = if ($mode -eq 'valid') { '' } else { "`n$mode" }
    [IO.File]::WriteAllText($clientArgs, "-cp`n`"$runtimeCp`"`ncom.dash.client.client.runtime.BridgeProtocolTest`npipe`n`"$($intentPath.Replace('\','/'))`"$extra", $utf8)
    $start = [Diagnostics.ProcessStartInfo]::new((Join-Path $javaBin 'java.exe'))
    $start.ArgumentList.Add('@' + $clientArgs)
    $start.WorkingDirectory = $PSScriptRoot; $start.UseShellExecute = $false; $start.CreateNoWindow = $true
    $start.WindowStyle = [Diagnostics.ProcessWindowStyle]::Hidden
    $start.RedirectStandardOutput = $true; $start.RedirectStandardError = $true
    $client = [Diagnostics.Process]::Start($start)
    $limit = [Threading.CancellationTokenSource]::new(15000)
    try {
        $server.WaitForConnectionAsync($limit.Token).GetAwaiter().GetResult()
        $challenge = if ($mode -eq 'malformed') { 'z' * 64 } else { [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant() }
        $out = [Text.Encoding]::ASCII.GetBytes((@{schema=1;challenge=$challenge} | ConvertTo-Json -Compress) + "`n")
        if ($mode -eq 'valid' -or $mode -eq 'malformed') { $server.Write($out, 0, $out.Length); $server.Flush() }
        $reader = [IO.StreamReader]::new($server, [Text.Encoding]::UTF8, $false, 4096, $true)
        $line = $reader.ReadLineAsync($limit.Token).GetAwaiter().GetResult()
        if ($mode -ne 'valid') {
            if ($null -ne $line) { throw 'Malformed challenge received a response' }
        } else {
            if ($null -eq $line -or [Text.Encoding]::UTF8.GetByteCount($line) -ge 8192) { throw 'Missing or unbounded response' }
            $response = $line | ConvertFrom-Json
            $mac = [Security.Cryptography.HMACSHA256]::new($secret)
            $expected = [Convert]::ToHexString($mac.ComputeHash([Text.Encoding]::ASCII.GetBytes("DashRuntime-v1`n$challenge`n$($response.payload)"))).ToLowerInvariant()
            $mac.Dispose()
            if ($expected -ne $response.mac) { throw 'Cross-language named-pipe HMAC mismatch' }
            $payload = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($response.payload)) | ConvertFrom-Json
            if ($payload.pid -ne $client.Id -or $payload.sessionId -ne $session -or $payload.gameDirectory -ne $gameDir) { throw 'Receipt identity mismatch' }
        }
        $reader.Dispose(); $server.Dispose()
        if (-not $client.WaitForExit(5000)) { $client.Kill($true); throw 'Test pipe client exceeded its exit timeout' }
        $stdout = $client.StandardOutput.ReadToEnd(); $stderr = $client.StandardError.ReadToEnd()
        if ($client.ExitCode -ne 0) { throw "Pipe client failed: $stderr" }
        Write-Output ($mode + ' named-pipe transport: passed')
    } finally {
        $limit.Dispose(); $server.Dispose(); [Array]::Clear($secret,0,$secret.Length)
        if (-not $client.HasExited) { $client.Kill($true) }
        $client.Dispose()
    }
}
