param([Parameter(Mandatory)][string]$Installer)
$ErrorActionPreference='Stop'
$targetVersion=(Get-Content -Raw -LiteralPath (Join-Path (Split-Path $PSScriptRoot) 'version.txt')).Trim()
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted') { throw 'Upgrade test requires a disposable GitHub runner' }
$dir=Join-Path $env:RUNNER_TEMP ('diary-upgrade-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $dir | Out-Null
$previous=Join-Path $dir 'v022.exe'
Invoke-WebRequest 'https://github.com/RussoTurissto/listamia-desktop/releases/download/v0.2.2/Listamia.exe' -OutFile $previous
if ((Get-FileHash $previous).Hash -ne '3B69BF89BDDFEB76C1D37803B80523F4E851ED718AD59CEE4A16DC75315E9C74') { throw 'Unexpected 0.2.2 digest' }
function Install([string]$file,[string]$log) {
    $info=[Diagnostics.ProcessStartInfo]::new($file)
    $info.UseShellExecute=$false
    foreach($arg in @('/qn','/norestart','/L*v',"$dir\$log")) { $info.ArgumentList.Add($arg) }
    $p=[Diagnostics.Process]::Start($info)
    $setupTrace=Join-Path ([IO.Path]::GetTempPath()) ("ListamiaSetup-"+$p.Id+".log")
    if (-not $p.WaitForExit(240000) -or $p.ExitCode -ne 0) {
        if (Test-Path -LiteralPath "$dir\$log") {
            Select-String -LiteralPath "$dir\$log" -Pattern 'Return value 3|PreserveDiaryData|CustomAction.*returned|Error [0-9]{4}' -Context 6,8 | Select-Object -Last 12 | Out-Host
            Get-Content -LiteralPath "$dir\$log" -Tail 60
        }
        $migrationLog=Join-Path $env:LOCALAPPDATA 'ListamiaData-migration.log'
        if (Test-Path -LiteralPath $migrationLog) { Get-Content -LiteralPath $migrationLog | Write-Host }
        if (Test-Path -LiteralPath $setupTrace) { Get-Content -LiteralPath $setupTrace | Write-Host }
        Get-CimInstance Win32_Process -Filter "Name='msiexec.exe' OR Name='Listamia.exe'" | Select-Object Name,ProcessId,ParentProcessId | Format-Table | Out-Host
        if(-not $p.HasExited) { $p.Kill($true); [void]$p.WaitForExit(15000) }
        throw 'Installer failed'
    }
}
function Installed {
    $roots = @('HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*','HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*')
    @(Get-ItemProperty $roots -ErrorAction SilentlyContinue | Where-Object DisplayName -eq Listamia)
}
Install $previous 'old.log'
$old=@(Installed)
Write-Host "Previous installation: $($old | Select-Object DisplayVersion,InstallLocation,PSChildName | ConvertTo-Json -Compress)"
if ($old.Count -ne 1 -or $old[0].DisplayVersion -ne '0.2.2') { throw 'Expected one previous version' }
$env:DIARY_TEST_DB=Join-Path $env:LOCALAPPDATA 'Listamia\diary.db'
New-Item -ItemType Directory -Force (Split-Path $env:DIARY_TEST_DB) | Out-Null
$seed = @"
import os, sqlite3
with sqlite3.connect(os.environ['DIARY_TEST_DB']) as db:
    db.execute('CREATE TABLE preferences(key TEXT PRIMARY KEY NOT NULL,value TEXT NOT NULL)')
    db.execute('INSERT INTO preferences VALUES(?, ?)', ('theme', 'DARK'))
    db.execute('PRAGMA user_version=2')
"@
$seed | python -
if ($LASTEXITCODE) { throw 'Cannot prepare old profile' }
$before=(Get-FileHash $env:DIARY_TEST_DB).Hash
$legacyBackup=Join-Path (Split-Path $env:DIARY_TEST_DB) 'diary.pre-test.db'
Copy-Item -LiteralPath $env:DIARY_TEST_DB -Destination $legacyBackup
$backupHash=(Get-FileHash -LiteralPath $legacyBackup).Hash
$preserved=Join-Path $env:LOCALAPPDATA 'ListamiaData\diary.db'
$preservedBackup=Join-Path (Split-Path $preserved) 'diary.pre-test.db'
if (Test-Path -LiteralPath (Split-Path $preserved)) { throw 'Unexpected existing test profile' }
function Assert-Preserved {
    if (-not (Test-Path -LiteralPath $preserved -PathType Leaf)) { throw 'Migrated diary database missing' }
    if ((Get-FileHash -LiteralPath $preserved).Hash -ne $before) { throw 'Installer modified diary data' }
    if (-not (Test-Path -LiteralPath $preservedBackup -PathType Leaf)) { throw 'Migrated backup missing' }
    if ((Get-FileHash -LiteralPath $preservedBackup).Hash -ne $backupHash) { throw 'Installer modified diary backup' }
}
Install $Installer 'new.log'
$new=@(Installed)
if ($new.Count -ne 1 -or $new[0].DisplayVersion -ne $targetVersion) { throw 'Incorrect MSI upgrade registration' }
if ($new[0].InstallLocation -ne $old[0].InstallLocation) { throw 'Install directory changed' }
Assert-Preserved
$migrationLog=Join-Path $env:LOCALAPPDATA 'ListamiaData-migration.log'
if (-not (Test-Path -LiteralPath $migrationLog) -or (Get-Content -Raw -LiteralPath $migrationLog) -notlike 'PASS:*') { throw 'Profile migration helper did not report success' }
Get-Content -LiteralPath $migrationLog | Write-Host
$exe=Join-Path $new[0].InstallLocation 'Listamia.exe'
if (-not (Test-Path -LiteralPath $exe)) { throw 'Missing launcher' }
$desktops=@([Environment]::GetFolderPath('Desktop'),[Environment]::GetFolderPath('CommonDesktopDirectory'))
$shortcut=Get-ChildItem $desktops -Filter 'Listamia.lnk' | Select-Object -First 1
if (-not $shortcut) { throw 'Desktop shortcut missing' }
$shell=New-Object -ComObject WScript.Shell
if ($shell.CreateShortcut($shortcut.FullName).TargetPath -ne $exe) { throw 'Incorrect shortcut target' }
if ((Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name Listamia -ErrorAction SilentlyContinue).Listamia) { throw 'Unexpected startup registration' }
$p=Start-Process msiexec.exe -ArgumentList @('/x',$new[0].PSChildName,'/qn','/norestart') -PassThru -Wait -WindowStyle Hidden
if ($p.ExitCode -ne 0 -or @(Installed).Count -ne 0 -or (Test-Path -LiteralPath $exe)) { throw 'Uninstall failed' }
Assert-Preserved
Write-Host 'PASS: 0.2.2 upgrade, one installation, retained location and database, launcher, shortcut, opt-in startup, uninstall.'

# Both upgrade scenarios run on the same disposable hosted VM. Archive only
# the synthetic profile from this completed test, rather than deleting it.
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted' -or @(Installed).Count -ne 0) { throw 'Unsafe test profile isolation' }
foreach ($name in @('Listamia','ListamiaData')) {
    $fixture=Join-Path $env:LOCALAPPDATA $name
    if (Test-Path -LiteralPath $fixture) {
        $item=Get-Item -LiteralPath $fixture
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unexpected test profile link' }
        Move-Item -LiteralPath $fixture -Destination (Join-Path $dir $name)
    }
}
Write-Host 'PASS: archived synthetic 0.2.2 migration fixture for independent upgrade scenario.'
