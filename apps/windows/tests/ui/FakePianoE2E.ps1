<#
.SYNOPSIS
  End-to-end check of the published app with the fake piano (no MIDI hardware, no sound), driven by UI Automation.
.DESCRIPTION
  Starts PianoCoach.exe with PIANOCOACH_FAKE_PIANO=1 and checks, on the bundled default score:
    1. Find devices lists only the fake pianos (no USB/Bluetooth scan).
    2. "Fake piano" plays the section with one wrong note in pass 1, then clean passes: the report shows the goal
       reached and the wrong note.
    3. Demo while it is connected: the fake piano receives the demo's MIDI messages.
    4. "Fake piano, drops after playing": the "Piano disconnected" notice appears.
    5. Connecting again works.
    6. Import… through the system file picker: a non-MusicXML file shows an error; a compressed .mxl (container.xml
       rootfile) is imported, listed and loaded; Delete removes it again (list and disk). Imported scores go to a scratch
       folder of this run (PIANOCOACH_SCORES_DIR, honoured only in test mode), never the user's own scores.
    6c. From image/PDF… with a fake Audiveris (AUDIVERIS): progress, the proof-read review with title/level/tags, the
       catalog sidecar, the fixes in the Import menu, reload after an outside edit and re-import after a new Audiveris export.
    7. Tempo mode at 80% with one early, one late and one missed event and one wrong note.
    8. History: the finished wait and tempo sessions are listed and saved (PIANOCOACH_HISTORY_DIR, a scratch folder of
       this run, test mode only); Delete removes one, which stays removed after restarting the app; Clear all empties
       the list and the file.
    9. Profiles (W16, W23): Settings › Profiles adds a plain profile (no kid or parent mode); the picker switches to it; it sees
       the same app; it practises on the fake piano and gets stars in the result line; the history is saved to its file
       only; switching back shows none of its sessions; Profiles shows each profile's practice; a profile is renamed and
       deleted (second click); after a restart (in the dark theme) the app starts on the picker.
   10. Note reading drill (W38): a set left early keeps nothing; "Fake piano, reads notes" answers a short set (one miss,
       then right) that climbs to Bass; Again starts at Bass; the summary, Home and 记录 show the saved set, which is the profile's only.
   11. Finding keys (W39): "Fake piano, finds keys" answers a short set of named keys in large type (one miss, then right)
       that climbs to Black-key groups; Again starts there; the summary, Home and 记录 show it apart from note reading, and
       another profile has none.
   11b. Play it back (W42, docs/ux.md "Play it back"): "Fake piano, plays it back" hears each phrase on its MIDI in, plays
       one wrong key in the first, then every phrase right; each phrase ends with sustain off and All Notes Off; the
       summary, Home and 记录 show the set, and another profile has none.
   12. Takes (W40, docs/ux.md "Record and compare"): the goal-reached practice of step 2 offers its last pass; Play my take
       plays it as "Your take"; Keep stars it; the piece's page lists it under Takes; Export writes a MIDI file
       (PIANOCOACH_EXPORT_DIR, test mode only); Compare plays the take, then the demo.
  Saves a screenshot after each step to -Shots. Exits non-zero on the first failed check.
.EXAMPLE
  pwsh apps/windows/tests/ui/FakePianoE2E.ps1 -App out/PianoCoach/PianoCoach.exe -Shots out/ui-shots
#>
param(
    [Parameter(Mandatory)][string]$App,
    [string]$Shots = (Join-Path ([IO.Path]::GetTempPath()) 'pianocoach-ui')
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Drawing
Add-Type @'
using System; using System.Collections.Generic; using System.Text; using System.Runtime.InteropServices;
public static class PcWin {
  [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr h, IntPtr dc, uint flags);
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
  public struct RECT { public int L, T, R, B; }
  [DllImport("user32.dll")] public static extern uint GetDpiForWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
[DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int cmd);
  [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll", EntryPoint = "GetWindowThreadProcessId")] static extern uint ThreadOf(IntPtr h, out uint pid);
  [DllImport("kernel32.dll")] static extern uint SetThreadExecutionState(uint flags);
  // Asks Windows to keep the system and display from idle sleep while the run lasts (best effort: a failure is ignored). It does
  // not stop a screen saver or policy lock; NeedDesktop catches those.
  public static void KeepAwake() { SetThreadExecutionState(0x80000003 /* CONTINUOUS | SYSTEM_REQUIRED | DISPLAY_REQUIRED */); }
  // Real key presses and clicks go to the lock screen while the session is locked, so a step using them fails here, saying why.
  // A heuristic: it only recognizes the lock screen (LockApp) in front, not every secure desktop.
  public static void NeedDesktop() {
    uint pid; ThreadOf(GetForegroundWindow(), out pid);
    string name = null;
    try { if (pid != 0) name = System.Diagnostics.Process.GetProcessById((int)pid).ProcessName; } catch (ArgumentException) { }
    if (name == "LockApp") throw new InvalidOperationException("The Windows session is locked: this test sends real key presses and mouse clicks, so run it on an unlocked desktop.");
  }
  [DllImport("user32.dll")] static extern void keybd_event(byte vk, byte scan, uint flags, UIntPtr extra);
  // A real key press and release (W17), delivered to the foreground window like typing.
  public static void Tap(char key, int holdMs) {
    NeedDesktop();
    keybd_event((byte)key, 0, 0, UIntPtr.Zero);
    System.Threading.Thread.Sleep(holdMs);
    keybd_event((byte)key, 0, 2 /* KEYEVENTF_KEYUP */, UIntPtr.Zero);
  }
  [DllImport("user32.dll")] static extern uint MapVirtualKeyW(uint code, uint mapType);
  // A letter key as an input method (Chinese Pinyin) hands it on: VK_PROCESSKEY with the physical key's scan code.
  public static void TapIme(char key, int holdMs) {
    NeedDesktop();
    var scan = (byte)MapVirtualKeyW(key, 0 /* MAPVK_VK_TO_VSC */);
    keybd_event(0xE5, scan, 0, UIntPtr.Zero);
    System.Threading.Thread.Sleep(holdMs);
    keybd_event((byte)key, scan, 2 /* KEYEVENTF_KEYUP */, UIntPtr.Zero);
  }
  [DllImport("user32.dll")] static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] static extern void mouse_event(uint flags, int x, int y, uint data, UIntPtr extra);
  // A real left click at a screen point (physical pixels), like a user with a mouse.
  public static void ClickAt(int x, int y) {
    NeedDesktop();
    SetCursorPos(x, y); System.Threading.Thread.Sleep(100);
    mouse_event(2 /* LEFTDOWN */, 0, 0, 0, UIntPtr.Zero); System.Threading.Thread.Sleep(60);
    mouse_event(4 /* LEFTUP */, 0, 0, 0, UIntPtr.Zero);
  }
  [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int w, int cx, uint flags);
  delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc p, IntPtr l);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll")] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern IntPtr GetWindow(IntPtr h, uint cmd);
  // The visible dialog (#32770) of one of the given processes whose owner chain leads to the app window `owner`. Only
  // the picker this app opened qualifies, never another program's dialog on a shared desktop.
  public static IntPtr FindDialog(int[] pids, IntPtr owner) {
    var found = IntPtr.Zero; var set = new HashSet<int>(pids);
    EnumWindows((h, l) => {
      uint pid; GetWindowThreadProcessId(h, out pid);
      var c = new StringBuilder(64); GetClassName(h, c, 64);
      if (set.Contains((int)pid) && c.ToString() == "#32770" && IsWindowVisible(h)) {
        for (var o = GetWindow(h, 4 /* GW_OWNER */); o != IntPtr.Zero; o = GetWindow(o, 4)) {
          if (o == owner) { found = h; return false; }
        }
      }
      return true;
    }, IntPtr.Zero);
    return found;
  }
  delegate bool EnumChild(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool EnumChildWindows(IntPtr p, EnumChild e, IntPtr l);
  [DllImport("user32.dll")] static extern int GetDlgCtrlID(IntPtr h);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern IntPtr SendMessage(IntPtr h, uint m, IntPtr w, string l);
  [DllImport("user32.dll")] static extern IntPtr SendMessage(IntPtr h, uint m, IntPtr w, IntPtr l);
  // Types the path into the dialog's "File name" edit (control 1148) and presses Open (IDOK). UIA cannot drive the
  // picker when PickerHost.exe hosts it, so this uses plain window messages, which are marshalled across processes.
  public static bool PickFile(IntPtr dlg, string path) {
    var edit = IntPtr.Zero; var ok = IntPtr.Zero;
    EnumChildWindows(dlg, (h, l) => {
      var c = new StringBuilder(64); GetClassName(h, c, 64); var id = GetDlgCtrlID(h);
      if (id == 1148 && c.ToString() == "Edit" && edit == IntPtr.Zero) { edit = h; }
      if (id == 1 && c.ToString() == "Button" && ok == IntPtr.Zero) { ok = h; }
      return true;
    }, IntPtr.Zero);
    if (edit == IntPtr.Zero || ok == IntPtr.Zero) { return false; }
    SendMessage(edit, 0x000C /* WM_SETTEXT */, IntPtr.Zero, path);
    SendMessage(dlg, 0x0111 /* WM_COMMAND */, (IntPtr)1 /* IDOK */, ok);
    return true;
  }
}
'@
$AE = [System.Windows.Automation.AutomationElement]
$PC = [System.Windows.Automation.PropertyCondition]
[PcWin]::KeepAwake()
[PcWin]::NeedDesktop()
New-Item -ItemType Directory -Force $Shots | Out-Null

function Wait-Until([scriptblock]$Condition, [int]$Seconds, [string]$What) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        try { $v = & $Condition; if ($v) { return $v } } catch { }
        Start-Sleep -Milliseconds 500
    }
    throw "Timed out after ${Seconds}s waiting for: $What`n  status: $(Text 'DeviceStatus')`n  activity: $(Text 'MidiActivity')`n  progress: $(Text 'ProgressText')"
}
function Find-Once([string]$Id) {
    # FindFirst has been seen to return nothing for an element that is there (a later read finds it), so look a few times.
    for ($i = 0; $i -lt 5; $i++) {
        $e = $script:Window.FindFirst('Descendants', (New-Object $PC ($AE::AutomationIdProperty, $Id)))
        if ($e) { return $e }
        Start-Sleep -Milliseconds 200
    }
}
# The page of the shell (docs/ux.md Navigation) each control is on; hidden pages are not in the UIA tree.
$PageOf = @{}
foreach ($id in 'RefreshButton', 'DeviceBox', 'ConnectButton', 'DisconnectButton', 'DeviceStatus', 'MidiActivity', 'ManageProfilesButton', 'AboutButton') { $PageOf[$id] = 'Settings' }
foreach ($id in 'HistoryList', 'DeleteHistoryButton', 'ClearHistoryButton', 'HistoryStatus', 'RecordsSummary') { $PageOf[$id] = 'Records' }
foreach ($id in 'TodayText', 'HomeContinue', 'DrillHome', 'DrillStart', 'KeysHome', 'KeysStart', 'EarHome', 'EarStart', 'DrillRetry', 'KeysRetry', 'EarRetry', 'ScalesHome', 'ScalesChoose') { $PageOf[$id] = 'Home' }
foreach ($id in 'DrillRecords', 'KeysRecords', 'EarRecords') { $PageOf[$id] = 'Records' }
foreach ($id in 'LibrarySearch', 'LibraryList', 'LibraryCount', 'LibraryOpen', 'LibraryLevel', 'LibrarySort', 'LibraryAdd') { $PageOf[$id] = 'Library' }
foreach ($id in 'SettingsImport', 'SettingsOmrImport', 'ThemeBox', 'ZoomDefaultBox', 'FingeringBox') { $PageOf[$id] = 'Settings' }
foreach ($id in 'NavHome', 'NavLibrary', 'NavRecords', 'NavSettings', 'ProfileButton', 'DevicePill') { $PageOf[$id] = 'Shell' }
foreach ($id in 'RestartButton', 'DemoButton', 'ProgressText', 'ReportText', 'LastResultText', 'KeyMapText', 'FollowButton', 'ScoreScroller',
    'TempoInfo', 'ReportTitle', 'RhythmHint', 'StartButton', 'PauseButton', 'ScoreAttribution', 'VerovioNotices', 'PracticeChip', 'PracticeMore', 'KeyboardToggle', 'ViewMore') { $PageOf[$id] = 'Practice' }
# docs/ux.md practice screen: the settings are in the summary chip's flyout, the score tools in the ⋯ menu, zoom in the view flyout.
foreach ($id in 'ScoreBox', 'HandsBox', 'GoalBox', 'SpeedBox', 'ModeBox', 'TempoBox', 'MetronomeCheck', 'RhythmCheck', 'LadderCheck', 'ChunksCheck', 'HandsInTurnCheck', 'HandsInTurnBox', 'SectionCheck', 'FromBox', 'FromPassBox', 'ToBox',
    'SettingsDone', 'PendingNote') { $PageOf[$id] = 'PracticeSettings' }
foreach ($id in 'ImportItem', 'OmrImportItem', 'QuickFixItem', 'DeleteScoreItem', 'FingeringOffItem', 'FingeringKeyItem', 'FingeringAllItem') { $PageOf[$id] = 'PracticeMenu' }
foreach ($id in 'ZoomResetButton', 'ZoomInButton', 'ZoomOutButton') { $PageOf[$id] = 'PracticeView' }
function Page-Of([string]$Id) { if ($Id -like 'Tag-*' -or $Id -like 'Length-*') { 'Library' } elseif ($Id -like 'ScaleKey-*' -or $Id -eq 'ScalesOctaves') { 'Scales' } else { $PageOf[$Id] } }
function Invoke-Element($e) {
    try { $e.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select() }
    catch { $e.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() }
}
# Shows a page the way a user would: Back out of practice, then the navigation item; practice through 回到练习 or 首页's Continue.
function Open-Flyout([string]$Button) {
    $b = Wait-Until { $e = Find-Once $Button; if ($e -and $e.Current.IsEnabled) { $e } } 15 "$Button enabled"
    try { $b.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern).Expand() }
    catch { $b.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() }
    Start-Sleep -Milliseconds 500
}
# Closes the settings flyout (Done), which resumes a practice it paused.
function Close-Settings {
    $done = Find-Once 'SettingsDone'
    if ($done) { $done.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke(); Start-Sleep -Milliseconds 400 }
}
function Go-Page([string]$Page) {
    if ($Page -in 'PracticeSettings', 'PracticeMenu', 'PracticeView') {
        if (-not (Find-Once 'PracticeChip')) { Go-Page 'Practice' }
        Open-Flyout @{ PracticeSettings = 'PracticeChip'; PracticeMenu = 'PracticeMore'; PracticeView = 'ViewMore' }[$Page]
        return
    }
    if ($Page -eq 'Scales') {
        Click 'ScalesChoose'
        Start-Sleep -Milliseconds 500
        return
    }
    if ($Page -eq 'Practice') {
        $resume = Find-Once 'ResumePractice'
        if ($resume) { $resume.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() }
        else {
            Go-Page 'Home'
            $continue = Wait-Until { $c = Find-Once 'HomeContinue'; if ($c -and $c.Current.IsEnabled) { $c } } 30 'Continue on 首页'
            $continue.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
        }
    }
    else {
        $back = Find-Once 'PracticeBack'
        if ($back) { $back.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke(); Start-Sleep -Milliseconds 300 }
        if ($Page -ne 'Shell') {
            $item = Wait-Until { Find-Once "Nav$Page" } 10 "the $Page navigation item"
            Invoke-Element $item
        }
    }
    Start-Sleep -Milliseconds 500
}
# Finds a control by AutomationId, showing its page first when it is on another one.
function Find([string]$Id) {
    if ((Page-Of $Id) -ne 'PracticeSettings') { Close-Settings }
    $e = Find-Once $Id
    if ($e) { return $e }
    $page = Page-Of $Id
    if ($page) { Go-Page $page; Find-Once $Id }
}
# A tile of the profile picker.
function Find-Pick([string]$Name) {
    $script:Window.FindFirst('Descendants', (New-Object System.Windows.Automation.AndCondition (New-Object $PC ($AE::AutomationIdProperty, 'PickProfile')), (New-Object $PC ($AE::NameProperty, $Name))))
}
# This run's app window, from its process's main window handle (a search of the whole desktop can stall on a window
# that is closing, such as the one of the app before a restart).
function App-Window {
    $proc.Refresh()
    if ($proc.MainWindowHandle -ne [IntPtr]::Zero) { $AE::FromHandle($proc.MainWindowHandle) }
}
function Text([string]$Id) { try { $e = Find $Id; if ($e) { $e.Current.Name } else { '' } } catch { '' } }
function Click([string]$Id) {
    $e = Wait-Until { Find $Id } 15 "button $Id"
    Wait-Until { $e.Current.IsEnabled } 15 "$Id enabled" | Out-Null
    $e.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
}
function Select-Item([string]$Id, [string]$Name) {
    $box = Find $Id
    $expand = $box.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
    $expand.Expand()
    # Find and select together: a virtualized item can be recycled between the two, so try again.
    Wait-Until {
        $found = $box.FindAll('Descendants', (New-Object $PC ($AE::ControlTypeProperty, [System.Windows.Automation.ControlType]::ListItem))) |
            Where-Object { $_.Current.Name -eq $Name } | Select-Object -First 1
        if (-not $found) {
            # A long list (the song library) is virtualized: realize the item the way a scrolling user would.
            $containers = $box.GetCurrentPattern([System.Windows.Automation.ItemContainerPattern]::Pattern)
            $found = $containers.FindItemByProperty($null, $AE::NameProperty, $Name)
            if ($found) { $found.GetCurrentPattern([System.Windows.Automation.VirtualizedItemPattern]::Pattern).Realize() }
        }
        if ($found) {
            try { $found.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select(); $true }
            catch [System.Windows.Automation.ElementNotAvailableException] { $null }
        }
    } 10 "'$Name' in $Id" | Out-Null
    $expand.Collapse()
    Start-Sleep -Milliseconds 800
}
function Select-Device([string]$Name) { Select-Item 'DeviceBox' $Name }
# While the picked device is the connected one, Connect is disabled, says so and names the device; another pick enables it.
function Check-ConnectState([string]$Device, [string]$Other) {
    $b = Find 'ConnectButton'
    $state = Wait-Until { if (-not $b.Current.IsEnabled -and $b.Current.Name -eq 'Connected ✓') { $b.Current.HelpText } } 10 "Connect disabled while $Device is connected"
    Check ($state -eq "Connected to $Device" -and (Find 'DisconnectButton').Current.IsEnabled) "Connect is disabled and names the connected device ($state); Disconnect is enabled"
    Select-Device $Other
    $again = Wait-Until { if ($b.Current.IsEnabled -and $b.Current.Name -eq 'Connect') { $true } } 10 "Connect enabled for $Other"
    Select-Device $Device
    $off = Wait-Until { if (-not $b.Current.IsEnabled) { $true } } 10 "Connect disabled again for $Device"
    Check ($again -and $off) "picking $Other re-enables Connect, picking $Device back disables it"
}
# -Settle waits for the scene to be drawn: UIA sees a panel before its first frame reaches the window, and PrintWindow
# would otherwise capture the previous scene (or black, just after a start).
function Shot([string]$Name, [int]$Settle = 0) {
    if ($Settle) { Start-Sleep -Milliseconds $Settle }
    $h = [IntPtr]$script:Window.Current.NativeWindowHandle
    $r = New-Object PcWin+RECT
    [void][PcWin]::GetWindowRect($h, [ref]$r)
    $bmp = New-Object System.Drawing.Bitmap ($r.R - $r.L), ($r.B - $r.T)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $dc = $g.GetHdc()
    [void][PcWin]::PrintWindow($h, $dc, 2)
    $g.ReleaseHdc($dc)
    $path = Join-Path $Shots "$Name.png"
    $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose(); $bmp.Dispose()
    Write-Host "  screenshot $path"
}
function Check([bool]$Ok, [string]$What) {
    if (-not $Ok) { throw "Check failed: $What`n  status: $(Text 'DeviceStatus')`n  activity: $(Text 'MidiActivity')`n  progress: $(Text 'ProgressText')`n  report: $(Text 'ReportText')" }
    Write-Host "ok - $What"
}
function Find-Name([string]$Name) { $script:Window.FindFirst('Descendants', (New-Object $PC ($AE::NameProperty, $Name))) }
function Score-Items {
    $box = Find 'ScoreBox'
    $expand = $box.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern)
    $expand.Expand()
    Start-Sleep -Milliseconds 500
    $names = @($box.FindAll('Descendants', (New-Object $PC ($AE::ControlTypeProperty, [System.Windows.Automation.ControlType]::ListItem))) |
        ForEach-Object { $_.Current.Name })
    $expand.Collapse()
    Start-Sleep -Milliseconds 300
    return $names
}
function Library-Rows {
    $list = Find 'LibraryList'
    @($list.FindAll('Children', (New-Object $PC ($AE::ControlTypeProperty, [System.Windows.Automation.ControlType]::ListItem))))
}
function History-Items {
    $list = Find 'HistoryList'
    , @($list.FindAll('Descendants', (New-Object $PC ($AE::ControlTypeProperty, [System.Windows.Automation.ControlType]::ListItem))) |
        ForEach-Object { $_.Current.Name })
}
function Saved-History {
    param([string]$Id = 'default')
    $file = Join-Path $historyDir "history-$Id.json"
    , @(if (Test-Path $file) { (Get-Content $file -Raw | ConvertFrom-Json).entries })
}
function Set-Text([string]$Id, [string]$Value) {
    (Wait-Until { Find $Id } 15 "text box $Id").GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).SetValue($Value)
}
# Shows 记录 with the history list (for the screenshots).
function Show-History {
    Find 'HistoryList' | Out-Null
    Start-Sleep -Milliseconds 500
}
# The system file dialog: in-process, or hosted by PickerHost.exe (Windows 11 runs Windows.Storage.Pickers out of process).
# Only this app's process and PickerHost processes started after Import… was clicked, and only a dialog owned by
# this app's window (see FindDialog).
function Find-Picker([int[]]$Before) {
    $hosts = @(Get-Process PickerHost -ErrorAction SilentlyContinue | Where-Object { $Before -notcontains $_.Id } | ForEach-Object Id)
    $h = [PcWin]::FindDialog([int[]](@($proc.Id) + $hosts), [IntPtr]$script:Window.Current.NativeWindowHandle)
    if ($h -ne [IntPtr]::Zero) { $h }
}
# Clicks Import… (or an item of its menu, such as From image/PDF…) and picks $Path in the system file dialog.
function Import-File([string]$Path, [string]$MenuItem = '') {
    $before = [int[]]@(Get-Process PickerHost -ErrorAction SilentlyContinue | ForEach-Object Id)
    if ($MenuItem) { Import-Menu | Out-Null; (Wait-Until { Find-Name $MenuItem } 10 "the $MenuItem menu item").GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() }
    else { Click 'ImportItem' }
    $dialog = Wait-Until { Find-Picker $before } 60 'the file picker'
    Wait-Until { [PcWin]::PickFile($dialog, $Path) } 15 'the File name box and Open button' | Out-Null
    Wait-Until { -not (Find-Picker $before) } 15 'the file picker to close' | Out-Null
}
# A MusicXML import asks for the library details (docs/ux.md); adds it under the English title $En (file name titles).
function Accept-Import([string]$En) {
    Wait-Until { Find-Name 'Add score' } 60 'the Add score dialog' | Out-Null
    Set-Text 'OmrTitleZh' ''
    Set-Text 'OmrTitleEn' $En
    Click 'PrimaryButton'
}
function Value([string]$Id) { (Wait-Until { Find $Id } 15 "box $Id").GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value }
# A compressed MusicXML (.mxl): the score is found through META-INF/container.xml, not by its name.
# Opens the practice screen's ⋯ menu (import, image/PDF recognition, the fixes, delete); returns an object whose
# Collapse() closes it with Esc (a button's flyout does not always offer the expand/collapse pattern).
function Import-Menu {
    Close-Settings
    if (-not (Find-Once 'PracticeChip')) { Go-Page 'Practice' }
    Open-Flyout 'PracticeMore'
    Wait-Until { (Find-Once 'ImportItem').Current.IsEnabled } 15 'Import… enabled' | Out-Null
    $menu = [pscustomobject]@{}
    $menu | Add-Member ScriptMethod Collapse {
        [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle)
        [PcWin]::Tap([char]0x1B, 60)
    }
    $menu
}
function New-Mxl([string]$Path, [string]$Xml) {
    Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::Open($Path, 'Create')
    try {
        foreach ($entry in @(
                @('mimetype', 'application/vnd.recordare.musicxml'),
                @('META-INF/container.xml', '<?xml version="1.0" encoding="UTF-8"?><container><rootfiles><rootfile full-path="music/piece.xml" media-type="application/vnd.recordare.musicxml+xml"/></rootfiles></container>'),
                @('music/piece.xml', $Xml))) {
            $w = New-Object System.IO.StreamWriter ($zip.CreateEntry($entry[0]).Open()), (New-Object System.Text.UTF8Encoding $false)
            $w.Write($entry[1]); $w.Dispose()
        }
    }
    finally { $zip.Dispose() }
}

$defaultScore = Get-Content (Join-Path (Split-Path $App) 'Scores\c-major-scale.musicxml') -Raw
$work = Join-Path ([IO.Path]::GetTempPath()) "pianocoach-e2e-$PID"
New-Item -ItemType Directory -Force $work | Out-Null

# Imported scores go to a scratch folder of this run (test mode only), not the user's %LOCALAPPDATA%\PianoCoach\Scores.
$scores = Join-Path $work 'scores'
$env:PIANOCOACH_FAKE_PIANO = '1'
# The note reading drill: a fixed seed (its fake piano rehearses the same prompts) and a 20-second set.
$env:PIANOCOACH_DRILL_SEED = '1'
$env:PIANOCOACH_DRILL_SECONDS = '20'
$env:PIANOCOACH_EAR_PHRASES = '4'
$env:PIANOCOACH_SCORES_DIR = $scores
# Practice history likewise goes to this run's folder (PIANOCOACH_HISTORY_DIR, test mode only).
$historyDir = Join-Path $work 'history'
$env:PIANOCOACH_HISTORY_DIR = $historyDir
$exportDir = Join-Path $work 'exports'
$env:PIANOCOACH_EXPORT_DIR = $exportDir
$env:PIANOCOACH_SLOW_LOAD = 'satie-gymnopedie' # every load of this piece is held 5 s, so the E2E can act during a load
# A stand-in for a checkout of the private lingshf/scores repo (PIANOCOACH_PRIVATE_SCORES): one piece, read in place.
$private = Join-Path $work 'private-scores'
New-Item -ItemType Directory -Force (Join-Path $private 'scores') | Out-Null
Copy-Item (Join-Path (Split-Path $App) 'Scores\twinkle.musicxml') (Join-Path $private 'scores\e2e-private.musicxml')
$privateCatalog = Get-Content (Join-Path (Split-Path $App) 'Library\catalog.json') -Raw -Encoding utf8 | ConvertFrom-Json
$privateCatalog.pieces = @([ordered]@{
        id = 'e2e-private'; title = @{ zh = '私人曲'; en = 'Private Tune'; pinyin = 'si ren qu' }
        composer = @{ zh = '某人'; en = 'Someone'; pinyin = 'mou ren' }; level = 6; tags = @('modern'); key = 'C major'; metre = '4/4'
        tempo = 100; measures = 4; durationSeconds = 10; source = 'private'; file = 'scores/e2e-private.musicxml'
        licence = @{ name = 'All rights reserved (personal copy)'; url = '' }; attribution = 'Someone, Private Tune · personal copy'
    })
$privateCatalog | ConvertTo-Json -Depth 20 | Set-Content (Join-Path $private 'catalog.json') -Encoding utf8
$env:PIANOCOACH_PRIVATE_SCORES = $private
# From image/PDF… runs the real tools/omr/omr.py (shipped with the app) against a fake Audiveris: it reports progress,
# then writes the bundled twinkle.musicxml as the "recognised" score and a stand-in Audiveris book.
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
$python = (Get-Command python -ErrorAction Stop).Source
$shim = Join-Path $work 'fake-audiveris.cmd'
Set-Content $shim "@`"$python`" `"$(Join-Path $repo 'tools\omr\tests\fake_audiveris.py')`" %*" -Encoding ascii
$env:AUDIVERIS = $shim
$env:FAKE_AUDIVERIS = @{
    lines  = @('INFO  [{stem}] Book 100 | 1 sheet in {stem}', 'INFO  [{stem}] StepMonitoring 50 | HEADS', 'INFO  [{stem}] StepMonitoring 50 | SYMBOLS')
    sleep  = 4
    copies = @{ '{stem}.musicxml' = (Join-Path (Split-Path $App) 'Scores\twinkle.musicxml') }
    files  = @{ '{stem}.omr' = 'book' }
    # Like the real Audiveris, a small image (staff lines about 5 pixels apart) is refused: the app enlarges it first.
    min_width = 1500
} | ConvertTo-Json -Compress
$proc = Start-Process -FilePath $App -PassThru
try {
    $script:Window = Wait-Until { App-Window } 60 'the app window'
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 60 'the default score to load' | Out-Null
    # The app log (next to the history; a failure in a UI callback is logged there and shown, not fatal) records the start
    # and the score being loaded, so a crash inside Verovio still names the score.
    $appLog = Get-ChildItem (Join-Path $historyDir 'logs') -Filter 'app-*.log' -ErrorAction SilentlyContinue | Get-Content -Raw
    Check (($appLog -match 'Piano Coach .* starting') -and ($appLog -match 'Loaded score')) "the app log records the start and the score loaded`n$appLog"

    # 1. Test mode lists only fake pianos.
    Click 'RefreshButton'
    Wait-Until { (Text 'DeviceStatus') -like 'Test mode*' } 15 'test-mode device list' | Out-Null
    Check $true 'Find devices lists fake pianos (and the computer keyboard) only, without a USB/Bluetooth scan'

    # 2. Practice with a wrong note until the goal is reached.
    Select-Device 'Fake piano (test)'
    Click 'ConnectButton'
    Wait-Until { (Text 'DeviceStatus') -eq 'Connected: Fake piano (test). The demo plays on the piano.' } 15 'connected' | Out-Null
    Wait-Until { (Text 'MidiActivity') -like 'Receiving:*' } 15 'notes arriving' | Out-Null
    Shot '1-practising'
    # A pause mid-pass holds the fake piano (closed loop): without it the piano plays on while notes are ignored and the
    # rest of the run is wrong notes (the native Clair de lune stall). The log names what paused it.
    Go-Page 'Practice'
    $midPass = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 2*') { $t } } 60 'the second pass'
    (Find 'PauseButton').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { if ((Find-Once 'PauseButton').Current.Name -eq 'Resume') { $true } } 10 'the practice to pause' | Out-Null
    Start-Sleep -Seconds 3
    (Find 'PauseButton').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { if ((Find-Once 'PauseButton').Current.Name -eq 'Pause') { $true } } 10 'the practice to resume' | Out-Null
    Go-Page 'Settings'
    Wait-Until { (Text 'ProgressText') -like 'Finished*' } 180 'the goal to be reached' | Out-Null
    $report = Text 'ReportText'
    Check ($report -match 'goal reached') "report shows the goal reached`n$report"
    Check ($report -match 'pass 1: 1 wrong note') 'report shows the wrong note in pass 1'
    Check ($report -match 'Wrong\s+1\b') 'exactly one wrong note'
    $pauseLog = (Get-ChildItem (Join-Path $historyDir 'logs') -Filter 'app-*.log' | Sort-Object Name | Get-Content -Raw) -join "`n"
    Check ($pauseLog -match 'Practice paused: Pause button' -and $pauseLog -match 'Practice resumed: Pause button') "a pause in $midPass held the fake piano (no extra wrong notes) and the log names it"
    $wait = Wait-Until { (History-Items) | Where-Object { $_ -like '* · Wait · goal reached*1 wrong*' } } 15 'the finished session in the history'
    Check ($true) "the finished wait session is in the history list: $wait"
    Shot '2-goal-reached'
    Check-ConnectState 'Fake piano (test)' 'Computer keyboard (QWERTY)'

    # W24 (docs/ux.md practice screen): a finished practice opens its report over the score; P8 lists the measures with
    # the most mistakes and R10 Practise these measures practises them with one more measure on each side.
    Go-Page 'Practice'
    $title = Wait-Until { $t = Text 'ReportTitle'; if ($t -like '*Practice complete*') { $t } } 10 'the report'
    Check ([bool]$title -and (Find-Once 'ReportMeasures')) "a finished practice shows its report and offers its measures with mistakes ($title)"
    $hot = Text 'ReportHotspotList'
    $worst = if ($hot -match '^m\. (\d+) · 1$') { [int]$Matches[1] } else { 0 }
    Check ($worst -ge 1) "the report lists the one measure with a mistake as R10 'm. N · count' ($hot)"
    $tint = (Find 'ScoreScroller').Current.HelpText
    Check ($tint -match '; 1 measures tinted') "the report tints the hotspot measure on the score ($tint)"
    Shot 'w24-report' 800
    # 12. Takes: the last pass is kept as a take; the report plays it back, keeps it, and the piece's page lists, exports and compares it.
    Wait-Until { Find-Once 'ReportPlayTake' } 20 'the take of the last pass on the report' | Out-Null
    Click 'ReportPlayTake'
    $playing = Wait-Until { if ((Text 'LastResultText') -eq 'Your take') { $true } } 15 'the take to play'
    Check $playing 'Play my take plays the last pass as "Your take"'
    Shot '12-take-playing'
    Wait-Until { Find-Once 'ReportKeep' } 120 'the report again after the take' | Out-Null
    Click 'ReportKeep'
    $kept = Wait-Until { $k = Find-Once 'ReportKeep'; if ($k -and $k.Current.Name -eq 'Kept') { $true } } 15 'the take to be kept'
    $takeFiles = @(Get-ChildItem $historyDir -Recurse -Filter '*.json' | Where-Object { $_.Directory.Name -like 'takes-*' })
    Check ($kept -and $takeFiles.Count -eq 1 -and ((Get-Content $takeFiles[0].FullName -Raw) -match '"kept":\s*true')) "Keep stars the take and saves it in the profile's takes ($($takeFiles.FullName -join ', '))"
    Click 'PracticeBack'
    $row = Wait-Until { $t = (Find-Once 'Take-0'); if ($t -and $t.Current.Name -like '★ *') { $t.Current.Name } } 15 'the kept take on the piece page'
    # Each of the 4 passes is a take, newest (the kept last pass) first.
    Check ($row -like '* · whole piece · both hands · Wait · 100% · *' -and (Find-Once 'Take-3') -and -not (Find-Once 'Take-4') -and -not (Find-Once 'DetailTakesEmpty')) "the piece page lists the 4 passes under Takes, the kept one first: $row"
    Shot '12-takes' 800
    Click 'TakeExport-0'
    $mid = Wait-Until { Get-ChildItem $exportDir -Filter '*.mid' -ErrorAction SilentlyContinue | Select-Object -First 1 } 15 'the exported take'
    $head = [IO.File]::ReadAllBytes($mid.FullName)[0..3]
    Check ([Text.Encoding]::ASCII.GetString([byte[]]$head) -eq 'MThd') "Export writes the take as a MIDI file: $($mid.Name)"
    # Close the Exported notice like a user, so the score is back where later steps click it.
    $close = Find-Once 'Notice' | ForEach-Object { $_.FindFirst('Descendants', (New-Object $PC ($AE::NameProperty, 'Close'))) }
    if ($close) { $close.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke() }
    Wait-Until { -not (Find-Name 'Exported') } 10 'the Exported notice to close' | Out-Null
    Click 'TakeCompare-0'
    Wait-Until { if ((Text 'LastResultText') -eq 'Your take') { $true } } 15 'Compare to play the take' | Out-Null
    Wait-Until { if ((Text 'LastResultText') -eq 'Demo') { $true } } 120 'Compare to play the demo after the take' | Out-Null
    Check $true 'Compare plays the take, then the demo'
    Click 'DemoButton'
    Wait-Until { Find-Once 'ReportMeasures' } 30 'the report after Compare is stopped' | Out-Null
    Click 'ReportMeasures'
    $chip = Wait-Until { $t = Text 'PracticeChip'; if ($t -like '*小节*') { $t } } 15 'the section of the mistakes'
    $from = [Math]::Max(1, $worst - 1)
    Check (-not (Find-Once 'ReportTitle') -and ($chip -like "*第 $from–$worst 小节*" -or $chip -like "*第 $from–$($worst + 1) 小节*")) "Practise these measures closes the report and practises measure $worst with one on each side: $chip"
    $cleared = Wait-Until { $h = (Find 'ScoreScroller').Current.HelpText; if ($h -match '; 0 measures tinted') { $h } } 10 'the tint to clear'
    Check ([bool]$cleared) 'the hotspot tint clears when practice starts'
    (Find 'SectionCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { ((Text 'ProgressText') -like 'Pass 1*') -and ((Text 'PracticeChip') -like '*整首*') } 15 'the whole piece again' | Out-Null
    # Opening the settings chip pauses the practice; closing it resumes.
    Open-Flyout 'PracticeChip'
    $paused = Wait-Until { $p = Find-Once 'PauseButton'; if ($p -and $p.Current.Name -eq 'Resume' -and (Find-Once 'HandsBox')) { $true } } 10 'the practice to pause while the settings are open'
    Check $paused 'opening the settings chip pauses the practice'
    Shot 'w24-settings' 800
    Close-Settings
    $resumed = Wait-Until { if ((Find-Once 'PauseButton').Current.Name -eq 'Pause') { $true } } 10 'the practice to resume'
    Check $resumed 'closing the settings resumes the practice'
    # Layout at 1280×800 with the piano connected: the keyboard is folded away, the score takes at least 75% of the
    # window and at most 8 controls stay on screen.
    $hw = [IntPtr]$script:Window.Current.NativeWindowHandle
    $dpi = [PcWin]::GetDpiForWindow($hw) / 96.0
    $was = New-Object PcWin+RECT; [void][PcWin]::GetWindowRect($hw, [ref]$was)
    [void][PcWin]::SetWindowPos($hw, [IntPtr]::Zero, 0, 0, [int](1280 * $dpi), [int](800 * $dpi), 0x0016)
    Start-Sleep -Milliseconds 1500
    $folded = (Find 'KeyboardToggle').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState -eq 'Off'
    Check $folded 'with a piano connected the on-screen keyboard is folded away'
    $win = $script:Window.Current.BoundingRectangle
    $view = (Find 'ScoreScroller').Current.BoundingRectangle
    $share = ($view.Width * $view.Height) / ($win.Width * $win.Height)
    Check ($share -ge 0.75) "the score takes at least 75% of a 1280x800 window ($([math]::Round($share * 100))%)"
    # M0 #112 R3: the on-screen keyboard (shown without a piano) may take space; one click hides it and gives the 75% back.
    $toggle = (Find 'KeyboardToggle').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern)
    $toggle.Toggle(); Start-Sleep -Milliseconds 1200
    $view = (Find 'ScoreScroller').Current.BoundingRectangle
    $withKeys = ($view.Width * $view.Height) / ($win.Width * $win.Height)
    $toggle.Toggle(); Start-Sleep -Milliseconds 1200
    $view = (Find 'ScoreScroller').Current.BoundingRectangle
    $hidden = ($view.Width * $view.Height) / ($win.Width * $win.Height)
    Check ($withKeys -ge 0.60 -and $hidden -ge 0.75) "with the keyboard shown the score keeps $([math]::Round($withKeys * 100))% (at least 60%); one click hides it: $([math]::Round($hidden * 100))%"
    $persistent = @('PracticeBack', 'PracticeChip', 'PracticeMore', 'PauseButton', 'StartButton', 'RestartButton', 'DemoButton', 'KeyboardToggle', 'ViewMore', 'FollowButton') |
        Where-Object { $e = Find-Once $_; $e -and -not $e.Current.IsOffscreen }
    Check ($persistent.Count -le 8) "at most 8 persistent practice controls: $($persistent -join ', ')"
    Shot 'w24-practice' 800
    # docs/fingering.md: fingering shows Key notes by default; the ⋯ menu and Settings › Display choose Off, Key notes or
    # All, the two stay in step and the choice is saved with the display settings.
    $displayJson = Join-Path $historyDir 'display.json'
    function Menu-Fingering([string]$Id) {
        Go-Page 'PracticeMenu'
        $item = (Find-Once $Id).GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern)
        $state = $item.Current.ToggleState
        if ($state -ne 'On') { $item.Toggle() }
        [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle); [PcWin]::Tap([char]27, 30)
        $state
    }
    function Saved-Fingering([string]$Want) {
        Wait-Until { $j = Get-Content $displayJson -Raw -ErrorAction SilentlyContinue | ConvertFrom-Json; if ($j.fingering -eq $Want) { $true } } 15 "fingering $Want to be saved"
    }
    Go-Page 'PracticeMenu'
    $keyByDefault = (Find-Once 'FingeringKeyItem').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState
    [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle); [PcWin]::Tap([char]27, 30)
    Check ($keyByDefault -eq 'On') 'fingering shows key notes by default'
    Shot 'fingering-key' 1500
    [void](Menu-Fingering 'FingeringOffItem')
    $off = Saved-Fingering 'off'
    Shot 'fingering-off' 1500
    $boxOff = (Find 'FingeringBox').GetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern).Current.GetSelection()[0].Current.Name
    Check ($off -and $boxOff -eq '关 · Off') "the ⋯ menu turns fingering off, saves it and Settings › Display shows it ($boxOff)"
    Select-Item 'FingeringBox' '全部 · All'
    $all = Saved-Fingering 'all'
    Go-Page 'PracticeMenu'
    $menuAll = (Find-Once 'FingeringAllItem').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState
    [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle); [PcWin]::Tap([char]27, 30)
    Check ($all -and $menuAll -eq 'On') 'Settings › Display shows all fingering, saves it and the ⋯ menu follows'
    Shot 'fingering-all' 1500
    [void](Menu-Fingering 'FingeringKeyItem')
    $on = Saved-Fingering 'key'
    Check ([bool]$on) 'the ⋯ menu goes back to key notes and saves it'
    # docs/fingering.md: clicking a note with the mouse offers its finger; the choice is drawn and saved for the piece,
    # and "Use the score's or suggested finger" removes it again.
    # A menu item of this app by AutomationId or name; the flyout's popup may be outside the window's UIA subtree.
    function Find-Flyout([string]$Id, [string]$Name) {
        $c = if ($Id) { New-Object $PC ($AE::AutomationIdProperty, $Id) } else { New-Object $PC ($AE::NameProperty, $Name) }
        $e = $script:Window.FindFirst('Descendants', $c)
        if ($e) { return $e }
        $AE::RootElement.FindFirst('Descendants', (New-Object System.Windows.Automation.AndCondition($c, (New-Object $PC ($AE::ProcessIdProperty, $proc.Id)))))
    }
    function Mouse-Click($e) {
        $r = $e.Current.BoundingRectangle
        [PcWin]::ClickAt([int]($r.X + ($r.Width / 2)), [int]($r.Y + ($r.Height / 2)))
    }
    function Click-FirstNote {
        if (-not (Find-Once 'PracticeChip')) { Go-Page 'Practice' }
        $at = Wait-Until { if ((Find 'ScoreScroller').Current.HelpText -match 'first note at (-?\d+),(-?\d+)') { , @([int]$Matches[1], [int]$Matches[2]) } } 15 'the first note''s position'
        $view = (Find 'ScoreScroller').Current.BoundingRectangle
        [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle); Start-Sleep -Milliseconds 300
        [PcWin]::ClickAt([int]($view.X + ($at[0] * $dpi)), [int]($view.Y + ($at[1] * $dpi)))
        Wait-Until { Find-Flyout 'Finger3' '' } 10 'the finger menu after a mouse click on the first note' | Out-Null
    }
    $fingerFile = Join-Path $historyDir 'fingering.json'
    Click-FirstNote
    Mouse-Click (Find-Flyout 'Finger3' '')
    $saved = Wait-Until { $j = Get-Content $fingerFile -Raw -ErrorAction SilentlyContinue | ConvertFrom-Json; $m = @($j.pieces.'bundled:c-major-scale.musicxml'.PSObject.Properties)[0]; if ($m -and $m.Value.finger -eq 3) { "note $($m.Name) $($m.Value.pitch)" } } 15 'finger 3 to be saved'
    Shot 'fingering-marked' 1500
    Check ([bool]$saved) "a mouse click on the first note offers its fingers; finger 3 is drawn and saved for the piece ($saved)"
    Click-FirstNote
    $three = (Find-Flyout 'Finger3' '').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState
    Mouse-Click (Wait-Until { $r = Find-Flyout '' "Use the score's or suggested finger"; if ($r -and $r.Current.IsEnabled) { $r } } 10 'the reset item enabled')
    # A click while the flyout is still opening can be lost; while the menu is open, click the item again.
    $cleared = Wait-Until {
        $j = Get-Content $fingerFile -Raw | ConvertFrom-Json
        if (@($j.pieces.PSObject.Properties).Count -eq 0) { $true }
        elseif (($r = Find-Flyout '' "Use the score's or suggested finger") -and $r.Current.IsEnabled) { Start-Sleep -Milliseconds 500; Mouse-Click $r }
    } 15 'the mark to be removed'
    Check ($three -eq 'On' -and [bool]$cleared) "the menu shows the note's finger 3 ($three); Use the score's or suggested finger removes the saved mark"
    Start-Sleep -Milliseconds 800
    # Pause the whole-piece practice started above: step 4's piano plays the scale on connecting, which would otherwise
    # complete it and add a fourth history entry.
    (Find 'PauseButton').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { if ((Find-Once 'PauseButton').Current.Name -eq 'Resume') { $true } } 10 'the practice to pause' | Out-Null

    # 3. With a piano connected the demo plays on it (D8/R7): the fake piano records it, ending with All Notes Off.
    # Locally, about 1 run in 8 the button got a second click (from no call of this script) that stops the demo
    # ("Stopped by: Stop listening button"). That case alone is retried once and reported; the count check stays exact.
    $demoRuns = 0
    do {
        $demoRuns++
        Click 'DemoButton'
        $out = Wait-Until { $t = Text 'MidiActivity'; if ($t -match 'fake piano received (\d+) MIDI') { [int]$Matches[1] } } 180 'the demo to finish'
        $why = Text 'MidiActivity'
        $doubled = $why -match 'Stopped by: Stop listening button'
        if ($doubled) { Write-Host "note: the demo was stopped by an extra button click the script did not make ($why); playing it again" }
    } while ($doubled -and $demoRuns -lt 2)
    Check (-not $doubled -and $why -match 'Stopped by: end') "the demo played to its end: $why"
    $expected = 2 * ([regex]::Matches($defaultScore, '<pitch>').Count - [regex]::Matches($defaultScore, '<tie type="stop"').Count)
    Check ($out -eq $expected) "demo-out: the fake piano received $out messages (a note-on and note-off for each of the score's $($expected / 2) notes)"
    Check ($why -match 'MIDI note messages, then 1 Sustain Off and 1 All Notes Off\.') "the demo ended with exactly one Sustain Off (CC64 0) then one All Notes Off (CC123) to the piano (R7.2): $why"
    Shot '3-demo-out'

    # 3a. P2 Listen (D8/R7) plays only the selected hands of the chosen section, from its start, and the score follows it:
    # the right hand of measures 3-4 is 2 of the scale's 4 measures (6000 ms at 80 bpm) and only its notes reach the piano.
    Select-Item 'HandsBox' 'Right'
    (Find 'SectionCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    foreach ($b in @(@('ToBox', 4), @('FromBox', 3))) {
        (Find $b[0]).GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue($b[1])
    }
    # Sample the followed measure on the practice screen only (MidiActivity is on the settings page) until Listen ends.
    # The elements are read directly, from the click on (Find and Text close the settings flyout first, which costs a
    # second per read: the 6 s section could be over before sampling began).
    $followed = [ordered]@{}
    $samples = [System.Collections.Generic.List[string]]::new()
    $scroller = Find 'ScoreScroller'
    $listen = Find 'DemoButton'
    $listen.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { $listen.Current.Name -eq 'Stop listening' } 30 'Listen to play' | Out-Null
    Wait-Until {
        $h = $scroller.Current.HelpText
        $playing = $listen.Current.Name -ne 'Listen'
        $samples.Add("$($listen.Current.Name): $h")
        if ($playing -and $h -match 'measure (\S+) on page') { $followed[$Matches[1]] = 1 }
        -not $playing
    } 60 'the section to be played' | Out-Null
    $why = Wait-Until { $t = Text 'MidiActivity'; if ($t -match 'fake piano received \d+ MIDI') { $t } } 15 'the demo-out count'
    $out = if ($why -match 'fake piano received (\d+) MIDI') { [int]$Matches[1] } else { -1 }
    [xml]$listenXml = $defaultScore
    $sectionNotes = @($listenXml.'score-partwise'.part.measure | Where-Object { $_.number -in '3', '4' } | ForEach-Object { $_.note } |
        Where-Object { $_.pitch -and $_.staff -eq '1' -and -not ($_.tie | Where-Object { $_.type -eq 'stop' }) }).Count
    Check ($out -eq 2 * $sectionNotes -and $why -match 'Stopped by: end' -and $why -match ' of 6000 ms\.') "Listen plays the right hand of measures 3-4 only: $out messages for its $sectionNotes notes ($why)"
    Check ($followed.Count -ge 2) "the score follows the section's measures while it plays ($($followed.Keys -join ', '); samples: $(($samples | ForEach-Object { ($_ -split ';')[0] } | Select-Object -Unique) -join ' | '); $($samples.Count) read))"
    Check ((Text 'DemoButton') -eq 'Listen') 'the button reads Listen again when it ends'
    (Find 'SectionCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Select-Item 'HandsBox' 'Both'

    # 3b. Disconnecting during the demo stops it; the piano gets its held notes released and All Notes Off on closing.
    Click 'DemoButton'
    Wait-Until { (Text 'DemoButton') -match 'Stop listening' } 30 'the second demo to play' | Out-Null
    Start-Sleep -Milliseconds 800
    Click 'DisconnectButton'
    $closing = Wait-Until { $t = Text 'MidiActivity'; if ($t -like 'Disconnected: on closing*') { $t } } 15 'the disconnect'
    Check ($closing -match 'received \d+ MIDI note messages, then [1-9]\d* Sustain Off and [1-9]\d* All Notes Off') "disconnecting mid-demo releases held notes, then sends Sustain Off and All Notes Off to the piano (R7.2): $closing"
    Wait-Until { (Text 'DemoButton') -notmatch 'Stop|Cancel' } 15 'the demo to stop' | Out-Null
    Check $true 'the demo stopped with the disconnect'

    # M0 #112 R2: a demo that ends while the settings are open leaves the practice paused until they close.
    if ((Find 'PauseButton').Current.Name -eq 'Resume') { (Find 'PauseButton').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle() }
    Wait-Until { if ((Find-Once 'PauseButton').Current.Name -eq 'Pause') { $true } } 10 'the practice to run' | Out-Null
    Click 'DemoButton'
    Wait-Until { (Text 'DemoButton') -match 'Stop listening' } 30 'the demo to play' | Out-Null
    Open-Flyout 'PracticeChip'
    Wait-Until { if ((Find-Once 'DemoButton').Current.Name -eq 'Listen') { $true } } 180 'the demo to end with the settings open' | Out-Null
    Start-Sleep -Milliseconds 500
    $held = (Find-Once 'HandsBox') -and (Find-Once 'PauseButton').Current.Name -eq 'Resume'
    Check $held 'a demo that ends while the settings are open leaves the practice paused'
    Close-Settings
    $resumed = Wait-Until { if ((Find-Once 'PauseButton').Current.Name -eq 'Pause') { $true } } 10 'the practice to resume'
    Check $resumed 'closing the settings then resumes the practice'
    if ((Find 'PauseButton').Current.Name -eq 'Pause') { (Find 'PauseButton').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle() }
    Wait-Until { if ((Find-Once 'PauseButton').Current.Name -eq 'Resume') { $true } } 10 'the practice to pause' | Out-Null

    # 4. A dropped connection is reported.
    Select-Device 'Fake piano, drops after playing (test)'
    Click 'ConnectButton'
    Wait-Until { (Text 'DeviceStatus') -like 'Lost connection to Fake piano, drops after playing*' } 180 'the lost device' | Out-Null
    $b = Find 'ConnectButton'
    Check ((Wait-Until { if ($b.Current.IsEnabled -and -not (Find 'DisconnectButton').Current.IsEnabled) { $true } } 10 'Connect enabled after the loss') -eq $true) 'a dropped connection re-enables Connect and disables Disconnect'
    $notice = Wait-Until { $script:Window.FindFirst('Descendants', (New-Object $PC ($AE::NameProperty, 'Piano disconnected'))) } 10 'the Piano disconnected notice'
    Check ($null -ne $notice) 'Piano disconnected notice shown'
    Shot '4-lost'

    # 5. Reconnect, from the notice's Reconnect button (docs/ux.md: a lost piano pauses the practice and offers it).
    Click 'NoticeReconnect'
    Wait-Until { (Text 'DeviceStatus') -like 'Connected: Fake piano, drops after playing*' } 15 'reconnected' | Out-Null
    Check $true 'reconnect after the loss'
    Shot '5-reconnected'

    # 5a. A piano that refuses MIDI from this PC (an unpaired FP-10): the demo is never silent, it plays on the PC and
    # the app says why.
    Select-Device 'Fake piano, refuses MIDI from this PC (test)'
    Click 'ConnectButton'
    $refused = Wait-Until { $t = Text 'DeviceStatus'; if ($t -like 'Connected: Fake piano, refuses MIDI from this PC (test). The demo plays on this PC: it only takes MIDI from a paired PC*') { $t } } 15 'the refusing piano'
    Check ($null -ne $refused) "the refusing piano is connected and the demo goes to the PC: $refused"
    Click 'DemoButton'
    $onPc = Wait-Until { $t = Text 'LastResultText'; if ($t -like 'Playing the piece on this PC*') { $t } } 30 'the demo on the PC'
    $warn = $script:Window.FindFirst('Descendants', (New-Object $PC ($AE::NameProperty, 'Demo plays on this PC')))
    Check ($null -ne $onPc -and $null -ne $warn) "the refused demo plays on this PC with a notice: $onPc"
    Shot '5a-demo-on-pc'
    Click 'DemoButton'
    Wait-Until { (Text 'DemoButton') -eq 'Listen' } 15 'the demo stopped' | Out-Null

    # 5c. A piano that never answers (a Bluetooth connect Windows never completes): Connect says so and Disconnect gives the
    # wait up; a second try times out with an error, and Connect is offered again for the picked device.
    Select-Device 'Fake piano, never answers (test)'
    Click 'ConnectButton'
    $b = Find 'ConnectButton'
    $waiting = Wait-Until { if ($b.Current.Name -eq 'Connecting…' -and -not $b.Current.IsEnabled -and (Find 'DisconnectButton').Current.IsEnabled) { $true } } 10 'the connect to wait'
    Check ($waiting -eq $true) 'while a connect waits, Connect shows Connecting… and Disconnect is enabled'
    # Connecting another device while one waits switches to it; the replaced connect ends without touching the new one.
    Select-Device 'Computer keyboard (QWERTY)'
    Click 'ConnectButton'
    Wait-Until { (Text 'DeviceStatus') -like 'Connected: Computer keyboard (QWERTY).*' } 15 'the switch to the computer keyboard' | Out-Null
    Start-Sleep 11 # past the replaced connect's 10 s limit, had it not been given up
    $status = Text 'DeviceStatus'
    $stale = $script:Window.FindFirst('Descendants', (New-Object $PC ($AE::NameProperty, 'Could not connect to Fake piano, never answers (test)')))
    Check ($status -like 'Connected: Computer keyboard (QWERTY).*' -and $null -eq $stale) "the replaced connect leaves the new connection's status alone: $status"
    Check-ConnectState 'Computer keyboard (QWERTY)' 'Fake piano, never answers (test)'
    Click 'DisconnectButton'
    Select-Device 'Fake piano, never answers (test)'
    Click 'ConnectButton'
    Wait-Until { if ($b.Current.Name -eq 'Connecting…' -and (Find 'DisconnectButton').Current.IsEnabled) { $true } } 10 'the connect to wait again' | Out-Null
    Click 'DisconnectButton'
    $given = Wait-Until { if ($b.Current.Name -eq 'Connect' -and $b.Current.IsEnabled -and -not (Find 'DisconnectButton').Current.IsEnabled) { $true } } 10 'the wait to be given up'
    Check ($given -eq $true) 'Disconnect gives up the waiting connect and Connect is enabled again for the picked device'
    Click 'ConnectButton'
    $timedOut = Wait-Until { $t = Text 'DeviceStatus'; if ($t -like 'Could not connect to Fake piano, never answers (test): * did not answer within 10 seconds*') { $t } } 30 'the connect to time out'
    $again = $b.Current.Name -eq 'Connect' -and $b.Current.IsEnabled -and -not (Find 'DisconnectButton').Current.IsEnabled
    $failed = $script:Window.FindFirst('Descendants', (New-Object $PC ($AE::NameProperty, 'Could not connect to Fake piano, never answers (test)')))
    Check ($null -ne $timedOut -and $again -and $null -ne $failed) "a connect that never finishes times out with an error and Connect is enabled again: $timedOut"
    Shot '5c-connect-timeout'

    # 5b. W17: the computer keyboard as the piano. The right hand of the scale is played with real key presses only
    # (A S D F G H J K = C4–C5), through the same input path and rules as a piano, until the goal is reached.
    Select-Device 'Computer keyboard (QWERTY)'
    Click 'ConnectButton'
    Wait-Until { (Text 'DeviceStatus') -eq 'Connected: Computer keyboard (QWERTY). Play with the letter keys; the demo plays on this PC.' } 15 'the computer keyboard' | Out-Null
    $map = Text 'KeyMapText'
    Check ($map -eq 'Keys: A W S E D F T G Y H U J K = C4–C5 · Z/X octave down/up') "the key map is shown: $map"
    Check-ConnectState 'Computer keyboard (QWERTY)' 'Fake piano (test)'
    Select-Item 'HandsBox' 'Right'
    (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(1)
    Click 'RestartButton'
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 15 'a new right-hand session' | Out-Null
    function Type-Keys([string]$Keys) {
        [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle)
        (Find 'RestartButton').SetFocus()
        Start-Sleep -Milliseconds 300
        foreach ($k in $Keys.ToCharArray()) { [PcWin]::Tap($k, 60); Start-Sleep -Milliseconds 120 }
    }
    Type-Keys 'X'
    $up = Wait-Until { $t = Text 'KeyMapText'; if ($t -like '*C5–C6*') { $t } } 10 'the octave up'
    Type-Keys 'Z'
    Wait-Until { (Text 'KeyMapText') -like '*C4–C5*' } 10 'the octave back down' | Out-Null
    Check $true "X and Z shift the octave up ($up) and back down"
    # M0 #112 R1: settings changed mid-pass never drop the pass. The goal changes in place; other settings wait for the next pass.
    Type-Keys 'ASD'
    $before = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1 in progress*' -and $t -notmatch 'measure 1, beat 1:') { $t } } 10 'a pass in progress'
    $where = ([regex]::Match($before, 'measure \d+.*?beat [\d.]+')).Value
    Open-Flyout 'PracticeChip'
    (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(2)
    Start-Sleep -Milliseconds 300
    Check (-not (Find-Once 'PendingNote')) 'a goal change applies at once'
    Select-Item 'HandsBox' 'Both'
    $pending = Wait-Until { Find-Once 'PendingNote' } 10 'the next-pass note'
    Check ([bool]$pending) "a hands change mid-pass waits for the next pass: $($pending.Current.Name)"
    Select-Item 'HandsBox' 'Right'
    Close-Settings
    $after = Text 'ProgressText'
    Check ($after -like 'Pass 1 in progress · clean streak 0/2*' -and $after -like "*$where*") "the pass keeps its place ($where) with the new goal: $after"
    # W33: once a run has started, its settings are never replaced by saved ones; the ones in use are saved for the piece.
    $kept = @((Get-Content (Join-Path $historyDir 'piece-settings.json') -Raw | ConvertFrom-Json).profiles.PSObject.Properties.Value |
        ForEach-Object { $_.PSObject.Properties.Value } | Where-Object { $_.hands -eq 'Right' })
    $card = (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).Current.Value
    Check ($kept.Count -ge 1 -and $card -eq 2 -and (Text 'ProgressText') -like "Pass 1 in progress*$where*") "the settings changed during a run stay, are saved for the piece ($($kept.Count)) and the run goes on"
    (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(1)
    Click 'RestartButton'
    Wait-Until { (Text 'ProgressText') -like 'Pass 1 in progress · clean streak 0/1 · measure 1, beat 1*' } 15 'a new pass with the new settings' | Out-Null
    Type-Keys 'ASDFGHJKKJHGFDSA'
    Wait-Until { (Text 'ProgressText') -like 'Finished*' } 30 'the keyboard-only piece to be finished' | Out-Null
    $report = Text 'ReportText'
    Check ($report -match 'goal reached' -and $report -notmatch 'wrong note') "a short piece is completed with the computer keyboard only, no wrong notes`n$report"
    Check ((Text 'MidiActivity') -match 'velocity 80\)') "keyboard notes have the fixed velocity: $(Text 'MidiActivity')"
    $sounded = if ((Text 'MidiActivity') -match 'sounded on this PC: (\d+)') { [int]$Matches[1] } else { 0 }
    Check ($sounded -ge 16) "the computer keyboard has no sound of its own, so its notes sound on this PC ($sounded)"
    Shot '5b-computer-keyboard' -Settle 500
    # P10 practise in chunks (R12): the 4-measure scale is m. 1–2, then m. 3–4, then m. 1–4; with goal 1 each step needs one clean pass.
    (Wait-Until { Find 'ChunksCheck' } 15 'the chunks option').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Chunk 1 of 3 · m. 1–2 · Pass 1 in progress · clean streak 0/1 · measure 1, beat 1*' } 15 'chunk step 1' | Out-Null
    # M0 #163 R1 (R12.6): a goal change mid-session waits for the next start; the running chunk keeps its goal.
    Type-Keys 'A'
    Wait-Until { (Text 'ProgressText') -like 'Chunk 1 of 3 · m. 1–2 · Pass 1 in progress · clean streak 0/1 · measure 1, beat 2*' } 10 'a chunk pass in progress' | Out-Null
    (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(2)
    $pending = Wait-Until { Find-Once 'PendingNote' } 10 'the next-start note'
    Check ([bool]$pending) "a goal change in a chunked session waits: $($pending.Current.Name)"
    Close-Settings
    $kept = Text 'ProgressText'
    Check ($kept -like 'Chunk 1 of 3 · m. 1–2 · Pass 1 in progress · clean streak 0/1 · measure 1, beat 2*') "the chunk keeps its goal and place: $kept"
    (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(1)
    Click 'RestartButton'
    Wait-Until { (Text 'ProgressText') -like 'Chunk 1 of 3 · m. 1–2 · Pass 1 in progress · clean streak 0/1 · measure 1, beat 1*' } 15 'a new chunked session' | Out-Null
    Type-Keys 'ASDFGHJK'
    $step2 = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Chunk 2 of 3 · m. 3–4 · Pass 1 in progress*measure 3, beat 1*') { $t } } 15 'chunk step 2'
    Check ([bool]$step2) "a clean pass of m. 1–2 moves on quietly to m. 3–4, the cursor on its first note: $step2 / $(Text 'LastResultText')"
    Type-Keys 'KJHGFDSA'
    $step3 = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Chunk 3 of 3 · m. 1–4 · Pass 1 in progress*measure 1, beat 1*') { $t } } 15 'chunk step 3'
    Check ([bool]$step3) "then the chunks are joined: $step3"
    Shot 'p10-chunks' -Settle 500
    Type-Keys 'ASDFGHJKKJHGFDSA'
    Wait-Until { (Text 'ProgressText') -like 'Chunk 3 of 3 · m. 1–4 · Finished*' } 30 'the chunked session to be finished' | Out-Null
    $chunked = @(Saved-History | Where-Object { $_.chunks })
    Check ($chunked.Count -eq 1 -and $chunked[0].chunks.completed -and $chunked[0].chunks.steps.Count -eq 3 -and $chunked[0].passes -eq 3) "the chunked session is saved with its three steps: $($chunked | ConvertTo-Json -Depth 4 -Compress)"
    (Find 'ChunksCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Pass 1 in progress*' } 15 'wait mode without chunks' | Out-Null
    # P5 hands in turn (R13): right hand, then left hand, then both, over the whole scale; with goal 1 each one-hand stage
    # needs one clean pass. The left hand (C3, G2, F2 G2, C3) is played two octaves down. Turning it on turns chunks off.
    (Find 'ChunksCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    (Find 'HandsInTurnCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    $chunksOff = (Find 'ChunksCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState
    $inTurn = (Wait-Until { Find 'HandsInTurnBox' } 10 'the In turn hands').GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).Current.Value
    Check ($chunksOff -eq 'Off' -and $inTurn -eq 'In turn') "hands in turn turns chunks off ($chunksOff) and shows the hands as $inTurn"
    Wait-Until { (Text 'ProgressText') -like 'Right hand · 1 of 3 · Pass 1 in progress · clean streak 0/1 · measure 1, beat 1: C4' } 15 'the right-hand stage' | Out-Null
    $chip = (Find 'PracticeChip').Current.Name
    Check ($chip -like '*左右手轮流*') "the settings chip says hands in turn: $chip"
    Type-Keys 'ASDFGHJKKJHGFDSA'
    $left = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Left hand · 2 of 3 · Pass 1 in progress · clean streak 0/1 · measure 1, beat 1: C3') { $t } } 15 'the left-hand stage'
    Check ([bool]$left) "a clean right-hand pass moves on quietly to the left hand, the cursor on its first note: $left / $(Text 'LastResultText')"
    Type-Keys 'ZZKGFGKXX'
    $both = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Both hands · 3 of 3 · Pass 1 in progress · clean streak 0/1 · measure 1, beat 1: C3 C4') { $t } } 15 'the both-hands stage'
    Check ([bool]$both) "then both hands: $both"
    Shot 'p5-hands-in-turn' -Settle 500
    (Find 'HandsInTurnCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Pass 1 in progress*' } 15 'wait mode without hands in turn' | Out-Null
    $turned = Wait-Until { $h = @(Saved-History | Where-Object { $_.handsInTurn }); if ($h.Count -eq 1) { $h } } 15 'the stopped hands-in-turn session to be saved'
    $stages = @($turned[0].handsInTurn.stages | ForEach-Object { "$($_.hands):$($_.passes)/$($_.cleanPasses)" }) -join ','
    Check ($turned[0].hands -eq 'Both' -and -not $turned[0].handsInTurn.completed -and $stages -eq 'right:1/1,left:1/1,both:0/0' -and $turned[0].passes -eq 2) "leaving it saves the stages reached with both hands: $stages $(if ($stages -ne 'right:1/1,left:1/1,both:0/0') { $turned | ConvertTo-Json -Depth 5 -Compress })"
    $kept = (Find 'HandsBox').GetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern).Current.GetSelection()[0].Current.Name
    Check ($kept -eq 'Right') "the hands choice is kept while hands in turn is on: $kept"
    Select-Item 'HandsBox' 'Both'
    (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(3)

    # The b592 QWERTY bug: a library piece is practised with real key presses, the way an input method (Chinese Pinyin)
    # hands letters on (ProcessKey + scan code), with the Demo button focused. D is a note then, not the demo shortcut,
    # and no key clicks the focused button; each note sounds on this PC and is matched.
    $scale = (Find 'ScoreBox').GetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern).Current.GetSelection()[0].Current.Name
    Set-Text 'LibrarySearch' 'tigers'
    $row = Wait-Until { $r = @(Library-Rows); if ($r.Count -eq 1) { $r[0] } } 10 "'tigers' to leave one piece"
    $row.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select()
    Click 'LibraryOpen'
    Wait-Until { Find-Once 'DetailStart' } 30 'the Two Tigers detail page' | Out-Null
    Click 'DetailStart'
    Wait-Until { (Text 'ProgressText') -like 'Pass 1 in progress*measure 1, beat 1*' } 60 'Two Tigers to load' | Out-Null
    Select-Item 'HandsBox' 'Right'
    Wait-Until { (Text 'ProgressText') -like '*measure 1, beat 1: C4' } 15 'a right-hand Two Tigers session' | Out-Null
    $soundedBefore = if ((Text 'MidiActivity') -match 'sounded on this PC: (\d+)') { [int]$Matches[1] } else { 0 }
    Go-Page 'Practice'
    [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle)
    (Wait-Until { Find 'DemoButton' } 15 'the Demo button').SetFocus()
    Start-Sleep -Milliseconds 300
    foreach ($k in 'ASDA'.ToCharArray()) { [PcWin]::TapIme($k, 60); Start-Sleep -Milliseconds 150 }
    $tigers = Wait-Until { $t = Text 'ProgressText'; if ($t -like '*measure 2, beat 1*') { $t } } 15 'Two Tigers to move on to measure 2'
    $activity = Text 'MidiActivity'
    $soundedAfter = if ($activity -match 'sounded on this PC: (\d+)') { [int]$Matches[1] } else { 0 }
    Check ([bool]$tigers -and (Text 'LastResultText') -notlike 'Wrong*' -and (Text 'DemoButton') -eq 'Listen') "C D E C typed through an input method are matched, the demo stays off: $tigers"
    Check ($soundedAfter - $soundedBefore -eq 4) "each typed note sounds on this PC ($soundedBefore → $soundedAfter): $activity"
    $inputLog = (Get-ChildItem (Join-Path $historyDir 'logs') -Filter 'app-*.log' | Sort-Object Name | Get-Content -Raw) -join "`n"
    Check ($inputLog -match 'INFO  \[\d+\] Practice started: Frère Jacques \(Two Tigers\)' -and $inputLog -match 'DEBUG \[\d+\] Input \d+: On E4 velocity 80') 'the log has a line per practice start and the input notes at debug level'
    Check ($inputLog -match 'DEBUG \[\d+\] Input method off for computer-keyboard notes') 'the input method is switched off while the computer keyboard plays notes on the practice page'
    Check ($inputLog -notmatch 'DEBUG \[\d+\] Key [A-Z] ') 'letter keys that are not played (typed text) are never written to the log'
    # W37: text typed through the input method into the search box plays nothing; back on the score, restarting from the
    # settings and playing straight after Done (no wait for the closing animation) is matched.
    $typedBefore = if ((Text 'MidiActivity') -match 'sounded on this PC: (\d+)') { [int]$Matches[1] } else { 0 }
    [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle)
    (Find 'LibrarySearch').SetFocus()
    Start-Sleep -Milliseconds 300
    foreach ($k in 'NIHAO'.ToCharArray()) { [PcWin]::TapIme($k, 60); Start-Sleep -Milliseconds 80 }
    Start-Sleep -Milliseconds 500
    $typedAfter = if ((Text 'MidiActivity') -match 'sounded on this PC: (\d+)') { [int]$Matches[1] } else { 0 }
    Check ($typedAfter -eq $typedBefore) "letters typed into the search box play no notes ($typedBefore → $typedAfter)"
    Set-Text 'LibrarySearch' ''
    Go-Page 'PracticeSettings'
    (Find-Once 'RestartButton').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Start-Sleep -Milliseconds 300
    (Find-Once 'SettingsDone').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle)
    foreach ($k in 'ASDA'.ToCharArray()) { [PcWin]::TapIme($k, 60); Start-Sleep -Milliseconds 120 }
    $again = Wait-Until { $t = Text 'ProgressText'; if ($t -like '*measure 2, beat 1*') { $t } } 15 'the restarted piece to move on to measure 2'
    Check ([bool]$again) "notes played right after closing the settings are matched (W37): $again"
    Set-Text 'LibrarySearch' ''
    Select-Item 'HandsBox' 'Both'
    Select-Item 'ScoreBox' $scale
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 "'$scale' to load again" | Out-Null
    # 6. Import through the real file picker: a non-MusicXML file shows an error, a compressed .mxl is added, then deleted.
    $tag = [guid]::NewGuid().ToString('N').Substring(0, 8)
    Click 'DisconnectButton'
    $bad = Join-Path $work "e2e-not-a-score-$tag.xml"
    Set-Content $bad '<?xml version="1.0" encoding="UTF-8"?><html><body>not a score</body></html>' -Encoding utf8
    Import-File $bad
    Wait-Until { Find-Name "Could not import `"e2e-not-a-score-$tag.xml`"" } 30 'the import error notice' | Out-Null
    Check $true 'importing a non-MusicXML file shows a visible error'

    # R8.3: a score whose repeats cannot be expanded unambiguously is rejected with a clear import error.
    $fixtures = Join-Path $PSScriptRoot '..\..\..\..\fixtures\complex'
    $rejected = Join-Path $work "e2e-rejected-$tag.musicxml"
    Copy-Item (Join-Path $fixtures 'rejected\volta-without-repeat.musicxml') $rejected
    Import-File $rejected
    Wait-Until { Find-Name "Could not import `"e2e-rejected-$tag.musicxml`"" } 60 'the rejected-score notice' | Out-Null
    $why = Wait-Until { @($script:Window.FindAll('Descendants', [System.Windows.Automation.Condition]::TrueCondition) | ForEach-Object { $_.Current.Name }) -like '*volta group without a backward repeat*' } 15 'the rejection reason'
    Check ([bool]$why) 'a score with an ambiguous repeat structure is rejected with a visible reason (R8.3)'
    Check (-not (Test-Path (Join-Path $scores "e2e-rejected-$tag.musicxml"))) 'a rejected score is not stored'

    # R8: a score with nested repeats is practised in performance order; repeated measures name their time through.
    $nested = Join-Path $work "e2e-nested-$tag.musicxml"
    Copy-Item (Join-Path $fixtures 'scores\synthetic-nested-repeats.musicxml') $nested
    Import-File $nested
    Accept-Import "e2e-nested-$tag"
    Wait-Until { Find-Name 'Score imported' } 60 'the nested-repeats import' | Out-Null
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 'the nested-repeats score to load' | Out-Null
    $passBox = Wait-Until { $b = Find 'FromPassBox'; if ($b -and -not $b.Current.IsOffscreen) { $b } } 15 'the section Time box'
    Check ($null -ne $passBox) 'a score with repeats offers the time through the section start measure'
    $section = Find 'SectionCheck'
    (Find 'SectionCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    foreach ($b in @(@('ToBox', 3), @('FromBox', 2), @('FromPassBox', 2))) {
        (Find $b[0]).GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue($b[1])
    }
    $label = Wait-Until { $t = Text 'ProgressText'; if ($t -like '*measure 2 (2nd time)*') { $t } } 15 'the section to start at the second time through measure 2'
    Check ([bool]$label) "a section starts at the chosen time through a repeated measure, named in performance order ($label)"
    Shot '6-nested-repeats'
    (Find 'SectionCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Click 'DeleteScoreItem'
    Click 'PrimaryButton'
    Wait-Until { (Score-Items) -notcontains "e2e-nested-$tag (imported)" } 15 'the nested-repeats score to be removed' | Out-Null

    # R8.11 (W15): a long score follows the current measure, pauses following on a manual scroll and resumes on 跟随.
    $long = Join-Path $work "e2e-follow-$tag.musicxml"
    Copy-Item (Join-Path $fixtures 'scores\fur-elise.musicxml') $long
    Import-File $long
    Accept-Import "e2e-follow-$tag"
    Wait-Until { @($script:Window.FindAll('Descendants', [System.Windows.Automation.Condition]::TrueCondition) | ForEach-Object { $_.Current.Name }) -like "*e2e-follow-$tag.musicxml*is now in the score list*" } 90 'the long-score import' | Out-Null
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 'the long score to load' | Out-Null
    $scroll = (Find 'ScoreScroller').GetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern)
    function Scroll-Percent { $scroll.Current.VerticalScrollPercent }
    # A collapsed button leaves the automation tree.
    function Follow-Hidden { $b = Find 'FollowButton'; -not $b -or $b.Current.IsOffscreen }
    Check ((Scroll-Percent) -le 1) "the long score starts at the top ($(Scroll-Percent)%)"
    (Find 'SectionCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    foreach ($b in @(@('ToBox', 80), @('FromBox', 70))) {
        (Find $b[0]).GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue($b[1])
    }
    Wait-Until { (Text 'ProgressText') -like '*measure 70*' } 15 'the section to start at measure 70' | Out-Null
    $down = Wait-Until { $v = Scroll-Percent; if ($v -gt 20) { $v } } 15 'the score to follow to measure 70'
    Check ([bool]$down) "section practice jumps the score to the section start and highlights its measure ($down%)"
    Check (Follow-Hidden) 'the Follow button is hidden while following'
    Shot '7-follow-section'
    $scroll.SetScrollPercent(-1, 0)
    $paused = Wait-Until { $b = Find 'FollowButton'; if ($b -and -not $b.Current.IsOffscreen) { $b } } 15 'following to pause after a manual scroll'
    Start-Sleep -Milliseconds 500
    Check ($paused -and (Scroll-Percent) -le 1) "a manual scroll pauses following and shows 跟随 ($(Scroll-Percent)%)"
    Shot '7-follow-paused'
    Click 'FollowButton'
    $back = Wait-Until { $v = Scroll-Percent; if ($v -gt 20) { $v } } 15 'the score to return to the current measure'
    Check ([bool]$back -and (Follow-Hidden)) "跟随 resumes following at the current measure ($back%)"
    (Find 'SectionCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like '*measure 0, beat 1*' } 15 'the whole piece to start at the pickup' | Out-Null
    Click 'DemoButton'
    # ScoreView reports the followed measure's page and whether it and the next system are in view.
    $page = Wait-Until { $h = (Find 'ScoreScroller').Current.HelpText; if ($h -match 'on page ([2-9]) of \d+; current and next system visible') { $h } } 240 'the demo to follow onto the next page'
    Check ([bool]$page -and (Scroll-Percent) -gt 5) "the demo follows the playing measure onto a later page with its next system in view: $page ($(Scroll-Percent)%)"
    Shot '7-follow-demo'
    # Follow layout at the CI size and a large one: everything drawn for the current system (its staves plus the space
    # up to its neighbours, where slurs, ornaments, dynamics and pedal marks go) is inside the score view, which is
    # inside the window; the large view shows at least two whole systems. The zoom follows the view, so it re-lays out.
    $h = [IntPtr]$script:Window.Current.NativeWindowHandle
    $scale = [PcWin]::GetDpiForWindow($h) / 96.0
    $r = New-Object PcWin+RECT; [void][PcWin]::GetWindowRect($h, [ref]$r)
    foreach ($size in @(@(1044, 780, 1), @(1920, 1080, 2))) {
        [void][PcWin]::SetWindowPos($h, [IntPtr]::Zero, 0, 0, [int]($size[0] * $scale), [int]($size[1] * $scale), 0x0016)
        $state = Wait-Until {
            $t = (Find 'ScoreScroller').Current.HelpText
            if ($t -match 'current system (-?\d+)-(-?\d+) of (\d+); (\d+) systems in view' -and [int]$Matches[1] -ge 0 -and
                [int]$Matches[2] -le [int]$Matches[3] -and [int]$Matches[4] -ge $size[2]) { $t }
        } 20 "the whole current system in view at $($size[0])x$($size[1])"
        $win = $script:Window.Current.BoundingRectangle
        $view = (Find 'ScoreScroller').Current.BoundingRectangle
        $inside = $view.Left -ge $win.Left -and $view.Top -ge $win.Top -and $view.Right -le $win.Right + 1 -and $view.Bottom -le $win.Bottom + 1
        Check $inside "follow at $($size[0])x$($size[1]): the current system is whole in the score view, which is in the window ($state)"
        Shot "7-follow-$($size[0])x$($size[1])" 500
    }
    # Zoom at the CI size: the − / % / + buttons re-render at 50%, 100% and 200% and follow keeps the current system whole.
    [void][PcWin]::SetWindowPos($h, [IntPtr]::Zero, 0, 0, [int](1044 * $scale), [int](780 * $scale), 0x0016)
    foreach ($z in @(@('ZoomOutButton', 50), @('ZoomResetButton', 100), @('ZoomInButton', 200))) {
        $want = $z[1]
        $state = Wait-Until {
            $t = (Find 'ScoreScroller').Current.HelpText
            if ($t -match "zoom $want%" -and $t -match 'current system (-?\d+)-(-?\d+) of (\d+)' -and [int]$Matches[1] -ge 0 -and
                [int]$Matches[2] -le [int]$Matches[3]) { $t }
            elseif ((Find $z[0]).Current.IsEnabled) { Click $z[0] }
        } 60 "zoom $want% with the current system in view"
        Check ([bool]$state -and (Text 'ZoomResetButton') -like "Zoom $want%*") "zoom $($want)%: re-rendered and the current system is whole in view ($state)"
        Shot "7-zoom-$want" 500
    }
    Click 'ZoomResetButton'
    Wait-Until { if ((Find 'ScoreScroller').Current.HelpText -match 'zoom 100%') { $true } } 20 'zoom back to 100%' | Out-Null
    [void][PcWin]::SetWindowPos($h, [IntPtr]::Zero, 0, 0, $r.R - $r.L, $r.B - $r.T, 0x0016)
    # Stop the follow demo (it may also have ended during the zoom re-renders). A stray second invoke (see step 3) would
    # start it again, so click until it stays stopped.
    Wait-Until {
        if ((Text 'DemoButton') -notmatch 'Stop|Cancel') { $true }
        else { Click 'DemoButton'; Start-Sleep -Seconds 2 }
    } 30 'the follow demo to stop' | Out-Null
    # docs/ux.md Settings › Display: the theme applies at once and is kept for the app; the score zoom is the profile's.
    Select-Item 'ZoomDefaultBox' '125%'
    $zoomed = Wait-Until { $t = (Find 'ScoreScroller').Current.HelpText; if ($t -match 'zoom 125%') { $t } } 30 'Display zoom 125% on the score'
    Check ([bool]$zoomed) 'Settings › Display sets the score zoom'
    Select-Item 'ZoomDefaultBox' '100%'
    Wait-Until { if ((Find 'ScoreScroller').Current.HelpText -match 'zoom 100%') { $true } } 30 'Display zoom back to 100%' | Out-Null
    Select-Item 'ThemeBox' '深色 · Dark'
    $theme = Wait-Until { $j = Get-Content (Join-Path $historyDir 'display.json') -Raw -ErrorAction SilentlyContinue | ConvertFrom-Json; if ($j.theme -eq 'dark') { $j.theme } } 15 'the dark theme to be saved'
    Check ($theme -eq 'dark') 'Settings › Display switches to the dark theme and saves it'
    Shot 'w24-display-dark' 1000
    Select-Item 'ThemeBox' '跟随系统 · System'
    Wait-Until { (Get-Content (Join-Path $historyDir 'display.json') -Raw | ConvertFrom-Json).theme -eq 'system' } 15 'the system theme to be saved' | Out-Null
    Click 'DeleteScoreItem'
    Click 'PrimaryButton'
    Wait-Until { (Score-Items) -notcontains "e2e-follow-$tag (imported)" } 15 'the long score to be removed' | Out-Null

    $mxl = Join-Path $work "e2e-import-$tag.mxl"
    New-Mxl $mxl (Get-Content (Join-Path (Split-Path $App) 'Scores\twinkle.musicxml') -Raw)
    Import-File $mxl
    Wait-Until { Find-Name 'Add score' } 60 'the Add score dialog' | Out-Null
    $prefill = (Value 'OmrTitleZh'), (Value 'OmrTitleEn'), (Value 'OmrComposerEn')
    Check (($prefill -join '|') -eq '小星星|Twinkle, Twinkle, Little Star|Traditional') "the import form is prefilled with both titles and the composer from the file ($($prefill -join ' | '))"
    Set-Text 'OmrComposerZh' '传统'
    Accept-Import "e2e-import-$tag"
    Wait-Until { Find-Name 'Score imported' } 60 'the import success notice' | Out-Null
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 'the imported score to load' | Out-Null
    # The drop-down's items are read while it is open; a read can come back incomplete, so look again until it lists it.
    $listed = Wait-Until { if ((Score-Items) -contains "e2e-import-$tag (imported)") { $true } } 15 'the imported score in the list'
    Check $listed 'a compressed .mxl (container.xml rootfile) is imported, listed and loaded'
    Shot '6-imported'
    $stored = Join-Path $scores "e2e-import-$tag.musicxml"
    Check ((Test-Path $stored) -and -not (Get-ChildItem $scores -Filter *.partial)) 'the imported copy is a complete file in the test scores folder'
    $meta = Get-Content (Join-Path $scores "e2e-import-$tag.meta.json") -Raw | ConvertFrom-Json
    Check ($meta.composer.en -eq 'Traditional' -and $meta.composer.zh -eq '传统' -and $meta.origin -eq 'musicxml') "a MusicXML import keeps its composer in the sidecar: $($meta | ConvertTo-Json -Compress)"
    Click 'DeleteScoreItem'
    Click 'PrimaryButton'
    Wait-Until { (Score-Items) -notcontains "e2e-import-$tag (imported)" } 15 'the imported score to be removed' | Out-Null
    Check (-not (Test-Path $stored)) 'deleting the imported score removes it from the list and from disk'

    # 6c. From image/PDF… (OMR): progress, then the proof-read review with library details; Add stores the score and
    # its catalog sidecar. Outside edits reload it at the same place, and a new export from Audiveris re-imports it.
    # twinkle-low.png is fixtures/omr/twinkle.png at a quarter of its size (620 × 877): it is enlarged before reading.
    Import-File (Join-Path $PSScriptRoot 'twinkle-low.png') 'From image/PDF…'
    Wait-Until { Find-Name 'Reading "twinkle-low.png"' } 60 'the recognition progress dialog' | Out-Null
    Wait-Until { (@($script:Window.FindAll('Descendants', [System.Windows.Automation.Condition]::TrueCondition) | ForEach-Object { $_.Current.Name }) -like 'Recognising:*') } 30 'recognition progress' | Out-Null
    Check $true 'From image/PDF… shows the recognition progress'
    Shot '6c-omr-progress'
    Wait-Until { Find-Name 'Recognised score' } 90 'the review dialog' | Out-Null
    Wait-Until { Find-Name 'Check the score against the original' } 15 'the proof-read notice in the review dialog' | Out-Null
    Check $true 'the review dialog asks to proof-read the score against the original'
    $omrTitle = "Twinkle OMR $tag"
    Set-Text 'OmrTitleZh' '小星星'
    Set-Text 'OmrTitleEn' $omrTitle
    Select-Item 'OmrLevel' '1'
    Set-Text 'OmrTags' 'Folk, kids'
    Shot '6d-omr-review' 500
    Click 'PrimaryButton'
    $omrName = "小星星 · $omrTitle (imported)"
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 'the recognised score to load' | Out-Null
    $listed = Wait-Until { if ((Score-Items) -contains $omrName) { $true } } 15 'the recognised score in the list'
    $omrStored = Join-Path $scores "$omrTitle.musicxml"
    $meta = Get-Content (Join-Path $scores "$omrTitle.meta.json") -Raw | ConvertFrom-Json
    Check ($listed -and (Test-Path $omrStored) -and $meta.title.zh -eq '小星星' -and $meta.level -eq 1 -and ($meta.tags -join ',') -eq 'folk,kids' -and $meta.source -eq 'imported' -and $meta.origin -eq 'omr') "the recognised score is added with its title, level and tags: $($meta | ConvertTo-Json -Compress)"
    $argv = Get-Content (Join-Path (Split-Path $meta.book) 'argv.json') -Raw | ConvertFrom-Json
    Add-Type -AssemblyName System.Drawing
    $read = [System.Drawing.Image]::FromFile($argv[-1])
    $w = $read.Width; $h = $read.Height; $read.Dispose()
    Check ($argv[-1] -ne (Join-Path $PSScriptRoot 'twinkle-low.png') -and $meta.original -eq (Join-Path $PSScriptRoot 'twinkle-low.png') -and $w -ge 2000 -and $w -le 2600 -and [long]$w * $h -le 20000000) "the low-resolution image (620 x 877) was enlarged to $w x $h before recognition, and the original is kept as the source ($($argv[-1]))"
    Shot '6e-omr-added' 500
    # M0 #69 R2: the library row names an imported piece's Chinese title once.
    Go-Page 'Library'
    Set-Text 'LibrarySearch' $omrTitle
    $row = Wait-Until { $r = @(Library-Rows); if ($r.Count -eq 1) { $r[0] } } 10 'the recognised score in the library'
    $rowName = $row.Current.Name
    Check ($rowName -like "小星星 · $omrTitle — *imported" -and ([regex]::Matches($rowName, '小星星')).Count -eq 1) "the library row names both titles once: $rowName"
    Set-Text 'LibrarySearch' ''

    $fix = Import-Menu
    $items = Wait-Until { $m = Find-Name 'Edit in MuseScore…'; $a = Find-Name 'Fix recognition in Audiveris…'; if ($m -and $a -and $m.Current.IsEnabled -and $a.Current.IsEnabled -and (Find-Name 'Save MusicXML as…')) { $true } } 10 'the fixes in the Import menu'
    Check $items 'for an imported score the Import menu offers fixing in MuseScore and Audiveris, and Save as'
    $fix.Collapse()
    Start-Sleep -Milliseconds 500

    # An outside edit (as MuseScore would save it): the score reloads, keeping the place.
    $edited = (Get-Content $omrStored -Raw) -replace '<step>C</step>', '<step>D</step>'
    [IO.File]::WriteAllText("$omrStored.tmp", $edited); Move-Item -Force "$omrStored.tmp" $omrStored
    Wait-Until { Find-Name "Reloaded `"小星星 · $omrTitle`"" } 30 'the reload notice' | Out-Null
    Check $true 'an outside edit of the stored score reloads it'
    Shot '6g-omr-reloaded' 500
    # A new export from Audiveris (after a fix there) replaces the stored score.
    $scale = Get-Content (Join-Path (Split-Path $App) 'Scores\c-major-scale.musicxml') -Raw
    [IO.File]::WriteAllText($meta.export, $scale)
    Wait-Until { if ((Get-Content $omrStored -Raw) -eq $scale) { $true } } 30 'the re-import from the Audiveris export' | Out-Null
    Wait-Until { Find-Name "Reloaded `"小星星 · $omrTitle`"" } 30 'the reload after the re-import' | Out-Null
    Check $true 'a new MusicXML export from Audiveris is re-imported and reloaded'

    # Quick fix in the app: pick the first note, raise it a semitone, make it a half note (the measure is flagged), undo
    # the duration, save. The stored MusicXML gets the sharp and stable note ids.
    Import-Menu | Out-Null
    $quick = Wait-Until { Find-Name 'Quick fix in Piano Coach' } 10 'the quick fix menu item'
    $quick.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { (Text 'QuickFixNote') -like 'Measure 1: C4, quarter*' } 30 'quick fix on the first note' | Out-Null
    function Tap-Vk([int[]]$Keys) {
        [void][PcWin]::SetForegroundWindow([IntPtr]$script:Window.Current.NativeWindowHandle)
        (Find 'RestartButton').SetFocus()
        Start-Sleep -Milliseconds 300
        foreach ($k in $Keys) { [PcWin]::Tap([char]$k, 60); Start-Sleep -Milliseconds 300 }
    }
    Tap-Vk 0x26 # Up
    Wait-Until { (Text 'QuickFixNote') -like 'Measure 1: C♯4, quarter*unsaved*' } 15 'the note raised to C#4' | Out-Null
    Tap-Vk 0x32 # 2: half note
    Wait-Until { (Text 'QuickFixIssues') -like '*measure 1 has 5 of 4 beats (too long)*' } 15 'the overfull measure flagged' | Out-Null
    Check $true 'quick fix raises a note with ↑ and flags a measure made too long with 2 (half note)'
    Shot '6h-quick-fix' 800
    Click 'QuickFixUndo'
    Wait-Until { (Text 'QuickFixIssues') -eq '' -and (Text 'QuickFixNote') -like 'Measure 1: C♯4, quarter*' } 15 'the duration undone' | Out-Null
    Click 'QuickFixSave'
    $saved = Wait-Until { $x = Get-Content $omrStored -Raw; if ($x -match '<accidental>sharp</accidental>' -and $x -match 'id="pcn') { $x } } 15 'the fixes saved'
    Check ($saved -match '<step>C</step><alter>1</alter><octave>4</octave>' -or $saved -match '<step>C</step>\s*<alter>1</alter>\s*<octave>4</octave>') 'Save writes the fixed pitch and note ids to the stored MusicXML'
    Click 'QuickFixDone'
    Wait-Until { -not (Find 'QuickFixPanel') -or (Find 'QuickFixPanel').Current.IsOffscreen } 10 'quick fix closed' | Out-Null
    Check $true 'Done leaves quick fix'
    Click 'DeleteScoreItem'
    Click 'PrimaryButton'
    Wait-Until { (Score-Items) -notcontains $omrName } 15 'the recognised score to be removed' | Out-Null
    Check (-not (Test-Path $omrStored) -and -not (Test-Path (Join-Path $scores "$omrTitle.meta.json"))) 'deleting it removes the score and its sidecar'

    Click 'AboutButton'
    $names = Wait-Until {
        $n = @($script:Window.FindAll('Descendants', [System.Windows.Automation.Condition]::TrueCondition) | ForEach-Object { $_.Current.Name })
        if ($n -like 'Verovio 6.4.1*') { , $n }
    } 30 'the About dialog'
    Check (@($names -like 'Verovio 6.4.1 · GNU LGPL-3.0*').Count -eq 1) 'About lists Verovio 6.4.1 under LGPL-3.0'
    Check (@($names -like 'This copy: *verovio*').Count -eq 1) 'About shows the shipped verovio-source.txt'
    $notices = Wait-Until { Find 'VerovioNotices' } 15 'the Verovio notices expander'
    $notices.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern).Expand()
    $text = Wait-Until {
        $t = @($notices.FindAll('Descendants', [System.Windows.Automation.Condition]::TrueCondition) | ForEach-Object { $_.Current.Name }) -like '*Hong Jiang*'
        if ($t) { $t[0] }
    } 15 'the notices text'
    $missing = @('Craig Stuart Sapp', 'Arseny Kapoulkine', 'Copyright (c) 2010 Hong Jiang', 'Thomas Fussell', 'Paul Walker',
        'Michael Barr', 'Toni Ronkko', 'SIL OPEN FONT LICENSE Version 1.1') | Where-Object { -not $text.Contains($_) }
    Check (-not $missing) "About shows the shipped notices of every component compiled into Verovio (missing: $missing)"
    Shot '7-about'
    Click 'CloseButton'
    Check ([bool](Find 'SettingsImport') -and [bool](Find-Once 'SettingsOmrImport')) 'Settings has the score import entries'
    Shot 'w24-settings-page' 800
    Go-Page 'Home'
    Wait-Until { Find-Once 'TodayText' } 15 'the home page' | Out-Null
    Shot 'w24-home' 800

    # The song library (D12): both titles, pinyin search and tag filters; opening a piece loads it with its attribution.
    $current = (Find 'ScoreBox').GetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern).Current.GetSelection()[0].Current.Name
    Go-Page 'Library'
    $count = Wait-Until { $t = Text 'LibraryCount'; if ($t -match '^(\d+) of \1 pieces$') { $t } } 15 'the library with every piece'
    $all = [int]($count -replace ' of.*')
    Check ($all -ge 40) "the library lists the catalog: $count"
    Set-Text 'LibrarySearch' 'mlh'
    $rows = Wait-Until { $r = @(Library-Rows); if ($r.Count -eq 1) { , $r } } 10 "the pinyin initials 'mlh' to leave one piece"
    Check ($rows[0].Current.Name -like 'Jasmine Flower · 茉莉花 — *') "pinyin initials find 茉莉花 with both titles: $($rows[0].Current.Name)"
    Set-Text 'LibrarySearch' 'srq'
    $rows = Wait-Until { $r = @(Library-Rows); if ($r.Count -eq 1) { , $r } } 10 "'srq' to find the private piece"
    Check ($rows[0].Current.Name -like 'Private Tune · 私人曲 — *private*') "a piece from the private scores checkout is in the library: $($rows[0].Current.Name)"
    Set-Text 'LibrarySearch' ''
    (Wait-Until { Find 'Tag-japan' } 10 'the Japan tag').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    $japan = Wait-Until { $t = Text 'LibraryCount'; if ($t -match '^(\d+) of') { if ([int]$Matches[1] -lt $all -and [int]$Matches[1] -gt 0) { $t } } } 10 'the Japan tag to narrow the list'
    Check ([bool]$japan) "a tag filter narrows the library: $japan"
    Check ([bool](Find-Once 'LibraryAdd')) 'the library has the + import menu'
    Shot '7b-library' 800
    (Find 'Tag-japan').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Set-Text 'LibrarySearch' 'satie'
    $row = Wait-Until { $r = @(Library-Rows); if ($r.Count -eq 1) { $r[0] } } 10 "'satie' to leave one piece"
    $row.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select()
    Click 'LibraryOpen'
    # docs/ux.md Navigation: Library -> piece detail (titles, attribution, settings card, Start) -> practice; Back returns to the detail.
    $credit = Wait-Until { $t = (Find-Once 'DetailAttribution').Current.Name; if ($t) { $t } } 60 'the Gymnopédie detail page'
    Check ($credit -eq 'Satie, Gymnopédie No. 1 (1888) · from PDMX / MuseScore.com · CC0 1.0') "Open shows the piece detail with its attribution: $credit"
    $titles = "$((Find-Once 'DetailTitle').Current.Name) / $((Find-Once 'DetailSubtitle').Current.Name)"
    Check ($titles -eq '吉诺佩蒂 第1号 / Gymnopédie No. 1') "the detail page shows both titles: $titles"
    Check ([bool](Find-Once 'HandsBox') -and -not (Find-Once 'ScoreBox')) 'the detail page has the practice settings card (no score picker)'
    Check ([bool](Find-Once 'DetailListen') -and [bool](Find-Once 'DetailMore')) 'the detail page offers Listen and the score tools'
    $preview = Wait-Until { $e = Find-Once 'DetailPreview'; if ($e -and $e.Current.Name -like 'Score preview: the first*') { $e.Current.Name } } 30 'the score preview'
    Check ([bool]$preview) "the detail page previews the score: $preview"
    Shot 'w24-detail' 1000
    Click 'DetailStart'
    $credit = Wait-Until { $t = Text 'ScoreAttribution'; if ($t) { $t } } 60 'the Gymnopédie attribution'
    Check ($credit -eq 'Satie, Gymnopédie No. 1 (1888) · from PDMX / MuseScore.com · CC0 1.0') "Start opens the piece for practice with its attribution: $credit"
    Click 'PracticeBack'
    Wait-Until { Find-Once 'DetailStart' } 15 'Back from practice to the detail page' | Out-Null
    Check $true 'Back from practice returns to the piece detail'
    Click 'DetailStart'
    Wait-Until { Find-Once 'ScoreAttribution' } 30 'practice again from the detail page' | Out-Null
    Shot '7c-library-piece' 1000
    $slow = (Find 'ScoreBox').GetCurrentPattern([System.Windows.Automation.SelectionPattern]::Pattern).Current.GetSelection()[0].Current.Name
    Select-Item 'ScoreBox' $current
    Wait-Until { -not (Text 'ScoreAttribution') } 60 'the attribution to go with the piece' | Out-Null
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 "'$current' to load again" | Out-Null
    # W33: while a piece loads, none of its settings can be changed, so the settings it opens with never overwrite an edit.
    Select-Item 'ScoreBox' $slow
    $controls = @('HandsBox', 'ModeBox', 'GoalBox', 'MetronomeCheck', 'ChunksCheck', 'HandsInTurnCheck' | ForEach-Object { Find-Once $_ } | Where-Object { $_ })
    $open = @($controls | Where-Object { $_.Current.IsEnabled } | ForEach-Object { $_.Current.AutomationId })
    $early = Find-Once 'ScoreAttribution'
    Check ($controls.Count -eq 6 -and $open.Count -eq 0 -and -not ($early -and $early.Current.Name)) "no practice setting can change while a piece loads ($($controls.Count) found, enabled: $($open -join ', '))"
    Wait-Until { Text 'ScoreAttribution' } 60 'the slow piece to load' | Out-Null
    Check ((Find 'MetronomeCheck').Current.IsEnabled) 'the settings can change again once it has loaded'
    # The b583 crash: planning Clair de lune's demo threw (two ties end on one note) and WinUI closed the app. Its demo
    # plays right after loading, stops, plays again and stops, and the app keeps answering.
    Set-Text 'LibrarySearch' 'clair'
    $row = Wait-Until { $r = @(Library-Rows); if ($r.Count -eq 1) { $r[0] } } 10 "'clair' to leave one piece"
    $row.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select()
    Click 'LibraryOpen'
    Wait-Until { Find-Once 'DetailStart' } 60 'the Clair de lune detail page' | Out-Null
    Click 'DetailStart'
    $credit = Wait-Until { $t = Text 'ScoreAttribution'; if ($t -like 'Debussy, Suite bergamasque III, Clair de lune*') { $t } } 120 'Clair de lune to load'
    Check ([bool]$credit) "Clair de lune opens for practice: $credit"
    foreach ($round in 1, 2) {
        Click 'DemoButton'
        $playing = Wait-Until { if ((Text 'DemoButton') -eq 'Stop listening') { $true } } 30 "Clair de lune's demo to play ($round)"
        Start-Sleep -Seconds 2
        $proc.Refresh(); $alive = -not $proc.HasExited -and $proc.Responding
        Check ($playing -eq $true -and $alive -and (Text 'LastResultText') -like 'Playing the piece*') "Clair de lune's demo plays and the app answers ($round)"
        Click 'DemoButton'
        $stopped = Wait-Until { if ((Text 'DemoButton') -eq 'Listen') { $true } } 15 "Clair de lune's demo to stop ($round)"
        Check ($stopped -eq $true) "Clair de lune's demo stops ($round)"
    }
    Set-Text 'LibrarySearch' ''
    Select-Item 'ScoreBox' $current
    Wait-Until { -not (Text 'ScoreAttribution') } 60 'the attribution to go with the piece' | Out-Null
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 "'$current' to load again" | Out-Null
    # P2: Listen on the piece's page while it still loads plays that piece once it has loaded, never the score still shown.
    Select-Item 'ScoreBox' $slow
    Click 'PracticeBack'
    Click 'DetailListen'
    Check ((Text 'DemoButton') -eq 'Listen') 'Listen waits while the piece loads'
    $heard = Wait-Until { if ((Text 'DemoButton') -eq 'Stop listening') { Text 'ScoreAttribution' } } 60 'Listen to play once the piece has loaded'
    Check ($heard -like 'Satie, Gymnop*') "Listen tapped while the piece loads plays it once it has loaded: $heard"
    Click 'DemoButton'
    Wait-Until { (Text 'DemoButton') -eq 'Listen' } 15 'Listen to stop' | Out-Null
    # Leaving practice before it has loaded drops it, even when practice is opened again before the load ends.
    Select-Item 'ScoreBox' $current
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' -and -not (Text 'ScoreAttribution') } 60 "'$current' to load again" | Out-Null
    Select-Item 'ScoreBox' $slow
    Click 'PracticeBack'
    Click 'DetailListen'
    Click 'PracticeBack'
    Click 'DetailStart'
    Wait-Until { Text 'ScoreAttribution' } 60 'the slow piece to load' | Out-Null
    Start-Sleep -Seconds 2
    Check ((Text 'DemoButton') -eq 'Listen') 'a Listen tapped before leaving practice during the load does not play'
    Select-Item 'ScoreBox' $current
    Wait-Until { -not (Text 'ScoreAttribution') } 60 'the attribution to go with the piece' | Out-Null
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 30 "'$current' to load again" | Out-Null
    # 7. Tempo mode at 80%: the fake piano plays in time with one early, one late and one missed event and one wrong note.
    Select-Item 'ModeBox' 'Tempo'
    $tempoBox = Wait-Until { Find 'TempoBox' } 15 'the Tempo % box'
    $tempoBox.GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(80)
    Wait-Until { (Text 'ProgressText') -like 'Tempo*(80% of*ready*' } 15 'tempo mode at 80%' | Out-Null
    Check ((Find 'MetronomeCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState -eq 'Off') 'the metronome is off by default (R14)'
    Select-Device 'Fake piano (test)'
    Click 'ConnectButton'
    Wait-Until { (Text 'ProgressText') -like '*· playing*' } 30 'the tempo run to start after the count-in' | Out-Null
    Shot '8-tempo-playing'
    Wait-Until { (Text 'ProgressText') -like '*· finished*' } 180 'the tempo run to finish' | Out-Null
    $report = Text 'ReportText'
    Check ($report -match 'Timing\s+\d+ on time, 1 early, 1 late, 1 missed') "tempo report grades one early, one late and one missed event`n$report"
    Check ($report -match 'Wrong\s+1\b') 'tempo report counts the one wrong note'
    # R14.3: tempo mode always counts in one bar; with the metronome off that is all it clicks (silent in test mode).
    $info = Text 'TempoInfo'
    Check ($info -match '^Count-in (\d+) beats · metronome off · (\d+) clicks' -and $Matches[1] -eq $Matches[2] -and [int]$Matches[1] -ge 2) "with the metronome off the tempo run clicks only its count-in: $info"
    Shot '9-tempo-report'
    Click 'DisconnectButton'
    # P9 tempo ladder (R11): its passes start at 60 % of the chosen 80 % (48 %) on step 1; a session with no finished pass is not saved.
    (Wait-Until { Find 'LadderCheck' } 15 'the tempo ladder option').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    $ladder = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1 · 48 % · step 1 of 5 · Tempo*(48% of*ready*') { $t } } 15 'the ladder on step 1'
    Check ([bool]$ladder) "the tempo ladder starts on step 1 at 60 % of 80 % ($ladder)"
    Shot 'p9-ladder' 800
    (Find 'LadderCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Tempo*(80% of*ready*' } 15 'tempo mode without the ladder' | Out-Null
    # P1 (R14.5): with the metronome on, wait mode counts in one bar at the Tempo % before the first pass and after a restart.
    (Find 'MetronomeCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Select-Item 'ModeBox' 'Wait'
    Check ([bool](Find 'TempoBox')) 'with the metronome on, wait mode shows the Tempo % of its count-in'
    $countIn = Wait-Until { $i = Text 'TempoInfo'; if ($i -match '^Count-in (\d+) beats · metronome on · (\d+) clicks' -and $Matches[1] -eq $Matches[2]) { $i } } 30 'the wait-mode count-in'
    Check ([bool]$countIn) "wait mode with the metronome on counts in one bar before the first pass: $countIn"
    Check ((Text 'ProgressText') -like 'Pass 1 in progress*') 'the cursor waits at the start after the count-in'
    Click 'RestartButton'
    $again = Wait-Until { $i = Text 'TempoInfo'; if ($i -match '^Count-in (\d+) beats · metronome on · (\d+) clicks' -and $Matches[1] -eq $Matches[2]) { $i } } 30 'the count-in after a restart'
    Check ([bool]$again) "a restart counts in again: $again"
    (Find 'MetronomeCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Select-Item 'ModeBox' 'Tempo'
    Wait-Until { (Text 'ProgressText') -like 'Tempo*(80% of*ready*' } 15 'tempo mode again' | Out-Null

    # 8. History (R4.4): the finished sessions (wait, computer keyboard, tempo) are saved in this run's history file; delete one, it stays deleted after a
    #    restart; Clear all empties it.
    $tempoRow = Wait-Until { (History-Items) | Where-Object { $_ -like '* · Tempo 80% · * 1 early, 1 late, 1 missed*' } } 15 'the tempo run in the history'
    $rows = History-Items
    Check ($rows.Count -eq 5) "the history lists the wait session, the computer-keyboard session, the chunked session, the hands-in-turn session and the tempo run: $($rows -join ' | ') (saved: $((Saved-History).Count))"
    Check ((Saved-History).Count -eq 5) 'all five sessions are saved in history.json'
    Check (@($rows | Where-Object { $_ -like '* · Wait, in chunks · goal reached*' }).Count -eq 1) 'the chunked session shows as practised in chunks'
    Check (@($rows | Where-Object { $_ -like '* · Wait, hands in turn · stopped at the both hands stage after 2 passes, 2 clean*' }).Count -eq 1) 'the hands-in-turn session shows the stage it stopped at'
    Show-History
    Shot '10-history'
    $row = Wait-Until {
        (Find 'HistoryList').FindAll('Descendants', (New-Object $PC ($AE::ControlTypeProperty, [System.Windows.Automation.ControlType]::ListItem))) |
            Where-Object { $_.Current.Name -eq $tempoRow } | Select-Object -First 1
    } 15 'the tempo row in the history list'
    $row.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select()
    Click 'DeleteHistoryButton'
    Wait-Until { (History-Items).Count -eq 4 } 15 'the deleted session to leave the list' | Out-Null
    Check (@(Saved-History | Where-Object mode -eq 'Tempo').Count -eq 0 -and (Saved-History).Count -eq 4) 'deleting a session removes it from the list and the file'
    Stop-Process -Id $proc.Id
    $proc.WaitForExit()
    # A display.json of the wrong shape must not stop the app: it starts in the system theme and says so.
    # Only a missing file is a first run: a folder in its place is reported too.
    $displayFile = Join-Path $historyDir 'display.json'
    Remove-Item $displayFile -ErrorAction SilentlyContinue
    New-Item -ItemType Directory $displayFile | Out-Null
    $proc = Start-Process -FilePath $App -PassThru
    $script:Window = Wait-Until { App-Window } 60 'the restarted app window'
    Wait-Until { Find-Name 'Display settings could not be read' } 30 'the display settings warning for a folder' | Out-Null
    Check (-not $proc.HasExited) 'a folder named display.json starts the app with a warning'
    Stop-Process -Id $proc.Id
    $proc.WaitForExit()
    Remove-Item $displayFile
    Set-Content $displayFile '[]'
    $proc = Start-Process -FilePath $App -PassThru
    $script:Window = Wait-Until { App-Window } 60 'the restarted app window'
    Wait-Until { Find-Name 'Display settings could not be read' } 30 'the display settings warning' | Out-Null
    Check (-not $proc.HasExited) 'an unusable display.json still starts the app, with a warning'
    Remove-Item $displayFile
    Wait-Until { (History-Items).Count } 30 'the history after a restart' | Out-Null
    $kept = History-Items
    Check ($kept.Count -eq 4 -and @($kept | Where-Object { $_ -like '* · Wait · *' }).Count -eq 2 -and @($kept | Where-Object { $_ -like '* · Wait, in chunks · *' }).Count -eq 1 -and @($kept | Where-Object { $_ -like '* · Wait, hands in turn · *' }).Count -eq 1) "after a restart the history still holds the four wait sessions: $kept"
    # W33 (R10.8, R14.7): after a restart the piece opens with this profile's last settings for it (tempo 80 %); the
    # practice mode is not one of them (it stays global, as Android AN31), so the piece opens in wait mode.
    $pieces = (Get-Content (Join-Path $historyDir 'piece-settings.json') -Raw | ConvertFrom-Json).profiles.PSObject.Properties.Value
    $saved = @($pieces | ForEach-Object { $_.PSObject.Properties.Value } | Where-Object { $_.tempoPercent -eq 80 })
    Check ($saved.Count -ge 1 -and -not ($saved[0].PSObject.Properties.Name -match '^(mode|goal)$')) 'the piece settings (without mode or goal) are saved in piece-settings.json'
    $reopened = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1*') { $t } } 30 'the piece to open in wait mode'
    Select-Item 'ModeBox' 'Tempo'
    $tempoAgain = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Tempo*(80% of*ready*') { $t } } 15 'the saved tempo % in tempo mode'
    Check ([bool]$tempoAgain) "after a restart the piece opens in wait mode ($reopened) with its saved tempo: $tempoAgain"
    Select-Item 'ModeBox' 'Wait'
    Wait-Until { (Text 'ProgressText') -notlike 'Tempo*' } 15 'wait mode again' | Out-Null
    Click 'ClearHistoryButton'
    Click 'PrimaryButton'
    Wait-Until { (Text 'HistoryStatus') -like 'No finished sessions*' } 15 'the history to be cleared' | Out-Null
    Check ((History-Items).Count -eq 0 -and (Saved-History).Count -eq 0) 'Clear all empties the list and the file'
    Check (-not (Get-ChildItem $historyDir -Filter *.partial)) 'no partial history file is left'
    Show-History
    Shot '11-history-cleared'

    # 8b. Rhythm practice (W41, P6, docs/ux.md "Rhythm practice"): any key taps the rhythm in tempo mode. The fake piano
    #     taps once in the count-in (an extra tap), then on time, early, late and misses one event; the report grades each
    #     beat per measure and the history keeps a Rhythm entry without stars.
    (Find 'RhythmCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Tempo*(80% of*ready*' } 15 'rhythm practice in tempo mode at 80%' | Out-Null
    Check ((Text 'PracticeChip') -like '*Rhythm 80*') "the summary chip says rhythm practice: $(Text 'PracticeChip')"
    Click 'RefreshButton' # the device list is empty after the restart above
    Wait-Until { (Text 'DeviceStatus') -like 'Test mode*' } 15 'test-mode device list' | Out-Null
    Select-Device 'Fake piano (test)'
    Click 'ConnectButton'
    Wait-Until { (Text 'ProgressText') -like '*· playing*' } 30 'the rhythm run to start after the count-in' | Out-Null
    Check ((Text 'RhythmHint') -eq 'Tap the rhythm on any key') 'a rhythm run shows the tap hint'
    Wait-Until { (Text 'ProgressText') -like '*· finished*' } 180 'the rhythm run to finish' | Out-Null
    Check ((Text 'ReportTitle') -like '*Rhythm run finished*') "the report is titled as a rhythm run: $(Text 'ReportTitle')"
    $report = Text 'ReportText'
    Check ($report -match 'Timing\s+\d+ on time, 1 early, 1 late, 1 missed' -and $report -match 'Extra taps 1\b') "the rhythm report grades one early, one late and one missed beat and the extra tap`n$report"
    $row0 = Wait-Until { Text 'RhythmRow0' } 15 'the first measure row of the rhythm report'
    Check ($row0 -match '^m\d+(?: \([^)]*\))?: beat 1 on time (?:0|[+-]\d+) ms.*; 1 extra tap$') "the first measure row shows each beat and the extra tap: $row0"
    $marks = @(for ($i = 0; $e = Find-Once "RhythmRow$i"; $i++) { $e.Current.Name })
    Check (@($marks | Where-Object { $_ -match ' early -\d+ ms' }).Count -ge 1 -and @($marks | Where-Object { $_ -match ' late \+\d+ ms' }).Count -ge 1 -and @($marks | Where-Object { $_ -match ' missed' }).Count -ge 1) "the measure rows show the early, late and missed beats: $($marks -join ' | ')"
    Shot 'p6-rhythm-report' 800
    $rhythmRow = Wait-Until { (History-Items) | Where-Object { $_ -like '* · Rhythm 80% · *' } } 15 'the rhythm run in the history'
    Check ($rhythmRow -like '*, 1 extra, *' -and $rhythmRow -notlike '*★*' -and $rhythmRow -notlike '*☆*') "the history row is a Rhythm entry with its extra tap and no stars: $rhythmRow"
    $savedRhythm = @(Saved-History)
    Check ($savedRhythm.Count -eq 1 -and $savedRhythm[0].rhythm -eq $true -and $savedRhythm[0].mode -eq 'Tempo' -and -not $savedRhythm[0].measureMistakes) 'the rhythm run is saved as a tempo entry marked rhythm, with no measure mistakes'
    Click 'DisconnectButton'
    # M0 review of #318: choosing wait mode or the ladder mid-run turns rhythm off and starts again at once, as the toggle does.
    (Find 'RhythmCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    (Find 'RhythmCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Tempo*ready*tap*' } 15 'a fresh rhythm run' | Out-Null
    Click 'StartButton'
    Wait-Until { (Text 'ProgressText') -like 'Tempo*· [cp]*' } 15 'the rhythm run to start counting in' | Out-Null
    Select-Item 'ModeBox' 'Wait'
    $waitAgain = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1*') { $t } } 15 'wait mode at once after a started rhythm run'
    Check ($waitAgain -notlike '*tap*' -and -not (Find-Once 'RhythmHint') -and (Find 'RhythmCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState -eq 'Off') "choosing wait mode mid-run leaves rhythm and starts a wait session at once: $waitAgain"
    (Find 'RhythmCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Tempo*ready*tap*' } 15 'rhythm practice again' | Out-Null
    Click 'StartButton'
    Wait-Until { (Text 'ProgressText') -like 'Tempo*· [cp]*' } 15 'the second rhythm run to start counting in' | Out-Null
    (Find 'LadderCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    $ladderAgain = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1 · 48 % · step 1 of 5 · Tempo*ready*') { $t } } 15 'the ladder at once after a started rhythm run'
    Check ($ladderAgain -notlike '*tap*' -and -not (Find-Once 'RhythmHint') -and (Find 'RhythmCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState -eq 'Off') "turning the ladder on mid-run leaves rhythm and starts the ladder at once: $ladderAgain"
    (Find 'LadderCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'PracticeChip') -notlike '*Rhythm*' } 15 'rhythm practice off' | Out-Null
    Select-Item 'ModeBox' 'Wait'
    Wait-Until { (Text 'ProgressText') -notlike 'Tempo*' } 15 'wait mode again' | Out-Null
    Click 'ClearHistoryButton'
    Click 'PrimaryButton'
    Wait-Until { (History-Items).Count -eq 0 -and (Saved-History).Count -eq 0 } 15 'the history to be cleared again' | Out-Null

    # 8c. Scales (W43, P11, docs/ux.md "Scales"): open D major from the Scales grid; a scale never practised starts in
    #     tempo mode with the ladder on. Two clean, even passes move the ladder up; leaving for another piece stops and
    #     saves it, and coming back keeps the ladder on (Android #337 R1). A tempo run's report shows the evenness, the
    #     history keeps it, and Home and the grid show D major as practised.
    Check ((Text 'ScalesHome') -eq 'Major and harmonic minor scales in every key, through the tempo ladder.') "the Scales card says what Scales is before any scale: $(Text 'ScalesHome')"
    $dKey = Wait-Until { Find 'ScaleKey-d-major' } 15 'the D major key in the Scales grid'
    Check ($dKey.Current.Name -eq 'D major, not practised') "D major is not practised yet: $($dKey.Current.Name)"
    $scaleKeys = @($script:Window.FindAll('Descendants', (New-Object $PC ($AE::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button))) | Where-Object { $_.Current.AutomationId -like 'ScaleKey-*' })
    Check ($scaleKeys.Count -eq 24) "the grid has the 24 keys: $($scaleKeys.Count)"
    Check ($dKey.Current.BoundingRectangle.Width -ge 48 -and $dKey.Current.BoundingRectangle.Height -ge 48) "a key is at least 48 px: $($dKey.Current.BoundingRectangle)"
    Shot 'w43-scales'
    $dKey.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { (Text 'DetailTitle') -eq 'D major scale' } 15 'the D major scale detail' | Out-Null
    Click 'DetailStart'
    $scaleFirst = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1 · 60 % · step 1 of 5 · Tempo*ready*') { $t } } 30 'the scale in tempo mode with the ladder'
    Check ([bool]$scaleFirst) "a scale never practised starts in tempo mode with the ladder on: $scaleFirst"
    Shot 'w43-scale-practice' 800
    Select-Device 'Fake piano (test)'
    Click 'ConnectButton'
    $scaleStep2 = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 3 · 70 % · step 2 of 5*') { $t } } 180 'two clean passes to move the ladder up'
    Check ([bool]$scaleStep2) "two clean passes move the scale's ladder up a step: $scaleStep2"
    Click 'DisconnectButton'
    Select-Item 'ScoreBox' $current
    Wait-Until { (Text 'ProgressText') -like 'Tempo*ready*' -and (Text 'ProgressText') -notlike '*step*' } 30 "'$current' in tempo mode" | Out-Null
    $scaleLadderRow = Wait-Until { (History-Items) | Where-Object { $_ -like '* · D major scale (*' } } 15 'the stopped scale ladder in the history'
    Check ($scaleLadderRow -match 'evenness ±\d+ ms') "the stopped ladder is saved with its evenness: $scaleLadderRow"
    $dKey = Wait-Until { $k = Find 'ScaleKey-d-major'; if ($k -and $k.Current.Name -eq 'D major, practised') { $k } } 15 'D major practised in the grid'
    $dKey.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Click 'DetailStart'
    $scaleBack = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1 · * % · step * of 5 · Tempo*ready*') { $t } } 30 'the scale again with its ladder'
    Check ([bool]$scaleBack -and (Find 'LadderCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Current.ToggleState -eq 'On') "after a session and another piece the scale keeps its ladder on (#337 R1): $scaleBack"
    (Find 'LadderCheck').GetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern).Toggle()
    Wait-Until { (Text 'ProgressText') -like 'Tempo*ready*' -and (Text 'ProgressText') -notlike '*step*' } 15 'a plain tempo run on the scale' | Out-Null
    Click 'ConnectButton'
    Wait-Until { (Text 'ProgressText') -like '*· finished*' } 180 'the scale tempo run to finish' | Out-Null
    $evenness = Text 'ReportEvenness'
    Check ($evenness -match '^Evenness ±\d+ ms$') "the scale's tempo report shows its evenness: $evenness"
    Shot 'w43-scale-report' 800
    Click 'DisconnectButton'
    $scaleRows = Wait-Until { $r = @((History-Items) | Where-Object { $_ -like '* · D major scale (*' }); if ($r.Count -eq 2) { $r } } 15 'both scale sessions in the history'
    Check (@($scaleRows | Where-Object { $_ -match 'evenness ±\d+ ms' }).Count -eq 2 -and @((Saved-History) | Where-Object { $null -ne $_.evennessMs }).Count -eq 2) "the history keeps the evenness of both scale sessions: $($scaleRows -join ' | ')"
    Check ((Text 'ScalesHome') -like 'D major*') "the Scales card shows the last scale: $(Text 'ScalesHome')"
    Check ((Find 'ScaleKey-d-major').Current.Name -eq 'D major, practised') 'the grid rings D major as practised'
    Select-Item 'ScoreBox' $current
    Select-Item 'ModeBox' 'Wait'
    Wait-Until { (Text 'ProgressText') -notlike 'Tempo*' } 15 'wait mode again' | Out-Null
    Click 'ClearHistoryButton'
    Click 'PrimaryButton'
    Wait-Until { (History-Items).Count -eq 0 -and (Saved-History).Count -eq 0 } 15 'the history to be cleared after scales' | Out-Null

    # 9. Profiles (W16, W23): plain named profiles, each with its own history and stars; everyone sees the same app.
    Click 'ManageProfilesButton'
    Set-Text 'ProfileName' 'Mia'
    Click 'ProfileAdd'
    Wait-Until { (Text 'ProfileStatus') -eq 'Added Mia.' } 15 'the profile to be added' | Out-Null
    $saved = (Get-Content (Join-Path $historyDir 'profiles.json') -Raw | ConvertFrom-Json).profiles
    $mia = $saved | Where-Object name -eq 'Mia'
    Check ($saved.Count -eq 2 -and $mia.dailyGoalMinutes -eq 20 -and -not $mia.PSObject.Properties['mode'] -and -not $mia.PSObject.Properties['hiddenLevels']) 'Profiles adds a plain profile (saved, 20-minute goal, no mode or hidden levels)'
    Click 'CloseButton'
    Click 'ProfileButton'
    $pick = Wait-Until { Find-Pick 'Mia' } 15 'Mia in the profile picker'
    Wait-Until { Find 'PickerTitle' } 15 'the picker title' | Out-Null
    Shot '12-picker' 1500
    $pick.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { (Text 'ProfileButton') -eq 'Profile: Mia' -and (Text 'HistoryStatus') -like 'No finished sessions*' } 15 "Mia's empty history" | Out-Null
    $same = 'NavLibrary', 'PracticeChip', 'PracticeMore', 'ModeBox', 'SectionCheck', 'HandsBox', 'ManageProfilesButton' | Where-Object { -not (Find $_) }
    Check ($same.Count -eq 0 -and -not (Find 'KidGreeting') -and -not (Find 'ContinueButton')) "a new profile sees the same app, with no kid home (missing: $same)"
    (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(1)
    Click 'RefreshButton'
    Wait-Until { (Text 'DeviceStatus') -like 'Test mode*' } 15 'test-mode device list' | Out-Null
    Select-Device 'Fake piano (test)'
    Click 'ConnectButton'
    $result = Wait-Until { $t = Text 'LastResultText'; if ($t -like 'Goal reached*★*') { $t } } 180 "Mia's stars"
    $miaSaved = @(Wait-Until { $k = @(Saved-History $mia.id); if ($k.Count -ge 1) { ,$k } } 15 "Mia's saved session")
    Click 'DisconnectButton'
    Check ($miaSaved.Count -eq 1 -and $miaSaved[0].goal -eq 1 -and (Saved-History).Count -eq 0) "Mia's practice ends with stars in the result line ($result) and is saved to her history only"
    $today = Wait-Until { $t = Text 'TodayText'; if ($t -like 'Today * of 20 min*1-day streak') { $t } } 15 "Mia's day and streak"
    Check $true "the profile's day and streak are shown: $today"
    Shot '13-profile-result'
    # The piece detail shows the profile's best stars, and another profile's after a switch (#133 review).
    Go-Page 'Practice'
    Click 'PracticeBack'
    $best = Wait-Until { $e = Find-Once 'DetailBest'; if ($e -and $e.Current.Name -like 'Best: * stars') { $e.Current.Name } } 15 "Mia's best on the detail page"
    # Start after a finished practice begins a new attempt, not the old report (#133 review).
    Click 'DetailStart'
    $fresh = Wait-Until { $t = Text 'ProgressText'; if ($t -like 'Pass 1*' -and -not (Find-Once 'ReportTitle')) { $t } } 15 'a new attempt from Start'
    Check ([bool]$fresh) "Start on a finished practice begins a new attempt: $fresh"
    Click 'PracticeBack'
    Wait-Until { Find-Once 'DetailBest' } 15 'the detail page again' | Out-Null
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Me' } 15 'Me in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    $meBest = Wait-Until { $e = Find-Once 'DetailBest'; if ($e -and $e.Current.Name -eq 'Not practised yet') { $e.Current.Name } } 15 "Me's best on the detail page"
    Check ([bool]$meBest) "the detail page's best follows the profile: Mia '$best', then Me '$meBest'"
    Wait-Until { (Text 'ProfileButton') -eq 'Profile: Me' -and (Text 'HistoryStatus') -like 'No finished sessions*' } 15 "Me's history" | Out-Null
    Check ((History-Items).Count -eq 0) "switching back to Me shows none of Mia's sessions"

    # W18: Profiles shows each profile's practice: Mia's session and stars, none for Me.
    Click 'ManageProfilesButton'
    Select-Item 'ProfilesList' 'Mia'
    $progress = Wait-Until { $t = Text 'ProfileProgress'; if ($t -like 'Mia: 1 session*') { $t } } 15 "Mia's progress"
    Check ($progress -match '★ [1-3] in total' -and $progress -like '*Songs (best stars)*★*' -and $progress -like '*Latest 1 session*') "Profiles shows Mia's sessions and stars: $progress"
    Shot '14-profile-progress'
    Select-Item 'ProfilesList' 'Me'
    Wait-Until { (Text 'ProfileProgress') -eq 'Me has no finished sessions yet.' } 15 "Me's empty progress" | Out-Null
    Check $true "Profiles shows each profile's own practice (Me: none)"
    # M0 #46 R1: an inactive profile's malformed history is set aside, and Profiles says so instead of "no sessions".
    $miaFile = Join-Path $historyDir "history-$($mia.id).json"
    $miaGood = Get-Content $miaFile -Raw
    Set-Content $miaFile '{"version":1,"entries":[{"id":"broken"}]}' -NoNewline
    Select-Item 'ProfilesList' 'Mia'
    $warn = Wait-Until { $t = Text 'ProfileProgress'; if ($t -like '⚠ Mia*could not be read*') { $t } } 15 "Mia's set-aside notice"
    Check ($warn -like '*history-*.json.unreadable*' -and (Test-Path "$miaFile.unreadable")) "Profiles reports a set-aside history: $($warn.Split([char]10)[0])"
    Select-Item 'ProfilesList' 'Me'
    Wait-Until { (Text 'ProfileProgress') -eq 'Me has no finished sessions yet.' } 15 "Me again" | Out-Null
    Select-Item 'ProfilesList' 'Mia'
    Wait-Until { (Text 'ProfileProgress') -like '⚠ Mia*' } 15 "the notice on a second look" | Out-Null
    Check $true 'the set-aside notice stays while Profiles is open'
    Set-Content $miaFile $miaGood -NoNewline
    Remove-Item "$miaFile.unreadable"
    # Rename, then delete with a second click.
    Set-Text 'ProfileName' 'Tom'
    Click 'ProfileAdd'
    Wait-Until { (Text 'ProfileStatus') -eq 'Added Tom.' } 15 'Tom to be added' | Out-Null
    Set-Text 'ProfileName' 'Tim'
    Click 'ProfileSave'
    Wait-Until { (Text 'ProfileStatus') -eq 'Saved.' } 15 'the rename' | Out-Null
    $names = @((Get-Content (Join-Path $historyDir 'profiles.json') -Raw | ConvertFrom-Json).profiles.name)
    Check (($names -join ',') -eq 'Me,Mia,Tim') "a profile is renamed ($($names -join ', '))"
    Click 'ProfileDelete'
    Check ((Text 'ProfileStatus') -eq 'Saved.' -and @((Get-Content (Join-Path $historyDir 'profiles.json') -Raw | ConvertFrom-Json).profiles).Count -eq 3) 'the first Delete click only asks'
    Click 'ProfileDelete'
    Wait-Until { (Text 'ProfileStatus') -eq 'Deleted Tim.' } 15 'the delete' | Out-Null
    $names = @((Get-Content (Join-Path $historyDir 'profiles.json') -Raw | ConvertFrom-Json).profiles.name)
    Check (($names -join ',') -eq 'Me,Mia') "the second click deletes it ($($names -join ', '))"
    Click 'CloseButton'
    Wait-Until { -not (Find 'ProfileName') } 15 'Profiles to close' | Out-Null

    # W38 (docs/ux.md Note reading drill): a set left before its end keeps nothing.
    $drillFile = Join-Path $historyDir 'drill-default.json'
    Click 'DrillStart'
    $prompt = Wait-Until { $t = Text 'DrillStaff'; if ($t -like 'Note to play: treble *') { $t } } 15 'the first drill prompt'
    Shot '14b-drill' 800
    Click 'PracticeBack'
    $drillHome = Wait-Until { $t = Text 'DrillHome'; if ($t -like 'One minute*') { $t } } 15 'Home after leaving the set'
    Check (-not (Test-Path $drillFile)) "a set left early is not kept ($prompt; Home: $drillHome)"
    # The fake piano that reads notes misses the first prompt once, then plays every prompt right: five in a row reach Bass.
    Select-Device 'Fake piano, reads notes (test)'
    Click 'ConnectButton'
    Click 'DrillStart'
    $level = Wait-Until { $t = Text 'DrillLevelText'; if ($t -eq 'Level 2 · Bass') { $t } } 60 'the drill to reach Bass'
    $summary = Wait-Until { $t = Text 'DrillSummary'; if ($t) { $t } } 60 'the end of the set'
    Shot '14c-drill-summary' 800
    Check ($summary -like '7 answered · 86 % right at the first try*' -and $summary -like '*Level reached: Bass*' -and $summary -match 'Missed most: [A-G][#b]?\d · 1') "the set climbs to $level and its summary shows the miss: $($summary -replace "`n", ' / ')"
    $sets = @(Wait-Until { if (Test-Path $drillFile) { $s = @((Get-Content $drillFile -Raw | ConvertFrom-Json).sets); if ($s.Count) { ,$s } } } 15 'the saved set')
    Check ($sets.Count -eq 1 -and $sets[0].answered -eq 7 -and $sets[0].rightFirstTry -eq 6 -and $sets[0].startLevel -eq 1 -and $sets[0].endLevel -eq 2) 'the finished set is saved to the profile''s drill file'
    # Again starts where the set ended, and a prompt is answered only once it is drawn (M0 #287 R1, R3).
    Click 'DrillAgain'
    $again = Wait-Until { $t = Text 'DrillStaff'; if ($t -like 'Note to play: *') { $t } } 15 'the next set''s first prompt'
    Check ((Text 'DrillLevelText') -eq 'Level 2 · Bass') "Again starts at the level reached ($again)"
    Click 'PracticeBack'
    $drillHome = Wait-Until { $t = Text 'DrillHome'; if ($t -like 'Last set: 86 % · * · Bass') { $t } } 15 'the last set on Home'
    $records = Wait-Until { $t = Text 'DrillRecords'; if ($t -like '*86 %*Bass*7 answered') { $t } } 15 'the set in 记录'
    Check $true "Home and 记录 show the set ($drillHome; $records)"
    Click 'DisconnectButton'
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Mia' } 15 'Mia in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    $miaDrill = Wait-Until { if ((Text 'ProfileButton') -eq 'Profile: Mia') { $t = Text 'DrillHome'; if ($t -like 'One minute*') { $t } } } 15 "Mia's drill card"
    Check ((Text 'DrillRecords') -eq 'No sets yet.') "another profile has none of the sets ($miaDrill)"
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Me' } 15 'Me in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { (Text 'ProfileButton') -eq 'Profile: Me' -and (Text 'DrillHome') -like 'Last set:*' } 15 "Me's last set again" | Out-Null

    # W39 (docs/ux.md Keyboard geography drill): the fake piano that finds keys misses the first key once, then finds every
    # key right: five in a row reach the black-key groups. The sets are kept apart from note reading.
    $keysFile = Join-Path $historyDir 'keys-default.json'
    Check ((Text 'KeysHome') -like 'One minute*') "Finding keys starts with no sets ($(Text 'KeysHome'))"
    Select-Device 'Fake piano, finds keys (test)'
    Click 'ConnectButton'
    Click 'KeysStart'
    $key = Wait-Until { $t = Text 'KeysPromptText'; if ($t -match '^Keys to find: [A-G]4$') { $t } } 15 'the first key to find'
    Shot '14d-keys' 300
    $level = Wait-Until { $t = Text 'DrillLevelText'; if ($t -eq 'Level 2 · Black-key groups') { $t } } 60 'finding keys to reach the black-key groups'
    $summary = Wait-Until { $t = Text 'DrillSummary'; if ($t) { $t } } 60 'the end of the finding keys set'
    Shot '14e-keys-summary' 800
    Check ($summary -like '7 answered · 86 % right at the first try*' -and $summary -like '*Level reached: Black-key groups*' -and $summary -match 'Missed most: [A-G]4 · 1') "the set (first key $key) climbs to $level and its summary shows the miss: $($summary -replace "`n", ' / ')"
    $sets = @(Wait-Until { if (Test-Path $keysFile) { $s = @((Get-Content $keysFile -Raw | ConvertFrom-Json).sets); if ($s.Count) { ,$s } } } 15 'the saved finding keys set')
    Check ($sets.Count -eq 1 -and $sets[0].answered -eq 7 -and $sets[0].startLevel -eq 1 -and $sets[0].endLevel -eq 2) 'the finished set is saved to the profile''s keys file'
    Check (@((Get-Content $drillFile -Raw | ConvertFrom-Json).sets).Count -eq 1) 'the note reading sets are untouched'
    Click 'DrillAgain'
    $again = Wait-Until { $t = Text 'KeysPromptText'; if ($t -like 'Keys to find: *') { $t } } 15 'the next finding keys prompt'
    Check ((Text 'DrillLevelText') -eq 'Level 2 · Black-key groups') "Again starts at the level reached ($again)"
    if ($again -like '*black keys*') {
        $count = Text 'KeysCount'
        Check ($count -match '^0 of [23]$') "a group shows how many keys are found ($count)"
    }
    Click 'PracticeBack'
    $keysHome = Wait-Until { $t = Text 'KeysHome'; if ($t -like 'Last set: 86 % · * · Black-key groups') { $t } } 15 'the last finding keys set on Home'
    Check ((Text 'DrillHome') -like 'Last set: 86 % · * · Bass') 'the note reading card still shows its own set'
    $records = Wait-Until { $t = Text 'KeysRecords'; if ($t -like '*86 %*Black-key groups*7 answered') { $t } } 15 'the finding keys set in 记录'
    Check ((Text 'DrillRecords') -notlike '*Black-key*') "记录 lists it under Finding keys only ($keysHome; $records)"
    Click 'DisconnectButton'
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Mia' } 15 'Mia in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    $miaKeys = Wait-Until { if ((Text 'ProfileButton') -eq 'Profile: Mia') { $t = Text 'KeysHome'; if ($t -like 'One minute*') { $t } } } 15 "Mia's finding keys card"
    Check ((Text 'KeysRecords') -eq 'No sets yet.') "another profile has none of the finding keys sets ($miaKeys)"
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Me' } 15 'Me in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { (Text 'ProfileButton') -eq 'Profile: Me' -and (Text 'KeysHome') -like 'Last set:*' } 15 "Me's finding keys set again" | Out-Null

    # W42 (docs/ux.md Play it back): the fake piano plays a phrase back only once it heard it; it plays one wrong key in the
    # first phrase, then all four right: three in a row reach level 2. The window is minimised as the first phrase is
    # about to play: the phrase stops and waits for Replay, which is not counted.
    $earFile = Join-Path $historyDir 'ear-default.json'
    Check ((Text 'EarHome') -like 'Short phrases*') "Play it back starts with no sets ($(Text 'EarHome'))"
    Select-Device 'Fake piano, plays it back (test)'
    Click 'ConnectButton'
    Click 'EarStart'
    $hwnd = [IntPtr]$script:Window.Current.NativeWindowHandle
    [void][PcWin]::ShowWindow($hwnd, 6) # SW_MINIMIZE, within the phrase's 600 ms lead or while it sounds
    Start-Sleep -Seconds 3
    [void][PcWin]::ShowWindow($hwnd, 9) # SW_RESTORE
    [void][PcWin]::SetForegroundWindow($hwnd)
    $starts = Wait-Until { $t = Text 'EarStarts'; if ($t -match '^Starts on [A-G]#?[0-9]$') { $t } } 15 'the first phrase'
    $stopped = Wait-Until { $t = Text 'EarStatus'; if ($t -like 'Stopped*') { $t } } 15 'the first phrase stopped by minimising'
    $hidden = (Get-ChildItem (Join-Path $historyDir 'logs') -Filter 'app-*.log' | Sort-Object Name | Get-Content -Raw) -join "`n"
    Check ($hidden -match 'Phrase 1 stopped: the window was hidden' -and $hidden -notmatch 'Phrase 1 released on the piano') "minimising stops the phrase, which does not resume ($stopped)"
    Shot '14f-ear' 200
    Click 'EarReplay'
    $summary = Wait-Until { $t = Text 'DrillSummary'; if ($t) { $t } } 90 'the end of the Play it back set'
    Shot '14g-ear-summary' 800
    Check ($summary -like '3/4 right at the first try*' -and $summary -like '*0 replays*' -and $summary -like '*Median *' -and $summary -like '*Level 1 → 2 · Three notes*') "the set ($starts) climbs to level 2: $($summary -replace "`n", ' / ')"
    $earLog = (Get-ChildItem (Join-Path $historyDir 'logs') -Filter 'app-*.log' | Sort-Object Name | Get-Content -Raw) -join "`n"
    $released = ([regex]::Matches($earLog, 'Phrase \d+ released on the piano: sustain off, all notes off')).Count
    Check ($earLog -match 'Phrase [A-G]#?\d( [A-G]#?\d)+ right in \d+ ms after a miss') 'the wrong key in the first phrase is graded a miss'
    Check ($released -ge 4 -and $earLog -notmatch 'NOT released on the piano') "every phrase ended with sustain off and All Notes Off on the piano ($released)"
    $sets = @(Wait-Until { if (Test-Path $earFile) { $s = @((Get-Content $earFile -Raw | ConvertFrom-Json).sets); if ($s.Count) { ,$s } } } 15 'the saved Play it back set')
    Check ($sets.Count -eq 1 -and $sets[0].answered -eq 4 -and $sets[0].rightFirstTry -eq 3 -and $sets[0].startLevel -eq 1 -and $sets[0].endLevel -eq 2) 'the finished set is saved to the profile''s ear file'
    Click 'PracticeBack'
    $earHome = Wait-Until { $t = Text 'EarHome'; if ($t -eq 'Last set: 3/4 · Level 2') { $t } } 15 'the last Play it back set on Home'
    $records = Wait-Until { $t = Text 'EarRecords'; if ($t -like '*3/4 · Level 2*0 replays') { $t } } 15 'the Play it back set in 记录'
    Check ((Text 'KeysRecords') -notlike '*3/4*') "记录 lists it under Play it back only ($earHome; $records)"
    Click 'DisconnectButton'
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Mia' } 15 'Mia in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    $miaEar = Wait-Until { if ((Text 'ProfileButton') -eq 'Profile: Mia') { $t = Text 'EarHome'; if ($t -like 'Short phrases*') { $t } } } 15 "Mia's Play it back card"
    Check ((Text 'EarRecords') -eq 'No sets yet.') "another profile has none of the Play it back sets ($miaEar)"
    # M0 #331 R1 (and the same for note reading and finding keys): while Me's sets cannot be read (the files are locked) a
    # failed read is never taken for no sets: Start stays off, Try again reads them again, and once they are read each set
    # starts at the level reached; the files are never written.
    $locked = @(
        @{ File = $earFile; Home = 'EarHome'; Start = 'EarStart'; Retry = 'EarRetry'; Started = 'Play it back set started at level (\d)' },
        @{ File = $drillFile; Home = 'DrillHome'; Start = 'DrillStart'; Retry = 'DrillRetry'; Started = 'Note reading set started at level (\d)' },
        @{ File = $keysFile; Home = 'KeysHome'; Start = 'KeysStart'; Retry = 'KeysRetry'; Started = 'Finding keys set started at level (\d)' })
    function App-Log { (Get-ChildItem (Join-Path $historyDir 'logs') -Filter 'app-*.log' | Sort-Object Name | Get-Content -Raw) -join "`n" }
    function Started-Level([string]$Pattern) { $m = [regex]::Matches((App-Log), $Pattern); if ($m.Count) { $m[$m.Count - 1].Groups[1].Value } }
    foreach ($k in $locked) {
        $k.Hash = (Get-FileHash $k.File).Hash
        $k.Level = "$((@((Get-Content $k.File -Raw | ConvertFrom-Json).sets) | Sort-Object { [DateTimeOffset]$_.finishedAt } -Descending | Select-Object -First 1).endLevel)"
    }
    $locks = @($locked | ForEach-Object { [System.IO.File]::Open($_.File, 'Open', 'Read', 'None') })
    try {
        Click 'ProfileButton'
        (Wait-Until { Find-Pick 'Me' } 15 'Me in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
        foreach ($k in $locked) {
            $failedHome = Wait-Until { if ((Text 'ProfileButton') -eq 'Profile: Me') { $t = Text $k.Home; if ($t -like 'Your sets could not be read*') { $t } } } 15 "Me's unreadable sets ($($k.Home))"
            Wait-Until { (Find $k.Retry).Current.IsEnabled } 15 "Try again ($($k.Retry))" | Out-Null
            Check (-not (Find $k.Start).Current.IsEnabled) "a failed read keeps $($k.Start) off and offers Try again ($failedHome)"
        }
        $failures = ([regex]::Matches((App-Log), 'sets could not be read')).Count
        Click 'NoticeRetry'
        Wait-Until { ([regex]::Matches((App-Log), 'sets could not be read')).Count -gt $failures } 15 'the failed read again' | Out-Null
        foreach ($k in $locked) { Wait-Until { (Find $k.Retry).Current.IsEnabled } 15 "Try again after the second failed read ($($k.Retry))" | Out-Null }
        Check (@($locked | Where-Object { (Find $_.Start).Current.IsEnabled -or (Text $_.Home) -notlike 'Your sets could not be read*' }).Count -eq 0) 'Try again while the sets still cannot be read keeps every Start off'
    } finally {
        $locks | ForEach-Object { $_.Dispose() }
    }
    foreach ($k in $locked) {
        Click $k.Retry
        $readHome = Wait-Until { $t = Text $k.Home; if ($t -like 'Last set:*' -and (Find $k.Start).Current.IsEnabled) { $t } } 15 "the sets read again ($($k.Home))"
        $starts = ([regex]::Matches((App-Log), $k.Started)).Count
        Click $k.Start
        $level = Wait-Until { if (([regex]::Matches((App-Log), $k.Started)).Count -gt $starts) { Started-Level $k.Started } } 15 "$($k.Start) after the sets were read again"
        Check ($level -eq $k.Level -and $level -ne '1') "after Try again ($readHome) $($k.Start) starts at the level reached, not level 1 (level $level)"
        Click 'PracticeBack'
        Wait-Until { (Text $k.Home) -eq $readHome } 15 "Home again ($($k.Home))" | Out-Null
        Check ((Get-FileHash $k.File).Hash -eq $k.Hash) "$(Split-Path $k.File -Leaf) is never written after a failed read (and a set left early is not kept)"
    }

    # M0 #55: a stopped practice (one completed pass, goal not reached) whose save fails is never lost silently. Me's history
    # file is replaced by a folder, so every write to it fails.
    $meFile = Join-Path $historyDir 'history-default.json'
    function Stop-After-One-Pass([string]$What) {
        (Find 'GoalBox').GetCurrentPattern([System.Windows.Automation.RangeValuePattern]::Pattern).SetValue(3)
        Select-Device 'Fake piano (test)'
        Click 'ConnectButton'
        $started = Get-Date
        Wait-Until { (Text 'ProgressText') -like '*Pass 2*' } 180 "a completed pass ($What)" | Out-Null
        Click 'DisconnectButton'
        return (Get-Date) - $started
    }
    Stop-After-One-Pass 'before a profile switch' | Out-Null
    Remove-Item $meFile -ErrorAction SilentlyContinue
    New-Item -ItemType Directory $meFile | Out-Null
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Mia' } 15 'Mia in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { Find-Name 'Me: Could not save this session to the history' } 30 "the failed save of Me's practice after switching to Mia" | Out-Null
    Check $true "switching profiles reports the old profile's failed save by its name"
    Click 'ProfileButton'
    (Wait-Until { Find-Pick 'Me' } 15 'Me in the picker').GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { (Text 'ProfileButton') -eq 'Profile: Me' } 15 'Me again' | Out-Null
    # M0 #66: the practice is left by Restart (its save fails in the background) and the new one has no pass to save;
    # closing must still wait for the earlier saves (this one and the one from the switch) and ask.
    $onePass = @(Stop-After-One-Pass 'before a restart')[-1]
    Click 'RestartButton'
    Wait-Until { (Text 'ProgressText') -like 'Pass 1*' } 15 'the restarted practice' | Out-Null
    # M0 #71: the fake piano keeps playing the new practice while the window waits to close; closing ended that practice
    # (no pass yet), so the pass the piano completes meanwhile is not practice to save.
    Select-Device 'Fake piano (test)'
    Click 'ConnectButton'
    $script:Window.GetCurrentPattern([System.Windows.Automation.WindowPattern]::Pattern).Close()
    Wait-Until { Find-Name 'Practice not saved' } 15 'the Practice not saved dialog on close' | Out-Null
    $closeAnyway = Wait-Until { Find-Name 'Close anyway' } 10 'the Close anyway button'
    Check (-not $proc.HasExited -and [bool]$closeAnyway) 'closing with a practice left unsaved by a restart keeps the window and offers Retry or Close anyway'
    Start-Sleep -Seconds ([int]$onePass.TotalSeconds + 5) # the fake piano would complete a pass by now
    Remove-Item $meFile
    Click 'PrimaryButton'
    Check ($proc.WaitForExit(15000)) 'after Retry succeeds the window closes'
    $kept = Saved-History
    Check ($kept.Count -eq 2 -and -not ($kept | Where-Object goalReached)) "Retry saved both left practices (switch and restart) and nothing played after closing ($($kept.Count) entries)"

    # Dark theme (test-only override): with two profiles the app starts on the picker; Mia's practice follows.
    if (-not $proc.HasExited) { Stop-Process -Id $proc.Id }
    $proc.WaitForExit()
    $env:PIANOCOACH_THEME = 'Dark'
    $proc = Start-Process -FilePath $App -PassThru
    $script:Window = Wait-Until { App-Window } 60 'the dark app window'
    $pick = Wait-Until { Find-Pick 'Mia' } 30 'the picker on start with two profiles'
    Wait-Until { Find 'PickerTitle' } 15 'the picker title' | Out-Null
    Check $true 'with more than one profile the app starts on the profile picker'
    Shot '16-dark-picker' 2500
    $pick.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
    Wait-Until { (Text 'ProfileButton') -eq 'Profile: Mia' -and (History-Items).Count -eq 1 } 15 "Mia's history after a restart" | Out-Null
    Shot '17-dark-practice' 1500
    # docs/ux.md screenshots in the dark theme: home, library, piece detail, settings.
    Go-Page 'Home'
    Wait-Until { Find-Once 'TodayText' } 15 'the dark home page' | Out-Null
    Shot '18-dark-home' 1000
    Go-Page 'Library'
    $row = Wait-Until { $r = @(Library-Rows); if ($r.Count -gt 0) { $r[0] } } 15 'the dark library rows'
    Shot '19-dark-library' 1000
    $row.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select()
    Click 'LibraryOpen'
    Wait-Until { Find-Once 'DetailStart' } 15 'the dark detail page' | Out-Null
    Shot '20-dark-detail' 1000
    Go-Page 'Settings'
    Wait-Until { Find-Once 'SettingsImport' } 15 'the dark settings page' | Out-Null
    Shot '21-dark-settings' 1000
    Write-Host 'Fake piano end-to-end: all checks passed.'
}
catch {
    if ($script:Window) { try { Shot 'failure' } catch { } }
    throw
}
finally {
    Remove-Item Env:PIANOCOACH_THEME -ErrorAction SilentlyContinue
    if (-not $proc.HasExited) { Stop-Process -Id $proc.Id }
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
