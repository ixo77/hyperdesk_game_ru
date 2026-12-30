@echo off
set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
set "ANDROID_HOME=C:\Users\ixo77\AppData\Local\Android\Sdk"
cd /d %~dp0
call gradlew.bat assembleDebug -PappVersionName=0.1.20-dev --no-daemon
echo GRADLE_EXIT_CODE=%ERRORLEVEL%
