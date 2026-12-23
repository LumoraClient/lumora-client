@echo off
rem Lumora Social server (friends, groups, chat). Braucht Java 21 oder neuer. Anleitung: SOCIAL.md
rem Optionen: --port 25600  --bind 0.0.0.0  --data lumora-social-data  --tls-keystore server.p12
cd /d "%~dp0"
java -jar "%~dp0lumora-social-server.jar" %*
pause
