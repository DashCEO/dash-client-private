$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$bin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path (Get-Command javac.exe -ErrorAction Stop).Source }
$cp = (Get-Content -LiteralPath "$repo/validation/helper/classpath.txt" -Raw).Trim().Replace('\','/')
$cp = ("$repo/build/classes/java/main;$repo/build/resources/main;" + $cp).Replace('\','/')
$testDir = (Join-Path $repo 'build/config-validation').Replace('\','/')
[IO.Directory]::CreateDirectory($testDir) | Out-Null
$source = (Join-Path $PSScriptRoot 'ConfigLifetimeTest.java').Replace('\','/')
$utf8 = [Text.UTF8Encoding]::new($false)
[IO.File]::WriteAllLines("$testDir/test.args",@('-encoding','UTF-8','--release','21','-cp',('"'+$cp+'"'),'-d',('"'+$testDir+'"'),('"'+$source+'"')), $utf8)
& "$bin/javac.exe" ('@'+$testDir+'/test.args')
if ($LASTEXITCODE) { throw 'Config test compilation failed' }
[IO.File]::WriteAllLines("$testDir/run.args",@('-cp',('"'+$testDir+';'+$cp+'"'),'com.dash.client.client.ConfigLifetimeTest'), $utf8)
& "$bin/java.exe" ('@'+$testDir+'/run.args')
if ($LASTEXITCODE) { throw 'Config test failed' }
