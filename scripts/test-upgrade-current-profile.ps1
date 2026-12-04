param(
    [Parameter(Mandatory)][string]$Installer,
    [Parameter(Mandatory)][ValidateSet('0.2.3','0.2.4','0.4.0','0.4.1','0.4.2','0.4.3','0.4.4')][string]$PreviousVersion
)
$ErrorActionPreference='Stop'
$targetVersion=(Get-Content -Raw -LiteralPath (Join-Path (Split-Path $PSScriptRoot) 'version.txt')).Trim()
# Published 0.4.1 mistakenly carries MSI ProductVersion 0.4.0.
$registeredPrevious=if ($PreviousVersion -eq '0.4.1') { '0.4.0' } else { $PreviousVersion }
if ($env:RUNNER_ENVIRONMENT -ne 'github-hosted') { throw 'Upgrade test requires a disposable GitHub runner' }
$dir=Join-Path $env:RUNNER_TEMP ("diary-upgrade-$PreviousVersion-"+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory $dir | Out-Null
$previous=Join-Path $dir 'previous.exe'
$digest=@{
    '0.2.3'='89D07843012F36082DB3EF5C6FABC7D028ACC7F56378B781CEBED2E3532BF264'
    '0.2.4'='75762604D3A5E676CE543807E02AAA1A13CFDE9F8EE1938E48E0B3214D8E8511'
    '0.4.0'='47658A5B46C23044023212B5AE91D04B9C5E5241219C3CA48380D9A7853B2B06'
    '0.4.1'='BE58F012925CDB742300A9F06996419D68967298504F497D6CEA4D1E69399355'
    '0.4.2'='1393C7A974E1F4A4F650A4E6DD69DB8143CDBC612F57BEE72C39A29C14AD679D'
    '0.4.3'='E3CAB18EB5F05381ED84F28A3AA4DEF12B8FD7820449EAF2D7524779DFCBA64B'
    '0.4.4'='A65FDEF242073CC764E2557161B48E553E40DD51C3F8A31E9ACA17237059D97D'
}
Invoke-WebRequest "https://github.com/RussoTurissto/listamia-desktop/releases/download/v$PreviousVersion/Listamia.exe" -OutFile $previous
if ((Get-FileHash $previous).Hash -ne $digest[$PreviousVersion]) { throw "Unexpected $PreviousVersion digest" }
function Installed {
    $roots=@('HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*','HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*')
    @(Get-ItemProperty $roots -ErrorAction SilentlyContinue | Where-Object DisplayName -eq Listamia)
}
function Install([string]$file,[string]$log,[int]$expected=0,[string[]]$properties=@()) {
    $info=[Diagnostics.ProcessStartInfo]::new($file)
    $info.UseShellExecute=$false
    foreach($arg in @('/qn','/norestart','/L*v',"$dir\$log")) { $info.ArgumentList.Add($arg) }
    foreach($property in $properties) { $info.ArgumentList.Add($property) }
    $p=[Diagnostics.Process]::Start($info)
    $setupTrace=Join-Path ([IO.Path]::GetTempPath()) ("ListamiaSetup-"+$p.Id+".log")
    try {
        if (-not $p.WaitForExit(240000)) {
            if(Test-Path -LiteralPath $setupTrace) { Get-Content -LiteralPath $setupTrace | Write-Host }
            if(Test-Path -LiteralPath "$dir\$log") { Get-Content -LiteralPath "$dir\$log" -Tail 100 | Write-Host }
            throw 'Installer timed out'
        }
        if ($p.ExitCode -ne $expected) {
            if(Test-Path -LiteralPath $setupTrace) { Get-Content -LiteralPath $setupTrace | Write-Host }
            if(Test-Path -LiteralPath "$dir\$log") {
                Select-String -LiteralPath "$dir\$log" -Pattern 'Return value 3|PreserveDiaryData|CustomAction.*returned|Error [0-9]{4}' -Context 6,8 | Select-Object -Last 12 | Out-Host
                Get-Content -LiteralPath "$dir\$log" -Tail 100 | Write-Host
            }
            $migrationLog=Join-Path $env:LOCALAPPDATA 'ListamiaData-migration.log'
            if(Test-Path -LiteralPath $migrationLog) { Get-Content -LiteralPath $migrationLog | Write-Host }
            throw "Installer exit $($p.ExitCode), expected $expected"
        }
    } finally { if(-not $p.HasExited){$p.Kill($true)};$p.Dispose() }
}
$profile=Join-Path $env:LOCALAPPDATA 'ListamiaData'
$lock=Join-Path $profile 'instance.lock'
$request=Join-Path $profile 'close-for-update.request'
$env:DIARY_TEST_DB=Join-Path $profile 'diary.db'
function Locked {
    if (-not (Test-Path -LiteralPath $lock)) { return $false }
    try { $s=[IO.File]::Open($lock,'Open','ReadWrite','None'); $s.Dispose(); return $false }
    catch [IO.IOException] { return $true }
}
function StartTray([string]$exe) {
    $p=Start-Process -FilePath $exe -ArgumentList @('--startup','--tray') -WindowStyle Hidden -PassThru
    try {
        $limit=(Get-Date).AddSeconds(30)
        while (-not (Locked) -and (Get-Date) -lt $limit -and -not $p.HasExited) { Start-Sleep -Milliseconds 150 }
        if ($p.HasExited -or -not (Locked)) { throw 'Diary did not acquire its instance lock' }
        Start-Sleep -Seconds 3
        return $p
    } catch { if(-not $p.HasExited){$p.Kill($true);[void]$p.WaitForExit(15000)};$p.Dispose();throw }
}
if (@(Installed).Count -ne 0) { throw 'Previous installer test left an installation' }
if (Test-Path -LiteralPath $profile) { throw 'Upgrade scenario requires a fresh synthetic profile' }
# The released 0.2.3 helper executes before CostFinalize. Its unattended
# initial install needs an explicit target, equivalent to choosing a folder in UI.
$oldTarget=Join-Path $env:LOCALAPPDATA 'Listamia'
Install $previous 'previous.log' 0 @("INSTALLDIR=$oldTarget")
$old=@(Installed)
if ($old.Count -ne 1 -or $old[0].DisplayVersion -ne $registeredPrevious) { throw "Expected actual $PreviousVersion installation" }
$oldExe=Join-Path $old[0].InstallLocation 'Listamia.exe'
$p=StartTray $oldExe
try {
    if ($PreviousVersion -eq '0.2.3') {
        Install $Installer 'blocked.log' 1602
        if ($p.HasExited -or -not (Locked)) { throw 'Old running diary was terminated by installer' }
        $still=@(Installed)
        if ($still.Count -ne 1 -or $still[0].DisplayVersion -ne $registeredPrevious) { throw 'Blocked upgrade modified installation' }
        Write-Host 'PASS: old tray process protected; installer refused to modify files.'
    } else {
        New-Item -ItemType File -Path $request -ErrorAction Stop | Out-Null
        if (-not $p.WaitForExit(15000) -or $p.ExitCode -ne 0 -or (Locked)) { throw 'Previous release failed cooperative shutdown' }
    }
} finally {
    # Old 0.2.3 cannot receive the new cooperative shutdown request. This is
    # disposable CI cleanup only, never the product installer behavior.
    if (-not $p.HasExited) { $p.Kill($true); [void]$p.WaitForExit(15000) }
    $p.Dispose()
}
if (Locked) { throw 'Old test lock not released' }
@'
import os, sqlite3, json
with sqlite3.connect(os.environ['DIARY_TEST_DB']) as db:
    assert db.execute('pragma quick_check').fetchone()[0]=='ok'
    db.execute('INSERT OR REPLACE INTO preferences(key,value) VALUES(?,?)',('ci-upgrade-marker','сохранено'))
    task=dict(id='ci-upgrade-task',dateEpochDay=20790,title='Проверка обновления',category='WORK',createdAtEpochMillis=1,updatedAtEpochMillis=1)
    db.execute('INSERT INTO tasks(id,day,payload) VALUES(?,?,?)',(task['id'],task['dateEpochDay'],json.dumps(task,ensure_ascii=False)))
    db.execute('INSERT INTO daily_notes(day,content,updated) VALUES(?,?,?)',(20790,'Заметка сохранена',1))
'@ | python -
if ($LASTEXITCODE) { throw 'Unable to seed current diary profile' }
$before=(Get-FileHash -LiteralPath $env:DIARY_TEST_DB).Hash
$attachmentDir=Join-Path $profile 'attachments'
New-Item -ItemType Directory -Force $attachmentDir | Out-Null
$attachment=Join-Path $attachmentDir 'ci-upgrade-preserved.txt'
'CI test attachment' | Set-Content -LiteralPath $attachment -Encoding utf8
$attachmentHash=(Get-FileHash -LiteralPath $attachment).Hash
$syncDir=Join-Path $profile 'sync'
New-Item -ItemType Directory -Force $syncDir | Out-Null
$pairing=Join-Path $syncDir 'paired-phone.sha256'
('a' * 64) | Set-Content -LiteralPath $pairing -Encoding ascii -NoNewline
$pairingHash=(Get-FileHash -LiteralPath $pairing).Hash
Install $Installer 'upgrade.log'
$new=@(Installed)
if ($new.Count -ne 1 -or $new[0].DisplayVersion -ne $targetVersion -or $new[0].InstallLocation -ne $old[0].InstallLocation) { throw 'Incorrect target upgrade registration' }
if ((Get-FileHash -LiteralPath $env:DIARY_TEST_DB).Hash -ne $before) { throw 'Current diary modified by installer' }
if ((Get-FileHash -LiteralPath $attachment).Hash -ne $attachmentHash) { throw 'Attachment modified by installer' }
if ((Get-FileHash -LiteralPath $pairing).Hash -ne $pairingHash) { throw 'Pairing modified by installer' }
$p=StartTray (Join-Path $new[0].InstallLocation 'Listamia.exe')
try {
    $limit=(Get-Date).AddSeconds(30)
    while (-not $p.HasExited -and (Get-Date) -lt $limit) {
        if (-not (Test-Path -LiteralPath $request)) { New-Item -ItemType File -Path $request -ErrorAction SilentlyContinue | Out-Null }
        if ($p.WaitForExit(2000)) { break }
    }
    if (-not $p.HasExited -or $p.ExitCode -ne 0 -or (Locked)) { throw 'Cooperative tray shutdown failed' }
    Write-Host "PASS: $targetVersion closed gracefully in tray and released profile lock."
} finally {
    if (-not $p.HasExited) { $p.Kill($true); [void]$p.WaitForExit(15000) }
    $p.Dispose()
    Remove-Item -LiteralPath $request -Force -ErrorAction SilentlyContinue
}
@'
import os, sqlite3
with sqlite3.connect(os.environ['DIARY_TEST_DB']) as db:
    assert db.execute('pragma quick_check').fetchone()[0]=='ok'
    assert db.execute('SELECT value FROM preferences WHERE key=?',('ci-upgrade-marker',)).fetchone()[0]=='сохранено'
    assert db.execute('SELECT count(*) FROM tasks WHERE id=?',('ci-upgrade-task',)).fetchone()[0]==1
    assert db.execute('SELECT content FROM daily_notes WHERE day=?',(20790,)).fetchone()[0]=='Заметка сохранена'
'@ | python -
if ($LASTEXITCODE) { throw 'Current diary did not retain settings after restart' }
if ((Get-FileHash -LiteralPath $pairing).Hash -ne $pairingHash) { throw 'Pairing modified after restart' }
$p=Start-Process msiexec.exe -ArgumentList @('/x',$new[0].PSChildName,'/qn','/norestart') -PassThru -Wait -WindowStyle Hidden
if ($p.ExitCode -ne 0 -or @(Installed).Count -ne 0) { throw 'Target uninstall failed' }
if ((Get-FileHash -LiteralPath $attachment).Hash -ne $attachmentHash) { throw 'Uninstall modified attachment' }
Write-Host "PASS: $PreviousVersion -> $targetVersion, database, attachments, settings, pairing and tray shutdown."

# Check clean installation without a supplied INSTALLDIR, retaining an existing
# data profile as a real user would after uninstalling the application.
$afterUninstall=(Get-FileHash -LiteralPath $env:DIARY_TEST_DB).Hash
Install $Installer 'fresh.log'
$fresh=@(Installed)
if ($fresh.Count -ne 1 -or $fresh[0].DisplayVersion -ne $targetVersion) { throw 'Fresh target installation failed' }
if ((Get-FileHash -LiteralPath $env:DIARY_TEST_DB).Hash -ne $afterUninstall) { throw 'Fresh install modified existing diary' }
$p=Start-Process msiexec.exe -ArgumentList @('/x',$fresh[0].PSChildName,'/qn','/norestart') -PassThru -Wait -WindowStyle Hidden
if ($p.ExitCode -ne 0 -or @(Installed).Count -ne 0) { throw 'Fresh installation uninstall failed' }
Write-Host "PASS: fresh $targetVersion installation without explicit target and existing profile preservation."
if (@(Installed).Count -eq 0) {
    $fixture=Get-Item -LiteralPath $profile
    $base=(Resolve-Path -LiteralPath $env:LOCALAPPDATA).Path
    if ($fixture.FullName -ne (Join-Path $base 'ListamiaData') -or
        ($fixture.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Unsafe test profile isolation' }
    $archive=Join-Path (Resolve-Path -LiteralPath $dir).Path 'ListamiaData'
    Move-Item -LiteralPath $fixture.FullName -Destination $archive
}
