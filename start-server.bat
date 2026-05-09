@echo off
REM Start the HackathonPS Spring Boot application
cd /d "c:\Users\Admin\Desktop\HackathonPS"
echo Starting Spring Boot Server...
call mvn spring-boot:run -DskipTests
pause
