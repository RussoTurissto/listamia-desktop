# Run locally in Windows PowerShell, not on GitHub Actions.
[CmdletBinding()]
param([string]$OutputDirectory = (Join-Path $env:USERPROFILE 'Listamia-signing'))
$ErrorActionPreference = 'Stop'
if (Test-Path $OutputDirectory) { throw "Directory already exists. Do not overwrite or regenerate the permanent key. Use the existing backup." }
if (Get-ChildItem Cert:\CurrentUser\My | Where-Object { $_.Subject -eq 'CN=Listamia' -and $_.HasPrivateKey }) {
    throw 'A Listamia private key already exists. Do not create a replacement.'
}
$password = Read-Host 'Enter a strong NEW PFX backup password' -AsSecureString
if ($password.Length -lt 16) { throw 'Use at least 16 characters.' }
New-Item -ItemType Directory -Path $OutputDirectory | Out-Null
$params = @{
    Subject = 'CN=Listamia'
    Type = 'CodeSigningCert'
    CertStoreLocation = 'Cert:\CurrentUser\My'
    KeyAlgorithm = 'RSA'
    KeyLength = 3072
    HashAlgorithm = 'SHA256'
    KeyExportPolicy = 'Exportable'
    NotAfter = (Get-Date).AddYears(10)
}
try {
    $cert = New-SelfSignedCertificate @params
    $pfx = Join-Path $OutputDirectory 'Listamia.pfx'
    $cer = Join-Path $OutputDirectory 'Listamia.cer'
    Export-PfxCertificate -Cert $cert -FilePath $pfx -Password $password -ChainOption EndEntityCertOnly | Out-Null
    Export-Certificate -Cert $cert -FilePath $cer -Type CERT | Out-Null
    $hash = (Get-FileHash -LiteralPath $cer -Algorithm SHA256).Hash
    Set-Content -LiteralPath (Join-Path $OutputDirectory 'certificate-sha256.txt') -Value $hash -Encoding ascii
    Write-Host "Created private PFX and public CER in $OutputDirectory"
    Write-Host "Certificate SHA-256: $hash"
    Write-Host 'Keep the PFX and password in separate protected backups. Never upload the PFX to the repository or chat.'
} finally { $password.Dispose() }
