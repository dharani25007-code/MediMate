from datetime import UTC, datetime, timedelta
import hashlib
from pathlib import Path
from types import SimpleNamespace
import uuid

from fastapi import HTTPException, Response
from fastapi.security import HTTPAuthorizationCredentials
import pytest

from app import main


def test_mobile_session_token_lifetime_and_logout_revocation():
    s = main.SessionLocal()
    email = f"mobile-{uuid.uuid4().hex[:8]}@medimate.local"
    user = main.User(email=email, password_hash=main.password_hash("StrongPass123!"))
    user.profile = main.Profile(full_name="Mobile Tester")
    s.add(user)
    s.commit()
    s.refresh(user)
    tok = ""
    try:
        res = main.mobile_session(user)
        tok = res["token"]
        assert res["expires_in_hours"] == 24 * 30
        assert tok

        dummy_req = SimpleNamespace(cookies={}, headers={})
        creds = HTTPAuthorizationCredentials(scheme="Bearer", credentials=tok)
        authed = main.current_user(dummy_req, creds, s)
        assert authed.id == user.id

        logout_req = SimpleNamespace(cookies={}, headers={"authorization": f"Bearer {tok}"})
        out = main.logout(logout_req, Response(), s)
        assert out == {"ok": True}

        with pytest.raises(HTTPException) as exc:
            main.current_user(dummy_req, creds, s)
        assert exc.value.status_code == 401
    finally:
        if tok:
            digest = hashlib.sha256(tok.encode()).hexdigest()
            revoked = s.get(main.RevokedSession, digest)
            if revoked:
                s.delete(revoked)
        existing = s.get(main.User, user.id)
        if existing:
            s.delete(existing)
        s.commit()
        s.close()


def test_android_apk_bundle_and_download_route():
    public_apk = Path(__file__).resolve().parents[2] / "frontend" / "public" / "medimate.apk"
    dist_apk = Path(__file__).resolve().parents[2] / "frontend" / "dist" / "medimate.apk"
    assert public_apk.is_file() and public_apk.stat().st_size > 100_000
    assert dist_apk.is_file() and dist_apk.stat().st_size == public_apk.stat().st_size

    if hasattr(main, "frontend_page"):
        resp = main.frontend_page("medimate.apk")
        assert resp.media_type == "application/vnd.android.package-archive"
        assert resp.headers.get("cache-control") == "no-cache"
        assert "MediMate.apk" in (resp.headers.get("content-disposition") or "")
