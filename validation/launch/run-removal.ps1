param(
    [Parameter(Mandatory=$true)][string]$Bundle,
    [Parameter(Mandatory=$true)][string]$Java,
    [Parameter(Mandatory=$true)][string]$Gson
)
$ErrorActionPreference = 'Stop'
$Bundle = (Resolve-Path -LiteralPath $Bundle).Path
$exe = Join-Path $Bundle 'DashClientLoader.exe'
$artifacts = Join-Path $Bundle 'SignedRuntime'
$manifest = Get-Content -Raw -Encoding UTF8 -LiteralPath (Join-Path $artifacts 'dash-release.json') | ConvertFrom-Json
$runtime = Join-Path $artifacts $manifest.runtime.file
$native = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..\loader\build-mingw\dash_release_smoke.exe')).Path
$probeSource = Join-Path $PSScriptRoot 'ControlProbe.java'
$sandbox = Join-Path ([IO.Path]::GetTempPath()) ('dash-qa ' + [guid]::NewGuid().ToString('N'))
$utf8 = [Text.UTF8Encoding]::new($false)
function Write-Fixture([string]$Path, [string]$Text) {
    if (!$Path.StartsWith($sandbox + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'Path outside new sandbox' }
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($Path)) | Out-Null
    [IO.File]::WriteAllText($Path, $Text, $utf8)
}
function Wait-Condition([scriptblock]$Test, [string]$What) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while (!(& $Test)) {
        if ($timer.Elapsed.TotalSeconds -gt 40) { throw "Timeout: $What ($sandbox)" }
        Start-Sleep -Milliseconds 100
    }
}
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public static class DashWindowQA {
    delegate bool Visitor(IntPtr hwnd, IntPtr unused);
    [DllImport("user32.dll")] static extern bool EnumWindows(Visitor cb, IntPtr unused);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr hwnd, out uint pid);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern int GetClassName(IntPtr hwnd, StringBuilder text, int length);
    [DllImport("user32.dll")] static extern IntPtr GetDlgItem(IntPtr hwnd, int id);
    [DllImport("user32.dll")] public static extern bool IsWindowEnabled(IntPtr hwnd);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)] static extern IntPtr SendMessageTimeout(IntPtr hwnd, uint id, IntPtr w, StringBuilder l, uint flags, uint ms, out IntPtr result);
    [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr hwnd, uint msg, IntPtr w, IntPtr l);
    public static IntPtr Window(uint pid) {
        IntPtr window = IntPtr.Zero;
        EnumWindows((h,unused) => {
            uint owner;
            GetWindowThreadProcessId(h, out owner);
            if (owner != pid) return true;
            var name = new StringBuilder(128);
            GetClassName(h,name,name.Capacity);
            if (name.ToString() != "DashClientLoaderWindow") return true;
            window = h;
            return false;
        }, IntPtr.Zero);
        return window;
    }
    public static IntPtr Primary(uint pid) { return GetDlgItem(Window(pid),101); }
    public static string Caption(IntPtr button) {
        if (button == IntPtr.Zero) return "";
        var caption = new StringBuilder(128);
        IntPtr unused;
        SendMessageTimeout(button, 13, (IntPtr)caption.Capacity, caption, 2, 2000, out unused);
        return caption.ToString();
    }
}
'@

if (Test-Path -LiteralPath $sandbox) { throw 'Expected a fresh test directory' }
& $native $artifacts $sandbox
if ($LASTEXITCODE -ne 0) { throw 'Signed installation failed' }
$root = (Get-ChildItem -LiteralPath $sandbox -Directory -Filter 'actual-release-*' | Select-Object -First 1).FullName
$game = Join-Path $root 'Minecraft-instance'
$data = Join-Path $root 'Loader'
$jar = Join-Path $game 'mods\dash-client.jar'
$pause = Join-Path $game '.dash-loader\pause.json'
$remove = Join-Path $game '.dash-loader\remove.json'
$id = 'fabric-loader-0.19.5-1.21.11'
Write-Fixture "$game\versions\1.21.11\1.21.11.json" '{"id":"1.21.11","javaVersion":{"majorVersion":21}}'
Write-Fixture "$game\versions\$id\$id.json" (@{id=$id;inheritsFrom='1.21.11';mainClass='net.fabricmc.loader.impl.launch.knot.KnotClient'} | ConvertTo-Json)
Write-Fixture "$data\settings.json" (@{schema=1;instanceDir=$game;metadataRoot=$game;versionId=$id;manualLaunch=$true;javaPath=$Java} | ConvertTo-Json)
# The signed bundle was checked by dash_release_smoke. Reject any older
# public release during a pre-publication reinstall of this exact fixture.
$digest = (Get-FileHash -LiteralPath (Join-Path $artifacts 'dash-release.json')).Hash.ToLowerInvariant()
Write-Fixture "$data\trusted-release-state.json" (@{schema=1;sequence=$manifest.releaseSequence;version=$manifest.version;manifestSha256=$digest} | ConvertTo-Json)
Write-Fixture "$game\control-qa" 'Isolated Loader window fixture'
Write-Fixture "$game\mods\other.jar" 'third party fixture'
Write-Fixture "$game\config\dash-client.json" 'preserve settings'
Write-Fixture "$game\logs\latest.log" 'preserve game log'
$others = @{}
Get-ChildItem -LiteralPath "$game\mods","$game\config","$game\logs" -File | Where-Object FullName -ne $jar | ForEach-Object {
    $others[$_.FullName] = (Get-FileHash -LiteralPath $_.FullName).Hash
}
function Assert-Preserved {
    foreach ($path in $others.Keys) {
        if ((Get-FileHash -LiteralPath $path).Hash -ne $others[$path]) { throw "Unexpected change in $path" }
    }
}
function Start-TestLoader {
    $script:loader = Start-Process -FilePath $exe -ArgumentList ('--data-dir "' + $data + '"') -WindowStyle Hidden -PassThru
    Wait-Condition { [DashWindowQA]::Primary($loader.Id) -ne [IntPtr]::Zero } 'Loader window'
}
function Close-TestLoader {
    if ($loader -and !$loader.HasExited) {
        $hwnd = [DashWindowQA]::Window($loader.Id)
        if ($hwnd -eq [IntPtr]::Zero -or ![DashWindowQA]::PostMessage($hwnd,0x10,[IntPtr]::Zero,[IntPtr]::Zero)) { throw 'Could not close test window normally' }
        if (!$loader.WaitForExit(15000) -or $loader.ExitCode -ne 0) { throw 'Loader did not exit normally' }
    }
}
$installLabel = 'Встановити DashClient знову'
$launchLabel = 'Запустити DashClient'
function Wait-Ready([string]$Label) {
    Wait-Condition {
        $button = [DashWindowQA]::Primary($loader.Id)
        [DashWindowQA]::IsWindowEnabled($button) -and [DashWindowQA]::Caption($button) -eq $Label
    } $Label
}
try {
    $probe = Start-Process -FilePath $Java -ArgumentList ('-cp "' + $runtime + ';' + $Gson + '" "' + $probeSource + '" "' + $game + '"') -WindowStyle Hidden -PassThru -RedirectStandardOutput "$root\probe.log" -RedirectStandardError "$root\probe.err"
    Wait-Condition { Test-Path -LiteralPath $pause } 'real Java pause'
    Start-TestLoader
    Wait-Condition { !(Test-Path -LiteralPath $pause) } 'C++ authenticated pause'
    if (!(Test-Path -LiteralPath $jar) -or (Test-Path -LiteralPath $remove)) { throw 'Pause alone requested removal' }
    Close-TestLoader
    Write-Fixture "$game\confirm-qa" 'confirmed in fixture'
    Wait-Condition { Test-Path -LiteralPath $remove } 'queued confirmation while Loader closed'
    $lock = [IO.File]::Open($jar,'Open','Read','Read')
    try {
        Start-TestLoader
        Start-Sleep -Seconds 4
        if ($probe.HasExited -or $loader.HasExited -or !(Test-Path -LiteralPath $jar) -or !(Test-Path -LiteralPath $remove) -or [DashWindowQA]::IsWindowEnabled([DashWindowQA]::Primary($loader.Id))) { throw 'Live file lock was not respected' }
        Assert-Preserved
    } finally { $lock.Dispose() }
    Wait-Condition {
        $button = [DashWindowQA]::Primary($loader.Id)
        !(Test-Path -LiteralPath $jar) -and !(Test-Path -LiteralPath $remove) -and
            [DashWindowQA]::Caption($button) -eq $installLabel -and ![DashWindowQA]::IsWindowEnabled($button)
    } 'unlocked installation removed before JVM exit, reinstall disabled'
    if ($probe.HasExited -or $loader.HasExited) { throw 'Removal did not complete while both processes were running' }
    Assert-Preserved
    Write-Output 'PASS production control code, pause, closed Loader, locked JAR retained then removed while same Java probe still running'
    Write-Fixture "$game\exit-qa" 'finish'
    if (!$probe.WaitForExit(15000) -or $probe.ExitCode -ne 0) { throw 'Java did not exit normally' }
    Wait-Ready $installLabel
    foreach ($iteration in 1,2) {
        Close-TestLoader
        Start-TestLoader
        Wait-Ready $installLabel
        if (Test-Path -LiteralPath $jar) { throw 'Automatic reinstall detected' }
    }
    $button = [DashWindowQA]::Primary($loader.Id)
    if (![DashWindowQA]::PostMessage($button,0xF5,[IntPtr]::Zero,[IntPtr]::Zero)) { throw 'BM_CLICK failed' }
    Wait-Ready $launchLabel
    if ((Get-FileHash -LiteralPath $jar).Hash -ne $manifest.runtime.sha256) { throw 'Reinstalled JAR hash mismatch' }
    if (Test-Path -LiteralPath "$game\.dash-loader\launch-session.json") { throw 'Reinstallation tried to launch the game' }
    Assert-Preserved
    Write-Output "PASS two Loader restarts, explicit Reinstall button, verified JAR, $($others.Count) unrelated files unchanged"
    Write-Output $sandbox
} finally {
    if ($probe -and !$probe.HasExited) { Write-Fixture "$game\exit-qa" 'finish fixture' }
    Close-TestLoader
}
