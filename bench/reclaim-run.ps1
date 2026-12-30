param(
    [Parameter(Mandatory=$true)][string]$Run,
    [switch]$Apply,
    [switch]$RetiredFailure
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$runs = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'runs')).ProviderPath.TrimEnd('\')
$runPath = (Resolve-Path -LiteralPath $Run).ProviderPath.TrimEnd('\')
$runInfo = Get-Item -LiteralPath $runPath -Force
if (($runInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
    -not $runPath.StartsWith($runs + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Not a resolved, ordinary run below bench/runs'
}
$batchDir = $runInfo.Parent
if (($batchDir.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
    $batchDir.Parent.FullName.TrimEnd('\') -ne $runs -or
    $batchDir.Name -notmatch '^\d{8}T\d{6}Z-[a-f0-9]{8}$' -or
    $runInfo.Name -notmatch '^r\d+-[A-Za-z0-9_-]+$') { throw 'Unexpected lab run path' }
$m = Get-Content -LiteralPath (Join-Path $runPath 'manifest.json') -Raw | ConvertFrom-Json
if ($m.isDisposableWorld -ne $true -or $m.exitCode -ne 0 -or
    ($m.state -ne 'passed' -and -not ($RetiredFailure -and $m.state -eq 'failed'))) {
    throw 'Run is not completed, or failed without a checked retirement receipt'
}
if ($m.properties.'level-name' -ne 'generated-world' -or -not (@($m.command) -match [regex]::Escape($runPath + '\report.json'))) {
    throw 'Manifest does not identify this generated world'
}
$stillLive = @(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
    Where-Object { $_.CommandLine -and $_.CommandLine.IndexOf($runPath, [StringComparison]::OrdinalIgnoreCase) -ge 0 })
if ($stillLive.Count -ne 0) { throw 'Benchmark Java process is still using this run' }
$baselineNeedsEvidence = -not (Test-Path -LiteralPath (Join-Path $batchDir.FullName 'summary.json') -PathType Leaf)
if ($baselineNeedsEvidence) { throw 'Retain the run until its evidence has been recorded' }
foreach ($f in @('manifest.json','stdout.log','stderr.log','gc.log','process-samples.json')) {
    if (-not (Test-Path -LiteralPath (Join-Path $runPath $f) -PathType Leaf)) { throw "Evidence absent: $f" }
}
if ($m.state -eq 'passed') {
    $reportHash = (Get-FileHash -LiteralPath (Join-Path $runPath 'report.json')).Hash
    if ($reportHash -ne $m.reportSha256) { throw 'Report SHA-256 mismatch' }
} else {
    $retired = Get-Content -LiteralPath (Join-Path $runPath 'retired-failure.json') -Raw | ConvertFrom-Json
    if ($retired.retainEvidence -ne $true -or $retired.scope -ne $runInfo.Name -or -not $retired.reason) {
        throw 'Failure retirement scope does not match'
    }
    foreach ($name in @('stdout.log','stderr.log','manifest.json')) {
        if ((Get-FileHash -LiteralPath (Join-Path $runPath $name)).Hash -ne $retired.hashes.$name) {
            throw "Failure evidence SHA-256 mismatch: $name"
        }
    }
    $reportHash = (Get-FileHash -LiteralPath (Join-Path $runPath 'retired-failure.json')).Hash
}
$lastLog = Get-Content -LiteralPath (Join-Path $runPath 'stdout.log') -Tail 40
if (-not ($lastLog -match 'All dimensions are saved')) { throw 'No verified clean save/shutdown' }
$targets = @('generated-world', 'libraries', 'versions', '.fabric')
$roots = foreach ($name in $targets) {
    $candidate = Join-Path $runPath $name
    if (-not (Test-Path -LiteralPath $candidate -PathType Container)) { continue }
    $resolved = (Resolve-Path -LiteralPath $candidate).ProviderPath
    if (-not $resolved.StartsWith($runPath + '\', [StringComparison]::OrdinalIgnoreCase) -or
        [IO.Path]::GetDirectoryName($resolved) -ne $runPath) { throw "Unsafe target $name" }
    $item = Get-Item -LiteralPath $resolved -Force
    if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Reparse target $name" }
    $bytes = [Int64]0
    $todo = [Collections.Generic.Stack[string]]::new()
    $todo.Push($resolved)
    while ($todo.Count -gt 0) {
        foreach ($entry in (Get-ChildItem -Force -LiteralPath ($todo.Pop()))) {
            if ($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Nested reparse $($entry.FullName)" }
            if ($entry.PSIsContainer) { $todo.Push($entry.FullName) }
            else { $bytes += $entry.Length }
        }
    }
    [ordered]@{ category=$name; relativePath=($resolved.Substring($runs.Length + 1)); absolutePath=$resolved; logicalBytes=$bytes }
}
foreach ($item in $roots) {
    if ($Apply) {
        Remove-Item -LiteralPath $item.absolutePath -Recurse -Force
        if (Test-Path -LiteralPath $item.absolutePath) { throw "Reclaim incomplete: $($item.relativePath)" }
    }
    $msg = [ordered]@{ utc=[DateTime]::UtcNow.ToString('o'); action=$(if ($Apply) { 'reclaimed' } else { 'preview' });
        category=$item.category; relativePath=$item.relativePath; logicalBytes=$item.logicalBytes; evidenceSha256=$reportHash }
    if ($Apply) { Add-Content -LiteralPath (Join-Path $runPath 'reclaimed.jsonl') -Value ($msg | ConvertTo-Json -Compress) -Encoding utf8 }
    $msg | ConvertTo-Json -Compress
}

