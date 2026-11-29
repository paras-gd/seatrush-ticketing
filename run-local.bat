@echo off
rem ============================================================================
rem  Runs SeatRush the "Spring Boot way" on this computer:
rem    - PostgreSQL, Redis and Kafka run in Docker (infrastructure only)
rem    - the web UI is built and served BY Spring Boot
rem    - the application itself runs with:  mvnw spring-boot:run
rem  Then open http://localhost:8080
rem  Needs: Docker Desktop (running), Node.js, and Java 21 (system install or the portable copy in .tools\)
rem ============================================================================
setlocal
cd /d "%~dp0"

rem --- prefer a portable JDK 21 placed in .tools\ (no system install needed), then any installed Temurin 21
for /d %%d in (".tools\jdk-21*") do set "JAVA_HOME=%CD%\%%d"
if not defined JAVA_HOME for /d %%d in ("C:\Program Files\Eclipse Adoptium\jdk-21*") do set "JAVA_HOME=%%d"
if defined JAVA_HOME set "PATH=%JAVA_HOME%\bin;%PATH%"

java -version 2>&1 | findstr /R /C:"version .2[1-9]" >nul
if errorlevel 1 (
  echo.
  echo [X] Java 21 or newer is required but was not found. Spring Boot 3 cannot run on Java 8.
  echo     Install Temurin 21 ^(https://adoptium.net^) or unzip a JDK 21 into the .tools folder, then run this again.
  exit /b 1
)

echo [1/4] Starting PostgreSQL, Redis and Kafka in Docker...
docker compose stop backend frontend >nul 2>&1
docker compose up -d postgres redis kafka
if errorlevel 1 goto :err
echo       waiting for the services to become healthy...
:wait
for /f %%s in ('docker inspect -f "{{.State.Health.Status}}" ticketing-kafka-1 2^>nul') do set KS=%%s
if not "%KS%"=="healthy" ( timeout /t 3 /nobreak >nul & goto :wait )

echo [2/4] Building the web UI (first run downloads npm packages)...
pushd frontend
call npm install --no-audit --no-fund
if errorlevel 1 ( popd & goto :err )
call npm run build
if errorlevel 1 ( popd & goto :err )
popd

echo [3/4] Copying the UI into Spring Boot's static folder...
if exist backend\src\main\resources\static rmdir /S /Q backend\src\main\resources\static
xcopy /E /I /Y /Q frontend\dist backend\src\main\resources\static >nul

echo [4/4] Starting Spring Boot (first run downloads Maven + libraries, be patient)...
echo       Open http://localhost:8080 when you see "Started TicketingApplication".
cd backend
call "%CD%\mvnw.cmd" spring-boot:run
exit /b %errorlevel%

:err
echo.
echo [X] A step failed - read the message above.
exit /b 1
