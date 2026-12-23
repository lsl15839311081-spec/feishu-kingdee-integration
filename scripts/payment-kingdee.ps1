param([Parameter(ValueFromRemainingArguments = $true)][string[]]$PaymentArguments)

$jar = Join-Path $PSScriptRoot '../target/integration-0.1.0.jar'
if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) {
    throw 'Build the application JAR with JDK 21 and mvn package before running this command.'
}
$java = 'java'
if ($env:JAVA_HOME) {
    $configuredJava = Join-Path $env:JAVA_HOME 'bin/java.exe'
    if (Test-Path -LiteralPath $configuredJava -PathType Leaf) {
        $java = $configuredJava
    }
}
& $java '-Dloader.main=cn.team.integration.PaymentKingdeeCli' '-cp' $jar org.springframework.boot.loader.launch.PropertiesLauncher @PaymentArguments
exit $LASTEXITCODE
