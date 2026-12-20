param(
    [switch]$Clean
)

$ErrorActionPreference = "Stop"

$Root = $PSScriptRoot
$AppDir = Join-Path $Root "app"
$BuildDir = Join-Path $Root "build"

# Resolve SDK / JDK (fallback to sibling dragonspeedXL\tools)
$DefaultTools = Join-Path (Split-Path $Root -Parent) "dragonspeedXL\tools"
$JdkHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $DefaultTools "jdk-17.0.20.1+1" }
$SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $DefaultTools "sdk" }

$BuildTools = Join-Path $SdkRoot "build-tools\34.0.0"
$AndroidJar = Join-Path $SdkRoot "platforms\android-34\android.jar"

$Javac = Join-Path $JdkHome "bin\javac.exe"
$Java = Join-Path $JdkHome "bin\java.exe"
$Keytool = Join-Path $JdkHome "bin\keytool.exe"
$Aapt2 = Join-Path $BuildTools "aapt2.exe"
$D8 = Join-Path $BuildTools "d8.bat"
$Zipalign = Join-Path $BuildTools "zipalign.exe"
$Apksigner = Join-Path $BuildTools "apksigner.bat"

foreach ($tool in @($Javac, $Java, $Keytool, $Aapt2, $D8, $Zipalign, $Apksigner, $AndroidJar)) {
    if (-not (Test-Path $tool)) {
        throw "Required tool not found: $tool"
    }
}

$env:JAVA_HOME = $JdkHome
$env:PATH = "$(Join-Path $JdkHome 'bin');$env:PATH"

if ($Clean -and (Test-Path $BuildDir)) {
    Remove-Item -Recurse -Force $BuildDir
}

$GenDir = Join-Path $BuildDir "gen"
$ClassesDir = Join-Path $BuildDir "classes"
$DexDir = Join-Path $BuildDir "dex"
$ResZip = Join-Path $BuildDir "res.zip"
$BaseApk = Join-Path $BuildDir "base.apk"
$AlignedApk = Join-Path $BuildDir "aligned.apk"
$OutApk = Join-Path $BuildDir "FrameHUD.apk"
$Keystore = Join-Path $BuildDir "debug.keystore"
$TmpDir = Join-Path $BuildDir "tmp"

foreach ($d in @($BuildDir, $GenDir, $ClassesDir, $DexDir, $TmpDir)) {
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}
$env:TEMP = $TmpDir
$env:TMP = $TmpDir

Write-Host "[1/6] aapt2 compile"
if (Test-Path $ResZip) { Remove-Item -Force $ResZip }
& $Aapt2 compile --dir (Join-Path $AppDir "res") -o $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/6] aapt2 link"
if (Test-Path $BaseApk) { Remove-Item -Force $BaseApk }
& $Aapt2 link -I $AndroidJar `
    --manifest (Join-Path $AppDir "AndroidManifest.xml") `
    --java $GenDir `
    -o $BaseApk `
    $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] javac"
$LibJars = @(Get-ChildItem -Path (Join-Path $AppDir "libs") -Filter "*.jar" -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
$JavaFiles = @(Get-ChildItem -Path (Join-Path $AppDir "src"), $GenDir -Filter "*.java" -Recurse | ForEach-Object { $_.FullName })
$LambdaStubs = Join-Path $BuildTools "core-lambda-stubs.jar"
$BootCp = "$AndroidJar;$LambdaStubs"
$CompileCp = (@($AndroidJar) + $LibJars) -join ";"
& $Javac -encoding UTF-8 -source 8 -target 8 -bootclasspath $BootCp -classpath $CompileCp -d $ClassesDir @JavaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[4/6] d8"
$ClassFiles = @(Get-ChildItem -Path $ClassesDir -Filter "*.class" -Recurse | ForEach-Object { $_.FullName })
$D8Inputs = @($ClassFiles) + $LibJars
& $D8 --lib $AndroidJar --min-api 26 --output $DexDir @D8Inputs
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] package + zipalign"
$UnsignedApk = Join-Path $BuildDir "unsigned.apk"
Copy-Item -Force $BaseApk $UnsignedApk
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($UnsignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    $dexPath = Join-Path $DexDir "classes.dex"
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dexPath, "classes.dex") | Out-Null
} finally {
    $zip.Dispose()
}

if (Test-Path $AlignedApk) { Remove-Item -Force $AlignedApk }
& $Zipalign -f -p 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] apksigner"
if (-not (Test-Path $Keystore)) {
    & $Keytool -genkeypair -v -keystore $Keystore -storepass android -alias androiddebugkey -keypass android `
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=FrameHUD Debug,O=Local,C=JP" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

if (Test-Path $OutApk) { Remove-Item -Force $OutApk }
& $Apksigner sign --ks $Keystore --ks-pass pass:android --key-pass pass:android --out $OutApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& $Apksigner verify --verbose $OutApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

$sizeKb = [Math]::Round((Get-Item $OutApk).Length / 1KB, 1)
Write-Host ""
Write-Host "BUILD SUCCESS: $OutApk ($sizeKb KB)"
