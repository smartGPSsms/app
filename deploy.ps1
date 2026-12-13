#requires -Version 7.0
[CmdletBinding()]
param(
    [switch]$ConfigureSigning,
    [string]$KeystorePath,
    [switch]$DryRun,
    [switch]$SyncOnly,
    [Alias('v')]
    [ValidatePattern('^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$')]
    [string]$VersionIncrement = '0.0.1'
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$Repo = 'smartGPSsms/app'
$Remote = "https://github.com/$Repo.git"
$Root = $PSScriptRoot
$Gradle = Join-Path $Root 'app/build.gradle.kts'
$SecretNames = @('APK_KEYSTORE_BASE64','APK_KEYSTORE_PASSWORD','APK_KEY_ALIAS','APK_KEY_PASSWORD')
$VersionPattern = 'versionName\s*=\s*"(\d+\.\d+\.\d+)"'
$CodePattern = 'versionCode\s*=\s*(\d+)\b'

function Invoke-Checked([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed (exit $LASTEXITCODE)." }
}
function Get-Checked([string]$Exe, [string[]]$Arguments) {
    $result = & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed (exit $LASTEXITCODE)." }
    return $result
}
function Read-AppVersion([string]$Content) {
    $names = [regex]::Matches($Content, $VersionPattern)
    $codes = [regex]::Matches($Content, $CodePattern)
    if ($names.Count -ne 1 -or $codes.Count -ne 1) {
        throw 'Oczekiwano jednego versionName X.Y.Z oraz jednego liczbowego versionCode.'
    }
    [pscustomobject]@{
        Name = [version]$names[0].Groups[1].Value
        Code = [long]$codes[0].Groups[1].Value
    }
}
function Next-AppVersion($Current) {
    $increment = [version]$VersionIncrement
    if ($VersionIncrement -eq '0.0.0') { throw 'Przyrost wersji musi byc wiekszy od zera.' }
    $name = '{0}.{1}.{2}' -f (([long]$Current.Name.Major) + $increment.Major), (([long]$Current.Name.Minor) + $increment.Minor), (([long]$Current.Name.Build) + $increment.Build)
    $null = [version]$name
    $code = $Current.Code + 1
    if ($Current.Code -lt 1 -or $code -gt 2100000000) { throw 'Nieprawidlowy versionCode lub przekroczony limit Androida.' }
    [pscustomobject]@{ Name = $name; Code = $code; Tag = "v$name" }
}
function Get-MissingSecrets {
    $existing = @(Get-Checked gh @('secret','list','--repo',$Repo,'--json','name','--jq','.[].name'))
    return @($SecretNames | Where-Object { $_ -notin $existing })
}
function Assert-RemoteTagFree([string]$Tag) {
    $tags = @(Get-Checked git @('ls-remote','--tags',$Remote,"refs/tags/$Tag"))
    if (($tags -join '').Trim()) { throw "Tag $Tag juz istnieje na GitHub. Nie nadpisuje wydan." }
}
function Watch-PublishedRelease([string]$Tag, [string]$Commit) {
    $deadline = (Get-Date).AddMinutes(3)
    $run = @()
    do {
        $json = (Get-Checked gh @('run','list','--repo',$Repo,'--workflow','release-apk.yml','--event','push','--commit',$Commit,'--limit','20','--json','databaseId,headBranch,headSha,status,conclusion,url')) -join [Environment]::NewLine
        $run = @((ConvertFrom-Json -InputObject $json) | Where-Object {
            $_.headSha -eq $Commit -and $_.headBranch -eq $Tag
        } | Select-Object -First 1)
        if ($run.Count -gt 0) { break }
        Start-Sleep -Seconds 5
    } while ((Get-Date) -lt $deadline)
    if ($run.Count -eq 0) {
        throw "Tag $Tag zostal wyslany, ale nie odnaleziono workflow. Sprawdz https://github.com/$Repo/actions."
    }
    $id = [string]$run[0].databaseId
    Write-Host "GitHub Actions: $($run[0].url)"
    & gh run watch $id --repo $Repo --exit-status
    if ($LASTEXITCODE -ne 0) {
        throw "Workflow $id nie zakonczyl sie sukcesem. Sprawdz: gh run view $id --repo $Repo --log-failed. Po naprawie ponow ten run, jesli przyczyna na to pozwala."
    }
    $release = $null
    $deadline = (Get-Date).AddSeconds(60)
    do {
        $raw = & gh release view $Tag --repo $Repo --json tagName,isDraft,isPrerelease,assets,url 2>$null
        if ($LASTEXITCODE -eq 0) {
            $candidate = ($raw -join [Environment]::NewLine) | ConvertFrom-Json
            $apk = @($candidate.assets | Where-Object { $_.name -ceq 'smartGPSsms.apk' -and $_.size -gt 0 })
            $sum = @($candidate.assets | Where-Object { $_.name -ceq 'SHA256SUMS.txt' -and $_.size -gt 0 })
            if ($candidate.tagName -eq $Tag -and -not $candidate.isDraft -and -not $candidate.isPrerelease -and $apk.Count -eq 1 -and $sum.Count -eq 1) {
                $release = $candidate
                break
            }
        }
        Start-Sleep -Seconds 5
    } while ((Get-Date) -lt $deadline)
    if (-not $release) { throw "Workflow zakonczony, ale nie potwierdzono publikacji APK i SHA256SUMS.txt dla $Tag." }
    Write-Host "SUKCES: opublikowano $Tag." -ForegroundColor Green
    Write-Host "APK: https://github.com/$Repo/releases/download/$Tag/smartGPSsms.apk"
    Write-Host "Release: $($release.url)"
}

foreach ($cmd in @('git','gh')) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) { throw "Brak $cmd. Zainstaluj Git i GitHub CLI." }
}
if (-not (Test-Path -LiteralPath $Gradle -PathType Leaf)) { throw 'Uruchom deploy.ps1 z katalogu projektu Android.' }
if ($SyncOnly -and $ConfigureSigning) { throw 'Nie lacz -SyncOnly z -ConfigureSigning.' }
$null = Get-Checked gh @('auth','status','--hostname','github.com')
$info = ((Get-Checked gh @('repo','view',$Repo,'--json','nameWithOwner,defaultBranchRef,visibility')) -join [Environment]::NewLine) | ConvertFrom-Json
$Branch = $info.defaultBranchRef.name
if (-not $Branch) { throw 'Repozytorium nie ma domyslnej galezi.' }
if ($info.visibility -ne 'PUBLIC') { throw 'Repozytorium nie jest publiczne. Nie zmieniam jego widocznosci.' }

if ($DryRun) {
    if ($SyncOnly) { Write-Host "DRY RUN: synchronizacja $Root z $Repo/$Branch, bez zapisu."; return }
    $encoded = (Get-Checked gh @('api',"repos/$Repo/contents/app/build.gradle.kts?ref=$Branch",'--jq','.content')) -join ''
    $source = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($encoded))
    $current = Read-AppVersion $source
    $next = Next-AppVersion $current
    Assert-RemoteTagFree $next.Tag
    Write-Host "DRY RUN: GitHub $($current.Name) -> $($next.Name); versionCode $($current.Code) -> $($next.Code). Bez zmian w plikach, sekretach i repozytorium."
    return
}

Invoke-Checked gh @('auth','setup-git','--hostname','github.com')
if (-not (Test-Path -LiteralPath (Join-Path $Root '.git'))) {
    Invoke-Checked git @('-C',$Root,'init','-b',$Branch)
}
$top = (Get-Checked git @('-C',$Root,'rev-parse','--show-toplevel') | Select-Object -First 1)
if ([IO.Path]::GetFullPath($top).TrimEnd([char[]]@('/','\')) -ine [IO.Path]::GetFullPath($Root).TrimEnd([char[]]@('/','\'))) {
    throw 'Katalog skryptu nie jest katalogiem glownym repozytorium. Przerwano przed synchronizacja.'
}

Write-Host "Synchronizacja z $Repo/$Branch (GitHub jest zrodlem prawdy)."
Write-Warning 'Lokalne zmiany w sledzonych plikach zostana nadpisane. Nie wykonuje git clean; pliki niekolidujace, nieobjete Git, pozostaja.'
Invoke-Checked git @('-C',$Root,'fetch','--no-tags',$Remote,"refs/heads/$Branch")
$head = (Get-Checked git @('-C',$Root,'rev-parse','FETCH_HEAD') | Select-Object -First 1).Trim()
$null = Get-Checked git @('-C',$Root,'show',('{0}:app/build.gradle.kts' -f $head))
Invoke-Checked git @('-C',$Root,'checkout','-f','-B',$Branch,$head)
Invoke-Checked git @('-C',$Root,'reset','--hard',$head)
Write-Host "Zsynchronizowano: $head" -ForegroundColor Green
if ($SyncOnly) { return }

if (-not (Test-Path -LiteralPath (Join-Path $Root '.github/workflows/release-apk.yml') -PathType Leaf)) { throw 'Brak workflow release-apk.yml.' }
$current = Read-AppVersion ([IO.File]::ReadAllText($Gradle))
$next = Next-AppVersion $current
$Tag = $next.Tag
Assert-RemoteTagFree $Tag
& git -C $Root show-ref --verify --quiet "refs/tags/$Tag"
if ($LASTEXITCODE -eq 0) { throw "Lokalny tag $Tag juz istnieje, a zdalny nie. Sprawdz poprzedni push; po weryfikacji usun tylko lokalny tag: git tag -d $Tag" }
if ($LASTEXITCODE -ne 1) { throw 'Nie udalo sie sprawdzic lokalnego tagu.' }

$missing = @(Get-MissingSecrets)
if ($ConfigureSigning -and $missing.Count -gt 0) {
    if ('APK_KEYSTORE_BASE64' -in $missing) {
        if (-not $KeystorePath -or -not (Test-Path -LiteralPath $KeystorePath -PathType Leaf)) { throw 'Brakuje magazynu kluczy. Podaj -KeystorePath <plik>.' }
        $b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $KeystorePath).Path))
        try {
            $b64 | & gh secret set APK_KEYSTORE_BASE64 --repo $Repo
            if ($LASTEXITCODE -ne 0) { throw 'Nie zapisano magazynu kluczy.' }
        } finally { Remove-Variable b64 -ErrorAction SilentlyContinue }
    }
    foreach ($name in $missing | Where-Object { $_ -ne 'APK_KEYSTORE_BASE64' }) {
        Write-Host "Brakujacy sekret: $name"
        Invoke-Checked gh @('secret','set',$name,'--repo',$Repo)
    }
    $missing = @(Get-MissingSecrets)
}
if ($missing.Count -gt 0) { throw "Brak GitHub Secrets: $($missing -join ', '). Uzyj -ConfigureSigning tylko do uzupelnienia brakujacych sekretow." }
Write-Host 'Podpis APK jest skonfigurowany. Bez pytan o hasla i bez zmian istniejacych sekretow.'

$original = [IO.File]::ReadAllText($Gradle)
$updated = [regex]::Replace($original,$VersionPattern,('versionName = "{0}"' -f $next.Name))
$updated = [regex]::Replace($updated,$CodePattern,('versionCode = {0}' -f $next.Code))
Write-Host "Wersja: $($current.Name) -> $($next.Name); versionCode: $($current.Code) -> $($next.Code)"
[IO.File]::WriteAllText($Gradle,$updated,[Text.UTF8Encoding]::new($false))
# Only the version file is committed. Never stage untracked local files.
Invoke-Checked git @('-C',$Root,'add','--','app/build.gradle.kts')
Invoke-Checked git @('-C',$Root,'commit','-m',"Deploy $Tag",'--','app/build.gradle.kts')
$commit = (Get-Checked git @('-C',$Root,'rev-parse','HEAD') | Select-Object -First 1).Trim()
Invoke-Checked git @('-C',$Root,'tag',$Tag,$commit)
# A concurrent change on GitHub causes the push to fail; no force push.
Invoke-Checked git @('-C',$Root,'push','--atomic',$Remote,"HEAD:refs/heads/$Branch","refs/tags/$Tag")
Write-Host "Wyslano $Tag. Sprawdzam build, podpis i publikacje."
Watch-PublishedRelease $Tag $commit
