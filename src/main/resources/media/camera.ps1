$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Runtime.WindowsRuntime
[Windows.Devices.Enumeration.DeviceInformation, Windows.Devices.Enumeration, ContentType=WindowsRuntime] | Out-Null
[Windows.Devices.Enumeration.DeviceInformationCollection, Windows.Devices.Enumeration, ContentType=WindowsRuntime] | Out-Null
$methods=[System.WindowsRuntimeSystemExtensions].GetMethods()
$generic=$methods | Where-Object { $_.Name -eq 'AsTask' -and $_.IsGenericMethodDefinition -and $_.GetParameters().Count -eq 1 -and $_.GetGenericArguments().Count -eq 1 } | Select-Object -First 1
$action=$methods | Where-Object { $_.Name -eq 'AsTask' -and -not $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncAction' } | Select-Object -First 1
function Wait-Result($operation,[type]$type) {
    $task=$generic.MakeGenericMethod($type).Invoke($null,@($operation))
    return $task.GetAwaiter().GetResult()
}
function Wait-Action($operation) {
    $task=$action.Invoke($null,@($operation))
    $task.GetAwaiter().GetResult()
}
$mode=$env:LISTAMIA_CAM_MODE
if($mode -notin @('LIST','SIZES','PHOTO')){throw 'Invalid camera operation'}
$collection=Wait-Result ([Windows.Devices.Enumeration.DeviceInformation]::FindAllAsync([Windows.Devices.Enumeration.DeviceClass]::VideoCapture)) ([Windows.Devices.Enumeration.DeviceInformationCollection])
$devices=@($collection | Where-Object { $_ -and $_.Id } | ForEach-Object { @{id=$_.Id;name=$_.Name} })
if($mode -eq 'LIST') {
    ConvertTo-Json -InputObject $devices -Compress
    exit 0
}
[Windows.Media.Capture.MediaCapture, Windows.Media.Capture, ContentType=WindowsRuntime] | Out-Null
[Windows.Media.Capture.MediaCaptureInitializationSettings, Windows.Media.Capture, ContentType=WindowsRuntime] | Out-Null
[Windows.Storage.StorageFolder, Windows.Storage, ContentType=WindowsRuntime] | Out-Null
[Windows.Storage.StorageFile, Windows.Storage, ContentType=WindowsRuntime] | Out-Null
[Windows.Media.MediaProperties.ImageEncodingProperties, Windows.Media.MediaProperties, ContentType=WindowsRuntime] | Out-Null
if($devices.Count -eq 0){throw 'No camera devices'}
$id=$env:LISTAMIA_CAM_ID
if($id -and -not ($devices | Where-Object { $_.id -eq $id })){throw 'Selected camera is disconnected'}
$settings=[Windows.Media.Capture.MediaCaptureInitializationSettings]::new()
$settings.StreamingCaptureMode=[Windows.Media.Capture.StreamingCaptureMode]::Video
if($id){$settings.VideoDeviceId=$id}
$capture=[Windows.Media.Capture.MediaCapture]::new()
try{
    Wait-Action ($capture.InitializeAsync($settings))
    $type=[Windows.Media.Capture.MediaStreamType]::Photo
    $properties=@($capture.VideoDeviceController.GetAvailableMediaStreamProperties($type))
    if($mode -eq 'SIZES'){
        $sizes=@($properties | Where-Object { $_.Width -gt 0 -and $_.Height -gt 0 } | ForEach-Object { @{width=[int]$_.Width;height=[int]$_.Height} })
        ConvertTo-Json -InputObject $sizes -Compress
        exit 0
    }
    if($env:LISTAMIA_CAM_SIZE){
        if($env:LISTAMIA_CAM_SIZE -notmatch '^([0-9]{1,5})x([0-9]{1,5})$'){throw 'Invalid camera resolution'}
        $w=[int]$Matches[1];$h=[int]$Matches[2]
        $selected=$properties | Where-Object { $_.Width -eq $w -and $_.Height -eq $h } | Select-Object -First 1
        if(-not $selected){throw 'Selected resolution is not supported'}
        Wait-Action ($capture.VideoDeviceController.SetMediaStreamPropertiesAsync($type,$selected))
    }
    $target=[IO.Path]::GetFullPath($env:LISTAMIA_CAM_TARGET)
    if([IO.Path]::GetExtension($target) -ne '.jpg'){throw 'Invalid photo destination'}
    $folder=Wait-Result ([Windows.Storage.StorageFolder]::GetFolderFromPathAsync([IO.Path]::GetDirectoryName($target))) ([Windows.Storage.StorageFolder])
    $file=Wait-Result ($folder.CreateFileAsync([IO.Path]::GetFileName($target),[Windows.Storage.CreationCollisionOption]::FailIfExists)) ([Windows.Storage.StorageFile])
    Wait-Action ($capture.CapturePhotoToStorageFileAsync([Windows.Media.MediaProperties.ImageEncodingProperties]::CreateJpeg(),$file))
    Write-Output 'OK'
}finally{
    if($capture -is [IDisposable]){$capture.Dispose()}
}
