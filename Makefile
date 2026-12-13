# OpenBench runs: make -j EXE=<name>
# The client keeps only the executable, so the jar is installed to a fixed path.

EXE      ?= kingbob
JAVA_HOME = C:/Users/ASUS/.jdks/openjdk-26.0.2
MVN       = "C:/Program Files/JetBrains/IntelliJ IDEA 2026.2.1/plugins/maven-plugin/lib/maven3/bin/mvn.cmd"
CSC       = C:/Windows/Microsoft.NET/Framework64/v4.0.30319/csc.exe
JAR_DIR   = C:/Users/ASUS/ChessTuning/OpenBench/Engines

.PHONY: all
all:
	cmd /c "set JAVA_HOME=$(JAVA_HOME)&& set PATH=$(JAVA_HOME)/bin;%PATH%&& $(MVN) -o -DskipTests package"
	cmd /c "if not exist C:\Users\ASUS\ChessTuning\OpenBench\Engines mkdir C:\Users\ASUS\ChessTuning\OpenBench\Engines"
	cmd /c "copy /Y target\KingBob.jar C:\Users\ASUS\ChessTuning\OpenBench\Engines\KingBob.jar"
	cmd /c "$(CSC) /nologo /optimize /out:$(EXE).exe tools\UciLaunch.cs"
