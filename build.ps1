$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
Set-Location $PSScriptRoot
$bin=Join-Path $env:JAVA_HOME 'bin'
$bt=Join-Path $env:ANDROID_HOME 'build-tools/34.0.0'
$jar=Join-Path $env:ANDROID_HOME 'platforms/android-34/android.jar'
$dir="build/run-"+[guid]::NewGuid().ToString('N')
New-Item -ItemType Directory -Path "$dir/classes","$dir/gen","$dir/dex" | Out-Null
& "$bt/aapt2.exe" compile --dir res -o "$dir/res.zip"
& "$bt/aapt2.exe" link -I $jar --manifest AndroidManifest.xml --rename-manifest-package com.local.shotai.glass.trial --java "$dir/gen" -A assets -o "$dir/app.apk" "$dir/res.zip"
$files=(Get-ChildItem src,"$dir/gen" -Recurse -Filter *.java).FullName
& "$bin/javac.exe" -encoding UTF-8 --release 8 -classpath $jar -d "$dir/classes" $files
& "$bin/jar.exe" cf "$dir/code.jar" -C "$dir/classes" .
& "$bin/java.exe" -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $jar --output "$dir/dex" "$dir/code.jar"
python -c "import sys,zipfile; a=zipfile.ZipFile(sys.argv[1]); z=zipfile.ZipFile(sys.argv[3],'w'); [z.writestr(i.filename,a.read(i),compress_type=i.compress_type) for i in a.infolist()];z.write(sys.argv[2],'classes.dex');z.close()" "$dir/app.apk" "$dir/dex/classes.dex" "$dir/packed.apk"
& "$bt/zipalign.exe" -f -p 4 "$dir/packed.apk" "$dir/aligned.apk"
if (!(Test-Path trial.keystore)) {
 & "$bin/keytool.exe" -genkeypair -keystore trial.keystore -alias trial -storepass android -keypass android -dname CN=LocalTrial -keyalg RSA -validity 3650
}
$out='build/Glass-4.3-trial.apk'
& "$bin/java.exe" -jar "$bt/lib/apksigner.jar" sign --ks trial.keystore --ks-pass pass:android --out $out "$dir/aligned.apk"
& "$bin/java.exe" -jar "$bt/lib/apksigner.jar" verify $out
