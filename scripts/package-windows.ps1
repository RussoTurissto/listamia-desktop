param(
    [Parameter(Mandatory)][string]$Image,
    [Parameter(Mandatory)][string]$Destination,
    [Parameter(Mandatory)][string]$Work
)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot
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
Copy-Item -LiteralPath "$PSScriptRoot\installer\ru.wxl" -Destination $resources
$fragment=Get-Content -Raw -Encoding utf8 -LiteralPath "$PSScriptRoot\installer\DiaryUI.wxi"
$fragment=$fragment.Substring($fragment.IndexOf('<Property'),$fragment.LastIndexOf('</Include>')-$fragment.IndexOf('<Property'))
$fragment=$fragment.Replace('$(var.JpConfigDir)/diary-logo.bmp',[Security.SecurityElement]::Escape("$resources\diary-logo.bmp"))
$preserve=Get-Content -Raw -Encoding utf8 -LiteralPath "$PSScriptRoot\installer\PreserveDiary.ps1"
$encoded=[Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($preserve))
if (-not $fragment.Contains('__DIARY_PRESERVE_COMMAND__')) { throw 'Missing profile preservation action' }
$fragment=$fragment.Replace('__DIARY_PRESERVE_COMMAND__',$encoded)
$template=$template.Replace('!(loc.MainFeatureTitle)','!(loc.Diary.MainFeatureTitle)').Replace('!(loc.DowngradeErrorMessage)','!(loc.Diary.DowngradeErrorMessage)').Replace('!(loc.DisallowUpgradeErrorMessage)','!(loc.Diary.DisallowUpgradeErrorMessage)')
$template=$template.Replace('<UIRef Id="JpUI"/>',$fragment)
$template=$template.Replace('<ComponentGroupRef Id="Files"/>','<ComponentGroupRef Id="Files"/><ComponentRef Id="DiaryStartup"/>')
$template=$template.Replace('JpProductLanguage=1033','JpProductLanguage=1049').Replace('<Product','<Product Codepage="1251"').Replace('<Package','<Package SummaryCodepage="1251"')
[IO.File]::WriteAllText("$resources\main.wxs",$template)
& "$jdk\bin\jpackage.exe" --verbose --type exe --name Listamia --app-image $Image --dest $Destination --app-version 0.2.3 --icon "$root\assets\listamia.ico" --vendor Listamia --description 'Личный ежедневник' --win-menu --win-menu-group Listamia --win-shortcut --win-shortcut-prompt --win-per-user-install --win-upgrade-uuid 'a9152aa0-5878-47d1-9799-72c1c06ff90a' --resource-dir $resources --temp "$Work\build"
if ($LASTEXITCODE) { throw "Не удалось создать установщик. Код $LASTEXITCODE" }
