$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
Set-Location $PSScriptRoot
$dir="build/probe-"+[guid]::NewGuid().ToString('N')
New-Item -ItemType Directory $dir | Out-Null
Copy-Item src,assets,res -Destination $dir -Recurse
Copy-Item tests/Probe.java "$dir/src/com/local/shotai/glass/"
(Get-Content AndroidManifest.xml -Raw).Replace('.MainActivity','.Probe').Replace('<uses-permission android:name="android.permission.INTERNET" />','') | Set-Content "$dir/AndroidManifest.xml"
(Get-Content build.ps1 -Raw).Replace('glass.trial','glass.offlineprobe') | Set-Content "$dir/build.ps1"
$pkg='com.local.shotai.glass.offlineprobe'
if ((adb shell pm list packages $pkg) -match $pkg) { throw 'Probe package exists' }
& "$dir/build.ps1"
Set-Location $PSScriptRoot
adb install "$dir/build/Glass-4.3-trial.apk"
try {
 adb shell am start -W -n "$pkg/com.local.shotai.glass.Probe"
 Start-Sleep -Seconds 3
 $lines=adb logcat -d -t 1000 -s GlassProbe
 $lines
 if ($lines[-1] -notmatch 'DONE') {throw 'Check probe output'}
} finally {
 adb uninstall $pkg
}
