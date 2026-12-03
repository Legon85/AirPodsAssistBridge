#requires -Version 5.1
[CmdletBinding()]
param(
    [ValidatePattern('^[A-Za-z0-9._-]+@[A-Za-z0-9.-]+$')]
    [string]$SshTarget = 'zre12f@192.168.2.217'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$credentialName = 'airpodsassistbridge-signing-password'
$remoteCredential = "/etc/credstore.encrypted/$credentialName"
$dpapiFile = Join-Path $env:APPDATA 'AirPodsAssistBridge\experiment-signing-password.dpapi'
$ssh = (Get-Command ssh.exe -ErrorAction Stop).Source

if (-not (Test-Path -LiteralPath $dpapiFile -PathType Leaf)) {
    throw "Existing Windows DPAPI credential was not found: $dpapiFile"
}

function Invoke-SshText {
    param([Parameter(Mandatory)][string]$RemoteCommand)

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $ssh
    $psi.Arguments = '-T -o BatchMode=yes -o ConnectTimeout=5 ' + $SshTarget + ' "' + $RemoteCommand + '"'
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true

    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $psi
    if (-not $process.Start()) {
        throw 'Could not start SSH verification process.'
    }

    $stdout = $process.StandardOutput.ReadToEnd()
    $stderr = $process.StandardError.ReadToEnd()
    $process.WaitForExit()

    if ($process.ExitCode -ne 0) {
        throw "Remote verification failed (exit $($process.ExitCode)): $stderr"
    }

    return $stdout.Trim()
}

$secure = $null
$networkCredential = $null
$plainText = $null
$process = $null
$bytes = $null

try {
    # Initialize the host-bound systemd credential backend (idempotent).
    $null = Invoke-SshText -RemoteCommand 'sudo -n systemd-creds setup && sudo -n test -s /var/lib/systemd/credential.secret && sudo -n test -d /etc/credstore.encrypted'

    # Decrypt DPAPI only in this Windows process. Never create a plaintext file,
    # command-line argument, environment variable, or log entry.
    $encryptedDpapi = Get-Content -LiteralPath $dpapiFile -Raw
    $secure = ConvertTo-SecureString $encryptedDpapi
    $networkCredential = [System.Net.NetworkCredential]::new('', $secure)
    $plainText = $networkCredential.Password

    if ([string]::IsNullOrEmpty($plainText)) {
        throw 'The DPAPI signing credential is empty.'
    }
    if ($plainText.Contains([char]10) -or $plainText.Contains([char]13)) {
        throw 'The signing credential must be a single line for systemd-creds and apksigner stdin.'
    }

    # Send the exact UTF-8 bytes over SSH stdin. The trailing LF is the credential
    # record terminator expected by systemd-creds and the Android signing tools.
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($plainText + [char]10)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $hash = [BitConverter]::ToString($sha.ComputeHash($bytes)).Replace('-', '').ToLowerInvariant()
    }
    finally {
        $sha.Dispose()
    }

    $remoteCommand = "sudo -n systemd-creds encrypt --with-key=host --name=$credentialName - $remoteCredential && sudo -n chmod 600 $remoteCredential"
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $ssh
    $psi.Arguments = '-T -o BatchMode=yes -o ConnectTimeout=5 ' + $SshTarget + ' "' + $remoteCommand + '"'
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true

    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $psi
    if (-not $process.Start()) {
        throw 'Could not start SSH provisioning process.'
    }

    # Use the raw stream so the bytes are UTF-8 regardless of the Windows locale.
    $process.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
    $process.StandardInput.BaseStream.Flush()
    $process.StandardInput.Close()

    $stdout = $process.StandardOutput.ReadToEnd()
    $stderr = $process.StandardError.ReadToEnd()
    $process.WaitForExit()

    if ($process.ExitCode -ne 0) {
        throw "systemd credential provisioning failed (exit $($process.ExitCode)): $stderr"
    }

    # Verify the encrypted credential by comparing hashes. The decrypted value
    # remains inside the SSH/systemd-creds/sha256sum pipeline and is never returned.
    $remoteHash = Invoke-SshText -RemoteCommand "sudo -n systemd-creds --name=$credentialName decrypt $remoteCredential - | sha256sum | cut -d ' ' -f1"
    if ($remoteHash -ne $hash) {
        throw 'Remote encrypted credential hash does not match the DPAPI source.'
    }

    $metadata = Invoke-SshText -RemoteCommand "sudo -n stat -c '%a %U:%G' $remoteCredential"
    if ($metadata -ne '600 root:root') {
        throw "Unexpected encrypted credential permissions/owner: $metadata"
    }

    Write-Output "Provisioned and verified: $remoteCredential (600 root:root)."
    Write-Output 'The plaintext password was streamed over SSH and was not written to disk or printed.'
}
finally {
    if ($bytes) { [Array]::Clear($bytes, 0, $bytes.Length) }
    $plainText = $null
    $networkCredential = $null
    if ($secure) { $secure.Dispose() }
    if ($process) { $process.Dispose() }
    [GC]::Collect()
}
