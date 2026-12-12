$ErrorActionPreference = 'Stop'
$java = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot\bin'
$classes = Join-Path $PSScriptRoot 'classes'
& (Join-Path $java 'javac.exe') -d $classes (Join-Path $PSScriptRoot 'PipeCancelProbe.java')
if ($LASTEXITCODE -ne 0) { throw 'Probe compile failed' }
foreach ($mode in @('channel','interrupt','async')) {
    $name = 'DashClient.CancelProbe.' + [Guid]::NewGuid().ToString('N')
    $server = [IO.Pipes.NamedPipeServerStream]::new($name,[IO.Pipes.PipeDirection]::InOut,1,[IO.Pipes.PipeTransmissionMode]::Byte,
        ([IO.Pipes.PipeOptions]::Asynchronous -bor [IO.Pipes.PipeOptions]::CurrentUserOnly))
    $start = [Diagnostics.ProcessStartInfo]::new((Join-Path $java 'java.exe'))
    foreach ($argument in @('-cp',$classes,'PipeCancelProbe',('\\.\pipe\'+$name),$mode)) { $start.ArgumentList.Add($argument) }
    $start.UseShellExecute=$false; $start.CreateNoWindow=$true; $start.WindowStyle=[Diagnostics.ProcessWindowStyle]::Hidden
    $start.RedirectStandardOutput=$true; $start.RedirectStandardError=$true
    $client = [Diagnostics.Process]::Start($start)
    try {
        if (-not $server.WaitForConnectionAsync().Wait(3000)) { throw 'Probe did not connect' }
        $exited = $client.WaitForExit(4000)
        if (-not $exited) { $client.Kill($true); $client.WaitForExit() }
        [PSCustomObject]@{Mode=$mode;BoundedExit=$exited;Output=$client.StandardOutput.ReadToEnd();Error=$client.StandardError.ReadToEnd()}
    } finally { $server.Dispose(); if (-not $client.HasExited) { $client.Kill($true) }; $client.Dispose() }
}
