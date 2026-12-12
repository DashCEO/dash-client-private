$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path (Get-Command java.exe -ErrorAction Stop).Source }
$out = Join-Path $PSScriptRoot 'classes'
New-Item -ItemType Directory -Path $out -Force | Out-Null
& (Join-Path $java 'javac.exe') -encoding UTF-8 -d $out (Join-Path $repo 'src\client\java\com\dash\client\client\helper\CooldownTracker.java') (Join-Path $PSScriptRoot 'CooldownTrackerTest.java')
if ($LASTEXITCODE -ne 0) { throw 'CooldownTracker test compilation failed' }
& (Join-Path $java 'java.exe') -cp $out CooldownTrackerTest
if ($LASTEXITCODE -ne 0) { throw 'CooldownTracker tests failed' }
$classpathFile = Join-Path $PSScriptRoot 'classpath.txt'
if (Test-Path -LiteralPath $classpathFile) {
    $cp = (Get-Content -LiteralPath $classpathFile -Raw).Trim().Replace('\', '/')
    $output = $out.Replace('\', '/')
    $source = (Join-Path $PSScriptRoot 'HelperConfigTest.java').Replace('\', '/')
    $compileArgs = Join-Path $PSScriptRoot 'compile.args'
    [IO.File]::WriteAllText($compileArgs, "-encoding`nUTF-8`n-cp`n`"$cp`"`n-d`n`"$output`"`n`"$source`"", [Text.UTF8Encoding]::new($false))
    & (Join-Path $java 'javac.exe') ('@' + $compileArgs)
    if ($LASTEXITCODE -ne 0) { throw 'HelperConfig test compilation failed' }
    $runArgs = Join-Path $PSScriptRoot 'run.args'
    [IO.File]::WriteAllText($runArgs, "-cp`n`"$output;$cp`"`ncom.dash.client.client.helper.HelperConfigTest", [Text.UTF8Encoding]::new($false))
    & (Join-Path $java 'java.exe') ('@' + $runArgs)
    if ($LASTEXITCODE -ne 0) { throw 'HelperConfig tests failed' }
}
