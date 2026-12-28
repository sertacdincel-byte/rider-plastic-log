# Compiles the core, runs its tests and builds build/distributions/PlasticLog-<version>.zip against the locally installed Rider.
# The core is compiled without Rider's jars on purpose: it has to stay usable from the command line.
# With -Workspace it also checks the core and the Log provider against a real Plastic workspace; that only reads.
# With -TestWorkspace it adds and checks in files, creates branches, labels and shelves and merges there, through a windowless Rider; it only accepts a repository "plasticlog-test-..." on the local server.
# With -RepositoryUrl it also writes updatePlugins.xml for a custom plugin repository hosted at that URL.
# Usage: ./build.ps1 [-RiderHome <path>] [-RepositoryUrl https://host/path] [-OfficialPlugin <path>] [-Workspace <Plastic workspace>] [-TestWorkspace <workspace of a throwaway repository> [-TestPart commit|history|branches|merges|shelves|menus|updates]] [-Jdeps <path to jdeps.exe>]
param(
    [string]$RiderHome = "$env:LOCALAPPDATA\Programs\Rider",
    [string]$OfficialPlugin = "$env:APPDATA\JetBrains\Rider2026.3\plugins\unity-version-control",
    [string]$Workspace,
    [string]$TestWorkspace,
    [ValidateSet('all', 'commit', 'history', 'branches', 'merges', 'shelves', 'menus', 'updates')][string]$TestPart = 'all',
    [string]$Jdeps,
    [string]$RepositoryUrl
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$javac = Join-Path $RiderHome 'jbr\bin\javac.exe'
$java = Join-Path $RiderHome 'jbr\bin\java.exe'
if (-not (Test-Path $javac)) { throw "javac not found at $javac; pass -RiderHome" }
$vcs = Join-Path $RiderHome 'plugins\platform-vcs-plugin\lib'
$official = Join-Path $OfficialPlugin 'lib'
if (-not (Test-Path $official)) { throw "The Unity Version Control plugin was not found at $OfficialPlugin; pass -OfficialPlugin" }
$ide = "$official\*;$RiderHome\lib\*;$RiderHome\lib\modules\*;$vcs\*;$vcs\modules\*"

$build = Join-Path $root 'build'
# A Rider that has just ended may hold its files a little longer.
for ($try = 1; Test-Path $build; $try++) {
    try { Remove-Item $build -Recurse -Force }
    catch { if ($try -ge 80) { throw }; Start-Sleep -Milliseconds 500 }
}
$classes, $tests, $plugin, $checks = 'classes', 'test-classes', 'plugin', 'check-classes' | ForEach-Object { (New-Item -ItemType Directory -Force (Join-Path $build $_)).FullName }

function Invoke-Javac([string]$Sources, [string]$Out, [string]$Classpath, [string[]]$Options) {
    $files = @(Get-ChildItem (Join-Path $root $Sources) -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    $cp = if ($Classpath) { @('-cp', $Classpath) } else { @() }
    & $javac --release 21 -encoding UTF-8 @Options @cp -d $Out @files
    if ($LASTEXITCODE) { throw "javac failed for $Sources" }
}
Invoke-Javac 'src\main\java' $classes '' @('-Xlint:all')
Invoke-Javac 'src\test\java' $tests $classes @('-Xlint:all')
& $java -cp "$classes;$tests" com.byteplugins.plasticlog.core.CoreTest
if ($LASTEXITCODE) { throw 'core tests failed' }
Invoke-Javac 'src\plugin\java' $plugin "$classes;$ide" @('-nowarn', '-proc:none')
Copy-Item (Join-Path $root 'src\plugin\resources\*') $plugin -Recurse
[xml]$descriptor = Get-Content (Join-Path $plugin 'META-INF\plugin.xml') -Encoding UTF8
$version = $descriptor.'idea-plugin'.version

# javac sees every jar of Rider, the installed plugin only the modules it declares; a missing one would be a NoClassDefFoundError there.
if (-not $Jdeps) { $Jdeps = Get-ChildItem "$env:ProgramFiles\Java\*\bin\jdeps.exe" -ErrorAction Ignore | Select-Object -First 1 -ExpandProperty FullName }
if ($Jdeps) {
    $used = & $Jdeps --multi-release 21 --ignore-missing-deps -verbose:package -cp "$classes;$RiderHome\lib\*;$vcs\modules\*" $plugin | Select-String '->\s+com\.intellij\S*\s+(\S+\.jar)\s*$' | ForEach-Object { $_.Matches[0].Groups[1].Value } | Sort-Object -Unique
    if (-not $used) { throw 'jdeps found no use of Rider at all' }
    # Part of the platform's own class loader and closed to plugins: declaring it keeps the plugin from loading.
    $embedded = @('intellij.platform.ide.core', 'intellij.platform.core.impl', 'intellij.platform.editor.ui', 'intellij.platform.diff', 'intellij.platform.core.ui', 'intellij.platform.ide', 'intellij.platform.ide.impl', 'intellij.platform.util.ui', 'intellij.platform.analysis')
    $declared = @($descriptor.'idea-plugin'.dependencies.module.name)
    $missing = @($used | Where-Object { $_ -like 'intellij.*' } | ForEach-Object { $_ -replace '\.jar$' } | Where-Object { $_ -notin $declared -and $_ -notin $embedded })
    if ($missing) { throw "plugin.xml does not declare: $($missing -join ', ')" }
    Write-Host "Rider jars used: $($used -join ', ')"
} else { Write-Warning 'jdeps not found: the module dependencies in plugin.xml were not checked' }

if ($Workspace) {
    Invoke-Javac 'src\check\java' $checks "$classes;$plugin;$ide" @('-nowarn', '-proc:none')
    $temp = (New-Item -ItemType Directory -Force (Join-Path $build 'temp')).FullName
    & $java "-Djava.io.tmpdir=$temp" -cp $classes com.byteplugins.plasticlog.core.Cli $Workspace 12
    if ($LASTEXITCODE) { throw 'the core found problems in the workspace' }
    & $java "-Djava.io.tmpdir=$temp" -cp "$classes;$plugin;$checks;$ide" com.byteplugins.plasticlog.ProviderCheck $Workspace
    if ($LASTEXITCODE) { throw 'the Log provider found problems in the workspace' }
}

Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$jar = Join-Path $build 'plasticlog.jar'
$z = [IO.Compression.ZipFile]::Open($jar, 'Create')
try {
    foreach ($dir in $classes, $plugin) {
        foreach ($f in Get-ChildItem $dir -Recurse -File) {
            $rel = $f.FullName.Substring($dir.Length).TrimStart('\').Replace('\', '/')
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($z, $f.FullName, $rel) | Out-Null
        }
    }
} finally { $z.Dispose() }
$dist = (New-Item -ItemType Directory -Force (Join-Path $build 'distributions')).FullName
$zipPath = Join-Path $dist "PlasticLog-$version.zip"
$z = [IO.Compression.ZipFile]::Open($zipPath, 'Create')
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($z, $jar, 'PlasticLog/lib/plasticlog.jar') | Out-Null
} finally { $z.Dispose() }

# A Rider of its own, with separate settings and no window, has to accept the plugin; it logs the reason when it does not.
$iso = (New-Item -ItemType Directory -Force (Join-Path $build 'rider')).FullName
Expand-Archive $zipPath (Join-Path $iso 'plugins')
Copy-Item $OfficialPlugin (Join-Path $iso 'plugins') -Recurse
$properties = Join-Path $iso 'idea.properties'
$base = $iso.Replace('\', '/')
# Its problems are ours: without the last line it would send them to JetBrains by itself.
[IO.File]::WriteAllLines($properties, [string[]](@('config', 'system', 'log', 'plugins' | ForEach-Object { "idea.$_.path=$base/$_" }) + 'ea.auto.report.allowed=false'))
$env:RIDER_PROPERTIES = $properties
try { Start-Process (Join-Path $RiderHome 'bin\rider.exe') -ArgumentList 'listBundledPlugins', "`"$iso\bundled.txt`"" -Wait } finally { $env:RIDER_PROPERTIES = $null }
$log = Get-Content (Join-Path $iso 'log\idea.log') -Encoding UTF8
$log | Select-String 'com\.byte(plugins)?\.plasticlog.*(isn.t loaded|not visible|depends on)' | Select-Object -First 3 | ForEach-Object { Write-Warning $_.Line }
if (-not ($log | Select-String 'Loaded custom plugins:.*Plastic Log')) { throw 'Rider did not load the plugin' }
Write-Host 'Rider loads the plugin'

if ($TestWorkspace) {
    $probe = (New-Item -ItemType Directory -Force (Join-Path $build 'probe-classes')).FullName
    Invoke-Javac 'src\probe\java' $probe "$classes;$plugin;$ide" @('-nowarn', '-proc:none')
    Copy-Item (Join-Path $root 'src\probe\resources\*') $probe -Recurse
    $lib = (New-Item -ItemType Directory -Force (Join-Path $iso 'plugins\PlasticLogProbe\lib')).FullName
    [IO.Compression.ZipFile]::CreateFromDirectory($probe, (Join-Path $lib 'probe.jar'))
    $report = Join-Path $iso 'probe.txt'
    [IO.File]::AppendAllLines($properties, [string[]]@('idea.trust.all.projects=true'))
    $env:RIDER_PROPERTIES = $properties
    try { $p = Start-Process (Join-Path $RiderHome 'bin\rider.exe') -ArgumentList 'plasticlogProbe', "`"$report`"", "`"$TestWorkspace`"", $TestPart -PassThru } finally { $env:RIDER_PROPERTIES = $null }
    if (-not $p.WaitForExit(110000)) { $p.Kill($true) }
    if (Test-Path $report) { Get-Content $report -Encoding UTF8 }
    if (-not (Test-Path $report) -or (Get-Content $report -Tail 1) -ne 'OK') { throw 'the plugin found problems inside Rider' }
}
Write-Host "Built $zipPath"

if ($RepositoryUrl) {
    $info = $descriptor.'idea-plugin'
    $zipName = Split-Path $zipPath -Leaf
    $base = $RepositoryUrl.TrimEnd('/')
    $esc = { param($s) [Security.SecurityElement]::Escape($s) }
    $repo = @"
<?xml version="1.0" encoding="UTF-8"?>
<plugins>
  <plugin id="$(& $esc $info.id)" url="$(& $esc "$base/$zipName")" version="$(& $esc $version)">
    <idea-version since-build="$(& $esc $info.'idea-version'.'since-build')"/>
    <name>$(& $esc $info.name)</name>
    <vendor>$(& $esc $info.vendor)</vendor>
    <description><![CDATA[$($info.description.'#cdata-section')]]></description>
    <change-notes><![CDATA[$($info.'change-notes'.'#cdata-section')]]></change-notes>
  </plugin>
</plugins>
"@
    $repoPath = Join-Path $dist 'updatePlugins.xml'
    [IO.File]::WriteAllText($repoPath, $repo, (New-Object Text.UTF8Encoding $false))
    Write-Host "Wrote $repoPath -> upload it next to $zipName at $base/"
}
