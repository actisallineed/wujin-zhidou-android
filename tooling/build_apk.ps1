param(
    [string]$DshApkPath = 'D:/Tools/WujinBuild/source/dsh-go-v2.3.3-arm64.apk',
    [string]$GameRepository = (Join-Path $env:USERPROFILE 'WorkBuddy/2026-12-05-20-24-05/AI做局-交付包-G-20261205-01/08-代码包'),
    [string]$OutputApk = '',
    [string]$AndroidVersionName = '1.0.0-rc2',
    [int]$AndroidVersionCode = 101
)

$ErrorActionPreference = 'Stop'
$Project = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$Python = (Join-Path $env:USERPROFILE '.cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe')
$Node = (Join-Path $env:USERPROFILE '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe')
$Npm = 'D:/HBuilderX.5.07.2026041006/HBuilderX/plugins/npm/node_modules/npm/bin/npm-cli.js'
$Jdk = 'D:/HBuilderX.5.07.2026041006/HBuilderX/plugins/amazon-corretto/bin'
$env:JAVA_HOME = Split-Path $Jdk -Parent
$env:Path = "$Jdk;$env:Path"
$AndroidTools = 'D:/Tools/WujinBuild/android-15'
$AndroidJar = 'D:/Tools/WujinBuild/android-35/android.jar'
$XzJar = 'D:/Tools/WujinBuild/xz-1.10.jar'
$ZxingJar = 'D:/Tools/WujinBuild/zxing.jar'
$RuntimeLibRoot = Join-Path $Project 'build/runtime-lib'
$RuntimeLibs = Join-Path $RuntimeLibRoot 'lib/arm64-v8a'
$AssetRoot = Join-Path $Project 'android-app/src/main/assets'
$build = Join-Path $Project 'build/android'

foreach ($path in @($DshApkPath, $GameRepository, $Python, $Node, $Npm, $Jdk, $AndroidTools, $AndroidJar, $XzJar, $ZxingJar)) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Required build input missing: $path" }
}

$commit = (& git -C $GameRepository rev-parse --short=7 HEAD).Trim()
if ($LASTEXITCODE -ne 0 -or $commit -ne '2abc3b4') {
    throw "Expected the reviewed game snapshot 2abc3b4, found $commit. Review and update the Android build id before using another commit."
}
$gameVersion = (& git -C $GameRepository show 'HEAD:package.json' | ConvertFrom-Json).version
$installer = Get-Content (Join-Path $Project 'android-app/src/main/java/io/github/wujinzhidou/GameInstaller.java') -Raw -Encoding UTF8
if (-not $installer.Contains("v$gameVersion-$commit")) { throw 'Android game asset version does not match the exported commit.' }

Write-Host "Exporting committed game source $commit (local uncommitted game changes are excluded)."
git -C $GameRepository status --short
$snapshot = Join-Path $Project "build/game-source-$commit-$(Get-Date -Format 'yyyyMMdd-HHmmss')"
New-Item -ItemType Directory -Path $snapshot | Out-Null
$archive = Join-Path $Project 'build/game-source.tar'
& git -C $GameRepository archive --format=tar --output=$archive HEAD package.json package-lock.json server.js qr.js src public data/scenarios test
if ($LASTEXITCODE -ne 0) { throw 'Could not export the committed game source.' }
tar.exe -xf $archive -C $snapshot
if ($LASTEXITCODE -ne 0) { throw 'Could not unpack the committed game source.' }
foreach ($file in @('VERSION', 'VERSION.md', 'CHANGELOG.md')) {
    $body = & git -C $GameRepository show "HEAD:$file"
    if ($LASTEXITCODE -ne 0) { throw "Committed game metadata is missing: $file" }
    [IO.File]::WriteAllText((Join-Path $snapshot $file), (($body -join "`n") + "`n"), [Text.UTF8Encoding]::new($false))
}

Write-Host 'Installing production game dependencies from the local npm cache.'
$env:npm_config_offline = 'true'
Push-Location $snapshot
try {
    & $Node $Npm ci --omit=dev --no-audit --no-fund --offline
    if ($LASTEXITCODE -ne 0) { throw 'npm ci --offline failed for the clean game snapshot.' }

    Write-Host 'Running all committed game tests.'
    & $Node --test --test-reporter=dot
    if ($LASTEXITCODE -ne 0) { throw 'The committed game test suite failed.' }
} finally {
    Pop-Location
}

Write-Host 'Preparing the game files for the APK.'
& $Python (Join-Path $Project 'tooling/package_game_assets.py') $snapshot $AssetRoot
if ($LASTEXITCODE -ne 0) { throw 'Could not stage game assets.' }

Write-Host 'Testing scenario migration from the last phone-tested APK.'
$scenarioTests = Join-Path $build 'scenario-tests'
New-Item -ItemType Directory -Force $scenarioTests | Out-Null
$scenarioInstaller = Join-Path $Project 'android-app/src/main/java/io/github/wujinzhidou/ScenarioBundleInstaller.java'
$scenarioTest = Join-Path $Project 'android-app/src/test/java/io/github/wujinzhidou/ScenarioBundleInstallerTest.java'
$previousCandidate = Join-Path $Project 'dist/WujinZhidou-v1.0.0-rc1-arm64.apk'
if (-not (Test-Path -LiteralPath $previousCandidate)) { throw "Missing phone-tested upgrade fixture: $previousCandidate" }
& (Join-Path $Jdk 'javac.exe') -encoding UTF-8 -source 8 -target 8 -d $scenarioTests $scenarioInstaller $scenarioTest
if ($LASTEXITCODE -ne 0) { throw 'Scenario migration test compilation failed.' }
& (Join-Path $Jdk 'java.exe') -cp $scenarioTests 'io.github.wujinzhidou.ScenarioBundleInstallerTest' $previousCandidate (Join-Path $AssetRoot 'game/data/scenarios')
if ($LASTEXITCODE -ne 0) { throw 'Scenario migration regression tests failed.' }

Write-Host 'Starting the staged game server and checking HTTP, room, QR and WebSocket paths.'
& $Node (Join-Path $Project 'tooling/smoke_server.mjs')
if ($LASTEXITCODE -ne 0) { throw 'The packaged game smoke test failed.' }

Write-Host 'Validating and slimming the DSH-Go release runtime.'
& $Python (Join-Path $Project 'tooling/slim_runtime.py') $DshApkPath (Join-Path $AssetRoot 'runtime/wujin-rootfs-arm64.tar.xz')
if ($LASTEXITCODE -ne 0) { throw 'Runtime extraction or checksum validation failed.' }
& $Python (Join-Path $Project 'tooling/extract_runtime_libs.py') $DshApkPath $RuntimeLibs
if ($LASTEXITCODE -ne 0) { throw 'Native PRoot extraction or checksum validation failed.' }

$classes = Join-Path $build 'classes'
$dex = Join-Path $build 'dex'
New-Item -ItemType Directory -Force $classes, $dex, (Join-Path $build 'generated') | Out-Null

Write-Host 'Compiling the Android app against Android SDK 35.'
$sources = Get-ChildItem (Join-Path $Project 'android-app/src/main/java') -Filter '*.java' -Recurse | ForEach-Object FullName
if (-not $sources) { throw 'No Android Java source files were found.' }
$classpath = "$AndroidJar;$XzJar;$ZxingJar"
& (Join-Path $Jdk 'javac.exe') -encoding UTF-8 -source 8 -target 8 -classpath $classpath -d $classes $sources
if ($LASTEXITCODE -ne 0) { throw 'javac failed.' }

$dexJar = Join-Path $build 'classes.jar'
if (Test-Path -LiteralPath $dexJar) { [IO.File]::Delete($dexJar) }
& (Join-Path $Jdk 'jar.exe') cf $dexJar -C $classes .
if ($LASTEXITCODE -ne 0) { throw 'Could not create the compiled app jar.' }

& (Join-Path $AndroidTools 'd8.bat') --min-api 26 --lib $AndroidJar --output $dex $dexJar $XzJar $ZxingJar
if ($LASTEXITCODE -ne 0) { throw 'D8 dex compilation failed.' }

$unsigned = Join-Path $build 'unsigned.apk'
$aaptLog = Join-Path $build 'aapt-package.log'
& (Join-Path $AndroidTools 'aapt.exe') package -f -M (Join-Path $Project 'android-app/src/main/AndroidManifest.xml') -S (Join-Path $Project 'res') -A $AssetRoot -I $AndroidJar -F $unsigned --min-sdk-version 26 --target-sdk-version 28 --version-code $AndroidVersionCode --version-name $AndroidVersionName -0 xz *> $aaptLog
if ($LASTEXITCODE -ne 0) { throw 'aapt could not build the Android resource package.' }

& (Join-Path $Jdk 'jar.exe') uf $unsigned -C $dex 'classes.dex'
if ($LASTEXITCODE -ne 0) { throw 'Could not insert classes.dex into the APK.' }
foreach ($name in @('libproot.so', 'libproot-loader.so', 'libtalloc.so', 'libandroid-shmem.so')) {
    & (Join-Path $Jdk 'jar.exe') uf $unsigned -C $RuntimeLibRoot "lib/arm64-v8a/$name"
    if ($LASTEXITCODE -ne 0) { throw "Could not insert $name into the APK." }
}
& $Python (Join-Path $Project 'tooling/store_apk_payloads.py') $unsigned
if ($LASTEXITCODE -ne 0) { throw 'Could not store compressed runtime/native APK payloads.' }

$keys = 'D:/Tools/WujinBuild/keys'
New-Item -ItemType Directory -Force $keys | Out-Null
$key = Join-Path $keys 'wujin-debug.keystore'
if (-not (Test-Path -LiteralPath $key)) {
    & (Join-Path $Jdk 'keytool.exe') -genkeypair -keystore $key -storepass android -keypass android -alias androiddebugkey -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000 -noprompt
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the local test signing key.' }
}

if (-not $OutputApk) { $OutputApk = Join-Path $Project "dist/WujinZhidou-v$AndroidVersionName-arm64.apk" }
$OutputApk = [IO.Path]::GetFullPath($OutputApk)
if (Test-Path -LiteralPath $OutputApk) {
    throw "Refusing to overwrite an existing APK. Increment AndroidVersionName and AndroidVersionCode, or choose a new OutputApk path: $OutputApk"
}
$outDir = Split-Path $OutputApk -Parent
New-Item -ItemType Directory -Force $outDir | Out-Null
$aligned = Join-Path $build 'aligned.apk'
& (Join-Path $AndroidTools 'zipalign.exe') -f -P 16 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed.' }
& (Join-Path $AndroidTools 'apksigner.bat') sign --ks $key --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out $OutputApk $aligned
if ($LASTEXITCODE -ne 0) { throw 'APK signing failed.' }
& (Join-Path $AndroidTools 'apksigner.bat') verify --verbose --print-certs $OutputApk
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
& (Join-Path $AndroidTools 'zipalign.exe') -c -P 16 4 $OutputApk
if ($LASTEXITCODE -ne 0) { throw 'APK alignment verification failed.' }
& $Python (Join-Path $Project 'tooling/verify_apk.py') $OutputApk
if ($LASTEXITCODE -ne 0) { throw 'APK content and embedded asset verification failed.' }
& (Join-Path $AndroidTools 'aapt.exe') dump badging $OutputApk
if ($LASTEXITCODE -ne 0) { throw 'APK manifest inspection failed.' }

$file = Get-Item -LiteralPath $OutputApk
Write-Host "Built APK $($file.FullName) ($([math]::Round($file.Length / 1MB, 1)) MiB), version $AndroidVersionName (code $AndroidVersionCode)"
Write-Host 'This build uses the local debug signing key and is for sideload testing or candidate review, not public distribution.'
