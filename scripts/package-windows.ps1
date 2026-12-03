param(
    [Parameter(Mandatory)][string]$Image,
    [Parameter(Mandatory)][string]$Destination,
    [Parameter(Mandatory)][string]$Work
)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot
$version=(Get-Content -Raw -LiteralPath (Join-Path $root 'version.txt')).Trim()
if ($version -notmatch '^[0-9]+\.[0-9]+\.[0-9]+
$jdk=$env:JAVA_HOME
$resources=Join-Path $Work 'resources'
New-Item -ItemType Directory -Force $resources,$Destination | Out-Null
& "$jdk\bin\jmod.exe" extract --dir "$Work\jpackage" "$jdk\jmods\jdk.jpackage.jmod"
if ($LASTEXITCODE) { throw 'Не удалось прочитать шаблон Windows Installer из JDK' }
$template=Get-Content -Raw -Encoding utf8 -LiteralPath "$Work\jpackage\classes\jdk\jpackage\internal\resources\main.wxs"
Add-Type -AssemblyName System.Drawing
$logo=[Drawing.Bitmap]::new(72,72)
$g=[Drawing.Graphics]::FromImage($logo)
$source=[Drawing.Image]::FromFile("$root\src\main\resources\brand\listamia.png")
try {
    $g.Clear([Drawing.Color]::FromArgb(249,244,229))
    $g.InterpolationMode=[Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.DrawImage($source,4,4,64,64)
    $logo.Save("$resources\diary-logo.bmp",[Drawing.Imaging.ImageFormat]::Bmp)
} finally { $source.Dispose(); $g.Dispose(); $logo.Dispose() }
$banner=[Drawing.Bitmap]::new(493,58)
$bg=[Drawing.Graphics]::FromImage($banner)
$brand=[Drawing.Image]::FromFile("$root\src\main\resources\brand\listamia.png")
try {
    $bg.Clear([Drawing.Color]::FromArgb(249,244,229))
    $bg.InterpolationMode=[Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $bg.DrawImage($brand,438,5,48,48)
    $banner.Save("$resources\diary-banner.bmp",[Drawing.Imaging.ImageFormat]::Bmp)
} finally { $brand.Dispose(); $bg.Dispose(); $banner.Dispose() }
Copy-Item -LiteralPath "$PSScriptRoot\installer\ru.wxl" -Destination $resources
$fragment=Get-Content -Raw -Encoding utf8 -LiteralPath "$PSScriptRoot\installer\DiaryUI.wxi"
$fragment=$fragment.Substring($fragment.IndexOf('<Property'),$fragment.LastIndexOf('</Include>')-$fragment.IndexOf('<Property'))
$fragment=$fragment.Replace('$(var.JpConfigDir)/diary-logo.bmp',[Security.SecurityElement]::Escape("$resources\diary-logo.bmp"))
# Windows 10/11 includes .NET Framework 4.x. Compile a standalone MSI helper.
# Its executable is embedded in the MSI Binary table, not a long CustomAction command.
$compiler=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$helper=Join-Path $resources 'PreserveDiary.exe'
if (-not (Test-Path -LiteralPath $compiler -PathType Leaf)) { throw 'Windows .NET Framework C# compiler not found' }
& $compiler /nologo /codepage:65001 /target:winexe /platform:anycpu /optimize+ /warnaserror+ "/out:$helper" "$PSScriptRoot\installer\PreserveDiary.cs" "$PSScriptRoot\installer\DiaryShutdown.cs"
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $helper -PathType Leaf)) { throw 'Profile migration helper compilation failed' }
if (-not $fragment.Contains('__DIARY_PRESERVE_EXE__')) { throw 'Missing profile preservation action' }
$fragment=$fragment.Replace('__DIARY_PRESERVE_EXE__',[Security.SecurityElement]::Escape($helper)).Replace('__DIARY_BANNER_BMP__',[Security.SecurityElement]::Escape("$resources\diary-banner.bmp"))
$template=$template.Replace('!(loc.MainFeatureTitle)','!(loc.Diary.MainFeatureTitle)').Replace('!(loc.DowngradeErrorMessage)','!(loc.Diary.DowngradeErrorMessage)').Replace('!(loc.DisallowUpgradeErrorMessage)','!(loc.Diary.DisallowUpgradeErrorMessage)')
$template=$template.Replace('<UIRef Id="JpUI"/>',$fragment)
$template=$template.Replace('<ComponentGroupRef Id="Files"/>','<ComponentGroupRef Id="Files"/><ComponentRef Id="DiaryStartup"/>')
# Resolve INSTALLDIR before the migration helper runs, including clean silent
# installs. InstallValidate -> RemoveExistingProducts is an MSI-supported
# early upgrade sequence; migration still executes before old files are removed.
$oldSequence='<RemoveExistingProducts Before="CostInitialize"/>'
if (-not $template.Contains($oldSequence)) { throw 'Unexpected jpackage upgrade sequence' }
$template=$template.Replace($oldSequence,'<RemoveExistingProducts After="InstallValidate"/>')
# jpackage enables downgrades for prebuilt app images. Keep newer installations
# registered and refuse them before the migration helper touches the profile.
$downgradeTest='<?ifdef JpAllowDowngrades ?>'
$downgradeMinimum='IncludeMinimum="$(var.JpUpgradeVersionOnlyDetectDowngrade)"'
if (-not $template.Contains($downgradeTest) -or -not $template.Contains($downgradeMinimum)) {
    throw 'Unexpected jpackage downgrade configuration'
}
$template=$template.Replace($downgradeTest,"<?undef JpAllowDowngrades?>`n  $downgradeTest")
$template=$template.Replace($downgradeMinimum,'IncludeMinimum="no"')
$template=$template.Replace('$(var.JpAppDescription)','Личный ежедневник')
$template=$template.Replace('JpProductLanguage=1033','JpProductLanguage=1049').Replace('<Product','<Product Codepage="1251"').Replace('<Package','<Package SummaryCodepage="1251"')
[IO.File]::WriteAllText("$resources\main.wxs",$template)
$msiDir=Join-Path $Work 'msi'
New-Item -ItemType Directory -Force $msiDir | Out-Null
& "$jdk\bin\jpackage.exe" --verbose --type msi --name Listamia --app-image $Image --dest $msiDir --app-version $version --icon "$root\assets\listamia.ico" --vendor Listamia --description 'Listamia personal diary' --win-menu --win-menu-group Listamia --win-shortcut --win-shortcut-prompt --win-per-user-install --win-upgrade-uuid 'a9152aa0-5878-47d1-9799-72c1c06ff90a' --resource-dir $resources --temp "$Work\build"
if ($LASTEXITCODE) { throw "Не удалось создать установщик. Код $LASTEXITCODE" }

$msi=@(Get-ChildItem -LiteralPath $msiDir -Filter *.msi -File)
if ($msi.Count -ne 1) { throw 'Expected exactly one MSI package' }
$installer=New-Object -ComObject WindowsInstaller.Installer
$db=$null; $view=$null; $record=$null
try {
    $db=$installer.GetType().InvokeMember('OpenDatabase','InvokeMethod',$null,$installer,@($msi[0].FullName,0))
    $q=[char]96
    $query="SELECT ${q}Value${q} FROM ${q}Property${q} WHERE ${q}Property${q}='ProductVersion'"
    $view=$db.GetType().InvokeMember('OpenView','InvokeMethod',$null,$db,@($query))
    [void]$view.GetType().InvokeMember('Execute','InvokeMethod',$null,$view,$null)
    $record=$view.GetType().InvokeMember('Fetch','InvokeMethod',$null,$view,$null)
    if (-not $record) { throw 'Missing MSI ProductVersion' }
    $actual=$record.GetType().InvokeMember('StringData','GetProperty',$null,$record,@(1))
    if ($actual -ne $version) { throw "MSI version mismatch: $actual vs $version" }
    Write-Host "Verified MSI ProductVersion: $actual"
} finally {
    if ($view) { [void]$view.GetType().InvokeMember('Close','InvokeMethod',$null,$view,$null) }
    foreach ($obj in @($record,$view,$db,$installer)) {
        if ($obj) { [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($obj) }
    }
}
$assemblyInfo=Join-Path $Work 'SetupVersion.cs'
@"
using System.Reflection;
[assembly: AssemblyVersion("$version.0")]
[assembly: AssemblyFileVersion("$version.0")]
"@ | Set-Content -LiteralPath $assemblyInfo -Encoding utf8
$setup=Join-Path $Destination 'Listamia.exe'
& $compiler /nologo /codepage:65001 /target:winexe /platform:x64 /optimize+ /warnaserror+ /reference:System.Windows.Forms.dll "/win32icon:$root\assets\listamia.ico" "/resource:$($msi[0].FullName),Listamia.msi" "/out:$setup" "$PSScriptRoot\installer\Setup.cs" "$PSScriptRoot\installer\DiaryShutdown.cs" $assemblyInfo
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $setup -PathType Leaf)) { throw 'Setup bootstrap compilation failed' }
$metadata=[Diagnostics.FileVersionInfo]::GetVersionInfo($setup)
if ($metadata.FileDescription -ne 'Установка Листамии') { throw 'Incorrect localized installer metadata' }
) { throw 'Invalid release version' }
$parts=$version.Split('.') | ForEach-Object { [int]$_ }
if ($parts[0] -gt 255 -or $parts[1] -gt 255 -or $parts[2] -gt 65535) { throw 'Version outside MSI limits' }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$versions=@()
foreach ($jar in Get-ChildItem (Join-Path $Image 'app') -Recurse -Filter *.jar -File) {
    $zip=[IO.Compression.ZipFile]::OpenRead($jar.FullName)
    try {
        $entry=$zip.GetEntry('listamia-version.txt')
        if ($entry) {
            $reader=[IO.StreamReader]::new($entry.Open())
            try { $versions += $reader.ReadToEnd().Trim() } finally { $reader.Dispose() }
        }
    } finally { $zip.Dispose() }
}
if ($versions.Count -ne 1 -or $versions[0] -ne $version) { throw 'Application image version mismatch' }
$jdk=$env:JAVA_HOME
$resources=Join-Path $Work 'resources'
New-Item -ItemType Directory -Force $resources,$Destination | Out-Null
& "$jdk\bin\jmod.exe" extract --dir "$Work\jpackage" "$jdk\jmods\jdk.jpackage.jmod"
if ($LASTEXITCODE) { throw 'Не удалось прочитать шаблон Windows Installer из JDK' }
$template=Get-Content -Raw -Encoding utf8 -LiteralPath "$Work\jpackage\classes\jdk\jpackage\internal\resources\main.wxs"
Add-Type -AssemblyName System.Drawing
$logo=[Drawing.Bitmap]::new(72,72)
$g=[Drawing.Graphics]::FromImage($logo)
$source=[Drawing.Image]::FromFile("$root\src\main\resources\brand\listamia.png")
try {
    $g.Clear([Drawing.Color]::FromArgb(249,244,229))
    $g.InterpolationMode=[Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.DrawImage($source,4,4,64,64)
    $logo.Save("$resources\diary-logo.bmp",[Drawing.Imaging.ImageFormat]::Bmp)
} finally { $source.Dispose(); $g.Dispose(); $logo.Dispose() }
$banner=[Drawing.Bitmap]::new(493,58)
$bg=[Drawing.Graphics]::FromImage($banner)
$brand=[Drawing.Image]::FromFile("$root\src\main\resources\brand\listamia.png")
try {
    $bg.Clear([Drawing.Color]::FromArgb(249,244,229))
    $bg.InterpolationMode=[Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $bg.DrawImage($brand,438,5,48,48)
    $banner.Save("$resources\diary-banner.bmp",[Drawing.Imaging.ImageFormat]::Bmp)
} finally { $brand.Dispose(); $bg.Dispose(); $banner.Dispose() }
Copy-Item -LiteralPath "$PSScriptRoot\installer\ru.wxl" -Destination $resources
$fragment=Get-Content -Raw -Encoding utf8 -LiteralPath "$PSScriptRoot\installer\DiaryUI.wxi"
$fragment=$fragment.Substring($fragment.IndexOf('<Property'),$fragment.LastIndexOf('</Include>')-$fragment.IndexOf('<Property'))
$fragment=$fragment.Replace('$(var.JpConfigDir)/diary-logo.bmp',[Security.SecurityElement]::Escape("$resources\diary-logo.bmp"))
# Windows 10/11 includes .NET Framework 4.x. Compile a standalone MSI helper.
# Its executable is embedded in the MSI Binary table, not a long CustomAction command.
$compiler=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$helper=Join-Path $resources 'PreserveDiary.exe'
if (-not (Test-Path -LiteralPath $compiler -PathType Leaf)) { throw 'Windows .NET Framework C# compiler not found' }
& $compiler /nologo /codepage:65001 /target:winexe /platform:anycpu /optimize+ /warnaserror+ "/out:$helper" "$PSScriptRoot\installer\PreserveDiary.cs" "$PSScriptRoot\installer\DiaryShutdown.cs"
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $helper -PathType Leaf)) { throw 'Profile migration helper compilation failed' }
if (-not $fragment.Contains('__DIARY_PRESERVE_EXE__')) { throw 'Missing profile preservation action' }
$fragment=$fragment.Replace('__DIARY_PRESERVE_EXE__',[Security.SecurityElement]::Escape($helper)).Replace('__DIARY_BANNER_BMP__',[Security.SecurityElement]::Escape("$resources\diary-banner.bmp"))
$template=$template.Replace('!(loc.MainFeatureTitle)','!(loc.Diary.MainFeatureTitle)').Replace('!(loc.DowngradeErrorMessage)','!(loc.Diary.DowngradeErrorMessage)').Replace('!(loc.DisallowUpgradeErrorMessage)','!(loc.Diary.DisallowUpgradeErrorMessage)')
$template=$template.Replace('<UIRef Id="JpUI"/>',$fragment)
$template=$template.Replace('<ComponentGroupRef Id="Files"/>','<ComponentGroupRef Id="Files"/><ComponentRef Id="DiaryStartup"/>')
# Resolve INSTALLDIR before the migration helper runs, including clean silent
# installs. InstallValidate -> RemoveExistingProducts is an MSI-supported
# early upgrade sequence; migration still executes before old files are removed.
$oldSequence='<RemoveExistingProducts Before="CostInitialize"/>'
if (-not $template.Contains($oldSequence)) { throw 'Unexpected jpackage upgrade sequence' }
$template=$template.Replace($oldSequence,'<RemoveExistingProducts After="InstallValidate"/>')
# jpackage enables downgrades for prebuilt app images. Keep newer installations
# registered and refuse them before the migration helper touches the profile.
$downgradeTest='<?ifdef JpAllowDowngrades ?>'
$downgradeMinimum='IncludeMinimum="$(var.JpUpgradeVersionOnlyDetectDowngrade)"'
if (-not $template.Contains($downgradeTest) -or -not $template.Contains($downgradeMinimum)) {
    throw 'Unexpected jpackage downgrade configuration'
}
$template=$template.Replace($downgradeTest,"<?undef JpAllowDowngrades?>`n  $downgradeTest")
$template=$template.Replace($downgradeMinimum,'IncludeMinimum="no"')
$template=$template.Replace('$(var.JpAppDescription)','Личный ежедневник')
$template=$template.Replace('JpProductLanguage=1033','JpProductLanguage=1049').Replace('<Product','<Product Codepage="1251"').Replace('<Package','<Package SummaryCodepage="1251"')
[IO.File]::WriteAllText("$resources\main.wxs",$template)
$msiDir=Join-Path $Work 'msi'
New-Item -ItemType Directory -Force $msiDir | Out-Null
& "$jdk\bin\jpackage.exe" --verbose --type msi --name Listamia --app-image $Image --dest $msiDir --app-version 0.4.0 --icon "$root\assets\listamia.ico" --vendor Listamia --description 'Listamia personal diary' --win-menu --win-menu-group Listamia --win-shortcut --win-shortcut-prompt --win-per-user-install --win-upgrade-uuid 'a9152aa0-5878-47d1-9799-72c1c06ff90a' --resource-dir $resources --temp "$Work\build"
if ($LASTEXITCODE) { throw "Не удалось создать установщик. Код $LASTEXITCODE" }

$msi=@(Get-ChildItem -LiteralPath $msiDir -Filter *.msi -File)
if ($msi.Count -ne 1) { throw 'Expected exactly one MSI package' }
$setup=Join-Path $Destination 'Listamia.exe'
& $compiler /nologo /codepage:65001 /target:winexe /platform:x64 /optimize+ /warnaserror+ /reference:System.Windows.Forms.dll "/win32icon:$root\assets\listamia.ico" "/resource:$($msi[0].FullName),Listamia.msi" "/out:$setup" "$PSScriptRoot\installer\Setup.cs" "$PSScriptRoot\installer\DiaryShutdown.cs"
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $setup -PathType Leaf)) { throw 'Setup bootstrap compilation failed' }
$metadata=[Diagnostics.FileVersionInfo]::GetVersionInfo($setup)
if ($metadata.FileDescription -ne 'Установка Листамии') { throw 'Incorrect localized installer metadata' }

if ($metadata.FileVersion -ne "$version.0" -or $metadata.ProductVersion -ne "$version.0") { throw 'Setup version mismatch' }
