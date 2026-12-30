param(
    [Parameter(Mandatory=$true)][string]$Run,
    [switch]$Apply
)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$runs=(Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'runs')).ProviderPath.TrimEnd('\')
$path=(Resolve-Path -LiteralPath $Run).ProviderPath.TrimEnd('\')
$folder=Get-Item -LiteralPath $path -Force
if ($folder.Name -notmatch '^tcp-smoke-\d{8}T\d{6}Z-[a-f0-9]{8}$' -or
    $folder.Parent.FullName -ne $runs -or ($folder.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
    ((Get-Item -LiteralPath $runs).Attributes -band [IO.FileAttributes]::ReparsePoint) -or
    (Test-Path -LiteralPath (Join-Path $runs 'exclusive.lock'))) { throw 'Run not local, ordinary, owned, idle TCP scratch' }
$m=Get-Content -LiteralPath (Join-Path $path 'manifest.json') -Raw | ConvertFrom-Json
if ($m.isBenchmarkTemplate -ne $false -or $m.clients -ne 8 -or $m.host -ne '127.0.0.1' -or
    $m.gameVersion -ne '1.21.1' -or $m.neoForgeVersion -ne '21.1.227' -or $m.serverExit -ne 0 -or
    $m.shutdownAllDimensionsSaved -ne $true -or $m.serverProperties.'level-name' -ne 'generated-tcp-world' -or
    $m.acceptedFixtureSha256 -ne '64a220d44851dbdf304e017ba17f99e7ea996a5bbe75b6b08d10fa5bcfbde2a1' -or
    $m.runtimeLockSha256 -ne '967686e5e8cc8fb37d80c335341641b77bb7e1b39c4293f51c976640043c5d61' -or
    (Test-Path -LiteralPath (Join-Path $path 'template-evidence.json')) -or
    (Get-Process -Id $m.javaPid -ErrorAction SilentlyContinue)) { throw 'Live or mismatched server or preserved template' }
$consumer=@(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe' OR Name='node.exe'" |
    Where-Object { $_.CommandLine -and $_.CommandLine.IndexOf($path,[StringComparison]::OrdinalIgnoreCase) -ge 0 })
if ($consumer.Count -ne 0) {throw 'TCP fixture still in use'}
$evidencePath=Join-Path $path 'independent-replay.json'
if (Test-Path -LiteralPath (Join-Path $path 'retired-failure.json')) {
    $evidencePath=Join-Path $path 'retired-failure.json'
    $evidence=Get-Content -LiteralPath $evidencePath -Raw | ConvertFrom-Json
    if ($evidence.retainEvidence -ne $true -or $evidence.scope -ne $folder.Name -or -not $evidence.reason) {throw 'Missing negative receipt'}
} else {
    $evidence=Get-Content -LiteralPath $evidencePath -Raw | ConvertFrom-Json
    if ($m.state -ne 'passed' -or $evidence.run -ne $folder.Name -or $evidence.chunkPackets -ne $m.totalReceivedChunkPackets -or
        (Test-Path -LiteralPath (Join-Path $path 'adjudication.json'))) {throw 'Positive receipt not verified'}
    $players=@($evidence.savedPlayers.PSObject.Properties)
    if($players.Count -ne 8) {throw 'Expected eight compact synthetic player proofs'}
    foreach($player in $players) {
        if ($player.Value.file -notmatch '^[a-f0-9-]{36}\.dat$' -or
            (Get-FileHash -LiteralPath (Join-Path $path ('verified-synthetic-players\'+$player.Value.file))).Hash -ne $player.Value.sha256) {
            throw 'Retained synthetic player data differs'
        }
    }
}
foreach($f in @('manifest.json','stdout.log','stderr.log','tcp-clients.log')) {
    if((Get-FileHash -LiteralPath (Join-Path $path $f)).Hash -ne $evidence.hashes.$f) {throw "Evidence mismatch: $f"}
}
if (-not ((Get-Content -LiteralPath (Join-Path $path 'stdout.log') -Tail 20) -match 'All dimensions are saved')) {throw 'No clean world save'}
$targets=foreach($name in @('generated-tcp-world','libraries')) {
    $f=Join-Path $path $name
    if(-not (Test-Path -LiteralPath $f -PathType Container)) {continue}
    $resolved=(Resolve-Path -LiteralPath $f).ProviderPath
    if($resolved -ne $f -or [IO.Path]::GetDirectoryName($resolved) -ne $path -or
        -not $resolved.StartsWith($runs+'\',[StringComparison]::OrdinalIgnoreCase)) {throw 'Bad absolute target'}
    $pending=[Collections.Generic.Stack[string]]::new()
    $pending.Push($resolved)
    $bytes=0L
    while($pending.Count) {
        $dir=$pending.Pop()
        if((Get-Item -LiteralPath $dir -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {throw 'Reparse directory'}
        foreach($entry in (Get-ChildItem -LiteralPath $dir -Force)) {
            if($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) {throw 'Reparse child'}
            if($entry.PSIsContainer){$pending.Push($entry.FullName)} else {$bytes+=$entry.Length}
        }
    }
    [ordered]@{absolutePath=$resolved;logicalBytes=$bytes}
}
foreach($target in $targets){
    if($Apply){
        Remove-Item -LiteralPath $target.absolutePath -Recurse -Force
        if(Test-Path -LiteralPath $target.absolutePath) {throw 'Reclaim incomplete'}
    }
    $entry=[ordered]@{utc=[datetime]::UtcNow.ToString('o');action=$(if($Apply){'reclaimed'}else{'preview'});
        relativePath=$target.absolutePath.Substring($runs.Length+1);logicalBytes=$target.logicalBytes;
        evidenceSha256=(Get-FileHash -LiteralPath $evidencePath).Hash}
    if($Apply){Add-Content -LiteralPath (Join-Path $path 'reclaimed.jsonl') -Encoding utf8 -Value ($entry|ConvertTo-Json -Compress)}
    $entry | ConvertTo-Json -Compress
}
