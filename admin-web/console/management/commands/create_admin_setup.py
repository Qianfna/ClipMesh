import hashlib
import json
import os
from pathlib import Path
import secrets
from datetime import timedelta
from django.conf import settings
from django.core.management.base import BaseCommand, CommandError
from django.db import transaction
from django.db.models import F
from django.utils import timezone
from console.models import AdministratorSetup, AuditEvent
from console.identity import primary_administrator
from console.recovery import RECOVERY_MINUTES, password_stamp, revoke_setups

class Command(BaseCommand):
    help = "Create a short-lived, one-use setup link using server operator authority. No passwords are reset by this command."
    def handle(self, *args, **options):
        user = primary_administrator()
        if user is None:
            raise CommandError("Formal admin account unavailable; no account changed")
        target = Path("/data/admin-setup.private")
        if target.exists():
            raise CommandError("Private setup handoff already exists; not overwritten")
        token = secrets.token_urlsafe(32)
        expires = timezone.now() + timedelta(minutes=RECOVERY_MINUTES)
        descriptor = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        try:
            with transaction.atomic():
                # Acquire a database write lock before reading the credential state.
                # SQLite ignores select_for_update; this serializes concurrent grants.
                type(user).objects.filter(pk=user.pk).update(last_login=F("last_login"))
                user.refresh_from_db()
                revoke_setups(user.pk)
                AdministratorSetup.objects.create(user=user, token_hash=hashlib.sha256(token.encode()).hexdigest(), expires_at=expires, enabled=True, password_stamp=password_stamp(user))
                AuditEvent.objects.create(actor="服务器运维", action="临时开启管理员恢复", target=user.get_username())
                with os.fdopen(descriptor, "w") as output:
                    json.dump({"url": settings.ADMIN_ORIGIN + "/administrator/setup/#" + token, "expiresAt": expires.isoformat(), "username": user.get_username()}, output)
        except Exception:
            target.unlink(missing_ok=True)
            raise
        self.stdout.write(f"Private, one-use administrator recovery enabled for {RECOVERY_MINUTES} minutes; closes after use or expiry. Account password unchanged.")
