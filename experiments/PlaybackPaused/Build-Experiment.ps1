$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$exp = $PSScriptRoot
$projectRoot = Split-Path (Split-Path $exp -Parent) -Parent
$tools = Join-Path $projectRoot 'build\android-15'
$androidJar = Join-Path $projectRoot 'platform\android-36\android.jar'
$jdk = 'D:\Pico 4 soft\apk instllers\EZPico\tools\jdk-22\bin'
$javac = Join-Path $jdk 'javac.exe'
$keytool = Join-Path $jdk 'keytool.exe'
$javaHome = Split-Path $jdk -Parent
$env:JAVA_HOME = $javaHome
$env:PATH = "$jdk;$env:PATH"

$classes = Join-Path $exp 'classes'
$dex = Join-Path $exp 'dex'
$out = Join-Path $exp 'build'
$manifest = Join-Path $exp 'AndroidManifest.xml'
$keystore = Join-Path $exp 'experiment-signing.jks'
$apkUnsigned = Join-Path $out 'unsigned.apk'
$apkAligned = Join-Path $out 'aligned.apk'
$apkFinal = Join-Path $out 'AirPodsAssistBridge.apk'
$secretDir = Join-Path $env:APPDATA 'AirPodsAssistBridge'
$secretFile = Join-Path $secretDir 'experiment-signing-password.dpapi'
$alias = 'bridge-experiment'
$java = Join-Path $jdk 'java.exe'
$apksignerJar = Join-Path $tools 'lib\apksigner.jar'

function Invoke-ProcessWithStdin {
    param(
        [Parameter(Mandatory)][string]$FilePath,
        [Parameter(Mandatory)][string]$Arguments,
        [Parameter(Mandatory)][byte[]]$InputBytes
    )

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $FilePath
    $psi.Arguments = $Arguments
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true

    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $psi
    if (-not $process.Start()) { throw "Could not start process: $FilePath" }

    try {
        $process.StandardInput.BaseStream.Write($InputBytes, 0, $InputBytes.Length)
        $process.StandardInput.BaseStream.Flush()
        $process.StandardInput.Close()
        $stdout = $process.StandardOutput.ReadToEnd()
        $stderr = $process.StandardError.ReadToEnd()
        $process.WaitForExit()

        return [pscustomobject]@{
            ExitCode = $process.ExitCode
            StdOut   = $stdout
            StdErr   = $stderr
        }
    }
    finally {
        $process.Dispose()
    }
}

foreach ($required in @($javac,$keytool,$java,$androidJar,(Join-Path $tools 'aapt.exe'),(Join-Path $tools 'zipalign.exe'),(Join-Path $tools 'd8.bat'),(Join-Path $tools 'lib\d8.jar'),$apksignerJar,$manifest)) {
    if (-not (Test-Path -LiteralPath $required)) { throw "Required build input missing: $required" }
}
New-Item -ItemType Directory -Force -Path $classes,$dex,$out,$secretDir | Out-Null

# Never create a new signing identity automatically: it would make updates to the
# already-installed application impossible. Restore the original key/DPAPI secret
# from the owner's secure storage if either file is missing.
if (-not (Test-Path -LiteralPath $keystore)) {
    throw "Signing keystore is missing: $keystore. Refusing to generate a new key."
}
if (-not (Test-Path -LiteralPath $secretFile)) {
    throw "DPAPI signing-password file is missing: $secretFile. Refusing to create a new signing identity."
}

$secure = ConvertTo-SecureString (Get-Content -LiteralPath $secretFile -Raw)
$ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try { $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
    $secure.Dispose()
}

# Verify the existing release keystore without exposing its password in process arguments.
$passwordBytes = [System.Text.Encoding]::UTF8.GetBytes($password + [char]10)
try {
    $keyArgs = '-list -v -keystore "' + $keystore + '" -alias "' + $alias + '"'
    $keyResult = Invoke-ProcessWithStdin -FilePath $keytool -Arguments $keyArgs -InputBytes $passwordBytes
}
finally {
    [Array]::Clear($passwordBytes, 0, $passwordBytes.Length)
}
if ($keyResult.ExitCode -ne 0) { throw "Could not read the signing keystore: $($keyResult.StdErr)" }
$keyInfoText = ($keyResult.StdOut + "`n" + $keyResult.StdErr).Replace(':', '').ToLowerInvariant()
$expectedCertificate = 'a8d9ca2d2d06b38a6cc67c9d4b7c51c84029ba6e96b8cc61323ae31791dc93f9'
if ($keyInfoText -notmatch [regex]::Escape($expectedCertificate)) {
    throw 'Signing certificate fingerprint does not match the published application. Refusing to build.'
}

# Clean only this experiment's generated compiler outputs.
Get-ChildItem -LiteralPath $classes -Force -ErrorAction SilentlyContinue | Remove-Item -Recurse -Force
Get-ChildItem -LiteralPath $dex -Force -ErrorAction SilentlyContinue | Remove-Item -Recurse -Force
foreach ($f in @($apkUnsigned,$apkAligned,$apkFinal)) {
    if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f -Force }
}

$sources = @(Get-ChildItem -LiteralPath (Join-Path $exp 'src') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
if ($sources.Count -ne 4) { throw "Expected 4 Java source files; found $($sources.Count)" }

Write-Output '=== JAVAC ==='
& $javac -encoding UTF-8 --release 8 -classpath $androidJar -d $classes $sources
if ($LASTEXITCODE -ne 0) { throw 'javac failed.' }

Write-Output '=== D8 ==='
$classFiles = @(Get-ChildItem -LiteralPath $classes -Recurse -Filter '*.class' | ForEach-Object { $_.FullName })
$d8 = Join-Path $tools 'd8.bat'
& $d8 --lib $androidJar --output $dex $classFiles
if ($LASTEXITCODE -ne 0) { throw 'D8 failed.' }
if (-not (Test-Path (Join-Path $dex 'classes.dex'))) { throw 'D8 did not produce classes.dex.' }

Write-Output '=== AAPT PACKAGE ==='
$aapt = Join-Path $tools 'aapt.exe'
& $aapt package -f -M $manifest -I $androidJar -F $apkUnsigned
if ($LASTEXITCODE -ne 0) { throw 'aapt package failed.' }

Write-Output '=== ADD DEX ==='
$sevenZip = 'C:\Program Files (x86)\FFAIO\bin\7z.exe'
if (-not (Test-Path $sevenZip)) { throw '7-Zip executable not found.' }
Push-Location $dex
try { & $sevenZip a -tzip -mx=0 $apkUnsigned 'classes.dex' | Out-Host }
finally { Pop-Location }
if ($LASTEXITCODE -ne 0) { throw 'Could not add classes.dex to APK.' }

Write-Output '=== ZIPALIGN ==='
$zipalign = Join-Path $tools 'zipalign.exe'
& $zipalign -f 4 $apkUnsigned $apkAligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed.' }

Write-Output '=== SIGN APK ==='
$signBytes = [System.Text.Encoding]::UTF8.GetBytes($password + "`n" + $password + "`n")
try {
    $signArgs = '-jar "' + $apksignerJar + '" sign --ks "' + $keystore + '" --ks-key-alias "' + $alias + '" --ks-pass stdin --key-pass stdin --out "' + $apkFinal + '" "' + $apkAligned + '"'
    $signResult = Invoke-ProcessWithStdin -FilePath $java -Arguments $signArgs -InputBytes $signBytes
}
finally {
    [Array]::Clear($signBytes, 0, $signBytes.Length)
    $password = $null
}
if ($signResult.ExitCode -ne 0) { throw "apksigner sign failed: $($signResult.StdErr)" }

Write-Output '=== VERIFY SIGNATURE ==='
$signatureInfo = & $java -jar $apksignerJar verify --verbose --print-certs $apkFinal 2>&1
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
$signatureText = ($signatureInfo -join "`n").Replace(':', '').ToLowerInvariant()
if ($signatureText -notmatch [regex]::Escape($expectedCertificate)) {
    throw 'Built APK certificate fingerprint does not match the published application. Refusing to publish this artifact.'
}
$signatureInfo | Write-Output

Write-Output '=== VERIFY PACKAGE ID ==='
& $aapt dump badging $apkFinal | Select-Object -First 4
if ($LASTEXITCODE -ne 0) { throw 'Could not inspect APK package metadata.' }

Write-Output '=== BUILD ARTIFACT ==='
Get-Item -LiteralPath $apkFinal | Select-Object FullName,Length,LastWriteTime
Get-FileHash -LiteralPath $apkFinal -Algorithm SHA256 | Format-List
