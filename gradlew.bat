@rem
@rem Gradle startup script for Windows (WIFIChat - Gradle 8.7)
@rem

@if "%DEBUG%"=="" @echo off
setlocal enabledelayedexpansion

set "APP_HOME=%~dp0"
if "%APP_HOME:~-1%"=="\" set "APP_HOME=%APP_HOME:~0,-1%"

set "APP_BASE_NAME=%~n0"

if defined JAVA_HOME (
    set "JAVACMD=%JAVA_HOME%\bin\java.exe"
    if not exist "%JAVACMD%" (
        echo ERROR: JAVA_HOME is set to an invalid directory: %JAVA_HOME%
        exit /b 1
    )
) else (
    set "JAVACMD=java.exe"
)

set "CLASSPATH=%APP_HOME%\gradle\wrapper\gradle-wrapper.jar"

if not exist "%CLASSPATH%" (
    echo ERROR: gradle\wrapper\gradle-wrapper.jar is missing.
    echo Generate it once with: gradle wrapper --gradle-version 8.7
    echo Or build directly with: gradle assembleDebug
    exit /b 1
)

"%JAVACMD%" -Xmx64m -Xms64m %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=%APP_BASE_NAME%" -classpath "%CLASSPATH%" org.gradle.wrapper.GradleWrapperMain %*
exit /b %ERRORLEVEL%
