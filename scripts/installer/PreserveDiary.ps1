# Run in the per-user MSI before RemoveExistingProducts.
# Keep the original data untouched; fail closed on copy errors or conflicting profiles.
$ErrorActionPreference = 'Stop'
$root = [Environment]::GetFolderPath('LocalApplicationData')
if ([string]::IsNullOrWhiteSpace($root)) { throw 'Local application data unavailable' }
$legacy = Join-Path $root 'Listamia'
$destination = Join-Path $root 'ListamiaData'
if (-not (Test-Path -LiteralPath $legacy -PathType Container)) { exit 0 }
$profile = @(Get-ChildItem -LiteralPath $legacy -File -Force | Where-Object {
    $_.Name -match '^diary\.db(?:-wal|-journal)?$|^diary\.pre-.*\.db$'
})
if ($profile.Count -eq 0) { exit 0 }
# A live 0.2.2 process holds this file open. Refuse migration of a live database.
$lock = [IO.File]::Open((Join-Path $legacy 'instance.lock'),[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
$stage = Join-Path $root ('ListamiaData.migration-' + [Guid]::NewGuid().ToString('N'))
try {
    New-Item -ItemType Directory -Path $stage | Out-Null
    $profile = @(Get-ChildItem -LiteralPath $legacy -File -Force | Where-Object {
        $_.Name -match '^diary\.db(?:-wal|-journal)?$|^diary\.pre-.*\.db$'
    })
    foreach ($file in $profile) {
        if ($file.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unexpected profile link' }
        $copy = Join-Path $stage $file.Name
        Copy-Item -LiteralPath $file.FullName -Destination $copy
        if ((Get-FileHash -LiteralPath $file.FullName).Hash -ne (Get-FileHash -LiteralPath $copy).Hash) {
            throw 'Legacy profile copy verification failed'
        }
    }
    if (Test-Path -LiteralPath $destination) {
        # Retry only if every legacy file already exists unchanged. Never overwrite newer data.
        if (-not (Test-Path -LiteralPath $destination -PathType Container)) { throw 'Profile destination is not a directory' }
        if ((Get-Item -LiteralPath $destination).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unexpected destination link' }
        foreach ($file in $profile) {
            $target = Join-Path $destination $file.Name
            if (-not (Test-Path -LiteralPath $target -PathType Leaf)) { throw 'Conflicting profile; preserve both copies' }
            if ((Get-Item -LiteralPath $target).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Unexpected profile link' }
            if ((Get-FileHash -LiteralPath $target).Hash -ne (Get-FileHash -LiteralPath (Join-Path $stage $file.Name)).Hash) { throw 'Conflicting profile; preserve both copies' }
        }
        foreach ($name in @('diary.db','diary.db-wal','diary.db-journal')) {
            if ((Test-Path -LiteralPath (Join-Path $destination $name)) -and $name -notin $profile.Name) { throw 'Conflicting SQLite profile' }
        }
    } else {
        [IO.Directory]::Move($stage,$destination)
    }
} finally {
    $lock.Dispose()
    if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
}
