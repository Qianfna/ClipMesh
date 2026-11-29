import hashlib
import io
import json
import stat
import tempfile
from datetime import timedelta
from pathlib import Path
from unittest.mock import patch
from django.contrib.auth import get_user_model
from django.contrib.auth.hashers import make_password
from django.core.management import call_command
from django.core.management.base import CommandError
from django.test import Client, TestCase
from django.utils import timezone
from .forms import AdministratorCredentialsForm
from .models import AdministratorSetup, AdministratorState, AuditEvent
from .recovery import password_stamp, recovery_open


class RecoverySecurityTests(TestCase):
    def setUp(self):
        self.old_password = "Original-Isolated-Password-573"
        self.new_password = "Changed-Isolated-Password-629"
        self.user = get_user_model().objects.create_superuser("recovery-owner", password=self.old_password)
        AdministratorState.objects.create(user=self.user, is_primary=True, must_change_password=False)
        self.token = "s" * 43

    def grant(self, user=None, token=None, **overrides):
        user = user or self.user
        return AdministratorSetup.objects.create(**{
            "user": user, "token_hash": hashlib.sha256((token or self.token).encode()).hexdigest(),
            "expires_at": timezone.now() + timedelta(minutes=10), "enabled": True,
            "password_stamp": password_stamp(user), **overrides,
        })

    def payload(self, token=None):
        return {"token": token or self.token, "username": self.user.username, "new_password1": self.new_password, "new_password2": self.new_password}

    def assert_closed(self):
        response = self.client.get("/administrator/setup/")
        self.assertContains(response, "管理员恢复未开启", status_code=404)
        self.assertNotContains(response, "setup-form", status_code=404)
        self.assertNotIn("csrftoken", response.cookies)

    def test_default_is_closed_even_with_old_style_record(self):
        self.grant(enabled=False, password_stamp="")
        self.assert_closed()
        self.assertEqual(self.client.post("/administrator/setup/", self.payload()).status_code, 404)
        self.assertEqual(self.client.post("/administrator/setup/", {"token": self.token, "action": "inspect"}).status_code, 404)
        self.assertEqual(Client(enforce_csrf_checks=True).post("/administrator/setup/", self.payload()).status_code, 404)
        self.user.refresh_from_db()
        self.assertTrue(self.user.check_password(self.old_password))

    def test_web_password_change_revokes_every_old_link(self):
        setup = self.grant()
        second = self.grant(token="t" * 43)
        self.client.force_login(self.user)
        response = self.client.post("/manage/password_change/", {"old_password": self.old_password, "new_password1": self.new_password, "new_password2": self.new_password})
        self.assertEqual(response.status_code, 302)
        for record in (setup, second):
            record.refresh_from_db()
            self.assertFalse(record.enabled)
            self.assertIsNotNone(record.used_at)
        self.client.logout()
        self.assert_closed()
        self.assertEqual(self.client.post("/administrator/setup/", self.payload()).status_code, 404)
        self.user.refresh_from_db()
        self.assertTrue(self.user.check_password(self.new_password))

    def test_failed_password_change_does_not_revoke(self):
        setup = self.grant()
        self.client.force_login(self.user)
        response = self.client.post("/manage/password_change/", {"old_password": "incorrect", "new_password1": self.new_password, "new_password2": self.new_password})
        self.assertEqual(response.status_code, 200)
        setup.refresh_from_db()
        self.assertTrue(setup.enabled)
        self.assertIsNone(setup.used_at)

    def test_model_save_password_change_revokes_and_restoring_old_hash_cannot_reopen(self):
        setup = self.grant()
        old_hash = self.user.password
        self.user.set_password(self.new_password)
        self.user.save(update_fields=["password"])
        setup.refresh_from_db()
        self.assertFalse(setup.enabled)
        self.assertIsNotNone(setup.used_at)
        self.user.password = old_hash
        self.user.save(update_fields=["password"])
        self.assert_closed()

    def test_bulk_password_update_bypassing_signals_still_blocks_old_link(self):
        self.grant()
        get_user_model().objects.filter(pk=self.user.pk).update(password=make_password(self.new_password))
        self.assert_closed()
        self.assertEqual(self.client.post("/administrator/setup/", self.payload()).status_code, 404)

    def test_new_window_does_not_resurrect_old_password_bound_link(self):
        self.grant()
        get_user_model().objects.filter(pk=self.user.pk).update(password=make_password(self.new_password))
        self.user.refresh_from_db()
        fresh = "u" * 43
        self.grant(token=fresh)
        self.assertEqual(self.client.get("/administrator/setup/").status_code, 200)
        self.assertEqual(self.client.post("/administrator/setup/", {"action": "inspect", "token": self.token}).status_code, 404)
        self.assertEqual(self.client.post("/administrator/setup/", {"action": "inspect", "token": fresh}).json()["username"], self.user.username)

    def test_expiry_closes_without_timer_or_server_restart(self):
        self.grant(expires_at=timezone.now() - timedelta(seconds=1))
        self.assert_closed()
        self.assertFalse(recovery_open())

    def test_successful_recovery_closes_and_cannot_be_replayed(self):
        setup = self.grant()
        response = self.client.post("/administrator/setup/", self.payload())
        self.assertEqual(response.status_code, 302)
        setup.refresh_from_db()
        self.assertFalse(setup.enabled)
        self.assertIsNotNone(setup.used_at)
        self.assert_closed()
        self.client.logout()
        self.assertEqual(self.client.post("/administrator/setup/", self.payload()).status_code, 404)
        self.assertTrue(self.client.login(username=self.user.username, password=self.new_password))

    def test_password_changed_after_validation_cannot_be_overwritten_by_stale_recovery(self):
        self.grant()
        original = AdministratorCredentialsForm.is_valid
        def change_after_validation(form):
            valid = original(form)
            get_user_model().objects.filter(pk=self.user.pk).update(password=make_password("Concurrent-Owner-Password-285"))
            return valid
        with patch.object(AdministratorCredentialsForm, "is_valid", change_after_validation):
            self.assertEqual(self.client.post("/administrator/setup/", self.payload()).status_code, 404)
        self.user.refresh_from_db()
        self.assertTrue(self.user.check_password("Concurrent-Owner-Password-285"))

    def test_other_user_password_change_and_rename_do_not_revoke_owner_grant(self):
        setup = self.grant()
        other = get_user_model().objects.create_superuser("other-isolated-admin", password=self.old_password)
        other.set_password(self.new_password)
        other.save()
        self.user.username = "renamed-recovery-owner"
        self.user.save(update_fields=["username"])
        setup.refresh_from_db()
        self.assertTrue(setup.enabled)
        self.assertTrue(recovery_open())

    def test_operator_command_opens_ten_minutes_replaces_old_grant_and_audits_no_secret(self):
        old = self.grant()
        with tempfile.TemporaryDirectory() as directory:
            handoff = Path(directory) / "setup.private"
            output = io.StringIO()
            before = timezone.now()
            with patch("console.management.commands.create_admin_setup.Path", return_value=handoff):
                call_command("create_admin_setup", stdout=output)
            value = json.loads(handoff.read_text())
            token = value["url"].split("#")[1]
            self.assertEqual(len(token), 43)
            current = AdministratorSetup.objects.get(token_hash=hashlib.sha256(token.encode()).hexdigest())
            self.assertTrue(current.enabled)
            self.assertGreaterEqual(current.expires_at, before + timedelta(minutes=10))
            self.assertLess(current.expires_at, timezone.now() + timedelta(minutes=10))
            self.assertEqual(current.password_stamp, password_stamp(self.user))
            self.assertEqual(stat.S_IMODE(handoff.stat().st_mode), 0o600)
            old.refresh_from_db()
            self.assertFalse(old.enabled)
            audit = str(list(AuditEvent.objects.values()))
            self.assertIn("临时开启管理员恢复", audit)
            for secret in (token, self.old_password, self.user.password):
                self.assertNotIn(secret, audit + output.getvalue())
            self.user.refresh_from_db()
            self.assertTrue(self.user.check_password(self.old_password))

    def test_failed_handoff_creation_does_not_open_recovery(self):
        with tempfile.TemporaryDirectory() as directory:
            handoff = Path(directory) / "setup.private"
            handoff.write_text("existing")
            with patch("console.management.commands.create_admin_setup.Path", return_value=handoff):
                with self.assertRaises(CommandError):
                    call_command("create_admin_setup")
            self.assertFalse(recovery_open())
            self.assertEqual(handoff.read_text(), "existing")

    def test_operator_can_close_without_password_change(self):
        setup = self.grant()
        with tempfile.TemporaryDirectory() as directory:
            handoff = Path(directory) / "setup.private"
            handoff.write_text("unused")
            with patch("console.management.commands.close_admin_setup.Path", return_value=handoff):
                call_command("close_admin_setup", stdout=io.StringIO())
            self.assertFalse(handoff.exists())
        setup.refresh_from_db()
        self.assertFalse(setup.enabled)
        self.assert_closed()
        self.user.refresh_from_db()
        self.assertTrue(self.user.check_password(self.old_password))

    def test_valid_link_holder_can_cancel_immediately_without_password(self):
        setup = self.grant()
        response = self.client.post("/administrator/setup/", {"token": self.token, "action": "cancel"})
        self.assertEqual(response.status_code, 404)
        setup.refresh_from_db()
        self.assertFalse(setup.enabled)
        self.assert_closed()
        self.user.refresh_from_db()
        self.assertTrue(self.user.check_password(self.old_password))

    def test_wrong_link_cannot_cancel_active_recovery(self):
        setup = self.grant()
        self.assertEqual(self.client.post("/administrator/setup/", {"token": "z" * 43, "action": "cancel"}).status_code, 404)
        setup.refresh_from_db()
        self.assertTrue(setup.enabled)

    def test_staff_and_normal_user_cannot_open_recovery_over_http(self):
        staff = get_user_model().objects.create_user("ordinary-staff", is_staff=True)
        for user in (None, staff, self.user):
            browser = Client()
            if user is not None:
                browser.force_login(user)
            self.assertEqual(browser.get("/administrator/setup/").status_code, 404)
            self.assertEqual(browser.post("/administrator/setup/", {"action": "enable"}).status_code, 404)
        self.assertFalse(AdministratorSetup.objects.exists())
