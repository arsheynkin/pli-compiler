@echo off
rem PL/I compiler launcher
rem The parallel collector: programs that store into large CHAR or BIT arrays run several
rem times faster than with the default (G1). Left out if the Java options choose a collector.
setlocal
set "PLIC_GC=-XX:+UseParallelGC"
echo.%JDK_JAVA_OPTIONS% %JAVA_TOOL_OPTIONS% | findstr /C:"GC" >nul && set "PLIC_GC="
java %PLIC_GC% -jar "%~dp0plic.jar" %*
