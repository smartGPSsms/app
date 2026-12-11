$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$version = '8.11.1'
if (-not (Get-Command java -ErrorAction SilentlyContinue) -and -not $env:JAVA_HOME) { throw 'Zainstaluj JDK 17 lub 21, lub ustaw JAVA_HOME na JBR z Android Studio.' }
if (-not $env:ANDROID_HOME -and -not (Test-Path 'local.properties')) {
    $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    if (Test-Path $sdk) { $env:ANDROID_HOME = $sdk } else { throw 'Zainstaluj Android SDK 35 lub ustaw ANDROID_HOME.' }
}
$cache = Join-Path $PSScriptRoot '.gradle-bootstrap'
$gradle = Join-Path $cache "gradle-$version\bin\gradle.bat"
if (-not (Test-Path $gradle)) {
    New-Item -ItemType Directory -Force $cache | Out-Null
    $url = "https://services.gradle.org/distributions/gradle-$version-bin.zip"
    $archive = Join-Path $cache "gradle-$version-bin.zip"
    Invoke-WebRequest $url -OutFile $archive
    $expected = ((Invoke-RestMethod "$url.sha256").ToString().Trim()).ToUpperInvariant()
    if ((Get-FileHash $archive -Algorithm SHA256).Hash -ne $expected) { throw 'Niepoprawna suma kontrolna Gradle.' }
    Expand-Archive $archive -DestinationPath $cache -Force
}
& $gradle --no-daemon :app:assembleDebug
if ($LASTEXITCODE -ne 0) { throw 'Build Android zakończony błędem.' }
Write-Host 'APK: app\build\outputs\apk\debug\app-debug.apk'
