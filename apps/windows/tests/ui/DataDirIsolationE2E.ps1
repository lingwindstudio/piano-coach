<#
.SYNOPSIS
  Real-mode data isolation: with PIANOCOACH_DATA_DIR set, the published app writes only under that folder.
.DESCRIPTION
  Starts PianoCoach.exe in real mode (no fake piano, no test-only folder overrides) with PIANOCOACH_DATA_DIR pointing at a
  scratch folder, presses Home › Continue, waits until the score is loaded and practice started, then closes it. Checks:
    1. The startup log line is in DATA_DIR\logs and names this process id, the data folder and (with -Build) the build.
    2. Nothing under the real per-user folders %LOCALAPPDATA%\PianoCoach and %APPDATA%\PianoCoach was created or changed
       (resolved as known folders, which the app uses; environment variables cannot redirect them).
  Run it where no other Piano Coach uses the default data folder at the same time (CI, or with the app closed).
.EXAMPLE
  pwsh apps/windows/tests/ui/DataDirIsolationE2E.ps1 -App out/PianoCoach/PianoCoach.exe -Build b612
#>
param(
    [Parameter(Mandatory)][string]$App,
    [string]$Build = ''
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
$AE = [System.Windows.Automation.AutomationElement]

function Check([bool]$Ok, [string]$What) {
    if (-not $Ok) { throw "FAILED: $What" }
    Write-Host "ok - $What"
}

function Wait-Until([scriptblock]$Condition, [int]$Seconds, [string]$What) {
    $until = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $until) {
        $r = & $Condition
        if ($r) { return $r }
        Start-Sleep -Milliseconds 250
    }
    throw "Timed out waiting for $What"
}

# Every file under the real per-user Piano Coach folders, with its size and last write time.
$userDirs = @(
    (Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'PianoCoach'),
    (Join-Path ([Environment]::GetFolderPath('ApplicationData')) 'PianoCoach')
)
function Snapshot {
    foreach ($dir in $userDirs) {
        if (Test-Path $dir) {
            "$dir (folder)"
            Get-ChildItem $dir -Recurse -Force -File | ForEach-Object { "$($_.FullName) $($_.Length) $($_.LastWriteTimeUtc.Ticks)" }
        }
    }
}

$work = Join-Path ([IO.Path]::GetTempPath()) "pianocoach-isolation-$PID"
$data = Join-Path $work 'data'
New-Item -ItemType Directory -Force $work | Out-Null
$before = @(Snapshot)

$start = [Diagnostics.ProcessStartInfo]::new((Resolve-Path $App).Path)
$start.UseShellExecute = $false
$start.WorkingDirectory = Split-Path $start.FileName
$start.Environment['PIANOCOACH_DATA_DIR'] = $data
foreach ($key in @('PIANOCOACH_FAKE_PIANO', 'PIANOCOACH_HISTORY_DIR', 'PIANOCOACH_SCORES_DIR', 'PIANOCOACH_SLOW_LOAD', 'PIANOCOACH_THEME')) {
    [void]$start.Environment.Remove($key)
}
$proc = [Diagnostics.Process]::Start($start)
try {
    $window = Wait-Until { $proc.Refresh(); if ($proc.MainWindowHandle -ne [IntPtr]::Zero) { $AE::FromHandle($proc.MainWindowHandle) } } 60 'the app window'
    $logText = { Get-ChildItem (Join-Path $data 'logs') -Filter 'app-*.log' -ErrorAction SilentlyContinue | Get-Content -Raw }
    # Home › Continue loads the last (first: the default) piece and starts practising it, so the app writes its usual data.
    $continue = Wait-Until { $window.FindFirst('Descendants', [System.Windows.Automation.PropertyCondition]::new($AE::AutomationIdProperty, 'HomeContinue')) } 60 'Home › Continue'
    $continue.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    $log = Wait-Until { $t = & $logText; if ($t -match 'Loaded score') { $t } } 90 'the first score to load (logged in DATA_DIR)'
    $line = ($log -split "`n" | Where-Object { $_ -match 'Piano Coach .* starting' } | Select-Object -First 1)
    Check ([bool]$line) "the startup line is logged in DATA_DIR\logs: $line"
    Check ($line -match "pid $($proc.Id),") "the startup line names this process (pid $($proc.Id))"
    Check ($line.Contains("data $([IO.Path]::GetFullPath($data)),")) "the startup line names the data folder"
    if ($Build) { Check ($line -match "\+$([regex]::Escape($Build))[. ]") "the startup line names build $Build" }

    $window.GetCurrentPattern([System.Windows.Automation.WindowPattern]::Pattern).Close()
    if (-not $proc.WaitForExit(15000)) {
        $closeAnyway = $window.FindFirst('Descendants', [System.Windows.Automation.PropertyCondition]::new($AE::NameProperty, 'Close anyway'))
        if ($closeAnyway) { $closeAnyway.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() }
    }
    Check ($proc.WaitForExit(15000)) 'the app closed'

    $after = @(Snapshot)
    $changed = @(Compare-Object $before $after | ForEach-Object { "$($_.SideIndicator) $($_.InputObject)" })
    Check ($changed.Count -eq 0) "nothing under $($userDirs -join ' or ') was created or changed`n$($changed -join "`n")"
    Write-Host 'Data isolation: all checks passed.'
}
finally {
    if (-not $proc.HasExited) { Stop-Process -Id $proc.Id }
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
