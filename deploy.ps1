#requires -Version 7.0
[CmdletBinding()]
param(
    [switch]$ConfigureSigning,
    [string]$KeystorePath,
    [switch]$DryRun
)
$ErrorActionPreference = 'Stop'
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
$Match = [regex]::Match((Get-Content -LiteralPath $Gradle -Raw), 'versionName\s*=\s*"(\d+\.\d+\.\d+)"')
if (-not $Match.Success) { throw 'Brak versionName w formacie X.Y.Z w app/build.gradle.kts.' }
$Version = $Match.Groups[1].Value
$Tag = "v$Version"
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
Invoke-Checked gh @('auth','status','--hostname','github.com')
$Info = (Get-Checked gh @('repo','view',$Repo,'--json','nameWithOwner,defaultBranchRef,visibility')) | ConvertFrom-Json
$Branch = $Info.defaultBranchRef.name
if (-not $Branch) { throw 'Repozytorium musi miec pierwszy commit (np. README).' }
Write-Host "Repo: $($Info.nameWithOwner) ($($Info.visibility)); branch: $Branch; tag: $Tag"
if ($DryRun) {
    Write-Host 'DRY RUN: bez zmian na GitHub. Pliki do synchronizacji:'
    $Files + $Dirs | ForEach-Object { Write-Host "  $_" }
    return
}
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
$Remote = "https://github.com/$Repo.git"
# Wymaga jednorazowego gh auth setup-git lub innego poprawnego uwierzytelnienia Git.
$RemoteTags = @(Get-Checked git @('ls-remote','--tags',$Remote,"refs/tags/$Tag"))
if ($RemoteTags.Count -and ($RemoteTags -join '').Trim()) { throw "Tag $Tag juz istnieje. Zwieksz versionName i versionCode lub ponow nieudany workflow w GitHub Actions." }
$Work = Join-Path ([IO.Path]::GetTempPath()) ('smartGPSsms-deploy-' + [guid]::NewGuid().ToString('N'))
try {
    Invoke-Checked git @('clone','--branch',$Branch,'--single-branch',$Remote,$Work)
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
    Write-Host "Wyslano $Tag. Kompilacja zostanie wykonana przez GitHub Actions."
    Write-Host "Status: https://github.com/$Repo/actions"
    Write-Host "Release po udanym buildzie: https://github.com/$Repo/releases/tag/$Tag"
    Write-Host "Staly URL po pierwszej udanej publikacji: https://github.com/$Repo/releases/latest/download/smartGPSsms.apk"
} finally {
    if (Test-Path -LiteralPath $Work) { Remove-Item -LiteralPath $Work -Recurse -Force }
}
