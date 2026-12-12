param(
    [Parameter(Mandatory=$true)][string]$KeyFile,
    [string]$Manifest,
    [string]$Signature,
    [string]$PublicHeader,
    [string]$KeyId = 'dash-release-2026-01',
    [switch]$CreateKey
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security
$entropy = [Text.Encoding]::UTF8.GetBytes('DashClient release signing key v1')
if ($CreateKey) {
    if (Test-Path -LiteralPath $KeyFile) { throw 'Refusing to overwrite an existing signing key.' }
    $parameters = New-Object Security.Cryptography.CngKeyCreationParameters
    $parameters.ExportPolicy = [Security.Cryptography.CngExportPolicies]::AllowPlaintextExport
    $key = [Security.Cryptography.CngKey]::Create([Security.Cryptography.CngAlgorithm]::ECDsaP256, $null, $parameters)
    try {
        $blob = $key.Export([Security.Cryptography.CngKeyBlobFormat]::EccPrivateBlob)
        $protected = [Security.Cryptography.ProtectedData]::Protect($blob, $entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($KeyFile))) | Out-Null
        [IO.File]::WriteAllBytes([IO.Path]::GetFullPath($KeyFile), $protected)
    } finally {
        if ($blob) { [Array]::Clear($blob, 0, $blob.Length) }
        $key.Dispose()
    }
}
$protected = [IO.File]::ReadAllBytes([IO.Path]::GetFullPath($KeyFile))
$blob = [Security.Cryptography.ProtectedData]::Unprotect($protected, $entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
try { $key = [Security.Cryptography.CngKey]::Import($blob, [Security.Cryptography.CngKeyBlobFormat]::EccPrivateBlob) }
finally { [Array]::Clear($blob, 0, $blob.Length) }
try {
    $public = $key.Export([Security.Cryptography.CngKeyBlobFormat]::EccPublicBlob)
    $hex = [BitConverter]::ToString($public,8,64).Replace('-','').ToLowerInvariant()
    if ($PublicHeader) {
        if ($KeyId -notmatch '^[a-zA-Z0-9-]{1,64}$') { throw 'Invalid key id.' }
        $content = "#pragma once`n#include <dash/Core.h>`nnamespace dash {`ninline TrustStore releaseTrustStore() { return {{`"$KeyId`", `"$hex`"}}; }`n}`n"
        [IO.File]::WriteAllText([IO.Path]::GetFullPath($PublicHeader),$content,(New-Object Text.UTF8Encoding $false))
    }
    if ($Manifest) {
        if (-not $Signature) { throw 'Signature output path is required.' }
        $bytes = [IO.File]::ReadAllBytes([IO.Path]::GetFullPath($Manifest))
        $sha = [Security.Cryptography.SHA256]::Create()
        try { $hash = $sha.ComputeHash($bytes) } finally { $sha.Dispose() }
        $signer = New-Object Security.Cryptography.ECDsaCng $key
        try {
            $sig = $signer.SignHash($hash)
            if ($sig.Length -ne 64) { throw 'Expected an IEEE P1363 P-256 signature.' }
            if (-not $signer.VerifyHash($hash,$sig)) { throw 'Signature self-verification failed.' }
        } finally { $signer.Dispose() }
        $envelope = [ordered]@{schema=1;keyId=$KeyId;algorithm='ECDSA-P256-SHA256';signature=[Convert]::ToBase64String($sig)}
        [IO.File]::WriteAllText([IO.Path]::GetFullPath($Signature),($envelope | ConvertTo-Json -Compress),(New-Object Text.UTF8Encoding $false))
        Write-Output 'Manifest signed and verified. Private key remains DPAPI-protected outside the repository.'
    }
} finally { $key.Dispose() }
