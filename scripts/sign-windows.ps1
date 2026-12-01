# Trusted main-branch CI only. No fallback to unsigned distributions.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted') { throw 'Signing requires an ephemeral GitHub-hosted runner' }
Write-Host '[sign] Validating signing configuration'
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
Write-Host '[sign] Locating Windows SDK SignTool'
$sdk = Join-Path ([Environment]::GetEnvironmentVariable('ProgramFiles(x86)')) 'Windows Kits\10\bin'
$signTool = Get-ChildItem -LiteralPath $sdk -Recurse -Filter signtool.exe | Where-Object { $_.Directory.Name -eq 'x64' } | Sort-Object FullName -Descending | Select-Object -First 1
if (-not $signTool) { throw 'Windows SDK SignTool not found' }
Write-Host '[sign] Locating packaged launcher'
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
$certutil = Join-Path $env:SystemRoot 'System32\certutil.exe'
$pwsh = (Get-Process -Id $PID).Path
function Invoke-Bounded([string]$program, [string[]]$arguments, [int]$seconds, [string]$stage) {
    Write-Host "[sign] START $stage (limit: $seconds s)"
    $info = [System.Diagnostics.ProcessStartInfo]::new()
    $info.FileName = $program
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardInput = $true
    foreach ($arg in $arguments) { [void]$info.ArgumentList.Add($arg) }
    $process = [System.Diagnostics.Process]::Start($info)
    if (-not $process) { throw "Cannot start: $stage" }
    try {
        $process.StandardInput.Close()
        if (-not $process.WaitForExit($seconds * 1000)) {
            try { $process.Kill($true) } catch { }
            [void]$process.WaitForExit(5000)
            throw "Timeout: $stage"
        }
        if ($process.ExitCode -ne 0) { throw "$stage failed (exit $($process.ExitCode))" }
        Write-Host "[sign] OK $stage"
    } finally { $process.Dispose() }
}
function CertHash($cert) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try { return [BitConverter]::ToString($sha.ComputeHash($cert.RawData)).Replace('-','') } finally { $sha.Dispose() }
}
# Run the platform trust check in a separate non-interactive process as well.
$verifyScript = Join-Path $temp 'verify.ps1'
@'
param([string]$File)
$ErrorActionPreference = 'Stop'
$sig = Get-AuthenticodeSignature -LiteralPath $File
if ($sig.Status -ne 'Valid' -or -not $sig.SignerCertificate -or -not $sig.TimeStamperCertificate) {
    throw "Invalid signature or missing trusted timestamp: $($sig.Status)"
}
$sha = [System.Security.Cryptography.SHA256]::Create()
try { $actual = [BitConverter]::ToString($sha.ComputeHash($sig.SignerCertificate.RawData)).Replace('-','') } finally { $sha.Dispose() }
if ($actual -ne $env:LISTAMIA_WINDOWS_CERT_SHA256.Trim().ToUpperInvariant()) { throw 'Publisher mismatch' }
Write-Host '[sign] Authenticode status, certificate fingerprint and timestamp verified'
'@ | Set-Content -LiteralPath $verifyScript -Encoding utf8
function AssertSignature([string]$file) {
    Invoke-Bounded -program $signTool.FullName -arguments @('verify','/pa','/all','/v','/tw',$file) -seconds 90 -stage 'SignTool verification'
    Invoke-Bounded -program $pwsh -arguments @('-NoLogo','-NoProfile','-NonInteractive','-File',$verifyScript,$file) -seconds 90 -stage 'Windows Authenticode verification'
}
function AssertWritable([string]$file) {
    $item = Get-Item -LiteralPath $file
    if ($item.IsReadOnly) {
        Write-Host '[sign] Clearing read-only attribute on generated executable'
        $item.IsReadOnly = $false
    }
    # Exclusive read/write probe before signing; does not change contents.
    $stream = [IO.File]::Open($item.FullName,[IO.FileMode]::Open,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
    try { Write-Host '[sign] Executable is writable and not locked' } finally { $stream.Dispose() }
}
function SignFile([string]$file) {
    AssertWritable $file
    $unsigned = Join-Path $temp ("unsigned-" + [Guid]::NewGuid().ToString('N') + '.exe')
    Copy-Item -LiteralPath $file -Destination $unsigned
    $servers = @('http://timestamp.digicert.com','http://timestamp.acs.microsoft.com')
    try {
        $signed = $false
        foreach ($server in $servers) {
            # Never keep a partially signed file after an unsuccessful attempt.
            Copy-Item -LiteralPath $unsigned -Destination $file -Force
            AssertWritable $file
            try {
                Invoke-Bounded -program $signTool.FullName -arguments @('sign','/debug','/s','My','/sha1',$thumb,'/fd','SHA256','/tr',$server,'/td','SHA256','/d','Listamia',$file) -seconds 100 -stage "Signing with timestamp server $server"
                $signed = $true
                break
            } catch {
                Write-Warning "Timestamp/signing attempt did not finish successfully: $server"
            }
        }
        if (-not $signed) { throw 'Signing failed with both timestamp servers' }
        AssertSignature $file
    } finally { Remove-Item -LiteralPath $unsigned -Force -ErrorAction SilentlyContinue }
}
try {
    Write-Host '[sign] Reading encrypted PFX'
    [IO.File]::WriteAllBytes($pfx,[Convert]::FromBase64String($env:LISTAMIA_WINDOWS_PFX_BASE64))
    $password = ConvertTo-SecureString $env:LISTAMIA_WINDOWS_PFX_PASSWORD -AsPlainText -Force
    Remove-Item Env:\LISTAMIA_WINDOWS_PFX_BASE64,Env:\LISTAMIA_WINDOWS_PFX_PASSWORD -ErrorAction SilentlyContinue
    $existing = @(Get-ChildItem Cert:\CurrentUser\My | ForEach-Object Thumbprint)
    Write-Host '[sign] Importing PFX into CurrentUser My'
    $imported = @(Import-PfxCertificate -FilePath $pfx -CertStoreLocation 'Cert:\CurrentUser\My' -Password $password)
    $importedThumbs = @($imported | Where-Object { $_.Thumbprint -notin $existing } | ForEach-Object Thumbprint)
    Remove-Item -LiteralPath $pfx -Force
    $password.Dispose()
    $password = $null
    Write-Host '[sign] PFX imported; validating pinned certificate'
    $matches = @($imported | Where-Object { $_.HasPrivateKey -and (CertHash $_) -eq $expected })
    if ($matches.Count -ne 1) { throw 'PFX does not contain exactly the expected signing key' }
    $cert = $matches[0]
    if ($cert.Subject -ne 'CN=Listamia' -or $cert.Issuer -ne $cert.Subject) { throw 'Unexpected self-signed publisher identity' }
    if ($cert.NotBefore -gt (Get-Date) -or $cert.NotAfter -le (Get-Date)) { throw 'Certificate outside validity period' }
    $thumb = $cert.Thumbprint
    Write-Host '[sign] Testing private key access'
    $rsa = [System.Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($cert)
    $pub = [System.Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPublicKey($cert)
    try {
        if (-not $rsa -or -not $pub) { throw 'RSA signing key unavailable' }
        $challenge = [Text.Encoding]::UTF8.GetBytes('Listamia CI key access test')
        $testSig = $rsa.SignData($challenge,[System.Security.Cryptography.HashAlgorithmName]::SHA256,[System.Security.Cryptography.RSASignaturePadding]::Pkcs1)
        if (-not $pub.VerifyData($challenge,$testSig,[System.Security.Cryptography.HashAlgorithmName]::SHA256,[System.Security.Cryptography.RSASignaturePadding]::Pkcs1)) {
            throw 'Private key signing test failed'
        }
        Write-Host '[sign] Private key access verified'
    } finally {
        if ($rsa) { $rsa.Dispose() }
        if ($pub) { $pub.Dispose() }
    }
    Export-Certificate -Cert $cert -FilePath $cer -Type CERT | Out-Null
    # Machine root store on the disposable hosted VM avoids the interactive
    # CurrentUser root-store trust confirmation dialog. Do not modify user PCs.
    Write-Host '[sign] Establishing temporary trust for the pinned certificate'
    if (-not (Test-Path "Cert:\LocalMachine\Root\$thumb")) {
        $addedRoot = $true
        Invoke-Bounded -program $certutil -arguments @('-f','-addstore','Root',$cer) -seconds 60 -stage 'Import temporary machine root'
    }
    if (-not (Test-Path "Cert:\LocalMachine\Root\$thumb")) { throw 'Temporary certificate trust not established' }
    Write-Host '[sign] Temporary trust established'
    # Ensure the installed app trusts exactly the same publisher as the signer.
    Write-Host '[sign] Checking embedded publisher fingerprint'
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
    Write-Host '[sign] Publisher fingerprint matched; signing launcher'
    SignFile $launcher[0].FullName
    $launcherHash = (Get-FileHash -LiteralPath $launcher[0].FullName -Algorithm SHA256).Hash
    $dest = Join-Path $temp 'installer'
    New-Item -ItemType Directory -Path $dest | Out-Null
    Invoke-Bounded -program (Join-Path $env:JAVA_HOME 'bin\jpackage.exe') -arguments @('--type','exe','--name','Listamia','--app-image',$image,'--dest',$dest,'--app-version','0.1.5','--icon',(Resolve-Path 'assets/listamia.ico').Path,'--vendor','Listamia','--description','Listamia personal diary','--win-menu','--win-menu-group','Listamia','--win-shortcut','--win-per-user-install','--win-dir-chooser','--win-upgrade-uuid','a9152aa0-5878-47d1-9799-72c1c06ff90a') -seconds 480 -stage 'Package signed app image'
    if ((Get-FileHash -LiteralPath $launcher[0].FullName -Algorithm SHA256).Hash -ne $launcherHash) { throw 'Packaging modified the signed launcher' }
    AssertSignature $launcher[0].FullName
    $installers = @(Get-ChildItem -LiteralPath $dest -Filter *.exe -File)
    if ($installers.Count -ne 1 -or $installers[0].Length -lt 1000000) { throw 'Installer missing or invalid' }
    Write-Host '[sign] Signing final installer'
    SignFile $installers[0].FullName
    New-Item -ItemType Directory -Force dist | Out-Null
    $out = 'dist/Listamia-0.1.0-rc5.exe'
    Copy-Item -LiteralPath $installers[0].FullName -Destination $out
    Copy-Item -LiteralPath $cer -Destination 'dist/Listamia.cer'
    AssertSignature $out
    $hash = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  Listamia-0.1.0-rc5.exe" | Set-Content -Encoding ascii dist/SHA256SUMS.txt
    "Launcher SHA-256: $launcherHash" | Write-Host
    Get-Content dist/SHA256SUMS.txt
} finally {
    if ($password) { $password.Dispose() }
    Write-Host '[sign] Removing temporary key material and trust'
    $cleanupError = $null
    if ($addedRoot -and $thumb) {
        try {
            if (Test-Path "Cert:\LocalMachine\Root\$thumb") {
                Invoke-Bounded -program $certutil -arguments @('-f','-delstore','Root',$thumb) -seconds 60 -stage 'Remove temporary machine root'
            }
        } catch { $cleanupError = $_ }
    }
    foreach ($t in $importedThumbs) { Remove-Item "Cert:\CurrentUser\My\$t" -DeleteKey -Force -ErrorAction SilentlyContinue }
    Remove-Item -LiteralPath $temp -Recurse -Force -ErrorAction SilentlyContinue
    if ($cleanupError) { throw 'Temporary root cleanup failed; artifact publication blocked' }
}
