if ((Get-Location).ProviderPath -ne (Split-Path -Parent $PSScriptRoot)) { throw 'Run from the isolated project root' }
$eula="$HOME\Desktop\VAR\tachyoncore-neoforge-local-test-authorization\eula.txt"
if ((Get-FileHash $eula).Hash -ne '64a220d44851dbdf304e017ba17f99e7ea996a5bbe75b6b08d10fa5bcfbde2a1' -or (Get-FileHash 'bench\cache\neoforge-21.1.227-runtime\installed-runtime-lock.json').Hash -ne '967686e5e8cc8fb37d80c335341641b77bb7e1b39c4293f51c976640043c5d61' -or (Get-FileHash 'bench\runs\tcp-smoke-20261217T045056Z-f3e77276\template-evidence.json').Hash -ne 'fcfdcfe0976436a869ded6bf542491d7d39efe33c15ec3d0160267efeccc25f0') {throw 'Fixture changed'}
if ((Test-Path bench\runs\exclusive.lock) -or (Get-Process java,javaw -ErrorAction SilentlyContinue)) {throw 'Busy lab'}
$ErrorActionPreference="Stop"
$gradle="$HOME\.gradle\wrapper\dists\gradle-9.9.4-bin\cz5288b31tb0e8cpplasp7z5l\gradle-9.9.4\bin\gradle.bat"
$hash=git rev-parse --short=7 HEAD
if ($hash -notmatch '^[a-f0-9]{7}$' -or (git status --porcelain -- core mc1.21.1)) {throw 'build requires clean source'}
$dest="bench\cache\tachyon-neoforge-$hash.jar"
if ((Test-Path $dest) -or !(Test-Path $gradle)) {throw 'Artifact exists or gradle unavailable'}
$dir="bench\runs\compile-persistent-$hash-$([datetime]::UtcNow.ToString('yyyyMMddTHHmmssZ'))"
New-Item -Path $dir -ItemType Directory -ErrorAction Stop | out-null
"Build logs at $dir"
$lock="$pwd\bench\runs\exclusive.lock"
$handle=[IO.File]::Open($lock,'CreateNew','Write','None')
try {
 $data=[Text.Encoding]::ASCII.GetBytes([string]$PID)
 $handle.Write($data,0,$data.Length)
 $handle.Flush()
 & $gradle -p core --offline --no-daemon --max-workers=4 test jar *> "$dir\core.log"
 if ($LASTEXITCODE -ne 0) {cat "$dir\core.log" -tail 60;throw 'Core failed'}
 & $gradle -p mc1.21.1 --offline --no-daemon --max-workers=4 :neoforge:remapJar *> "$dir\neoforge.log"
 if ($LASTEXITCODE -ne 0) {cat "$dir\neoforge.log" -tail 80;throw 'NeoForge build failed'}
 if ((git rev-parse --short=7 HEAD) -ne $hash -or (git status --porcelain -- core mc1.21.1)) {throw 'Build source changed before pinning'}
 Copy-Item -LiteralPath "mc1.21.1\neoforge\build\libs\tachyoncore-2.0.0-mc1.21.1-neoforge.jar" -Destination $dest -ErrorAction Stop
 $tests=@(Get-ChildItem 'core\build\test-results\test' -Filter 'TEST-*.xml'|ForEach-Object{
   $suite=([xml](Get-Content -Raw -LiteralPath $_.FullName)).testsuite
   [ordered]@{name=$suite.name;tests=[int]$suite.tests;failures=[int]$suite.failures;skipped=[int]$suite.skipped;errors=[int]$suite.errors;sha256=(Get-FileHash -LiteralPath $_.FullName).Hash}
 })
 if(!$tests -or @($tests | Where-Object {$_.failures -or $_.errors}).Count) { throw 'No clean suite receipts' }
 $tests | ConvertTo-Json -Depth 4| Set-Content -Encoding UTF8 "$dir\suites.json"
 $rec=[ordered]@{rev=(git rev-parse HEAD);artifact=$dest;sha256=(Get-FileHash $dest).Hash;coreLog=(Get-FileHash "$dir\core.log").Hash;neoforgeLog=(Get-FileHash "$dir\neoforge.log").Hash;gradle=(Get-FileHash $gradle).Hash;suites=(Get-FileHash "$dir\suites.json").Hash}
 $rec | ConvertTo-Json | Set-Content -Encoding utf8 "$dir\artifacts.json"
 cat "$dir\artifacts.json"
} finally {
 $handle.Dispose()
 if ((Get-Content -LiteralPath $lock) -eq [string]$PID){Remove-Item -LiteralPath $lock}
}
