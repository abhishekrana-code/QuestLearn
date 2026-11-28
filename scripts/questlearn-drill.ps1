# Re-runs the QuestLearn watchdog drills: kill the preview, kill the backend, and
# stage a live but unanswering service for each start-in-progress guard, so those
# branches are proved instead of only read. The preview is staged by hiding the page
# it serves; the backend is staged by suspending its threads, which leaves the port
# open and the process in the list while /actuator/health hangs.
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\questlearn-drill.ps1
#
# Needs an elevated shell. The QuestLearn watchdog task runs as SYSTEM and holds
# logs\watchdog.lock, and the listeners it starts can only be stopped with
# administrator rights, so the script stops the task, runs a manual watchdog in its
# place with -FailMinutes 0 -NoAlert, and starts the task again at the end.
#
# Each case waits for the log line that proves what happened rather than only for a
# port to answer: a restarted service answered, the start guard waited, and the
# guard path logged that no alert was needed. -NoAlert means a drill never mails.
#
# The stack and the task are always put back, even when a case fails. Exit code 0
# means every case passed and the stack was restored; 1 means look at the FAIL line.

$ErrorActionPreference = 'Stop'

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = New-Object Security.Principal.WindowsPrincipal($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this from an elevated PowerShell: it stops a SYSTEM task and the listeners that task started.'
}

$root = Split-Path -Parent $PSScriptRoot
$logs = Join-Path $root 'logs'
$frontend = Join-Path $root 'questlearn-frontend'
$watchdogScript = Join-Path $PSScriptRoot 'questlearn-watchdog.ps1'
$logFile = Join-Path $logs 'watchdog.log'
$healthUrl = 'http://localhost:8091/actuator/health'
$previewUrl = 'http://localhost:5180/'
$watchdogTask = 'QuestLearn watchdog'
$demoTask = 'QuestLearn demo'
$previewIndex = Join-Path $frontend 'dist\index.html'
$previewIndexAside = "$previewIndex.off"
New-Item -ItemType Directory -Force -Path $logs | Out-Null

. (Join-Path $PSScriptRoot 'questlearn-common.ps1')

# Suspending is the only way to make the running JVM exist without answering: the
# port stays bound and Win32_Process still lists it, so the guard sees a start that
# is in progress rather than a dead service.
if (-not ('QuestLearnProcess' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class QuestLearnProcess {
    [DllImport("kernel32.dll", SetLastError = true)]
    public static extern IntPtr OpenProcess(int access, bool inherit, int pid);

    [DllImport("kernel32.dll", SetLastError = true)]
    public static extern bool CloseHandle(IntPtr handle);

    [DllImport("ntdll.dll")]
    public static extern int NtSuspendProcess(IntPtr handle);

    [DllImport("ntdll.dll")]
    public static extern int NtResumeProcess(IntPtr handle);
}
'@
}

$results = @()

function Test-Url {
    param([string]$Url, [int]$TimeoutSeconds = 5)
    try {
        $response = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec $TimeoutSeconds
        return $response.StatusCode -eq 200
    } catch {
        return $false
    }
}

function Wait-Url {
    param([string]$Url, [int]$Seconds = 60)
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-Url -Url $Url) { return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

function Test-LockFree {
    try {
        $lock = [System.IO.File]::Open((Join-Path $logs 'watchdog.lock'), [System.IO.FileMode]::OpenOrCreate,
            [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
        $lock.Close()
        return $true
    } catch {
        return $false
    }
}

function Wait-Lock {
    param([bool]$Free, [int]$Seconds = 20)
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        if ((Test-LockFree) -eq $Free) { return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

function Get-LogLines {
    if (Test-Path $logFile) { return @(Get-Content $logFile) }
    return @()
}

# Only the lines written since $Mark, so an earlier run cannot satisfy a case.
function Get-LogTail {
    param([int]$Mark)
    return @(Get-LogLines | Select-Object -Skip $Mark)
}

function Wait-LogLine {
    param([int]$Mark, [string]$Pattern, [int]$Seconds = 45)
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        if ((Get-LogTail -Mark $Mark) -match $Pattern) { return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}

function Add-Result {
    param([string]$Case, [bool]$Passed, [string]$Detail)
    $script:results += [pscustomobject]@{ Case = $Case; Passed = $Passed; Detail = $Detail }
}

$manual = $null
$stackRestored = $false

try {
    if (-not (Test-Url -Url $healthUrl) -or -not (Test-Url -Url $previewUrl)) {
        throw 'The stack is not answering before the drill; the backend on 8091 and the preview on 5180 must both be up.'
    }

    # Under ErrorActionPreference Stop a task that is already stopped throws.
    try { Stop-ScheduledTask -TaskName $watchdogTask } catch { }
    if (-not (Wait-Lock -Free $true -Seconds 15)) {
        throw 'logs\watchdog.lock is still held; stop the other watchdog before drilling.'
    }

    $manual = Start-Process -FilePath 'powershell' `
        -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', ('"{0}"' -f $watchdogScript),
            '-IntervalSeconds', '2', '-FailMinutes', '0', '-NoAlert' `
        -WindowStyle Hidden `
        -PassThru `
        -RedirectStandardOutput (Join-Path $logs 'drill-watchdog.log') `
        -RedirectStandardError (Join-Path $logs 'drill-watchdog.err.log')
    if (-not (Wait-Lock -Free $false -Seconds 15)) {
        throw 'The manual watchdog did not take logs\watchdog.lock.'
    }
    "Manual watchdog running (pid $($manual.Id)); the SYSTEM task is stopped for the drill."

    # 1. The preview is killed: nothing is left to guard, so the restart path must
    #    stop the (already empty) port, start preview again and mail the restart.
    $mark = (Get-LogLines).Count
    $stoppedPreview = Stop-Backend -Port 5180
    $previewOutage = -not (Test-Url -Url $previewUrl)
    $previewBack = Wait-Url -Url $previewUrl -Seconds 60
    $previewRestartLine = Wait-LogLine -Mark $mark -Pattern 'Preview answered again after' -Seconds 20
    # The alert line lands just after the recovery line, sometimes in the same
    # second, so it is waited for rather than read once.
    $previewMailLine = Wait-LogLine -Mark $mark -Pattern 'Alert not sent \(-NoAlert\): \[QuestLearn\] Preview restarted' -Seconds 20
    Add-Result 'preview kill' ($previewOutage -and $previewBack -and $previewRestartLine -and $previewMailLine) `
        "stopped: $stoppedPreview; outage seen: $previewOutage; answered again: $previewBack; restart logged: $previewRestartLine; alert logged: $previewMailLine"

    # 2. The backend is killed: the same restart path, with the jar and its longer
    #    start budget.
    $mark = (Get-LogLines).Count
    $stoppedBackend = Stop-Backend -Port 8091
    $backendOutage = -not (Test-Url -Url $healthUrl)
    $backendBack = Wait-Url -Url $healthUrl -Seconds 120
    $backendRestartLine = Wait-LogLine -Mark $mark -Pattern 'Backend answered again after' -Seconds 30
    $backendMailLine = Wait-LogLine -Mark $mark -Pattern 'Alert not sent \(-NoAlert\): \[QuestLearn\] Backend restarted' -Seconds 20
    Add-Result 'backend kill' ($backendOutage -and $backendBack -and $backendRestartLine -and $backendMailLine) `
        "stopped: $stoppedBackend; outage seen: $backendOutage; answered again: $backendBack; restart logged: $backendRestartLine; alert logged: $backendMailLine"

    # 3. The preview stays alive but stops answering, by hiding the page it serves.
    #    The guard must wait for it instead of killing it, and must send no mail.
    $mark = (Get-LogLines).Count
    if (-not (Test-Url -Url $previewUrl)) {
        Add-Result 'preview start guard' $false 'skipped: the preview is not answering, so there is no live process to guard'
    } else {
        $guardWaited = $false
        $guardRecovered = $false
        $guardNoRestart = $false
        $guardNoAlert = $false
        $guardMailed = $true
        $staged = $false
        try {
            Move-Item -LiteralPath $previewIndex -Destination $previewIndexAside -Force
            $staged = $true
            $unanswered = -not (Test-Url -Url $previewUrl)
            $guardWaited = Wait-LogLine -Mark $mark -Pattern 'process exists but is not answering' -Seconds 45
            Move-Item -LiteralPath $previewIndexAside -Destination $previewIndex -Force
            $staged = $false
            $guardRecovered = Wait-Url -Url $previewUrl -Seconds 30
            $guardNoRestart = Wait-LogLine -Mark $mark -Pattern 'without a restart' -Seconds 20
            $guardNoAlert = Wait-LogLine -Mark $mark -Pattern 'No alert needed' -Seconds 10
            $guardMailed = @((Get-LogTail -Mark $mark) | Where-Object { $_ -match 'Alert not sent|Alert: ' }).Count -gt 0
        } finally {
            if ($staged -and (Test-Path $previewIndexAside)) {
                Move-Item -LiteralPath $previewIndexAside -Destination $previewIndex -Force
            }
        }
        Add-Result 'preview start guard' ($unanswered -and $guardWaited -and $guardRecovered -and $guardNoRestart -and $guardNoAlert -and -not $guardMailed) `
            "answered nothing: $unanswered; guard waited: $guardWaited; answered on its own: $guardRecovered; no-restart line: $guardNoRestart; no-alert line: $guardNoAlert; mail attempted: $guardMailed"
    }

    # 4. The backend stays alive but stops answering: its threads are suspended, so
    #    the port is open and the JVM is still listed while health hangs. The guard
    #    must wait for that JVM instead of killing it and starting another.
    $mark = (Get-LogLines).Count
    $backendPid = @(Get-BackendOwner -Port 8091) | Select-Object -First 1
    if (-not $backendPid -or -not (Test-Url -Url $healthUrl)) {
        Add-Result 'backend start guard' $false 'skipped: no answering backend listener to suspend'
    } else {
        $healthHung = $false
        $backendGuardWaited = $false
        $backendBack = $false
        $backendNoRestart = $false
        $backendNoAlert = $false
        $backendMailed = $true
        $suspended = $false
        $handle = [QuestLearnProcess]::OpenProcess(0x0800, $false, [int]$backendPid)
        try {
            if ($handle -eq [IntPtr]::Zero) { throw "Cannot open pid $backendPid to suspend it." }
            [QuestLearnProcess]::NtSuspendProcess($handle) | Out-Null
            $suspended = $true
            $healthHung = -not (Test-Url -Url $healthUrl -TimeoutSeconds 6)
            $backendGuardWaited = Wait-LogLine -Mark $mark -Pattern 'A backend process exists but is not answering' -Seconds 60
            [QuestLearnProcess]::NtResumeProcess($handle) | Out-Null
            $suspended = $false
            $backendBack = Wait-Url -Url $healthUrl -Seconds 30
            $backendNoRestart = Wait-LogLine -Mark $mark -Pattern 'without a restart' -Seconds 25
            $backendNoAlert = Wait-LogLine -Mark $mark -Pattern 'No alert needed' -Seconds 10
            $backendMailed = @((Get-LogTail -Mark $mark) | Where-Object { $_ -match 'Alert not sent|Alert: ' }).Count -gt 0
        } finally {
            if ($suspended) { [QuestLearnProcess]::NtResumeProcess($handle) | Out-Null }
            if ($handle -ne [IntPtr]::Zero) { [QuestLearnProcess]::CloseHandle($handle) | Out-Null }
        }
        Add-Result 'backend start guard' ($healthHung -and $backendGuardWaited -and $backendBack -and $backendNoRestart -and $backendNoAlert -and -not $backendMailed) `
            "health hung: $healthHung; guard waited: $backendGuardWaited; answered on its own: $backendBack; no-restart line: $backendNoRestart; no-alert line: $backendNoAlert; mail attempted: $backendMailed"
    }
} finally {
    if (Test-Path $previewIndexAside) {
        Move-Item -LiteralPath $previewIndexAside -Destination $previewIndex -Force
    }
    if ($manual -and -not $manual.HasExited) {
        Stop-Process -Id $manual.Id -Force -ErrorAction SilentlyContinue
    }
    # Stop-Process leaves the started services behind, and the demo task wants to
    # start them itself, so the ports are cleared before it runs.
    Stop-Backend -Port 8091 | Out-Null
    Stop-Backend -Port 5180 | Out-Null
    try { Start-ScheduledTask -TaskName $demoTask } catch { }
    $stackUp = (Wait-Url -Url $healthUrl -Seconds 180) -and (Wait-Url -Url $previewUrl -Seconds 60)
    try { Start-ScheduledTask -TaskName $watchdogTask } catch { }
    $stackRestored = $stackUp -and (Wait-Lock -Free $false -Seconds 20)
}

foreach ($result in $results) {
    $status = if ($result.Passed) { 'PASS' } else { 'FAIL' }
    '{0} {1}: {2}' -f $status, $result.Case, $result.Detail
}
'Stack restored and watchdog task running: {0}' -f $stackRestored

$failures = @($results | Where-Object { -not $_.Passed }).Count
if ($failures -eq 0 -and $stackRestored) { exit 0 } else { exit 1 }
