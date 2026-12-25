# SPDX-License-Identifier: AGPL-3.0-only
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$Serial,

    [ValidatePattern('^[a-zA-Z0-9_-]{1,40}$')]
    [string]$Label = 'snapshot',

    [string]$AdbPath = 'adb',

    [string]$OutputRoot = (Join-Path $env:LOCALAPPDATA 'FitBaus\diagnostics\native-wifi')
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$null = Get-Command $AdbPath -ErrorAction Stop
$state = (& $AdbPath -s $Serial get-state 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $state -ne 'device') {
    throw "Selected console is not reachable: $state"
}
$fingerprint = (& $AdbPath -s $Serial shell getprop ro.build.fingerprint 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $fingerprint -ne 'intel/byt_t_crv2_64/byt_t_crv2:5.1.1/LMY47Z/BCX10A51-V0.0.169:eng/release-keys') {
    throw "Unqualified console build fingerprint: $fingerprint"
}

$stamp = [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff')
$destination = Join-Path $OutputRoot "$stamp-$Label"
if (Test-Path -LiteralPath $destination) { throw "Snapshot already exists: $destination" }
$null = New-Item -ItemType Directory -Path $destination -Force
$results = [System.Collections.Generic.List[object]]::new()

function Save-AdbEvidence {
    param([string]$Name, [string[]]$AdbArguments)
    $file = Join-Path $destination "$Name.txt"
    $started = [DateTime]::UtcNow.ToString('o')
    & $AdbPath -s $Serial @AdbArguments 2>&1 | Out-File -LiteralPath $file -Encoding utf8
    $exitCode = $LASTEXITCODE
    $results.Add([pscustomobject]@{
        name = $Name
        arguments = $AdbArguments
        startedUtc = $started
        finishedUtc = [DateTime]::UtcNow.ToString('o')
        exitCode = $exitCode
    })
    if ($exitCode -ne 0) { Write-Warning "$Name exited $exitCode; evidence may be incomplete" }
}

[pscustomobject]@{
    label = $Label
    serial = $Serial
    fingerprint = $fingerprint
    hostUtc = [DateTime]::UtcNow.ToString('o')
} | ConvertTo-Json | Out-File -LiteralPath (Join-Path $destination 'capture.json') -Encoding utf8

Save-AdbEvidence 'device-date' @('shell', 'date')
Save-AdbEvidence 'logcat-main' @('logcat', '-d', '-v', 'threadtime', '-b', 'main')
Save-AdbEvidence 'logcat-system' @('logcat', '-d', '-v', 'threadtime', '-b', 'system')
Save-AdbEvidence 'logcat-events' @('logcat', '-d', '-v', 'threadtime', '-b', 'events')
Save-AdbEvidence 'uptime' @('shell', 'cat', '/proc/uptime')
Save-AdbEvidence 'processes' @('shell', 'ps')
Save-AdbEvidence 'dmesg' @('shell', 'dmesg')
Save-AdbEvidence 'wifi' @('shell', 'dumpsys', 'wifi')
Save-AdbEvidence 'wifip2p' @('shell', 'dumpsys', 'wifip2p')
Save-AdbEvidence 'connectivity' @('shell', 'dumpsys', 'connectivity')
Save-AdbEvidence 'fitbaus-package' @('shell', 'dumpsys', 'package', 'com.fitbaus.bikebridge')
Save-AdbEvidence 'storage' @('shell', 'df')
Save-AdbEvidence 'storage-monitor' @('shell', 'dumpsys', 'devicestoragemonitor')
Save-AdbEvidence 'tombstones-before' @('shell', 'ls', '-l', '/data/tombstones')
Save-AdbEvidence 'core-list' @('shell', 'ls', '-l', '/logs/core')
Save-AdbEvidence 'retained-crash-log-root' @('shell', 'ls', '-ld', '/sdcard/logs')
Save-AdbEvidence 'retained-core-list' @('shell', 'for f in /sdcard/logs/crashlog*/*.core; do if [ -f "$f" ]; then ls -l "$f" || exit 1; fi; done')
Save-AdbEvidence 'mounts' @('shell', 'cat', '/proc/mounts')
Save-AdbEvidence 'core-pattern' @('shell', 'cat', '/proc/sys/kernel/core_pattern')
$tombstoneDir = Join-Path $destination 'tombstones'
Save-AdbEvidence 'tombstone-pull' @('pull', '/data/tombstones', $tombstoneDir)
Save-AdbEvidence 'tombstones-after' @('shell', 'ls', '-l', '/data/tombstones')
Save-AdbEvidence 'uptime-end' @('shell', 'cat', '/proc/uptime')
Save-AdbEvidence 'processes-end' @('shell', 'ps')
$results | ConvertTo-Json -Depth 4 | Out-File -LiteralPath (Join-Path $destination 'commands.json') -Encoding utf8

if (Test-Path -LiteralPath $tombstoneDir) {
    Get-ChildItem -LiteralPath $tombstoneDir -File -Recurse |
        Sort-Object FullName |
        ForEach-Object {
            [pscustomobject]@{
                name = $_.Name
                bytes = $_.Length
                sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash
            }
        } | Export-Csv -LiteralPath (Join-Path $destination 'tombstone-hashes.csv') -NoTypeInformation -Encoding utf8
}
$failures = @($results | Where-Object { $_.exitCode -ne 0 })
Write-Host "Snapshot: $destination"
Write-Host 'Private diagnostics: do not commit or publicly share raw evidence.'
if ($failures.Count -gt 0) {
    Write-Warning "CAPTURE_PARTIAL: $($failures.Count) command(s) failed; inspect commands.json"
    exit 1
}
Write-Host 'CAPTURE_COMMANDS_COMPLETE: inspect content, timestamps and hashes; qualification not implied.'
