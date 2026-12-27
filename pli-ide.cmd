@echo off
rem PL/I IDE launcher
start "" javaw -cp "%~dp0plic.jar" pli.ide.Ide %*
