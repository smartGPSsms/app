#requires -Version 7.0
[CmdletBinding()]
param(
    [switch]$ConfigureSigning,
    [string]$KeystorePath,
    [switch]$DryRun,
    [Alias('v')]
    [ValidatePattern('^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$')]
    [string]$VersionIncrement = '0.0.1'
)
$ErrorActionPreference = 'Stop'
# Native commands are checked explicitly, including on PowerShell 7.3+.
$PSNativeCommandUseErrorActionPreference = $false
$Repo = 'smartGPSsms/app'
$Root = $PSScriptRoot
$Workflow = '.github/workflows/release-apk.yml'
$SecretNames = @('APK_KEYSTORE_BASE64','APK_KEYSTORE_PASSWORD','APK_KEY_ALIAS','APK_KEY_PASSWORD')
function Invoke-Checked([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed (exit $LASTEXITCODE)." }
}
function Get-Checked([string]$Exe, [string[]]$Arguments) {
    $result = & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed (exit $LASTEXITCODE)." }
    return $result
}
foreach ($cmd in @('git','gh')) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) { throw "Brak $cmd. Zainstaluj Git i GitHub CLI." }
}
$Gradle = Join-Path $Root 'app/build.gradle.kts'
if (-not (Test-Path -LiteralPath $Gradle -PathType Leaf)) { throw 'Umiesc deploy.ps1 w katalogu glownym projektu Android.' }
$VersionPattern = 'versionName\s*=\s*"(\d+\.\d+\.\d+)"'
$CodePattern = 'versionCode\s*=\s*(\d+)\b'
function Read-AppVersion([string]$Content) {
    $names = [regex]::Matches($Content, $VersionPattern)
    $codes = [regex]::Matches($Content, $CodePattern)
    if ($names.Count -ne 1 -or $codes.Count -ne 1) {
        throw 'Oczekiwano dokladnie jednego versionName X.Y.Z i jednego liczbowego versionCode w app/build.gradle.kts.'
    }
    [pscustomobject]@{
        Name = [version]$names[0].Groups[1].Value
        Code = [long]$codes[0].Groups[1].Value
    }
}
$OriginalGradle = [IO.File]::ReadAllText($Gradle)
$Current = Read-AppVersion $OriginalGradle
$Increment = [version]$VersionIncrement
if ($VersionIncrement -eq '0.0.0') { throw 'Przyrost wersji musi byc wiekszy od zera.' }
# Przyrost skladowych (bez zerowania nizszych czesci wersji).
$Version = '{0}.{1}.{2}' -f (([long]$Current.Name.Major) + $Increment.Major), (([long]$Current.Name.Minor) + $Increment.Minor), (([long]$Current.Name.Build) + $Increment.Build)
$NextVersion = [version]$Version
$NextCode = $Current.Code + 1
if ($Current.Code -lt 1 -or $NextCode -gt 2100000000) { throw 'Nieprawidlowy versionCode lub przekroczony limit Androida.' }
$NewGradle = [regex]::Replace($OriginalGradle, $VersionPattern, ('versionName = "{0}"' -f $Version))
$NewGradle = [regex]::Replace($NewGradle, $CodePattern, ('versionCode = {0}' -f $NextCode))
$Tag = "v$Version"
Write-Host "Wersja: $($Current.Name) -> $Version (przyrost $VersionIncrement); versionCode: $($Current.Code) -> $NextCode"
$Files = @('.gitignore','README.md','build.gradle.kts','settings.gradle.kts','gradle.properties','build.ps1','deploy.ps1','app/build.gradle.kts',$Workflow)
$Dirs = @('app/src','tests')
foreach ($f in $Files) {
    if (-not (Test-Path -LiteralPath (Join-Path $Root $f) -PathType Leaf)) { throw "Brak pliku: $f" }
}
foreach ($d in $Dirs) {
    if (-not (Test-Path -LiteralPath (Join-Path $Root $d) -PathType Container)) { throw "Brak katalogu: $d" }
    $suspect = Get-ChildItem -LiteralPath (Join-Path $Root $d) -Recurse -Force -File | Where-Object {
        $_.Name -match '(?i)(\.jks$|\.keystore$|\.p12$|\.pfx$|\.pem$|\.key$|^\.env($|\.)|^local\.properties$|^google-services\.json$)'
    }
    if ($suspect) { throw "Znaleziono potencjalny sekret w $d. Usun go z katalogu publikowanego." }
}
# Validate signing arguments before any remote mutation.
if ($ConfigureSigning -and (-not $KeystorePath -or -not (Test-Path -LiteralPath $KeystorePath -PathType Leaf))) {
    throw 'Podaj -KeystorePath z istniejacym magazynem kluczy.'
}
Invoke-Checked gh @('auth','status','--hostname','github.com')
# A missing or inaccessible repository can both return HTTP 404. Do not
# treat authentication, network or server errors as a missing repository.
$Probe = & gh api "repos/$Repo" --jq '.full_name' 2>&1
$ProbeExit = $LASTEXITCODE
$ProbeText = ($Probe | Out-String).Trim()
if ($ProbeExit -ne 0) {
    if ($ProbeText -notmatch '(?i)HTTP\s+404\b') {
        throw "Nie mozna sprawdzic repozytorium $Repo. GitHub: $ProbeText"
    }
    if ($DryRun) {
        Write-Host "DRY RUN: repo $Repo nie istnieje lub jest niedostepne. Skrypt sprobuje utworzyc publiczne repo z README."
        $Files + $Dirs | ForEach-Object { Write-Host "  $_" }
        return
    }
    Write-Host "Tworzenie PUBLICZNEGO repozytorium $Repo z README..."
    & gh repo create $Repo --public --add-readme
    if ($LASTEXITCODE -ne 0) {
        throw "Nie utworzono $Repo. Sprawdz uprawnienia konta do tworzenia repozytoriow publicznych w organizacji oraz ewentualne SSO. Jesli repo juz istnieje, przyznaj dostep."
    }
}
$Info = (Get-Checked gh @('repo','view',$Repo,'--json','nameWithOwner,defaultBranchRef,visibility')) | ConvertFrom-Json
$Branch = $Info.defaultBranchRef.name
if (-not $Branch) { throw 'Repozytorium musi miec pierwszy commit (np. README).' }
Write-Host "Repo: $($Info.nameWithOwner) ($($Info.visibility)); branch: $Branch; tag: $Tag"
if ($Info.visibility -ne 'PUBLIC') { throw 'Repo nie jest publiczne. Nie zmieniam jego widocznosci automatycznie. Publiczne pobieranie APK wymaga publicznego repo.' }
if ($DryRun) {
    Write-Host 'DRY RUN: bez zmian na GitHub. Pliki do synchronizacji:'
    $Files + $Dirs | ForEach-Object { Write-Host "  $_" }
    return
}
# Check the tag before changing signing secrets or uploading code.
$Remote = "https://github.com/$Repo.git"
Invoke-Checked gh @('auth','setup-git','--hostname','github.com')
$RemoteTags = @(Get-Checked git @('ls-remote','--tags',$Remote,"refs/tags/$Tag"))
if ($RemoteTags.Count -and ($RemoteTags -join '').Trim()) { throw "Tag $Tag juz istnieje. Sprawdz lokalna wersje lub ponow nieudany workflow w GitHub Actions." }
if ($ConfigureSigning) {
    if (-not $KeystorePath -or -not (Test-Path -LiteralPath $KeystorePath -PathType Leaf)) { throw 'Podaj -KeystorePath z istniejacym magazynem kluczy.' }
    $ResolvedKey = (Resolve-Path -LiteralPath $KeystorePath).Path
    $Base64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($ResolvedKey))
    try {
        $Base64 | & gh secret set APK_KEYSTORE_BASE64 --repo $Repo
        if ($LASTEXITCODE -ne 0) { throw 'Nie zapisano magazynu kluczy w GitHub Secrets.' }
    } finally { Remove-Variable Base64 -ErrorAction SilentlyContinue }
    foreach ($name in $SecretNames | Where-Object { $_ -ne 'APK_KEYSTORE_BASE64' }) {
        Write-Host "Podaj wartosc $name (bez zapisu do plikow projektu)."
        Invoke-Checked gh @('secret','set',$name,'--repo',$Repo)
    }
}
$ExistingSecrets = @(Get-Checked gh @('secret','list','--repo',$Repo,'--json','name','--jq','.[].name'))
$Missing = @($SecretNames | Where-Object { $_ -notin $ExistingSecrets })
if ($Missing.Count) { throw "Brak GitHub Secrets: $($Missing -join ', '). Uzyj -ConfigureSigning -KeystorePath <plik>." }
$Work = Join-Path ([IO.Path]::GetTempPath()) ('smartGPSsms-deploy-' + [guid]::NewGuid().ToString('N'))
try {
    Invoke-Checked git @('clone','--branch',$Branch,'--single-branch',$Remote,$Work)
    $RemoteGradle = Join-Path $Work 'app/build.gradle.kts'
    if (Test-Path -LiteralPath $RemoteGradle -PathType Leaf) {
        $RemoteVersion = Read-AppVersion ([IO.File]::ReadAllText($RemoteGradle))
        if ($NextVersion -le $RemoteVersion.Name -or $NextCode -le $RemoteVersion.Code) {
            throw "Lokalna wersja jest nieaktualna. GitHub: $($RemoteVersion.Name), versionCode $($RemoteVersion.Code). Zsynchronizuj app/build.gradle.kts przed deploy."
        }
    }
    foreach ($f in $Files) {
        $Dest = Join-Path $Work $f
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Dest) | Out-Null
        Copy-Item -LiteralPath (Join-Path $Root $f) -Destination $Dest -Force
    }
    foreach ($d in $Dirs) {
        $Dest = Join-Path $Work $d
        if (Test-Path -LiteralPath $Dest) { Remove-Item -LiteralPath $Dest -Recurse -Force }
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Dest) | Out-Null
        Copy-Item -LiteralPath (Join-Path $Root $d) -Destination $Dest -Recurse -Force
    }
    # Zmien wersje w kopii roboczej. Lokalny plik pozostaje nietkniety do push.
    [IO.File]::WriteAllText((Join-Path $Work 'app/build.gradle.kts'), $NewGradle, [Text.UTF8Encoding]::new($false))
    if ([IO.File]::ReadAllText($Gradle) -cne $OriginalGradle) { throw 'Lokalny Gradle zmienil sie podczas deploy. Uruchom ponownie.' }
    # Staging tylko okreslonych plikow; bez APK, lokalnych konfiguracji i kluczy.
    Invoke-Checked git (@('-C',$Work,'add','--') + $Files + $Dirs)
    Invoke-Checked git @('-C',$Work,'diff','--cached','--stat')
    & git -C $Work diff --cached --quiet
    if ($LASTEXITCODE -eq 1) {
        Invoke-Checked git @('-C',$Work,'commit','-m',"Deploy $Tag")
    } elseif ($LASTEXITCODE -ne 0) { throw 'Nie udalo sie sprawdzic staged diff.' }
    Invoke-Checked git @('-C',$Work,'tag',$Tag)
    # Atomic push: branch i tag razem, bez --force.
    Invoke-Checked git @('-C',$Work,'push','--atomic','origin',"HEAD:refs/heads/$Branch","refs/tags/$Tag")
    if ([IO.File]::ReadAllText($Gradle) -ceq $OriginalGradle) {
        [IO.File]::WriteAllText($Gradle, $NewGradle, [Text.UTF8Encoding]::new($false))
    } else {
        Write-Warning "Tag $Tag wyslano, ale lokalny Gradle zmienil sie podczas push. Ustaw recznie versionName=$Version i versionCode=$NextCode."
    }
    Write-Host "Wyslano $Tag. Kompilacja zostanie wykonana przez GitHub Actions."
    Write-Host "Status: https://github.com/$Repo/actions"
    Write-Host "Release po udanym buildzie: https://github.com/$Repo/releases/tag/$Tag"
    Write-Host "Staly URL po pierwszej udanej publikacji: https://github.com/$Repo/releases/latest/download/smartGPSsms.apk"
} finally {
    if (Test-Path -LiteralPath $Work) { Remove-Item -LiteralPath $Work -Recurse -Force }
}
