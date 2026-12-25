# SPDX-License-Identifier: AGPL-3.0-only

[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$Serial,

    [string]$AdbPath = 'adb'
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

$failed = $false
function Show-Evidence {
    param([string]$Title, [string[]]$AdbArguments)
    Write-Host "`n=== $Title ===" -ForegroundColor Cyan
    $output = & $AdbPath -s $Serial @AdbArguments 2>&1
    $exitCode = $LASTEXITCODE
    $output | Out-Host
    if ($exitCode -ne 0 -or (($output | Out-String) -match '(?im)permission denied|not found|no such file|error:|can.t find service')) {
        Write-Warning "$Title may be incomplete (exit $exitCode)"
        $script:failed = $true
    }
}

Show-Evidence 'Device date' @('shell', 'date')
Show-Evidence 'Filesystem free space' @('shell', 'df')
Show-Evidence 'Android storage monitor' @('shell', 'dumpsys', 'devicestoragemonitor')
Show-Evidence 'Mounts' @('shell', 'cat', '/proc/mounts')
Show-Evidence 'Kernel core pattern' @('shell', 'cat', '/proc/sys/kernel/core_pattern')
Show-Evidence 'Core staging directory' @('shell', 'ls', '-ld', '/logs/core')
Show-Evidence 'Core staging files' @('shell', 'ls', '-l', '/logs/core')
Show-Evidence 'Retained crash-log root' @('shell', 'ls', '-ld', '/sdcard/logs')
Show-Evidence 'Retained crash logs' @('shell', 'ls', '-l', '/sdcard/logs')
Show-Evidence 'Retained core files' @('shell', 'for d in /sdcard/logs/crashlog*; do if [ -d "$d" ]; then ls -ld "$d" || exit 1; for f in "$d"/*.core; do if [ -f "$f" ]; then ls -l "$f" || exit 1; fi; done; fi; done')
Show-Evidence 'Tombstones' @('shell', 'ls', '-l', '/data/tombstones')

Write-Host "`nNo device files or settings were changed."
if ($failed) {
    Write-Warning 'STORAGE_CHECK_PARTIAL: review diagnostic errors.'
    exit 1
}
Write-Host 'STORAGE_CHECK_COMPLETE: inspect free space and core listings; not a qualification result.'
