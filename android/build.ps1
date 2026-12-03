param(
    [string]$JdkPath = $env:JAVA_HOME,
    [string]$SdkPath = $env:ANDROID_HOME,
    [switch]$Offline,
    [switch]$DeviceTests,
    [switch]$Qa
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$projectPath = $PSScriptRoot
if (-not $Qa) {
    foreach ($name in @('release.jks', 'release.properties')) {
        if (-not (Test-Path -LiteralPath (Join-Path $projectPath "signing\$name") -PathType Leaf)) {
            throw '正式构建需要当前发布签名，请恢复 android/signing 目录的完整备份。仅测试时可使用 -Qa。'
        }
    }
}
if (-not $JdkPath -or -not (Test-Path -LiteralPath (Join-Path $JdkPath 'bin\java.exe') -PathType Leaf)) { throw '请通过 JAVA_HOME 或 -JdkPath 指定 JDK 21。' }
if (-not $SdkPath -or -not (Test-Path -LiteralPath $SdkPath -PathType Container)) { throw '请通过 ANDROID_HOME 或 -SdkPath 指定 Android SDK。' }
$JdkPath = (Resolve-Path -LiteralPath $JdkPath).Path
$SdkPath = (Resolve-Path -LiteralPath $SdkPath).Path
$sdkProperty = $SdkPath.Replace('\', '/').Replace(':', '\:')
$sdkProperty = [regex]::Replace($sdkProperty, '[^\x20-\x7e]', { param($match) '\u{0:X4}' -f [int][char]$match.Value })
$localProperties = Join-Path $projectPath 'local.properties'
$properties = if (Test-Path -LiteralPath $localProperties -PathType Leaf) { [IO.File]::ReadAllText($localProperties) } else { '' }
$sdkLine = '(?m)^[ \t]*sdk\.dir(?:[ \t]*[:=]|[ \t]+)[^\r\n]*'
if ($properties -cmatch $sdkLine) {
    $updatedProperties = [regex]::Replace($properties, $sdkLine, { "sdk.dir=$sdkProperty" })
} else {
    $updatedProperties = $properties
    if ($properties -and -not $properties.EndsWith("`n")) { $updatedProperties += [Environment]::NewLine }
    $updatedProperties += "sdk.dir=$sdkProperty" + [Environment]::NewLine
}
if ($updatedProperties -cne $properties) { [IO.File]::WriteAllText($localProperties, $updatedProperties, [Text.UTF8Encoding]::new($false)) }
$previousJavaHome = $env:JAVA_HOME

Push-Location $projectPath
try {
    $env:JAVA_HOME = $JdkPath
    $gradleArguments = @(':app:testDebugUnitTest', '--console=plain')
    if ($Qa) { $gradleArguments += ':app:lintDebug' }
    else { $gradleArguments += @(':app:verifyReleaseSigning', ':app:lintRelease', ':app:assembleRelease') }
    if ($Qa -or $DeviceTests) { $gradleArguments += @(':app:assembleDebug', ':app:assembleDebugAndroidTest') }
    if ($Offline) { $gradleArguments += '--offline' }
    & (Join-Path $projectPath 'gradlew.bat') @gradleArguments
    if ($LASTEXITCODE -ne 0) { throw '构建或验证失败。' }
    if ($Qa) {
        foreach ($apk in @('debug\app-debug.apk', 'androidTest\debug\app-debug-androidTest.apk')) {
            $qaApk = Join-Path $projectPath "app\build\outputs\apk\$apk"
            if (-not (Test-Path -LiteralPath $qaApk -PathType Leaf)) { throw "未生成 QA APK：$qaApk" }
            Write-Output "已生成：$qaApk"
        }
        return
    }
    $builtApk = Join-Path $projectPath 'app\build\outputs\apk\release\app-release.apk'
    $sdkBuildTools = Join-Path $SdkPath 'build-tools\37.0.0'
    $certificateReport = & (Join-Path $sdkBuildTools 'apksigner.bat') verify --print-certs $builtApk
    if ($LASTEXITCODE -ne 0) { throw 'APK 签名校验失败。' }
    $signers = @($certificateReport | Select-String 'certificate SHA-256 digest:\s*([a-f0-9]{64})\s*$' |
        ForEach-Object { $_.Matches[0].Groups[1].Value } | Sort-Object -Unique)
    $publishedSigner = (Get-Content -LiteralPath (Join-Path $projectPath 'gradle\release-certificate.sha256') -Raw).Trim()
    if ($signers.Count -ne 1 -or $signers[0] -ne $publishedSigner) {
        throw 'APK 签名证书与当前发布指纹不一致。'
    }
    $metadataPath = Join-Path $projectPath 'app\build\outputs\apk\release\output-metadata.json'
    $metadata = Get-Content -LiteralPath $metadataPath -Raw | ConvertFrom-Json
    $version = $metadata.elements[0].versionName
    $apkName = "账号验证管家-v$version.apk"
    $releasePath = Join-Path $projectPath 'release'
    New-Item -ItemType Directory -Force -Path $releasePath | Out-Null
    $apkPath = Join-Path $releasePath $apkName
    Copy-Item -LiteralPath $builtApk -Destination $apkPath -Force
    $hash = Get-FileHash -LiteralPath $apkPath -Algorithm SHA256
    [System.IO.File]::WriteAllText((Join-Path $releasePath "SHA256-v$version.txt"), "$($hash.Hash)  $apkName`n", [System.Text.UTF8Encoding]::new($false))
    Copy-Item -LiteralPath (Join-Path $projectPath '使用说明.txt') -Destination $releasePath -Force
    Write-Output "已生成：$apkPath"
} finally {
    $env:JAVA_HOME = $previousJavaHome
    Pop-Location
}
