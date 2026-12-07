"""Lightweight HTTP API server for submitting Android Voice Studio ZIPs and tracking training jobs."""

import argparse
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import queue
import re
import shlex
import shutil
import stat
import threading
import time
from typing import Dict, Optional
import uuid
import zipfile

from .config import PipelineConfig
from .pipeline import run_voice_job


_SAFE_NAME_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_-]{1,31}$")


class JobManager:
    def __init__(self, workspace_root: Path, config: Optional[PipelineConfig] = None, dry_run: bool = False):
        self.workspace_root = workspace_root
        self.workspace_root.mkdir(parents=True, exist_ok=True)
        self.config = config or PipelineConfig()
        self.dry_run = dry_run
        self._queue: "queue.Queue[Dict[str, str]]" = queue.Queue()
        self._lock = threading.Lock()
        self._daily_counts: Dict[str, int] = {}
        self._worker = threading.Thread(target=self._worker_loop, daemon=True, name="FasihJobWorker")
        self._worker.start()

    def _today_key(self) -> str:
        return time.strftime("%Y-%m-%d", time.gmtime())

    def check_and_increment_quota(self) -> bool:
        day = self._today_key()
        with self._lock:
            used = self._daily_counts.get(day, 0)
            if used >= self.config.max_jobs_per_day:
                return False
            self._daily_counts[day] = used + 1
            return True

    def submit_zip(self, zip_bytes: bytes, voice_name: str, gender: str = "male", quality: str = "compact") -> str:
        if not _SAFE_NAME_RE.match(voice_name):
            raise ValueError("Voice name must be 2-32 ASCII characters starting with a letter.")
        if gender not in ("male", "female"):
            raise ValueError("gender must be 'male' or 'female'")
        if quality not in ("compact", "premium"):
            raise ValueError("quality must be 'compact' or 'premium'")
        if len(zip_bytes) > self.config.max_upload_mb * 1024 * 1024:
            raise ValueError(f"Upload exceeds limit of {self.config.max_upload_mb} MB")
        if not self.check_and_increment_quota():
            raise PermissionError("Daily server training quota exceeded")

        job_id = uuid.uuid4().hex[:12]
        job_dir = self.workspace_root / job_id
        raw_dir = job_dir / "raw_upload"
        raw_dir.mkdir(parents=True, exist_ok=True)

        zip_tmp = job_dir / "upload.zip"
        zip_tmp.write_bytes(zip_bytes)
        raw_root = raw_dir.resolve()
        max_uncompressed = max(64 * 1024 * 1024, self.config.max_upload_mb * 4 * 1024 * 1024)
        total_uncompressed = 0
        try:
            with zipfile.ZipFile(zip_tmp, "r") as zf:
                for member in zf.infolist():
                    if stat.S_ISLNK(member.external_attr >> 16):
                        raise ValueError("Symlinks in zip upload are rejected")
                    rel = Path(member.filename)
                    if rel.is_absolute() or ".." in rel.parts:
                        raise ValueError("Unsafe zip path detected")
                    dest = (raw_root / rel).resolve()
                    if not dest.is_relative_to(raw_root):
                        raise ValueError("Zip traversal rejected")
                    if member.is_dir():
                        dest.mkdir(parents=True, exist_ok=True)
                    else:
                        dest.parent.mkdir(parents=True, exist_ok=True)
                        with zf.open(member, "r") as src, open(dest, "wb") as dst:
                            while True:
                                chunk = src.read(65536)
                                if not chunk:
                                    break
                                total_uncompressed += len(chunk)
                                if total_uncompressed > max_uncompressed:
                                    raise ValueError("Uncompressed zip payload exceeds limit")
                                dst.write(chunk)
        except Exception:
            shutil.rmtree(job_dir, ignore_errors=True)
            raise
        finally:
            if zip_tmp.exists():
                zip_tmp.unlink()

        status_path = job_dir / "job_status.json"
        status_path.write_text(
            json.dumps({"job_id": job_id, "stage": "QUEUED", "progress": 0}, indent=2),
            encoding="utf-8",
        )
        self._queue.put(
            {
                "job_id": job_id,
                "voice_name": voice_name,
                "gender": gender,
                "quality": quality,
            }
        )
        return job_id

    def get_status(self, job_id: str) -> Optional[Dict[str, object]]:
        if not re.fullmatch(r"[a-f0-9]{12}", job_id):
            return None
        p = self.workspace_root / job_id / "job_status.json"
        if not p.is_file():
            return None
        return json.loads(p.read_text(encoding="utf-8"))

    def get_package_path(self, job_id: str) -> Optional[Path]:
        st = self.get_status(job_id)
        if not st or st.get("stage") != "PACKAGED":
            return None
        zp = st.get("zip_path")
        if not zp:
            return None
        p = Path(str(zp))
        return p if p.is_file() else None

    def _worker_loop(self) -> None:
        while True:
            task = self._queue.get()
            job_id = task["job_id"]
            job_dir = self.workspace_root / job_id
            raw_dir = job_dir / "raw_upload"
            try:
                run_voice_job(
                    job_dir=job_dir,
                    raw_upload_dir=raw_dir,
                    voice_name=task["voice_name"],
                    gender=task["gender"],
                    quality=task["quality"],
                    config=self.config,
                    dry_run=self.dry_run,
                )
            except Exception as exc:
                err_payload = {
                    "job_id": job_id,
                    "stage": "FAILED",
                    "progress": 100,
                    "error": str(exc),
                }
                (job_dir / "job_status.json").write_text(
                    json.dumps(err_payload, ensure_ascii=False, indent=2),
                    encoding="utf-8",
                )
            finally:
                self._queue.task_done()


def make_handler(manager: JobManager):
    class FasihApiHandler(BaseHTTPRequestHandler):
        def _send_json(self, code: int, data: object) -> None:
            body = json.dumps(data, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self) -> None:
            path = self.path.split("?", 1)[0]
            if path == "/health":
                self._send_json(HTTPStatus.OK, {"status": "ok", "dry_run": manager.dry_run})
                return
            if path.startswith("/jobs/"):
                parts = [p for p in path.split("/") if p]
                if len(parts) == 2:
                    st = manager.get_status(parts[1])
                    if st is None:
                        self._send_json(HTTPStatus.NOT_FOUND, {"error": "job not found"})
                    else:
                        self._send_json(HTTPStatus.OK, st)
                    return
                if len(parts) == 3 and parts[2] == "download":
                    pkg = manager.get_package_path(parts[1])
                    if pkg is None:
                        self._send_json(HTTPStatus.NOT_FOUND, {"error": "package not ready or failed QC"})
                        return
                    data = pkg.read_bytes()
                    self.send_response(HTTPStatus.OK)
                    self.send_header("Content-Type", "application/zip")
                    self.send_header("Content-Disposition", f'attachment; filename="{pkg.name}"')
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                    return
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not found"})

        def do_POST(self) -> None:
            path = self.path.split("?", 1)[0]
            if path != "/jobs":
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "not found"})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid Content-Length"})
                return
            max_bytes = manager.config.max_upload_mb * 1024 * 1024
            if length <= 0 or length > max_bytes:
                self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": "invalid upload size"})
                return

            voice_name = self.headers.get("X-Voice-Name", "CustomVoice")
            gender = self.headers.get("X-Voice-Gender", "male")
            quality = self.headers.get("X-Voice-Quality", "compact")
            body = self.rfile.read(length)
            try:
                job_id = manager.submit_zip(body, voice_name=voice_name, gender=gender, quality=quality)
                self._send_json(
                    HTTPStatus.ACCEPTED,
                    {"job_id": job_id, "status_url": f"/jobs/{job_id}", "download_url": f"/jobs/{job_id}/download"},
                )
            except PermissionError as exc:
                self._send_json(HTTPStatus.TOO_MANY_REQUESTS, {"error": str(exc)})
            except ValueError as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})

        def log_message(self, format: str, *args) -> None:
            pass

    return FasihApiHandler


def serve(host: str, port: int, workspace: Path, dry_run: bool = False) -> None:
    manager = JobManager(workspace, dry_run=dry_run)
    httpd = ThreadingHTTPServer((host, port), make_handler(manager))
    print(f"Fasih pipeline server listening on http://{host}:{port} (dry_run={dry_run})")
    httpd.serve_forever()


def main() -> None:
    parser = argparse.ArgumentParser(description="Run Fasih voice build API server.")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=int(os.environ.get("PORT", "8080")))
    parser.add_argument("--workspace", type=Path, default=Path("./jobs_workspace"))
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    serve(args.host, args.port, args.workspace, dry_run=args.dry_run)


if __name__ == "__main__":
    main()
