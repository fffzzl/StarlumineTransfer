param([string[]]$Nodes=@('remote'),[switch]$Probe,[switch]$Flow)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$env:JAVA_HOME='C:\Program Files\Zulu\zulu-25'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
$all=@{}
try {
 foreach($node in $Nodes) {
  if($node -notin "proxy","remote","normal","lobby","target"){throw "Invalid node"}
  $proxy=$node -in 'proxy','remote'
  $argsJava=if($proxy){'-Xmx512m -jar Velocity.jar'}else{'-Xmx1536m -XX:ActiveProcessorCount=2 -jar leaf.jar nogui'}
  $info=[Diagnostics.ProcessStartInfo]::new("$env:JAVA_HOME\bin\java.exe",$argsJava)
  $info.WorkingDirectory=(Resolve-Path "../lab/$node").Path
  $info.UseShellExecute=$false
  $info.CreateNoWindow=$true
  $info.RedirectStandardInput=$true
  $info.RedirectStandardOutput=$true
  $info.RedirectStandardError=$true
  $p=[Diagnostics.Process]::Start($info)
  $all[$node]=$p
  $err=$p.StandardError.ReadToEndAsync()
  do {
   $line=$p.StandardOutput.ReadLineAsync().WaitAsync([timespan]::FromSeconds(60)).Result
   if($null -eq $line){throw "$node startup failed $($err.Result)"}
   if($line -match '\[.* ERROR\]|Starting Minecraft server|Listening on|Ready:|Done \('){Write-Host $node $line}
  } until ($line -match 'Done \(')
  $null=$p.StandardOutput.ReadToEndAsync()
 }
 if($Flow){
  javac -cp dist/StarlumineTransfer.jar -d out Probe.java Flow.java
  if($LASTEXITCODE){throw "compile failed"}
  java -cp "dist/StarlumineTransfer.jar;out" star.Flow
  if($LASTEXITCODE){throw "flow failed"}
 }
 if($Probe){
  javac -cp dist/StarlumineTransfer.jar -d out Probe.java
  java -cp 'dist/StarlumineTransfer.jar;out' star.Probe
  if($LASTEXITCODE){throw 'probe failed'}
 }
} finally {
 foreach($node in $all.Keys){
  $p=$all[$node]
  if(!$p.HasExited){
   $p.StandardInput.WriteLine($(if($node -in 'proxy','remote'){'shutdown'}else{'stop'}))
   if(!$p.WaitForExit(30000)){$p.Kill()}
  }
 }
}
