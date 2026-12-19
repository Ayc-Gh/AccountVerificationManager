param(
    [ValidateSet('All', 'Windows', 'Android')]
    [string]$Platform = 'All',
    [string]$JdkPath = $env:JAVA_HOME,
    [string]$SdkPath = $env:ANDROID_HOME,
    [switch]$Offline,
    [switch]$Qa
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$projectRoot = $PSScriptRoot
$configPath = Join-Path $projectRoot 'local-build.psd1'
if (Test-Path -LiteralPath $configPath) {
    $config = Import-PowerShellDataFile -LiteralPath $configPath
    if (-not $JdkPath -and $config.ContainsKey('JdkPath')) { $JdkPath = $config.JdkPath }
    if (-not $SdkPath -and $config.ContainsKey('SdkPath')) { $SdkPath = $config.SdkPath }
}
$logDirectory = Join-Path $projectRoot '.local\verification'
New-Item -ItemType Directory -Force -Path $logDirectory | Out-Null
if ($Platform -eq 'All' -or $Platform -eq 'Windows') {
    & (Join-Path $projectRoot 'build.ps1') -OutputDirectory 'release' 2>&1 |
        Tee-Object -FilePath (Join-Path $logDirectory 'windows-build.log')
}
if ($Platform -eq 'All' -or $Platform -eq 'Android') {
    if (-not $JdkPath -or -not $SdkPath) {
        throw 'Set JdkPath and SdkPath in local-build.psd1 or pass them as parameters.'
    }
    if ($Platform -eq 'All') {
        & (Join-Path $projectRoot 'tests\interop\verify-interop.ps1') -JdkPath $JdkPath 2>&1 |
            Tee-Object -FilePath (Join-Path $logDirectory 'interop.log')
    }
    $androidLog = if ($Qa) { 'android-qa-build.log' } else { 'android-build.log' }
    & (Join-Path $projectRoot 'android\build.ps1') -JdkPath $JdkPath -SdkPath $SdkPath -Offline:$Offline -Qa:$Qa 2>&1 |
        Tee-Object -FilePath (Join-Path $logDirectory $androidLog)
}
