"""Standalone FastAPI app for Arena Hub pytest (mock Arena included)."""
from pathlib import Path

from fastapi import FastAPI
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles

from backend.kai_arena_hub.router import STATIC_DIR, arena_hub_router
from tests.mock_arena_server import router as mock_router

app = FastAPI(title='KAI Arena Hub (test)')
app.include_router(arena_hub_router)
app.include_router(mock_router)
if STATIC_DIR.is_dir():
    app.mount('/static', StaticFiles(directory=str(STATIC_DIR)), name='arena-static')


@app.get('/')
async def dashboard():
    return FileResponse(STATIC_DIR / 'index.html')
