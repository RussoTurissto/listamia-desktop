param(
    [Parameter(Mandatory)][string]$Launcher,
    [Parameter(Mandatory)][string]$PresentMon,
    [Parameter(Mandatory)][string]$OutputDirectory,
    [switch]$RequestTraceConsent,
    [switch]$SynchronizedResize,
    [ValidateSet("DEFAULT","DIRECT3D","OPENGL")][string]$Renderer="DEFAULT"
)
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force $OutputDirectory | Out-Null
Add-Type -AssemblyName System.Windows.Forms
Add-Type @"
using System;
using System.Runtime.InteropServices;
public class DiaryPointer {
    [StructLayout(LayoutKind.Sequential)] public struct Rect { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out Rect r);
    [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] public static extern void mouse_event(uint flags,int x,int y,uint data,UIntPtr extra);
    [DllImport("user32.dll")] public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr context);
}
"@
[void][DiaryPointer]::SetThreadDpiAwarenessContext([IntPtr](-4))
$cursor = [System.Windows.Forms.Cursor]::Position
$info = [Diagnostics.ProcessStartInfo]::new((Resolve-Path $Launcher))
$info.UseShellExecute = $false
$info.Environment['LOCALAPPDATA'] = Join-Path $OutputDirectory 'profile'
$options=@("-Dskiko.rendering.windows.waitForFrameVsyncOnRedrawImmediately="+$SynchronizedResize.IsPresent.ToString().ToLowerInvariant())
if ($Renderer -ne 'DEFAULT') { $options += "-Dskiko.renderApi=$Renderer" }
$info.Environment['JAVA_TOOL_OPTIONS']=($options -join ' ')
$launcherProcess = [Diagnostics.Process]::Start($info)
$app = $launcherProcess
function Bounds {
    $bounds = New-Object DiaryPointer+Rect
    if (-not [DiaryPointer]::GetWindowRect($app.MainWindowHandle,[ref]$bounds)) { throw 'Window not available' }
    $bounds
}
function Capture([string]$name,[int]$seconds) {
    $csv=Join-Path $OutputDirectory ($name+'.csv')
    $p=[Diagnostics.ProcessStartInfo]::new($PresentMon)
    $p.UseShellExecute=$RequestTraceConsent.IsPresent -and $name -eq 'resize'
    if ($p.UseShellExecute) { $p.Verb='runas'; $p.WindowStyle='Hidden' }
    else { $p.CreateNoWindow=$true }
    foreach($arg in @('--process_id',$app.Id,'--session_name',("Diary"+$app.Id),'--output_file',$csv,'--timed',$seconds,'--terminate_after_timed','--no_console_stats','--v1_metrics')) {
        $p.ArgumentList.Add([string]$arg)
    }
    [Diagnostics.Process]::Start($p)
}
try {
    for ($i=0; $i -lt 100; $i++) {
        $app.Refresh()
        if ($app.HasExited) { throw "Launcher exited: $($app.ExitCode)" }
        if ($app.MainWindowHandle -ne 0) { break }
        if ($i % 5 -eq 0) {
            $child=Get-CimInstance Win32_Process -Filter "ParentProcessId=$($launcherProcess.Id)" |
                Where-Object { $_.ExecutablePath -eq $info.FileName } | Select-Object -First 1
            if ($child) { $app=Get-Process -Id $child.ProcessId }
        }
        Start-Sleep -Milliseconds 150
    }
    $bounds=Bounds
    [void][DiaryPointer]::SetForegroundWindow($app.MainWindowHandle)
    Start-Sleep -Seconds 2
    $app.Refresh()
    $cpu=$app.TotalProcessorTime
    $idleTime=[Diagnostics.Stopwatch]::StartNew()
    $idle=Capture 'idle' 4
    $idle.WaitForExit()
    if ($idleTime.ElapsedMilliseconds -lt 4000) { Start-Sleep -Milliseconds (4000-$idleTime.ElapsedMilliseconds) }
    $idleTime.Stop()
    $app.Refresh()
    "Idle capture exit=$($idle.ExitCode), CPU seconds=$(($app.TotalProcessorTime-$cpu).TotalSeconds) over $($idleTime.Elapsed.TotalSeconds) s, working set MiB=$([math]::Round($app.WorkingSet64/1MB))"
    $x=$bounds.Right-2
    $y=[int](($bounds.Top+$bounds.Bottom)/2)
    $capture=Capture 'resize' 10
    $app.Refresh()
    $busyCpu=$app.TotalProcessorTime
    $busyTime=[Diagnostics.Stopwatch]::StartNew()
    Start-Sleep -Milliseconds 500
    [void][DiaryPointer]::SetForegroundWindow($app.MainWindowHandle)
    if (-not [DiaryPointer]::SetCursorPos($x,$y)) { throw "Windows rejected pointer input" }
    [DiaryPointer]::mouse_event(2,0,0,0,[UIntPtr]::Zero)
    try {
        for ($cycle=0; $cycle -lt 3; $cycle++) {
            for ($step=0; $step -le 80; $step++) {
                [void][DiaryPointer]::SetCursorPos(($x-$step*5),$y)
                Start-Sleep -Milliseconds 10
            }
            $narrow=Bounds
            for ($step=80; $step -ge 0; $step--) {
                [void][DiaryPointer]::SetCursorPos(($x-$step*5),$y)
                Start-Sleep -Milliseconds 10
            }
        }
    } finally { [DiaryPointer]::mouse_event(4,0,0,0,[UIntPtr]::Zero) }
    $busyTime.Stop()
    $app.Refresh()
    "During drag: CPU seconds=$(($app.TotalProcessorTime-$busyCpu).TotalSeconds) over $($busyTime.Elapsed.TotalSeconds) s, working set MiB=$([math]::Round($app.WorkingSet64/1MB))"
    $capture.WaitForExit()
    "Resize capture exit=$($capture.ExitCode), measured right edge travel=$($bounds.Right-$narrow.Right) px"
    if ($bounds.Right-$narrow.Right -lt 300) { throw 'Window border did not follow input. Capture unsuitable for comparison.' }
    if ($capture.ExitCode -ne 0) { throw 'PresentMon capture failed' }
    $all=@(Import-Csv (Join-Path $OutputDirectory 'resize.csv'))
    $shown=@($all | Where-Object { $_.Dropped -eq '0' })
    "Presents=$($all.Count), displayed=$($shown.Count), positive render samples=$(@($all | Where-Object { [double]$_.msGPUActive -gt 0 }).Count)"
    $frames=@($shown | Where-Object { [double]$_.MsBetweenDisplayChange -gt 0 } |
        ForEach-Object { [double]$_.MsBetweenDisplayChange } | Sort-Object)
    if ($frames.Count -lt 30) { throw 'Insufficient displayed-frame samples' }
    foreach($p in @(50,95,99)) { "p$p = $($frames[[int][math]::Ceiling($frames.Count*$p/100)-1]) ms" }
    "Displayed intervals = $($frames.Count)"
} finally {
    [System.Windows.Forms.Cursor]::Position=$cursor
    if (-not $app.HasExited) { $app.Kill(); $app.WaitForExit() }
    $app.Dispose()
    $launcherProcess.Dispose()
}
