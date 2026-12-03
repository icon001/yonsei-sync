@echo off
rem Build standalone folder (bundled JRE, no Java install needed): dist\YonseiSync\YonseiSync.exe
rem Usage: run 'mvn -B package -DskipTests' first, then this file.
rem User data kept across rebuilds: lib (JDBC driver jars in lib\drivers), config, logs
setlocal
cd /d "%~dp0"
if "%JAVA_HOME%"=="" set JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-17.0.9.9-hotspot
set JP="%JAVA_HOME%\bin\jpackage.exe"
if exist dist\input rmdir /s /q dist\input
if exist dist\_keep rmdir /s /q dist\_keep
mkdir dist\_keep
for %%D in (lib config logs) do if exist dist\YonseiSync\%%D move "dist\YonseiSync\%%D" "dist\_keep\%%D" >nul
if exist dist\YonseiSync rmdir /s /q dist\YonseiSync
mkdir dist\input\lib || exit /b 1
copy /y ys-app\target\ys-app-0.2.0-SNAPSHOT.jar dist\input\ >nul || exit /b 1
copy /y ys-app\target\lib\*.jar dist\input\lib\ >nul || exit /b 1
%JP% --type app-image --name YonseiSync --input dist\input --main-jar ys-app-0.2.0-SNAPSHOT.jar ^
  --main-class kr.co.rotex.ysync.app.Main --dest dist ^
  --add-modules java.base,java.desktop,java.sql,java.naming,java.management,java.logging,java.xml,java.security.jgss,java.security.sasl,java.net.http,java.prefs,jdk.unsupported,jdk.charsets,jdk.crypto.ec ^
  --java-options "-Dysync.home=$APPDIR\.." --java-options "-Dfile.encoding=UTF-8" --arguments --show || exit /b 1
rmdir /s /q dist\input
for %%D in (lib config logs) do if exist dist\_keep\%%D (
  if exist dist\YonseiSync\%%D rmdir /s /q dist\YonseiSync\%%D
  move "dist\_keep\%%D" "dist\YonseiSync\%%D" >nul
)
rmdir /s /q dist\_keep
if not exist dist\YonseiSync\lib\drivers mkdir dist\YonseiSync\lib\drivers
echo Done: dist\YonseiSync\YonseiSync.exe
