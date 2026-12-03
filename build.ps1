$ErrorActionPreference = 'Stop'

$ProjectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$CurseForgeInstall = Join-Path $env:USERPROFILE "curseforge\minecraft\Install"
$JdkBin = Join-Path $CurseForgeInstall "runtime\java-runtime-gamma\windows-x64\java-runtime-gamma\bin"
$Javac = Join-Path $JdkBin "javac.exe"
$Java = Join-Path $JdkBin "java.exe"
$Jar = Join-Path $JdkBin "jar.exe"
$LibRoot = Join-Path $CurseForgeInstall "libraries"

$ModVersion = "1.0.3"
$JarName = "PKR-edition-$ModVersion.jar"
$BuildDir = Join-Path $ProjectRoot "build"
$MainClassesDir = Join-Path $BuildDir "classes"
$TestClassesDir = Join-Path $BuildDir "test-classes"
$ToolClassesDir = Join-Path $BuildDir "tool-classes"
$SanitizedCpDir = Join-Path $BuildDir "compile-cp"
$OutputJar = Join-Path $BuildDir $JarName

# Forge 1.16.5-36.2.34 + MC 1.16.5 SRG jars (forge-client must precede mc-srg)
$ForgeClientJar = "$LibRoot\net\minecraftforge\forge\1.16.5-36.2.34\forge-1.16.5-36.2.34-client.jar"
$McSrgJar = "$LibRoot\net\minecraft\client\1.16.5-20210115.111550\client-1.16.5-20210115.111550-srg.jar"
$AsmJar = "$LibRoot\org\ow2\asm\asm\9.1\asm-9.1.jar"

$OtherProdJars = @(
    "$LibRoot\net\minecraftforge\forge\1.16.5-36.2.34\forge-1.16.5-36.2.34-universal.jar",
    "$LibRoot\net\minecraftforge\forge\1.16.5-36.2.34\forge-1.16.5-36.2.34.jar",
    "$LibRoot\net\minecraftforge\eventbus\4.0.0\eventbus-4.0.0.jar",
    "$LibRoot\net\minecraftforge\forgespi\3.2.0\forgespi-3.2.0.jar",
    "$LibRoot\net\minecraftforge\coremods\4.0.6\coremods-4.0.6.jar",
    "$LibRoot\net\minecraftforge\accesstransformers\3.0.1\accesstransformers-3.0.1.jar",
    "$LibRoot\cpw\mods\modlauncher\8.1.3\modlauncher-8.1.3.jar",
    "$LibRoot\com\electronwill\night-config\core\3.6.3\core-3.6.3.jar",
    "$LibRoot\com\electronwill\night-config\toml\3.6.3\toml-3.6.3.jar",
    "$LibRoot\org\apache\commons\commons-lang3\3.5\commons-lang3-3.5.jar",
    "$LibRoot\com\google\guava\guava\21.0\guava-21.0.jar",
    "$LibRoot\com\google\code\gson\gson\2.8.0\gson-2.8.0.jar",
    "$LibRoot\com\mojang\authlib\2.1.28\authlib-2.1.28.jar",
    "$LibRoot\com\mojang\brigadier\1.0.17\brigadier-1.0.17.jar",
    "$LibRoot\com\mojang\datafixerupper\4.0.26\datafixerupper-4.0.26.jar",
    "$LibRoot\org\lwjgl\lwjgl\3.2.2\lwjgl-3.2.2.jar",
    "$LibRoot\org\lwjgl\lwjgl-glfw\3.2.2\lwjgl-glfw-3.2.2.jar",
    "$LibRoot\org\apache\logging\log4j\log4j-api\2.15.0\log4j-api-2.15.0.jar",
    "$LibRoot\org\apache\logging\log4j\log4j-core\2.15.0\log4j-core-2.15.0.jar",
    "$AsmJar",
    "$LibRoot\org\ow2\asm\asm-commons\9.1\asm-commons-9.1.jar",
    "$LibRoot\org\ow2\asm\asm-tree\9.1\asm-tree-9.1.jar",
    "$LibRoot\org\ow2\asm\asm-util\9.1\asm-util-9.1.jar",
    "$LibRoot\org\ow2\asm\asm-analysis\9.1\asm-analysis-9.1.jar",
    "$LibRoot\com\google\code\findbugs\jsr305\3.0.2\jsr305-3.0.2.jar"
)

$ProdJars = @($ForgeClientJar, $OtherProdJars[0], $OtherProdJars[1], $McSrgJar) + $OtherProdJars[2..($OtherProdJars.Length - 1)]

foreach ($j in $ProdJars) {
    if (-not (Test-Path -LiteralPath $j)) {
        throw "Missing library jar: $j"
    }
}

if (Test-Path -LiteralPath $BuildDir) {
    Remove-Item -LiteralPath $BuildDir -Recurse -Force
}
New-Item -ItemType Directory -Path $MainClassesDir, $TestClassesDir, $ToolClassesDir, $SanitizedCpDir -Force | Out-Null

# Strip malformed Java 8 enum param annotations in temp copies so javac 17 --release 8 can read them
Write-Host "Preparing compile jars..."
& $Javac --release 8 -encoding UTF-8 -cp $AsmJar -d $ToolClassesDir (Join-Path $ProjectRoot "tools\SanitizeCompileJar.java")
if ($LASTEXITCODE -ne 0) { throw "SanitizeCompileJar compile failed" }

$SanitizedForgeClient = Join-Path $SanitizedCpDir "forge-client-compile.jar"
$SanitizedMcSrg = Join-Path $SanitizedCpDir "mc-srg-compile.jar"
& $Java -cp "$ToolClassesDir;$AsmJar" SanitizeCompileJar $ForgeClientJar $SanitizedForgeClient
if ($LASTEXITCODE -ne 0) { throw "Failed to prepare forge-client jar" }
& $Java -cp "$ToolClassesDir;$AsmJar" SanitizeCompileJar $McSrgJar $SanitizedMcSrg
if ($LASTEXITCODE -ne 0) { throw "Failed to prepare mc-srg jar" }

$CompileJars = @($SanitizedForgeClient, $OtherProdJars[0], $OtherProdJars[1], $SanitizedMcSrg) + $OtherProdJars[2..($OtherProdJars.Length - 1)]
$CompileCp = $CompileJars -join ";"

Write-Host "Compiling mod..."
$MainSources = Get-ChildItem -LiteralPath (Join-Path $ProjectRoot "src\main\java") -Recurse -Filter "*.java" |
    Select-Object -ExpandProperty FullName
& $Javac --release 8 -encoding UTF-8 -proc:none -Xlint:all,-deprecation,-path -cp $CompileCp -d $MainClassesDir @MainSources
if ($LASTEXITCODE -ne 0) { throw "Compile failed ($LASTEXITCODE)" }

Write-Host "Packaging $JarName..."
$ResRoot = Join-Path $ProjectRoot "src\main\resources"
$ManifestFile = Join-Path $ResRoot "META-INF\MANIFEST.MF"
Get-ChildItem -LiteralPath $ResRoot -Recurse -File | ForEach-Object {
    $rel = $_.FullName.Substring($ResRoot.Length + 1)
    if ($rel -ieq "META-INF\MANIFEST.MF") { return }
    $dest = Join-Path $MainClassesDir $rel
    $destDir = Split-Path -Parent $dest
    if (-not (Test-Path -LiteralPath $destDir)) {
        New-Item -ItemType Directory -Path $destDir -Force | Out-Null
    }
    Copy-Item -LiteralPath $_.FullName -Destination $dest -Force
}

& $Jar cfm $OutputJar $ManifestFile -C $MainClassesDir .
if ($LASTEXITCODE -ne 0) { throw "jar failed ($LASTEXITCODE)" }

Write-Host "Running tests..."
$TestSources = Get-ChildItem -LiteralPath (Join-Path $ProjectRoot "src\test\java") -Recurse -Filter "*.java" |
    Select-Object -ExpandProperty FullName
& $Javac --release 8 -encoding UTF-8 -proc:none -Xlint:all,-deprecation,-path -cp "$OutputJar;$CompileCp" -d $TestClassesDir @TestSources
if ($LASTEXITCODE -ne 0) { throw "Test compile failed ($LASTEXITCODE)" }

$RunCp = "$TestClassesDir;$OutputJar;$($ProdJars -join ';')"
& $Java -cp $RunCp com.pkr.pkredition.test.BytecodeVerifierTest $OutputJar @ProdJars
if ($LASTEXITCODE -ne 0) { throw "BytecodeVerifierTest failed" }

& $Java -cp $RunCp com.pkr.pkredition.test.ToolEvaluatorTest
if ($LASTEXITCODE -ne 0) { throw "ToolEvaluatorTest failed" }

& $Java -cp $RunCp com.pkr.pkredition.test.SelfUpdaterTest
if ($LASTEXITCODE -ne 0) { throw "SelfUpdaterTest failed" }

$JarInfo = Get-Item -LiteralPath $OutputJar
$Hash = (Get-FileHash -LiteralPath $OutputJar -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host ""
Write-Host "Built: $($JarInfo.FullName) ($($JarInfo.Length) bytes)"
Write-Host "SHA256: $Hash"
