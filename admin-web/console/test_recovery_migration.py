from datetime import timedelta
from django.contrib.auth.hashers import make_password
from django.db import connection
from django.db.migrations.executor import MigrationExecutor
from django.test import TransactionTestCase
from django.utils import timezone


class RecoveryMigrationTests(TransactionTestCase):
    def test_upgrade_revokes_legacy_link_without_changing_account(self):
        previous = [("console", "0003_primary_administrator")]
        current = [("console", "0004_recovery_window")]
        executor = MigrationExecutor(connection)
        executor.migrate(previous)
        try:
            old_apps = executor.loader.project_state(previous).apps
            User = old_apps.get_model("auth", "User")
            Setup = old_apps.get_model("console", "AdministratorSetup")
            hashed_password = make_password("Legacy-Isolated-Password-938")
            user = User.objects.create(username="legacy-owner", password=hashed_password, is_active=True, is_staff=True, is_superuser=True)
            setup = Setup.objects.create(user_id=user.pk, token_hash="a" * 64, expires_at=timezone.now() + timedelta(minutes=30))
            executor = MigrationExecutor(connection)
            executor.migrate(current)
            apps = executor.loader.project_state(current).apps
            migrated = apps.get_model("console", "AdministratorSetup").objects.get(pk=setup.pk)
            self.assertFalse(migrated.enabled)
            self.assertIsNotNone(migrated.used_at)
            self.assertEqual(migrated.password_stamp, "")
            unchanged = apps.get_model("auth", "User").objects.get(pk=user.pk)
            self.assertEqual(unchanged.password, hashed_password)
            self.assertEqual(unchanged.username, "legacy-owner")
        finally:
            MigrationExecutor(connection).migrate(current)
