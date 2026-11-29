import hashlib
import json
import re
import tempfile
from datetime import timedelta
from pathlib import Path
from unittest.mock import patch
from django.contrib.auth import get_user_model
from django.core.management import call_command
from django.core.management.base import CommandError
from django.test import Client, TestCase, override_settings
from django.utils import timezone
from .models import AdministratorSetup, AdministratorState, AuditEvent
from .recovery import password_stamp

class AdministratorSetupTests(TestCase):
    def setUp(self):
        self.user = get_user_model().objects.create_superuser("admin", password="old-bootstrap-password-for-test")
        AdministratorState.objects.create(user=self.user, must_change_password=True, is_primary=True)
        self.token = "a" * 43
        self.setup = AdministratorSetup.objects.create(user=self.user, token_hash=hashlib.sha256(self.token.encode()).hexdigest(), expires_at=timezone.now() + timedelta(minutes=10), enabled=True, password_stamp=password_stamp(self.user))

    def payload(self):
        return {"token": self.token, "username":"admin", "new_password1": "MyOwn-Memorable-Password-12", "new_password2": "MyOwn-Memorable-Password-12"}

    def test_user_can_set_own_password_without_bootstrap_and_login_again(self):
        response = self.client.post("/administrator/setup/", self.payload())
        self.assertRedirects(response, "/manage/", fetch_redirect_response=False)
        self.assertEqual(self.client.session["_auth_user_id"], str(self.user.pk))
        self.assertFalse(AdministratorState.objects.get(user=self.user).must_change_password)
        self.client.logout()
        response = self.client.post("/manage/login/", {"username": "admin", "password": "MyOwn-Memorable-Password-12", "next": "/manage/"})
        self.assertEqual(response.status_code, 302)
        self.assertFalse(self.client.login(username="admin", password="old-bootstrap-password-for-test"))

    def test_expired_or_consumed_setup_cannot_reset_password(self):
        self.setup.expires_at = timezone.now() - timedelta(minutes=1)
        self.setup.save()
        response = self.client.post("/administrator/setup/", self.payload())
        self.assertContains(response, "已过期或已使用", status_code=404)
        self.user.refresh_from_db()
        self.assertTrue(self.user.check_password("old-bootstrap-password-for-test"))

    def test_single_use_link_and_no_password_in_audit(self):
        self.client.post("/administrator/setup/", self.payload())
        self.client.logout()
        response = self.client.post("/administrator/setup/", self.payload())
        self.assertContains(response, "已过期或已使用", status_code=404)
        self.assertNotIn(self.payload()["new_password1"], str(list(AuditEvent.objects.values())))

    def test_csrf_required_and_invalid_token_does_not_change_user(self):
        client = Client(enforce_csrf_checks=True)
        self.assertEqual(client.post("/administrator/setup/", self.payload()).status_code, 403)
        self.assertContains(self.client.post("/administrator/setup/", {**self.payload(), "token": "invalid"}), "无效")
        self.user.refresh_from_db()
        self.assertTrue(self.user.check_password("old-bootstrap-password-for-test"))

    def test_setup_page_contains_no_initial_password_or_token(self):
        response = self.client.get("/administrator/setup/")
        self.assertContains(response, "无需输入初始密码")
        self.assertNotContains(response, "old-bootstrap-password-for-test")
        self.assertNotContains(response, self.token)
        self.assertEqual(response["Referrer-Policy"], "same-origin")
        self.assertContains(response, '<meta name="referrer" content="same-origin">')
        self.assertNotContains(response, "no-referrer")

    def test_cleanup_preserves_test_account_with_user_changed_password(self):
        test_user = get_user_model().objects.create_superuser("qa-ui-test", password="Changed-By-Real-User-12")
        with tempfile.TemporaryDirectory() as directory:
            private = Path(directory) / "qa-browser.private"
            private.write_text(json.dumps({"username": "qa-ui-test", "account": "qa-panel-test", "password": "generated-old-test-password", "newPassword": "generated-new-test-password"}))
            with patch("console.management.commands.finish_browser_qa.Path", return_value=private), patch("console.management.commands.finish_browser_qa.relay.call") as remote:
                with self.assertRaises(CommandError):
                    call_command("finish_browser_qa")
                remote.assert_not_called()
            self.assertTrue(private.exists())
            self.assertTrue(get_user_model().objects.filter(pk=test_user.pk).exists())

    def test_private_setup_can_choose_username_and_inspect_after_rename(self):
        inspect=self.client.post("/administrator/setup/",{"action":"inspect","token":self.token})
        self.assertEqual(inspect.json()["username"],"admin")
        response=self.client.post("/administrator/setup/",{**self.payload(),"username":"Qianfan"})
        self.assertEqual(response.status_code,302)
        self.user.refresh_from_db();self.assertEqual(self.user.username,"Qianfan")
        self.assertTrue(AdministratorState.objects.get(user=self.user).is_primary)
        self.client.logout()
        self.assertTrue(self.client.login(username="Qianfan",password="MyOwn-Memorable-Password-12"))


@override_settings(CSRF_COOKIE_SECURE=True, SESSION_COOKIE_SECURE=True)
class AdministratorSetupHttpsCsrfTests(TestCase):
    def setUp(self):
        self.user = get_user_model().objects.create_superuser("isolated-csrf-admin", password="Old-Isolated-Password-12")
        self.token = "b" * 43
        self.setup = AdministratorSetup.objects.create(user=self.user, token_hash=hashlib.sha256(self.token.encode()).hexdigest(), expires_at=timezone.now() + timedelta(minutes=10), enabled=True, password_stamp=password_stamp(self.user))
        self.browser = Client(enforce_csrf_checks=True)
        page = self.browser.get("/administrator/setup/", secure=True)
        self.csrf = re.search(r'name="csrfmiddlewaretoken" value="([A-Za-z0-9]+)"', page.content.decode()).group(1)
        self.assertTrue(page.cookies["csrftoken"]["secure"])
        self.payload = {"token": self.token, "username": self.user.username, "csrfmiddlewaretoken": self.csrf, "new_password1": "New-Isolated-Password-12", "new_password2": "New-Isolated-Password-12"}

    def assert_unchanged(self):
        self.user.refresh_from_db()
        self.setup.refresh_from_db()
        self.assertTrue(self.user.check_password("Old-Isolated-Password-12"))
        self.assertIsNone(self.setup.used_at)

    def test_https_inspect_then_native_form_submission_logs_in(self):
        response = self.browser.post("/administrator/setup/", {"action": "inspect", "token": self.token, "csrfmiddlewaretoken": self.csrf}, secure=True, HTTP_ORIGIN="https://testserver")
        self.assertEqual(response.json(), {"username": self.user.username})
        self.assertEqual(response["Referrer-Policy"], "same-origin")
        self.assert_unchanged()
        response = self.browser.post("/administrator/setup/", self.payload, secure=True, HTTP_REFERER="https://testserver/administrator/setup/")
        self.assertRedirects(response, "/manage/", fetch_redirect_response=False)
        self.assertEqual(self.browser.session["_auth_user_id"], str(self.user.pk))
        self.user.refresh_from_db()
        self.setup.refresh_from_db()
        self.assertTrue(self.user.check_password("New-Isolated-Password-12"))
        self.assertIsNotNone(self.setup.used_at)

    def test_null_and_foreign_origins_still_rejected(self):
        for origin in ("null", "https://untrusted.example"):
            with self.subTest(origin=origin):
                response = self.browser.post("/administrator/setup/", self.payload, secure=True, HTTP_ORIGIN=origin, HTTP_REFERER="https://testserver/administrator/setup/")
                self.assertContains(response, "本次提交未保存", status_code=403)
                self.assertNotContains(response, self.token, status_code=403)
                self.assertNotContains(response, self.payload["new_password1"], status_code=403)
                self.assertNotContains(response, "DEBUG=True", status_code=403)
                self.assert_unchanged()

    def test_https_missing_referer_and_origin_still_rejected(self):
        response = self.browser.post("/administrator/setup/", self.payload, secure=True)
        self.assertEqual(response.status_code, 403)
        self.assert_unchanged()

    def test_same_origin_without_csrf_token_still_rejected(self):
        payload = {key: value for key, value in self.payload.items() if key != "csrfmiddlewaretoken"}
        response = self.browser.post("/administrator/setup/", payload, secure=True, HTTP_ORIGIN="https://testserver")
        self.assertEqual(response.status_code, 403)
        self.assert_unchanged()

    def test_rotated_csrf_cookie_can_recover_with_fresh_get(self):
        self.browser.cookies["csrftoken"] = "c" * 32
        response = self.browser.post("/administrator/setup/", self.payload, secure=True, HTTP_ORIGIN="https://testserver")
        self.assertContains(response, 'href="/administrator/setup/"', status_code=403)
        self.assertIn("no-store", response["Cache-Control"])
        self.assert_unchanged()
        page = self.browser.get("/administrator/setup/", secure=True)
        csrf = re.search(r'name="csrfmiddlewaretoken" value="([A-Za-z0-9]+)"', page.content.decode()).group(1)
        response = self.browser.post("/administrator/setup/", {**self.payload, "csrfmiddlewaretoken": csrf}, secure=True, HTTP_ORIGIN="https://testserver")
        self.assertEqual(response.status_code, 302)

    def test_invalid_form_keeps_policy_and_link_usable_for_retry(self):
        response = self.browser.post("/administrator/setup/", {**self.payload, "new_password2": "Mismatch-Password-12"}, secure=True, HTTP_ORIGIN="https://testserver")
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response["Referrer-Policy"], "same-origin")
        self.assertContains(response, '<meta name="referrer" content="same-origin">')
        self.assert_unchanged()
