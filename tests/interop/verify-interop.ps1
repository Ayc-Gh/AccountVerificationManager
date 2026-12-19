param([string]$JdkPath = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$javac = Join-Path $JdkPath 'bin\javac.exe'
$java = Join-Path $JdkPath 'bin\java.exe'
$javaRoot = Join-Path $repo 'android\app\src\main\java'
$cs = @('Core.cs','History.cs','Organization.cs','OrganizationStore.cs','HistoryTransfer.cs') |
    ForEach-Object { Join-Path $repo $_ }
$checks = Join-Path $repo '.checks'
$work = Join-Path $checks ('interop-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $work | Out-Null
Push-Location -LiteralPath $work
try {
    & $compiler /nologo /optimize+ /r:System.Security.dll /out:TransferBridge.exe $cs (Join-Path $PSScriptRoot 'TransferBridge.cs')
    if ($LASTEXITCODE -ne 0) { throw 'Windows bridge compilation failed' }
    & $javac -encoding UTF-8 --release 17 -sourcepath $javaRoot -d . (Join-Path $PSScriptRoot 'TransferBridge.java')
    if ($LASTEXITCODE -ne 0) { throw 'Java bridge compilation failed' }
    & .\TransferBridge.exe out
    if ($LASTEXITCODE -ne 0) { throw 'Windows export failed' }
    & $java -cp . TransferBridge
    if ($LASTEXITCODE -ne 0) { throw 'Java import or export failed' }
    & .\TransferBridge.exe in
    if ($LASTEXITCODE -ne 0) { throw 'Windows import failed' }
} finally {
    Pop-Location
    $actual = (Resolve-Path -LiteralPath $work).Path
    if ($actual -eq $work -and (Split-Path -Parent $actual) -eq $checks -and
        (Split-Path -Leaf $actual) -match '^interop-[0-9a-f]{32}$') {
        Remove-Item -LiteralPath $actual -Recurse -Force
    }
}
