param([ValidateSet('proxy','remote','normal','lobby','target')]$Node)
$env:JAVA_HOME='C:\Program Files\Zulu\zulu-25'
$env:Path="$env:JAVA_HOME\bin;$env:Path"
Set-Location "$PSScriptRoot/../lab/$Node" -ErrorAction Stop
if ($Node -in 'proxy','remote') { java -Xmx512m -jar Velocity.jar }
else { java -Xmx1536m -XX:ActiveProcessorCount=2 -jar leaf.jar nogui }
