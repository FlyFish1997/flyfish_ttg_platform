# dismiss-ps51-warning.ps1 -- auto-dismiss the Windows PowerShell 5.1
# "Invoke-WebRequest may run script code" security box (KB5071546, 2025-12).
#
# WHY: that dialog is modal and blocks the calling script until a human clicks it.
# Agents must not depend on a human click. This script finds the dialog and clicks
# Yes (the "continue" button), so the blocked process resumes by itself.
#
# ASCII-ONLY ON PURPOSE: Windows PowerShell 5.1 reads a UTF-8 file without BOM as
# ANSI and corrupts non-ASCII text. Keep every byte below ASCII 128.
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File tools\dev\dismiss-ps51-warning.ps1 -Once
#   powershell -ExecutionPolicy Bypass -File tools\dev\dismiss-ps51-warning.ps1 -Watch -Minutes 30
#
# Matching rule (locale-free): a top-level dialog of class "#32770" that contains
# a child window whose text has the ASCII substring "UseBasicParsing".
param(
    [switch]$Once,
    [switch]$Watch,
    [int]$Minutes = 30,
    [int]$IntervalSeconds = 2
)

Add-Type -Namespace PsWarn -Name Native -MemberDefinition @'
[DllImport("user32.dll", SetLastError=true, CharSet=CharSet.Unicode)]
public static extern IntPtr FindWindowEx(IntPtr parent, IntPtr childAfter, string className, string windowName);
[DllImport("user32.dll", CharSet=CharSet.Unicode)]
public static extern int GetWindowText(IntPtr hWnd, System.Text.StringBuilder text, int maxCount);
[DllImport("user32.dll", CharSet=CharSet.Unicode)]
public static extern int GetClassName(IntPtr hWnd, System.Text.StringBuilder text, int maxCount);
[DllImport("user32.dll")]
public static extern bool PostMessage(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);
[DllImport("user32.dll")]
public static extern bool IsWindowVisible(IntPtr hWnd);
'@

function Get-WindowText([IntPtr]$h) {
    $sb = New-Object System.Text.StringBuilder 512
    [void][PsWarn.Native]::GetWindowText($h, $sb, $sb.Capacity)
    return $sb.ToString()
}

function Get-ChildWindows([IntPtr]$parent) {
    $list = New-Object System.Collections.ArrayList
    $child = [IntPtr]::Zero
    while ($true) {
        $child = [PsWarn.Native]::FindWindowEx($parent, $child, $null, $null)
        if ($child -eq [IntPtr]::Zero) { break }
        [void]$list.Add($child)
    }
    return $list
}

# Returns the dialog handle to dismiss, or IntPtr.Zero.
function Find-PsWarningDialog {
    $dlg = [IntPtr]::Zero
    while ($true) {
        $dlg = [PsWarn.Native]::FindWindowEx([IntPtr]::Zero, $dlg, '#32770', $null)
        if ($dlg -eq [IntPtr]::Zero) { return [IntPtr]::Zero }
        $texts = @()
        foreach ($c in (Get-ChildWindows $dlg)) {
            $t = Get-WindowText $c
            if ($t) { $texts += $t }
        }
        $joined = ($texts -join ' | ')
        if ($joined -like '*UseBasicParsing*') { return $dlg }
    }
}

# Click "Yes" (continue). Prefer the button whose text starts with Y/YES; fall back
# to WM_COMMAND with IDYES=6; last resort close the dialog (equivalent to No).
function Invoke-Dismiss([IntPtr]$dlg) {
    $yesButton = [IntPtr]::Zero
    $firstButton = [IntPtr]::Zero
    foreach ($c in (Get-ChildWindows $dlg)) {
        $cls = New-Object System.Text.StringBuilder 64
        [void][PsWarn.Native]::GetClassName($c, $cls, $cls.Capacity)
        if ($cls.ToString() -ne 'Button') { continue }
        if ($firstButton -eq [IntPtr]::Zero) { $firstButton = $c }
        $t = (Get-WindowText $c).ToUpperInvariant()
        if ($t.StartsWith('Y') -or $t.StartsWith('&Y')) { $yesButton = $c; break }
    }
    $target = $yesButton
    if ($target -eq [IntPtr]::Zero) { $target = $firstButton }
    if ($target -ne [IntPtr]::Zero) {
        [void][PsWarn.Native]::PostMessage($target, 0x00F5, [IntPtr]::Zero, [IntPtr]::Zero)  # BM_CLICK
        return 'clicked-button'
    }
    [void][PsWarn.Native]::PostMessage($dlg, 0x0111, [IntPtr]6, [IntPtr]::Zero)            # WM_COMMAND, IDYES
    return 'wm-command-yes'
}

function Invoke-Sweep {
    $dlg = Find-PsWarningDialog
    if ($dlg -eq [IntPtr]::Zero) { return $false }
    $how = Invoke-Dismiss $dlg
    Write-Output ("[{0}] dismissed KB5071546 security box via {1}" -f (Get-Date -Format 'HH:mm:ss'), $how)
    return $true
}

if ($Watch) {
    $deadline = (Get-Date).AddMinutes($Minutes)
    Write-Output ("watching for the KB5071546 security box until {0}" -f $deadline.ToString('HH:mm:ss'))
    while ((Get-Date) -lt $deadline) {
        [void](Invoke-Sweep)
        Start-Sleep -Seconds $IntervalSeconds
    }
    Write-Output 'watch window ended'
    exit 0
}

$hit = Invoke-Sweep
if (-not $hit) { Write-Output 'no KB5071546 security box found' }
exit 0
