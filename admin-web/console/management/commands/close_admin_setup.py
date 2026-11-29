from django.core.management.base import BaseCommand
from django.db import transaction
from django.utils import timezone
from pathlib import Path
from console.models import AdministratorSetup, AuditEvent


class Command(BaseCommand):
    help = "Close outstanding administrator recovery grants using server operator authority."

    def handle(self, *args, **options):
        with transaction.atomic():
            count = AdministratorSetup.objects.filter(used_at__isnull=True).update(enabled=False, used_at=timezone.now())
            AuditEvent.objects.create(actor="服务器运维", action="关闭管理员恢复", target=f"撤销 {count} 个入口")
        Path("/data/admin-setup.private").unlink(missing_ok=True)
        self.stdout.write("Administrator recovery closed; account passwords unchanged.")
