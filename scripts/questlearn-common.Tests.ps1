# Pester tests for the pure helpers in questlearn-common.ps1.
#
#   powershell -NoProfile -Command "Invoke-Pester scripts\questlearn-common.Tests.ps1 -EnableExit"

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
. (Join-Path $here 'questlearn-common.ps1')

Describe 'Get-VerityVerdict' {
    It 'passes with the time and address when the backend signed in' {
        $row = Get-VerityVerdict -ElapsedMs 210 -Verdict ([pscustomobject]@{
            configured = $true
            ok         = $true
            reason     = 'ok'
            detail     = 'Signed in and read a CSRF token.'
            baseUrl    = 'https://verity.test/api/v1'
        })

        $row.Status | Should Be 'PASS'
        $row.Detail | Should Match '210 ms'
        $row.Detail | Should Match 'https://verity.test/api/v1'
    }

    It 'fails for a rejected password and names the settings to check' {
        $row = Get-VerityVerdict -Verdict ([pscustomobject]@{
            configured = $true
            ok         = $false
            reason     = 'credentials'
            detail     = 'The course materials service rejected this server''s credentials.'
            baseUrl    = 'https://verity.test/api/v1'
        })

        $row.Status | Should Be 'FAIL'
        $row.Detail | Should Match 'VERITY_SERVICE_EMAIL'
        $row.Detail | Should Match 'VERITY_SERVICE_PASSWORD'
    }

    It 'fails with the backend detail for an outage' {
        $row = Get-VerityVerdict -Verdict ([pscustomobject]@{
            configured = $true
            ok         = $false
            reason     = 'unreachable'
            detail     = 'The document service did not answer in time. Try again shortly.'
            baseUrl    = 'https://verity.test/api/v1'
        })

        $row.Status | Should Be 'FAIL'
        $row.Detail | Should Be 'The document service did not answer in time. Try again shortly.'
    }

    It 'fails when the feature is off in the running backend' {
        $row = Get-VerityVerdict -Verdict ([pscustomobject]@{
            configured = $false
            ok         = $false
            reason     = 'not-configured'
            detail     = 'Course materials are not configured on this server.'
            baseUrl    = 'https://verity.test/api/v1'
        })

        $row.Status | Should Be 'FAIL'
        $row.Detail | Should Match 'not configured'
    }

}
