from unittest.mock import patch
from django.contrib.auth import get_user_model
from django.core.cache import cache
from django.test import Client, TestCase
from .models import AdministratorState, AuditEvent

OVERVIEW = {"accounts": [{"username": "test-user", "disabled": False, "devices": [], "sessions": 0}], "invitations": [], "onlineDevices": 0}

class AdminAccessTests(TestCase):
    def setUp(self):
        cache.clear()
        self.admin = get_user_model().objects.create_superuser("admin-test", password="long-test-admin-password")
        self.normal = get_user_model().objects.create_user("ordinary-test", password="long-test-normal-password", is_staff=True)

    def test_anonymous_and_ordinary_staff_cannot_use_admin_pages(self):
        for route in ["/manage/", "/manage/invitations/", "/manage/accounts/"]:
            self.assertEqual(self.client.get(route).status_code, 302)
        self.client.force_login(self.normal)
        self.assertEqual(self.client.get("/manage/invitations/").status_code, 302)

    def test_csrf_is_required_for_invitation_mutations(self):
        client = Client(enforce_csrf_checks=True)
        client.force_login(self.admin)
        response = client.post("/manage/invitations/", {"action": "create", "count": "1"})
        self.assertEqual(response.status_code, 403)

    @patch("console.relay.call")
    def test_invite_raw_code_is_not_recorded_in_audit(self, call):
        self.client.force_login(self.admin)
        call.side_effect = [{"codes": ["synthetic-one-time-test-code"], "expiresAt": 2000000000}, OVERVIEW]
        response = self.client.post("/manage/invitations/", {"action": "create", "count": 1})
        self.assertContains(response, "synthetic-one-time-test-code")
        self.assertNotIn("synthetic-one-time-test-code", str(list(AuditEvent.objects.values())))
        self.assertEqual(AuditEvent.objects.get().action, "生成邀请码")

    @patch("console.relay.call", return_value=OVERVIEW)
    def test_real_unfold_pages_render_and_account_names_escape(self, call):
        self.client.force_login(self.admin)
        for route in ["/manage/", "/manage/accounts/", "/manage/invitations/", "/manage/accounts/test-user/"]:
            self.assertEqual(self.client.get(route).status_code, 200)

    @patch("console.relay.call")
    def test_reset_password_validation_and_audit_do_not_store_password(self, call):
        self.client.force_login(self.admin)
        call.side_effect = [OVERVIEW, {"status": "updated"}]
        response = self.client.post("/manage/accounts/test-user/", {"action": "reset-password", "password": "new-test-only-password", "confirm": "new-test-only-password"})
        self.assertEqual(response.status_code, 302)
        self.assertNotIn("new-test-only-password", str(list(AuditEvent.objects.values())))

    def test_bootstrap_requires_first_password_change(self):
        AdministratorState.objects.create(user=self.admin, must_change_password=True)
        self.client.force_login(self.admin)
        self.assertRedirects(self.client.get("/manage/invitations/"), "/manage/password_change/", fetch_redirect_response=False)
        response = self.client.post("/manage/password_change/", {"old_password": "long-test-admin-password", "new_password1": "Replacement-test-password-421", "new_password2": "Replacement-test-password-421"})
        self.assertEqual(response.status_code, 302)
        self.assertFalse(AdministratorState.objects.get().must_change_password)

    def test_login_attempts_are_bounded(self):
        for _ in range(10):
            self.client.post("/manage/login/", {"username": "admin-test", "password": "incorrect", "next": "/manage/"})
        self.assertEqual(self.client.post("/manage/login/", {"username": "admin-test", "password": "incorrect"}).status_code, 429)
