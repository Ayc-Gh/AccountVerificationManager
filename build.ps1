param([string]$OutputDirectory = 'release')
$ErrorActionPreference = 'Stop'
$projectDir = $PSScriptRoot
$compilerPath = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path -LiteralPath $compilerPath)) {
    $compilerPath = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe'
}
if (-not (Test-Path -LiteralPath $compilerPath)) { throw '.NET Framework compiler was not found.' }
$releaseDir = Join-Path $projectDir $OutputDirectory
$checksDir = Join-Path $projectDir '.checks'
New-Item -ItemType Directory -Path $releaseDir,$checksDir -Force | Out-Null

$iconPath = Join-Path $projectDir 'app.ico'
if (-not (Test-Path -LiteralPath $iconPath -PathType Leaf)) { throw 'The application icon was not found.' }

$corePath = Join-Path $projectDir 'Core.cs'
$qrPath = Join-Path $projectDir 'QrImport.cs'
$zxingPath = Join-Path $projectDir 'third_party\zxing\zxing.dll'
if ((Get-FileHash -LiteralPath $zxingPath -Algorithm SHA256).Hash -ne '643A5A3DB0AE02998B507BEB82DBC362A2D5593B429963DB17EB78089AABB95A') {
    throw 'The pinned ZXing.Net dependency checksum does not match.'
}
$qrReferences = @("/r:$zxingPath", "/resource:$zxingPath,AccountVerificationManager.zxing.dll", '/r:System.Drawing.dll')
$testExe = Join-Path $checksDir 'Tests.exe'
& $compilerPath /nologo /target:exe /optimize+ "/out:$testExe" $corePath (Join-Path $projectDir 'Tests.cs')
if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
& $testExe
if ($LASTEXITCODE -ne 0) { throw 'Core verification failed.' }

$smartTestExe = Join-Path $checksDir 'SmartTests.exe'
& $compilerPath /nologo /target:exe /optimize+ "/out:$smartTestExe" $corePath (Join-Path $projectDir 'SmartTests.cs')
if ($LASTEXITCODE -ne 0) { throw 'Smart recognition test compilation failed.' }
& $smartTestExe
if ($LASTEXITCODE -ne 0) { throw 'Smart recognition verification failed.' }

$qrTestExe = Join-Path $checksDir 'QrTests.exe'
& $compilerPath /nologo /target:exe /optimize+ @qrReferences "/out:$qrTestExe" $corePath $qrPath (Join-Path $projectDir 'QrTests.cs')
if ($LASTEXITCODE -ne 0) { throw 'QR test compilation failed.' }
& $qrTestExe
if ($LASTEXITCODE -ne 0) { throw 'QR verification failed.' }

$transferPath = Join-Path $projectDir 'HistoryTransfer.cs'
$historyPath = @((Join-Path $projectDir 'History.cs'), (Join-Path $projectDir 'Organization.cs'), (Join-Path $projectDir 'OrganizationStore.cs'))
$historyTestExe = Join-Path $checksDir 'HistoryTests.exe'
& $compilerPath /nologo /target:exe /optimize+ /r:System.Security.dll "/out:$historyTestExe" $corePath $historyPath $transferPath (Join-Path $projectDir 'HistoryTests.cs') (Join-Path $projectDir 'OrganizationTests.cs')
if ($LASTEXITCODE -ne 0) { throw 'History test compilation failed.' }
& $historyTestExe
if ($LASTEXITCODE -ne 0) { throw 'History verification failed.' }

$oauthTestExe = Join-Path $checksDir 'OAuthTests.exe'
$usagePath = Join-Path $projectDir 'AccountUsage.cs'
$sessionPath = Join-Path $projectDir 'LoginSessionStore.cs'
& $compilerPath /nologo /target:exe /optimize+ /r:System.Web.Extensions.dll /r:System.Security.dll "/out:$oauthTestExe" (Join-Path $projectDir 'OAuth.cs') (Join-Path $projectDir 'BrowserLogin.cs') $usagePath $sessionPath $corePath $historyPath (Join-Path $projectDir 'OAuthTests.cs')
if ($LASTEXITCODE -ne 0) { throw 'OAuth test compilation failed.' }
& $oauthTestExe
if ($LASTEXITCODE -ne 0) { throw 'OAuth verification failed.' }
if (Get-Command node -ErrorAction SilentlyContinue) {
    Push-Location $projectDir
    try { & node (Join-Path $projectDir 'BrowserFillTests.js'); if ($LASTEXITCODE -ne 0) { throw 'Browser filling verification failed.' } }
    finally { Pop-Location }
}

$appExe = Join-Path $releaseDir '账号验证管家.exe'
$transferUiPath = @((Join-Path $projectDir 'HistoryTransferUi.cs'), (Join-Path $projectDir 'OrganizationUi.cs'), (Join-Path $projectDir 'OrganizationActions.cs'), (Join-Path $projectDir 'OrganizationDialogs.cs'))
$otpDialogPath = Join-Path $projectDir 'OtpReplaceDialog.cs'
$loginSources = @((Join-Path $projectDir 'OAuth.cs'), (Join-Path $projectDir 'BrowserLogin.cs'), (Join-Path $projectDir 'LoginDialog.cs'), $usagePath, $sessionPath)
& $compilerPath /nologo /target:winexe /platform:anycpu /optimize+ /r:System.Windows.Forms.dll /r:System.Security.dll /r:System.Web.Extensions.dll @qrReferences "/win32manifest:$(Join-Path $projectDir 'app.manifest')" "/win32icon:$iconPath" "/out:$appExe" @loginSources $corePath $historyPath $transferPath $qrPath $otpDialogPath $transferUiPath (Join-Path $projectDir 'Program.cs') (Join-Path $projectDir 'AssemblyInfo.cs')
if ($LASTEXITCODE -ne 0) { throw 'Application compilation failed.' }
$uiCheckExe = Join-Path $checksDir 'UiChecks.exe'
& $compilerPath /nologo /target:exe /main:UiChecks /optimize+ /r:System.Windows.Forms.dll /r:System.Security.dll /r:System.Web.Extensions.dll @qrReferences "/out:$uiCheckExe" @loginSources $corePath $historyPath $transferPath $qrPath $otpDialogPath $transferUiPath (Join-Path $projectDir 'Program.cs') (Join-Path $projectDir 'UiChecks.cs') (Join-Path $projectDir 'OrganizationUiChecks.cs')
if ($LASTEXITCODE -ne 0) { throw 'UI integration test compilation failed.' }
& $uiCheckExe
if ($LASTEXITCODE -ne 0) { throw 'UI integration verification failed.' }
Copy-Item -LiteralPath (Join-Path $projectDir '使用说明.txt') -Destination $releaseDir -Force
Copy-Item -LiteralPath (Join-Path $projectDir 'THIRD_PARTY_NOTICES.txt') -Destination $releaseDir -Force
Copy-Item -LiteralPath (Join-Path $projectDir 'third_party\zxing\LICENSE.txt') -Destination (Join-Path $releaseDir 'ZXing-LICENSE.txt') -Force
Write-Output "Built: $appExe"
