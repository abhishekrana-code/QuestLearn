# Restarts the QuestLearn backend when it stops answering on 8091, and the preview
# that serves the public demo on 5180, and says so.
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\questlearn-watchdog.ps1
#
# Both services go through one loop over $services. A row says how to probe the
# service, how to start it, how a start in progress is recognised, how long its start
# may take, what to call it and which log to point at. A third thing to watch would
# be a third row, not a second copy of the failure timer, the alert and the restart
# bookkeeping.
#
# It polls /actuator/health and the preview's root page every 30 seconds and only
# acts after one of them has been unhealthy for two minutes, so a rebuild by
# questlearn-watch-java.ps1 (about 27 seconds) or a restore (about 30) never looks
# like a death. They are watched separately because the Funnel answers 502 while
# nobody listens on 5180 even when the API is perfectly healthy.
#
# When a service stays unhealthy: a start that is visibly in progress is allowed to
# finish first, because stopping it throws that work away; otherwise the process that
# owns its port is stopped, the service is started again, and its page is awaited.
# Then it emails the same address the backup check uses, one email per outage, plus a
# follow-up only if the first one said the service was still down and it later came
# back, so a service that cannot start does not mail on every attempt. A wait that
# ends with the service answering on its own is not mailed at all, and the log says
# so: nothing was restarted, so a restart mail would be untrue.
#
#   -IntervalSeconds 30        how often the checks run
#   -FailMinutes 2             unhealthy for this long before a restart
#   -RestartTimeoutSeconds 480 how long one backend start may take before it is killed
#   -NoAlert                   log the alerts instead of sending them, for a drill

param(
    [int]$IntervalSeconds = 30,
    [int]$FailMinutes = 2,
    # A backend start takes about 10s on an idle machine and was measured at 71s
    # under load, but 245s when the logon task started it while Windows was still
    # booting. The old 180s budget was shorter than that start, so the watchdog
    # killed a JVM that was still loading classes, started over, and mailed "still
    # down" thirty seconds before the retry answered. Eight minutes covers a
    # boot-time start and still bounds a real crash loop.
    [int]$RestartTimeoutSeconds = 480,
    [switch]$NoAlert
)

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$backend = Join-Path $root 'questlearn-backend'
$frontend = Join-Path $root 'questlearn-frontend'
$logs = Join-Path $root 'logs'
$jar = Join-Path $backend 'target\questlearn-1.0.0.jar'
$logFile = Join-Path $logs 'watchdog.log'
$previewUrl = 'http://localhost:5180/'
New-Item -ItemType Directory -Force -Path $logs | Out-Null

# Two watchdogs would fight over the same ports, so a second copy exits immediately.
# A file opened with FileShare.None is the lock: unlike a named mutex it needs no
# privilege to create across sessions, it works between the SYSTEM task and a manual
# run, and the handle is released by the operating system even if the script is
# killed mid-restart.
$lockPath = Join-Path $logs 'watchdog.lock'
try {
    $lock = [System.IO.File]::Open($lockPath, [System.IO.FileMode]::OpenOrCreate,
        [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
} catch {
    Write-Output 'Another QuestLearn watchdog is already running.'
    exit 0
}

function Write-Log {
    param([string]$Message)
    $line = '[{0:yyyy-MM-dd HH:mm:ss}] {1}' -f (Get-Date), $Message
    # Console, not the pipeline: inside Restart-Service the pipeline is the function's
    # return value, so Write-Output there swallowed the log lines into the result.
    [Console]::Out.WriteLine($line)
    Add-Content -Path $logFile -Value $line -Encoding utf8
}

. (Join-Path $PSScriptRoot 'questlearn-common.ps1')

function Send-Alert {
    param([string]$Subject, [string]$Body)
    if ($NoAlert) {
        Write-Log "Alert not sent (-NoAlert): $Subject"
        return
    }
    $notifier = Join-Path $PSScriptRoot 'questlearn-notify.ps1'
    try {
        $output = & powershell -NoProfile -ExecutionPolicy Bypass -File $notifier -Subject $Subject -Body $Body 2>&1
        $code = $LASTEXITCODE
        foreach ($line in $output) { Write-Log "Alert: $line" }
        if ($code -ne 0) { Write-Log 'The alert could not be delivered.' }
    } catch {
        Write-Log "The alert could not be sent: $($_.Exception.Message)"
    }
}

# The preview is the only service here whose probe is a plain page, so its probe and
# its start live with it rather than in the shared helpers.
function Test-Preview {
    try {
        $response = Invoke-WebRequest -Uri $previewUrl -UseBasicParsing -TimeoutSec 5
        return $response.StatusCode -eq 200
    } catch {
        return $false
    }
}

# The production build, not the dev server: the Funnel proxies to this port and the
# public demo is served from dist.
function Start-Preview {
    Start-Process -FilePath 'cmd.exe' `
        -ArgumentList '/c', 'npm run preview' `
        -WorkingDirectory $frontend `
        -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $logs 'frontend.log') `
        -RedirectStandardError (Join-Path $logs 'frontend.err.log')
}

# One restart for every service, driven by the row: wait out a start that is already
# running, otherwise stop whatever owns the port, start it again, await the probe.
function Restart-Service {
    param([pscustomobject]$Service)

    if ($Service.StartInProgress -and (& $Service.StartInProgress)) {
        Write-Log "A $($Service.DisplayName) process exists but is not answering; waiting for it to finish starting."
        $waitTimer = [System.Diagnostics.Stopwatch]::StartNew()
        while ($waitTimer.Elapsed.TotalSeconds -lt $Service.TimeoutSeconds) {
            Start-Sleep -Seconds 3
            if (& $Service.Probe) {
                Write-Log ('{0} answered again after {1:N0} seconds, without a restart.' -f $Service.Name, $waitTimer.Elapsed.TotalSeconds)
                return @{ Stopped = 'nothing, the start in progress was allowed to finish'; Recovered = $true; Waited = $true; Seconds = [math]::Round($waitTimer.Elapsed.TotalSeconds, 0) }
            }
            if (-not (& $Service.StartInProgress)) { break }
        }
        Write-Log 'The start in progress did not become healthy; stopping it and starting again.'
    }

    # Stop-Backend is the shared "stop whatever owns this port" helper; it takes the
    # port as a parameter and is not backend-specific.
    $stopped = Stop-Backend -Port $Service.Port
    Write-Log "Stopped $($Service.DisplayName): $stopped"
    & $Service.Start

    $timer = [System.Diagnostics.Stopwatch]::StartNew()
    while ($timer.Elapsed.TotalSeconds -lt $Service.TimeoutSeconds) {
        Start-Sleep -Seconds 3
        if (& $Service.Probe) {
            Write-Log ('{0} answered again after {1:N0} seconds.' -f $Service.Name, $timer.Elapsed.TotalSeconds)
            return @{ Stopped = $stopped; Recovered = $true; Waited = $false; Seconds = [math]::Round($timer.Elapsed.TotalSeconds, 0) }
        }
    }
    Write-Log "$($Service.Name) still not answering $($Service.TimeoutSeconds) seconds after the restart."
    return @{ Stopped = $stopped; Recovered = $false; Waited = $false; Seconds = $Service.TimeoutSeconds }
}

# One alert for every service and every kind of message. The row supplies the names,
# the URL label, the log and the manual command, so the prose stays in one place.
function Send-ServiceAlert {
    param(
        [pscustomobject]$Service,
        [ValidateSet('Restarted', 'StillDown', 'BackUp')][string]$Kind,
        [double]$MinutesDown = 0,
        [int]$Attempt = 1,
        $Outcome
    )

    $subject = switch ($Kind) {
        'Restarted' { "[QuestLearn] $($Service.Name) restarted on $($env:COMPUTERNAME)" }
        'StillDown' { "[QuestLearn] $($Service.Name) is still down on $($env:COMPUTERNAME)" }
        'BackUp' { "[QuestLearn] $($Service.Name) back up on $($env:COMPUTERNAME)" }
    }

    $lines = switch ($Kind) {
        'Restarted' { "The QuestLearn $($Service.DisplayName) stopped answering and was restarted successfully." }
        'StillDown' { "The QuestLearn $($Service.DisplayName) stopped answering and is STILL DOWN after a restart attempt." }
        'BackUp' { "The QuestLearn $($Service.DisplayName) is answering again after an outage that a restart did not fix." }
    }

    if ($Service.Note) {
        $lines += ''
        $lines += $Service.Note
    }
    $lines += ''
    $lines += "Machine:     $($env:COMPUTERNAME)"
    $lines += "$($Service.UrlLabel): $($Service.Url)"

    if ($Kind -eq 'BackUp') {
        $lines += "Attempts:    $Attempt"
    } else {
        $lines += ('Down for:    {0:N1} minute(s) before restarting' -f $MinutesDown)
        $lines += "Stopped:     $($Outcome.Stopped)"
        $recovery = if ($Outcome.Recovered) {
            "$($Service.RecoveredPhrase) after $($Outcome.Seconds) seconds"
        } else {
            "no answer within $($Service.TimeoutSeconds) seconds"
        }
        $lines += "Recovery:    $recovery"
        $lines += "Attempt:     $Attempt for this outage"
        $lines += "$($Service.Name) log: $($Service.LogPath)"
    }
    $lines += "Watchdog:    $logFile"

    if ($Kind -ne 'BackUp') {
        $lines += ''
        $lines += 'To start it by hand:'
        $lines += "  $($Service.ManualCommand)"
    }

    Send-Alert -Subject $subject -Body ($lines -join [Environment]::NewLine)
}

# Each service is described once. Probe, Start and StartInProgress are scriptblocks so
# the loop can treat every row alike without knowing what the row runs.
$services = @(
    [pscustomobject]@{
        Name = 'Backend'
        DisplayName = 'backend'
        UrlLabel = 'Health URL'
        Url = 'http://localhost:8091/actuator/health'
        Port = 8091
        TimeoutSeconds = $RestartTimeoutSeconds
        RecoveredPhrase = 'healthy'
        LogPath = Join-Path $logs 'backend.log'
        ManualCommand = 'cd questlearn-backend; java -Xms256m -Xmx768m -jar target\questlearn-1.0.0.jar --server.port=8091'
        Note = $null
        Probe = { Test-BackendHealth }
        Start = { Start-Backend -Jar $jar -WorkingDirectory $backend -LogDirectory $logs }
        StartInProgress = { Test-BackendStartInProgress }
    },
    [pscustomobject]@{
        Name = 'Preview'
        DisplayName = 'preview on 5180'
        UrlLabel = 'Preview URL'
        Url = $previewUrl
        Port = 5180
        # npm and vite are up in seconds; a minute each is generous, and a longer
        # budget would only delay acting on a preview that genuinely cannot start.
        TimeoutSeconds = 120
        RecoveredPhrase = 'answering'
        LogPath = Join-Path $logs 'frontend.log'
        ManualCommand = 'cd questlearn-frontend; npm run preview'
        Note = 'The Funnel serves the public demo from this port, so the public URL answers 502 while it is down.'
        Probe = { Test-Preview }
        Start = { Start-Preview }
        StartInProgress = { Test-PreviewStartInProgress }
    }
)

Write-Log ('Watchdog started: watching ' +
    (($services | ForEach-Object { "$($_.Name) at $($_.Url) (start budget $($_.TimeoutSeconds)s)" }) -join ', ') +
    " every ${IntervalSeconds}s, restarting after $FailMinutes minute(s) of failure.")

$trackers = @{}
foreach ($service in $services) {
    $trackers[$service.Name] = [pscustomobject]@{
        UnhealthySince = $null
        Attempts = 0
        Alerted = $false
        AlertedWhileDown = $false
    }
}

while ($true) {
    $now = Get-Date

    foreach ($service in $services) {
        $tracker = $trackers[$service.Name]

        if (& $service.Probe) {
            if ($tracker.UnhealthySince) {
                Write-Log ('{0} answered again after {1:N1} minute(s) without a restart.' -f $service.Name, ($now - $tracker.UnhealthySince).TotalMinutes)
                if ($tracker.Alerted -and $tracker.AlertedWhileDown) {
                    Send-ServiceAlert -Service $service -Kind BackUp -Attempt $tracker.Attempts
                }
            }
            $tracker.UnhealthySince = $null
            $tracker.Attempts = 0
            $tracker.Alerted = $false
            $tracker.AlertedWhileDown = $false
            continue
        }

        if (-not $tracker.UnhealthySince) {
            $tracker.UnhealthySince = $now
            Write-Log "$($service.Name) check failed; starting its failure timer."
            continue
        }

        if (($now - $tracker.UnhealthySince).TotalMinutes -lt $FailMinutes) { continue }

        $tracker.Attempts++
        $minutesDown = ($now - $tracker.UnhealthySince).TotalMinutes
        Write-Log ('Restarting {0} after {1:N1} minute(s) unhealthy (attempt {2}).' -f $service.Name, $minutesDown, $tracker.Attempts)
        $outcome = Restart-Service -Service $service
        if ($outcome.Waited) {
            # Nothing was stopped or started, so an outage mail would claim a restart
            # that never happened. The recovery itself is already in the log above.
            Write-Log "No alert needed: the $($service.DisplayName) was still starting and answered on its own."
        } elseif (-not $tracker.Alerted) {
            $kind = if ($outcome.Recovered) { 'Restarted' } else { 'StillDown' }
            Send-ServiceAlert -Service $service -Kind $kind -MinutesDown $minutesDown -Attempt $tracker.Attempts -Outcome $outcome
            $tracker.Alerted = $true
            $tracker.AlertedWhileDown = -not $outcome.Recovered
        } else {
            Write-Log "Already alerted about this $($service.DisplayName) outage; not emailing again."
        }
        # The next attempt needs another full failure window, which is what keeps a
        # crash loop to one restart per FailMinutes instead of one per poll.
        $tracker.UnhealthySince = $null
    }

    Start-Sleep -Seconds $IntervalSeconds
}
