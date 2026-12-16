# PowerShell 7.3+ and JDK 25. Use local dependencies, never redistribute server JARs.
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
Set-Location $PSScriptRoot
if(Test-Path 'C:\Program Files\Zulu\zulu-25\bin\javac.exe') { $env:JAVA_HOME='C:\Program Files\Zulu\zulu-25' }
if($env:JAVA_HOME){$env:Path="$env:JAVA_HOME\bin$([IO.Path]::PathSeparator)$env:Path"}
if(Test-Path lib/Velocity.jar) {
    $deps='lib'
    $sql=(Get-Item lib/sqlite-jdbc-3.49.1.0.jar).FullName
    $paths=@('lib/Velocity.jar','lib/limboauth-1.1.14.jar','lib/limboapi-1.2.0.jar',$sql)
} else {
    $sql=(Get-Item ../lab/lobby/libraries/org/xerial/sqlite-jdbc/3.49.1.0/sqlite-jdbc-3.49.1.0.jar).FullName
    $paths=@('../lab/proxy/Velocity.jar','../lab/proxy/plugins/limboauth-1.1.14.jar','../lab/proxy/plugins/limboapi-1.2.0.jar',$sql)
}
$cp=$paths -join [IO.Path]::PathSeparator
New-Item -Force -ItemType Directory out,dist | Out-Null
$stage=New-Item -ItemType Directory (Join-Path out ([guid]::NewGuid().ToString('N')))
$files=(Get-ChildItem src/*.java).FullName
javac -encoding UTF-8 -cp $cp -d $stage.FullName $files
Push-Location $stage.FullName
try {jar xf $sql org/sqlite META-INF/maven/org.xerial/sqlite-jdbc/LICENSE META-INF/maven/org.xerial/sqlite-jdbc/LICENSE.zentus} finally {Pop-Location}
jar cf dist/StarlumineTransfer.jar velocity-plugin.json resources -C $stage.FullName .
