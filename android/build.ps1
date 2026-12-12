$ErrorActionPreference = "Stop"
$SDK = "C:\Users\zrd\AppData\Local\Android\Sdk"
$BT = "$SDK\build-tools\36.1.0"
$ANDROID_JAR = "$SDK\platforms\android-36.1\android.jar"
$JDK = "C:\Users\zrd\.jdks\jbr-17.0.14"
$ROOT = "Z:\共享\Rokid眼镜\近场对讲\v2.0\android"
$env:JAVA_HOME = $JDK
$env:PATH = "$JDK\bin;$env:PATH"
$BUILD = "$ROOT\build"

if (Test-Path $BUILD) { Remove-Item $BUILD -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$BUILD\classes", "$BUILD\gen", "$BUILD\dex" | Out-Null

Write-Host "== 1. aapt2 compile =="
& "$BT\aapt2.exe" compile --dir "$ROOT\res" -o "$BUILD\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "== 2. aapt2 link =="
& "$BT\aapt2.exe" link -o "$BUILD\app-unsigned.apk" -I "$ANDROID_JAR" `
    --manifest "$ROOT\AndroidManifest.xml" `
    -R "$BUILD\res.zip" `
    --java "$BUILD\gen" `
    --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "== 3. javac =="
$sources = @()
$sources += Get-ChildItem "$ROOT\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$sources += Get-ChildItem "$BUILD\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac --release 8 -encoding UTF-8 -cp "$ANDROID_JAR" -d "$BUILD\classes" @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "== 4. d8 =="
& "$BT\d8.bat" --lib "$ANDROID_JAR" --min-api 23 --output "$BUILD\dex" (Get-ChildItem "$BUILD\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "== 5. package =="
Copy-Item "$BUILD\app-unsigned.apk" "$BUILD\app-dex.apk" -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($BUILD + "\app-dex.apk", "Update")
$dex = "$BUILD\dex\classes.dex"
if (Test-Path $dex) {
    $entry = $zip.CreateEntry("classes.dex")
    $s = $entry.Open()
    $bytes = [System.IO.File]::ReadAllBytes($dex)
    $s.Write($bytes, 0, $bytes.Length)
    $s.Close()
}
$zip.Dispose()

Write-Host "== 6. zipalign + sign =="
& "$BT\zipalign.exe" -f 4 "$BUILD\app-dex.apk" "$BUILD\app-aligned.apk"
& "$BT\apksigner.bat" sign --ks "$ROOT\debug.keystore" --ks-pass pass:android --key-pass pass:android `
    --out "$ROOT\NearVoice.apk" "$BUILD\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "sign failed" }

Write-Host "== BUILD OK: $ROOT\NearVoice.apk =="
