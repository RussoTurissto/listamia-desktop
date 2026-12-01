# Trusted main-branch CI only. No fallback to unsigned distributions.
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_REF -ne 'refs/heads/main' -or $env:GITHUB_EVENT_NAME -eq 'pull_request') {
    throw 'Signing is restricted to trusted main branch CI.'
}
foreach ($name in @('LISTAMIA_WINDOWS_PFX_BASE64','LISTAMIA_WINDOWS_PFX_PASSWORD','LISTAMIA_WINDOWS_CERT_SHA256')) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
        throw "Missing GitHub secret: $name. No installer will be released."
    }
}
$expected = $env:LISTAMIA_WINDOWS_CERT_SHA256.Trim().ToUpperInvariant()
if ($expected -notmatch '^[A-F0-9]{64}$') { throw 'Invalid expected SHA-256 certificate fingerprint' }
$sdk = Join-Path ([Environment]::GetEnvironmentVariable('ProgramFiles(x86)')) 'Windows Kits\10\bin'
$signTool = Get-ChildItem -LiteralPath $sdk -Recurse -Filter signtool.exe | Where-Object { $_.Directory.Name -eq 'x64' } | Sort-Object FullName -Descending | Select-Object -First 1
if (-not $signTool) { throw 'Windows SDK SignTool not found' }
$launcher = @(Get-ChildItem build/compose/binaries/main/app -Recurse -Filter Listamia.exe)
if ($launcher.Count -ne 1) { throw 'Expected exactly one Listamia launcher' }
$image = $launcher[0].Directory.FullName
$temp = Join-Path $env:RUNNER_TEMP ("listamia-sign-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $temp | Out-Null
$pfx = Join-Path $temp 'private.pfx'
$cer = Join-Path $temp 'public.cer'
$thumb = $null
$importedThumbs = @()
$addedRoot = $false
$password = $null
function CertHash($cert) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try { return [BitConverter]::ToString($sha.ComputeHash($cert.RawData)).Replace('-','') } finally { $sha.Dispose() }
}
function AssertSignature([string]$file) {
    & $signTool.FullName verify /pa /all /v /tw $file
    if ($LASTEXITCODE -ne 0) { throw "SignTool verification failed: $file" }
    $signature = Get-AuthenticodeSignature -LiteralPath $file
    if ($signature.Status -ne 'Valid' -or -not $signature.SignerCertificate -or -not $signature.TimeStamperCertificate) {
        throw "Invalid or missing timestamped signature: $file"
    }
    if ((CertHash $signature.SignerCertificate) -ne $expected) { throw "Unexpected publisher: $file" }
}
function SignFile([string]$file) {
    & $signTool.FullName sign /s My /sha1 $thumb /fd SHA256 /tr 'http://timestamp.digicert.com' /td SHA256 /d 'Listamia' $file
    if ($LASTEXITCODE -ne 0) { throw "SignTool signing failed: $file" }
    AssertSignature $file
}
try {
    [IO.File]::WriteAllBytes($pfx,[Convert]::FromBase64String($env:LISTAMIA_WINDOWS_PFX_BASE64))
    $password = ConvertTo-SecureString $env:LISTAMIA_WINDOWS_PFX_PASSWORD -AsPlainText -Force
    Remove-Item Env:\LISTAMIA_WINDOWS_PFX_BASE64,Env:\LISTAMIA_WINDOWS_PFX_PASSWORD -ErrorAction SilentlyContinue
    $existing = @(Get-ChildItem Cert:\CurrentUser\My | ForEach-Object Thumbprint)
    $imported = @(Import-PfxCertificate -FilePath $pfx -CertStoreLocation 'Cert:\CurrentUser\My' -Password $password)
    $importedThumbs = @($imported | Where-Object { $_.Thumbprint -notin $existing } | ForEach-Object Thumbprint)
    Remove-Item -LiteralPath $pfx -Force
    $password.Dispose()
    $password = $null
    $matches = @($imported | Where-Object { $_.HasPrivateKey -and (CertHash $_) -eq $expected })
    if ($matches.Count -ne 1) { throw 'PFX does not contain exactly the expected signing key' }
    $cert = $matches[0]
    if ($cert.Subject -ne 'CN=Listamia' -or $cert.Issuer -ne $cert.Subject) { throw 'Unexpected self-signed publisher identity' }
    if ($cert.NotBefore -gt (Get-Date) -or $cert.NotAfter -le (Get-Date)) { throw 'Certificate outside validity period' }
    $thumb = $cert.Thumbprint
    Export-Certificate -Cert $cert -FilePath $cer -Type CERT | Out-Null
    # Trust only the pinned public certificate, only on the ephemeral runner.
    if (-not (Test-Path "Cert:\CurrentUser\Root\$thumb")) {
        Import-Certificate -FilePath $cer -CertStoreLocation 'Cert:\CurrentUser\Root' | Out-Null
        $addedRoot = $true
    }
    # Ensure the installed app trusts exactly the same publisher as the signer.
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $pins = @()
    foreach ($jar in Get-ChildItem (Join-Path $image 'app') -Recurse -Filter *.jar -File) {
        $zip = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
        try {
            $entry = $zip.GetEntry('update-publisher.sha256')
            if ($entry) {
                $reader = [IO.StreamReader]::new($entry.Open())
                try { $pins += $reader.ReadToEnd().Trim().ToUpperInvariant() } finally { $reader.Dispose() }
            }
        } finally { $zip.Dispose() }
    }
    if ($pins.Count -ne 1 -or $pins[0] -ne $expected) { throw 'Application publisher pin missing or mismatched' }
    SignFile $launcher[0].FullName
    $launcherHash = (Get-FileHash -LiteralPath $launcher[0].FullName -Algorithm SHA256).Hash
    $dest = Join-Path $temp 'installer'
    New-Item -ItemType Directory -Path $dest | Out-Null
    & (Join-Path $env:JAVA_HOME 'bin\jpackage.exe') --type exe --name Listamia --app-image $image --dest $dest --app-version 0.1.3 --vendor Listamia --description 'Listamia personal diary' --win-menu --win-menu-group Listamia --win-shortcut --win-per-user-install --win-dir-chooser --win-upgrade-uuid 'a9152aa0-5878-47d1-9799-72c1c06ff90a'
    if ($LASTEXITCODE -ne 0) { throw 'jpackage failed' }
    if ((Get-FileHash -LiteralPath $launcher[0].FullName -Algorithm SHA256).Hash -ne $launcherHash) { throw 'Packaging modified the signed launcher' }
    AssertSignature $launcher[0].FullName
    $installers = @(Get-ChildItem -LiteralPath $dest -Filter *.exe -File)
    if ($installers.Count -ne 1 -or $installers[0].Length -lt 1000000) { throw 'Installer missing or invalid' }
    SignFile $installers[0].FullName
    New-Item -ItemType Directory -Force dist | Out-Null
    $out = 'dist/Listamia-0.1.0-rc3.exe'
    Copy-Item -LiteralPath $installers[0].FullName -Destination $out
    Copy-Item -LiteralPath $cer -Destination 'dist/Listamia.cer'
    AssertSignature $out
    $hash = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  Listamia-0.1.0-rc3.exe" | Set-Content -Encoding ascii dist/SHA256SUMS.txt
    "Launcher SHA-256: $launcherHash" | Write-Host
    Get-Content dist/SHA256SUMS.txt
} finally {
    if ($password) { $password.Dispose() }
    if ($addedRoot -and $thumb) { Remove-Item "Cert:\CurrentUser\Root\$thumb" -Force -ErrorAction SilentlyContinue }
    foreach ($t in $importedThumbs) { Remove-Item "Cert:\CurrentUser\My\$t" -DeleteKey -Force -ErrorAction SilentlyContinue }
    Remove-Item -LiteralPath $temp -Recurse -Force -ErrorAction SilentlyContinue
}
