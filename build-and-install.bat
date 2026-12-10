@echo off
setlocal enabledelayedexpansion

echo === DupClean Studio v3.1 VS Code Builder ===

:: 1. Locate Android Studio bundled JDK (JBR)
if exist "C:\Program Files\Android\Android Studio\jbr\bin\java.exe" (
    set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
) else if exist "%LOCALAPPDATA%\Programs\Android Studio\jbr\bin\java.exe" (
    set "JAVA_HOME=%LOCALAPPDATA%\Programs\Android Studio\jbr"
)

if defined JAVA_HOME (
    set "PATH=%JAVA_HOME%\bin;%PATH%"
    echo Using JAVA_HOME: %JAVA_HOME%
) else (
    echo WARNING: Android Studio JBR not found in default paths. Using system Java if available.
)

:: 2. Locate Android SDK
if not defined ANDROID_HOME (
    if exist "%LOCALAPPDATA%\Android\Sdk" (
        set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
    ) else if exist "C:\Android\Sdk" (
        set "ANDROID_HOME=C:\Android\Sdk"
    )
)

if defined ANDROID_HOME (
    set "PATH=%ANDROID_HOME%\platform-tools;%PATH%"
    set "SDK_ESCAPED=%ANDROID_HOME:\=\\%"
    > local.properties echo sdk.dir=!SDK_ESCAPED!
    echo Using ANDROID_HOME: %ANDROID_HOME%
) else (
    echo ERROR: Android SDK not found. Set ANDROID_HOME or install SDK via Android Studio.
    exit /b 1
)

:: 3. Locate Gradle (wrapper, global, or cached Gradle distribution from Android Studio)
set "GRADLE_CMD="
if exist "gradlew.bat" (
    set "GRADLE_CMD=gradlew.bat"
) else (
    where gradle >nul 2>&1
    if !errorlevel! equ 0 (
        set "GRADLE_CMD=gradle"
    ) else (
        for /d %%D in ("%USERPROFILE%\.gradle\wrapper\dists\gradle-8.*") do (
            for /d %%H in ("%%D\*") do (
                if exist "%%H\gradle-8.*\bin\gradle.bat" (
                    for %%B in ("%%H\gradle-8.*\bin\gradle.bat") do set "GRADLE_CMD=%%~fB"
                )
            )
        )
    )
)

if not defined GRADLE_CMD (
    echo ERROR: No Gradle binary found in PATH or %USERPROFILE%\.gradle\wrapper\dists.
    echo Open the folder once in Android Studio to generate gradlew.bat, then run this script in VS Code.
    exit /b 1
)

echo Using Gradle: %GRADLE_CMD%
call "%GRADLE_CMD%" installDebug
if %errorlevel% neq 0 (
    echo Build or install failed. Check the error output above.
    exit /b %errorlevel%
)

echo Launching DupClean Studio on connected device...
adb shell am start -n com.dupclean.studio/.MainActivity
echo Done!
