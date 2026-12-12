param(
    [int]$Port = 8000,
    [switch]$Reinstall
)

$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    if (-not (Test-Path ".venv\Scripts\python.exe")) {
        python -m venv .venv
        if ($LASTEXITCODE -ne 0) { throw "Failed to create Python virtual environment." }
    }

    if ($Reinstall -or -not (Test-Path ".venv\Scripts\uvicorn.exe")) {
        .\.venv\Scripts\python.exe -m pip install -r backend\requirements.txt
        if ($LASTEXITCODE -ne 0) { throw "Failed to install backend Python packages." }
    }

    if (-not (Test-Path "backend\.env")) {
        .\.venv\Scripts\python.exe -c "import secrets, pathlib; src=pathlib.Path('backend/.env.example').read_text(); pathlib.Path('backend/.env').write_text(src.replace('replace-with-a-long-random-secret', secrets.token_hex(32)))"
        if ($LASTEXITCODE -ne 0) { throw "Failed to initialize backend/.env." }
    }

    if ($Reinstall -or -not (Test-Path "frontend\node_modules\.bin\tsc.cmd")) {
        Push-Location frontend
        try {
            npm install
            if ($LASTEXITCODE -ne 0) { throw "npm install failed." }
        } finally {
            Pop-Location
        }
    }

    Push-Location frontend
    try {
        npm run build
        if ($LASTEXITCODE -ne 0) { throw "Frontend build failed." }
    } finally {
        Pop-Location
    }

    $inUse = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
    if ($inUse) {
        Write-Host "Port $Port is already in use (PID $($inUse[0].OwningProcess)). Stop that server or run: .\run-local.ps1 -Port 8001" -ForegroundColor Yellow
        exit 1
    }

    Write-Host "Starting MediMate on http://127.0.0.1:$Port (Ctrl+C to stop)..." -ForegroundColor Cyan
    & ".\.venv\Scripts\uvicorn.exe" app.main:app --app-dir backend --host 127.0.0.1 --port $Port
} finally {
    Pop-Location
}
