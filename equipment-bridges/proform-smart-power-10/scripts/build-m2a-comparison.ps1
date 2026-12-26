# SPDX-License-Identifier: AGPL-3.0-only
[CmdletBinding()]
param([string]$OutputRoot = (Join-Path $env:LOCALAPPDATA ('FitBaus\diagnostics\m2a-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))))
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$native = Join-Path $repo 'equipment-bridges\proform-smart-power-10\native'
. (Join-Path $PSScriptRoot 'native-apk-identity.ps1')
$commit = & git -C $repo rev-parse HEAD
if ($LASTEXITCODE -ne 0) { throw 'Cannot identify source commit.' }
$changes = & git -C $repo status --porcelain --untracked-files=no
if ($LASTEXITCODE -ne 0 -or $changes) { throw 'Tracked source must be clean.' }
if (Test-Path $OutputRoot) { throw "Output already exists: $OutputRoot" }
$root = (New-Item -ItemType Directory -Path $OutputRoot).FullName
$jdk = Get-ChildItem -Path (Join-Path $env:ProgramFiles 'Microsoft') -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
if (-not $env:JAVA_HOME) { throw 'JDK 21 JAVA_HOME required.' }
$records = @()
Push-Location $native
try {
    foreach ($plan in @('auth', 'lockout')) {
        & .\gradlew.bat ':bridge-app:assembleDebug' '-PbridgeIdentity=staging' "-PunlockQualification=$plan" '--console=plain'
        if ($LASTEXITCODE -ne 0) { throw "Staging $plan build failed." }
        $apk = Join-Path $native 'bridge-app\build\outputs\apk\debug\bridge-app-debug.apk'
        $id = Assert-ApkQualificationIdentity -ApkPath $apk -ExpectedApplicationId 'com.fitbaus.bikebridge.native' -ExpectedUnlock $plan
        $target = Join-Path $root "m2a-$plan.apk"
        Copy-Item -LiteralPath $apk -Destination $target
        $records += [pscustomobject]@{ plan = $plan; applicationId = $id.ApplicationId; apk = $target; sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $target).Hash }
    }
} finally { Pop-Location }
[pscustomobject]@{ commit = $commit; builds = $records } | ConvertTo-Json -Depth 5 | Set-Content -Encoding UTF8 (Join-Path $root 'manifest.json')
Write-Host "Build-only evidence: $root"
$records | Format-Table -AutoSize
