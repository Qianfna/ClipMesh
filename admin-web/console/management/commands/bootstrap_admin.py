import json
import os
from pathlib import Path
from django.contrib.auth import get_user_model
from django.core.management.base import BaseCommand
from django.db import transaction
from console.models import AdministratorState

class Command(BaseCommand):
    help = "Create the first administrator from a mounted private bootstrap file."
    def handle(self, *args, **options):
        with transaction.atomic():
            if get_user_model().objects.filter(is_superuser=True).exists():
                return
            value = json.loads(Path(os.environ.get("ADMIN_BOOTSTRAP_FILE", "/run/admin-bootstrap.json")).read_text())
            if len(value["password"]) < 20:
                raise ValueError("Bootstrap administrator password is too short")
            user = get_user_model().objects.create_superuser(username=value["username"], password=value["password"])
            AdministratorState.objects.create(user=user, must_change_password=True, is_primary=True)
        self.stdout.write("Administrator initialized; first login requires a password change.")
