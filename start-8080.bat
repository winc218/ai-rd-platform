@echo off
cd /d "C:\Users\winc2\Documents\deepseek-harness\default-workspace\ai-rd-platform\backend"
"C:\Users\winc2\Documents\deepseek-harness\default-workspace\tools\jdk-17.0.13+11\bin\java.exe" -Djava.io.tmpdir="C:\Users\winc2\Documents\deepseek-harness\default-workspace\tmp" -jar "C:\Users\winc2\Documents\deepseek-harness\default-workspace\ai-rd-platform\backend\target\ai-rd-platform-1.0.0.jar" --server.port=8080 >> "C:\Users\winc2\Documents\deepseek-harness\default-workspace\ai-rd-platform\backend\target\run-8080.log" 2>&1
