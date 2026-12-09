# 手工打包 APK（不需要 Gradle）
# 前置：JDK 17+，Android SDK 含 platforms;android-35 与 build-tools（自动选用最新版本）
param(
    [string]$SdkRoot = "C:\Android\Sdk",
    [string]$OutDir = "D:\ai_temp_files\iunx-build",
    [string]$Keystore = "D:\ai_temp_files\android-build\app\debug.keystore",
    [string]$VersionName = "1.12",
    [int]$VersionCode = 13
)

$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent $PSScriptRoot
$android = Join-Path $repo "android"
$apk = Join-Path $repo "docs\Iunx.apk"
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

$bt = Get-ChildItem (Join-Path $SdkRoot "build-tools") -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName "aapt2.exe") } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $bt) { throw "缺少 Android SDK build-tools: $SdkRoot" }
$bt = $bt.FullName
$jar = Join-Path $SdkRoot "platforms\android-35\android.jar"
if (-not (Test-Path $jar)) { throw "缺少 SDK 组件: $jar" }

$env:JAVA_HOME = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { (Get-Command java).Source | Split-Path -Parent | Split-Path -Parent }
$env:Path = "$env:JAVA_HOME\bin;" + $env:Path

if (-not (Test-Path $Keystore)) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Keystore) | Out-Null
    & keytool -genkeypair -keystore $Keystore -storepass android -keypass android `
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=Android Debug,O=Android,C=US"
    if ($LASTEXITCODE -ne 0) { throw "生成签名密钥失败" }
}

Push-Location $android
try {
    Write-Host "==> aapt2 compile"
    & "$bt\aapt2.exe" compile --dir res -o "$OutDir\compiled.zip"
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

    Write-Host "==> aapt2 link"
    # --java 生成 R.java 供代码引用图标等资源；其中是常量，javac 会内联，所以 R.class 不进 dex
    $genDir = "$OutDir\gen"
    if (Test-Path $genDir) { Remove-Item -LiteralPath $genDir -Recurse -Force }
    & "$bt\aapt2.exe" link -o "$OutDir\base.apk" -I $jar --manifest AndroidManifest.xml `
        -R "$OutDir\compiled.zip" --auto-add-overlay --min-sdk-version 26 --target-sdk-version 35 `
        --version-code $VersionCode --version-name $VersionName --java $genDir
    if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

    Write-Host "==> javac"
    $classesDir = "$OutDir\classes"
    if (Test-Path $classesDir) { Remove-Item -LiteralPath $classesDir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $classesDir | Out-Null
    $sources = @(Get-ChildItem "src\com\iunx\mobile\*.java" | ForEach-Object { $_.FullName }) + "$genDir\com\iunx\mobile\R.java"
    & javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath $jar -d $classesDir $sources
    if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

    Write-Host "==> d8"
    $dexDir = "$OutDir\dex"
    if (Test-Path $dexDir) { Remove-Item -LiteralPath $dexDir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
    $classes = Get-ChildItem "$classesDir\com\iunx\mobile\*.class" | Where-Object { $_.Name -notlike "R.*" } | ForEach-Object { $_.FullName }
    & "$bt\d8.bat" --lib $jar --min-api 26 --output $dexDir $classes
    if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

    Write-Host "==> 打包 dex"
    Copy-Item "$OutDir\base.apk" "$OutDir\work.apk" -Force
    & jar uf "$OutDir\work.apk" -C $dexDir classes.dex | Out-Null

    Write-Host "==> zipalign"
    & "$bt\zipalign.exe" -f -p 4 "$OutDir\work.apk" "$OutDir\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

    Write-Host "==> 签名"
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $apk) | Out-Null
    & "$bt\apksigner.bat" sign --ks $Keystore --ks-pass pass:android --key-pass pass:android --out $apk "$OutDir\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "apksigner 失败" }

    Write-Host ""
    Write-Host "完成: $apk"
} finally {
    Pop-Location
}
