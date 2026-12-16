. "$PSScriptRoot/build.ps1"
$testCp=@('out/tests','dist/StarlumineTransfer.jar',$cp) -join [IO.Path]::PathSeparator
javac -encoding UTF-8 -cp $testCp -d out/tests Test.java ConfigTest.java Flow.java Probe.java
java --enable-native-access=ALL-UNNAMED -cp $testCp star.Test
java -cp $testCp star.ConfigTest
